package com.gesaracino.cithara.library.radio

import androidx.annotation.Keep
import androidx.room.withTransaction
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.OutboxHandler
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.subsonic.profile.Capabilities
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.google.gson.Gson
import java.util.UUID

@Keep
private data class RadioIntent(
    val key: String, val serverId: String?, val action: String,
    val name: String, val stream: String, val homepage: String?,
    val baseline: RadioStationValue? = null, val beforeIds: List<String>? = null,
    val sent: RadioStationValue? = null, val candidateId: String? = null,
    val deleteAfterCreate: Boolean = false,
)
@Keep
private data class RadioMapping(val serverId: String)

/** Server-scoped station intents; unknown creation outcomes are never replayed automatically. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class RadioOutbox(
    private val db: AppDatabase,
    private val changes: ServerChangeCounter,
    private val read: suspend (String) -> RadioRead,
    private val write: suspend (String, String, WriteOperation, List<Pair<String, String>>) -> WriteResult,
    private val allowed: (String, String) -> Boolean,
    private val recordUnsupported: (String, String) -> Unit,
    private val needsHomepage: (String) -> Boolean,
) : OutboxHandler {
    constructor(db: AppDatabase, changes: ServerChangeCounter, reader: RadioSnapshotReader,
        writer: OutboxWriteClient) : this(db, changes, reader::read, writer::send,
        { server, operation -> Capabilities(serverId = { server }).shouldCall(operation) },
        { server, operation -> Capabilities(serverId = { server }).record(operation, ApiOutcome.NotSupported) },
        { server -> ServerPolicies.isActive(ServerPolicies.AMPACHE_RADIO_STATION_NEEDS_HOMEPAGE_URL, ServerProfileStore().get(server), false) })

    override val kind = KIND
    override fun refusalState(code: String): String = if (code == CONFLICT_CODE) CONFLICT else OutboxProcessor.REFUSED
    private val gson = Gson()
    private val confirmedCreates = mutableMapOf<String, RadioStationValue>()
    private fun parse(row: OutboxEntry): RadioIntent = gson.fromJson(row.payload, RadioIntent::class.java)
    private fun operation(key: String) = "radio:$key"
    private fun mapping(key: String) = "radio-map:$key"
    private fun normalHomepage(value: String?) = value?.trim()?.takeIf { it.isNotEmpty() }
    private fun same(station: RadioStationValue, value: RadioStationValue) =
        station.name == value.name && station.stream == value.stream && normalHomepage(station.homepage) == normalHomepage(value.homepage)
    private fun desired(value: RadioIntent) = RadioStationValue(value.serverId.orEmpty(), value.name, value.stream, normalHomepage(value.homepage))

    suspend fun create(server: String, epoch: Long, name: String, stream: String, homepage: String?): String? {
        val temp = "pending_radio_${UUID.randomUUID()}"
        return if (enqueue(server, epoch, RadioIntent(temp, null, CREATE, name, stream, homepage))) temp else null
    }

    suspend fun edit(server: String, epoch: Long, id: String, name: String, stream: String, homepage: String?): Boolean =
        enqueue(server, epoch, RadioIntent(id, id, UPDATE, name, stream, homepage))

    suspend fun delete(server: String, epoch: Long, id: String): Boolean =
        enqueue(server, epoch, RadioIntent(id, id, DELETE, "", "", null))

    private suspend fun enqueue(server: String, epoch: Long, incoming: RadioIntent): Boolean {
        var saved = false
        changes.commitIfCurrentSuspending(server, epoch) {
            db.withTransaction {
                if (db.serverDao().getById(server) == null) return@withTransaction
                val mapped = db.outboxDao().get(server, mapping(incoming.key))?.let { gson.fromJson(it.payload, RadioMapping::class.java).serverId }
                val key = incoming.key
                val old = db.outboxDao().get(server, operation(key))
                val previous = old?.takeIf { it.kind == kind }?.let(::parse)
                if ((previous?.action == DELETE || previous?.deleteAfterCreate == true) && incoming.action == UPDATE) return@withTransaction
                if (previous?.action == CREATE && incoming.action == DELETE && old.state in setOf(OutboxProcessor.PENDING, OutboxProcessor.RETRY, OutboxProcessor.AUTH, OutboxProcessor.REFUSED)) {
                    db.outboxDao().acknowledge(server, old.operationId, old.revision)
                    saved = true
                    return@withTransaction
                }
                val resolvedId = mapped ?: previous?.serverId ?: incoming.serverId
                val value = when {
                    previous?.action == CREATE && incoming.action == UPDATE -> previous.copy(name = incoming.name, stream = incoming.stream, homepage = incoming.homepage)
                    previous?.action == CREATE && incoming.action == DELETE -> previous.copy(deleteAfterCreate = true)
                    incoming.action == CREATE -> incoming
                    else -> {
                        val baseline = previous?.baseline ?: resolvedId?.let { id -> db.internetRadioStationDao().getById(server, id) }
                            ?.let { cache -> RadioStationValue(cache.id, cache.name.orEmpty(), cache.streamUrl.orEmpty(), cache.homePageUrl) }
                        if (incoming.action == DELETE && baseline != null) incoming.copy(key = key, serverId = resolvedId,
                            name = baseline.name, stream = baseline.stream, homepage = baseline.homepage, baseline = baseline)
                        else incoming.copy(key = key, serverId = resolvedId, baseline = baseline)
                    }
                }
                val uncertainCreate = previous?.action == CREATE && old?.state in setOf(OutboxProcessor.SENDING, OutboxProcessor.UNCERTAIN)
                val state = if (uncertainCreate) OutboxProcessor.UNCERTAIN else OutboxProcessor.PENDING
                val now = System.currentTimeMillis()
                db.outboxDao().put(OutboxEntry(server, operation(key), UUID.randomUUID().toString(), kind,
                    operation(key), gson.toJson(value), now, now, 0, state))
                saved = true
            }
        }
        return saved
    }

    override suspend fun send(entry: OutboxEntry): WriteResult {
        val value = parse(entry)
        val operation = when (value.action) {
            CREATE -> WriteOperation.CREATE_INTERNET_RADIO_STATION
            UPDATE -> WriteOperation.UPDATE_INTERNET_RADIO_STATION
            DELETE -> WriteOperation.DELETE_INTERNET_RADIO_STATION
            else -> return WriteResult.Refused(entry.revision, "INVALID_RADIO_ACTION")
        }
        if (!allowed(entry.serverId, operation.path)) return WriteResult.Refused(entry.revision, "NOT_SUPPORTED")
        val fresh = when (val result = read(entry.serverId)) {
            is RadioRead.Fresh -> result.stations
            RadioRead.Authentication -> return WriteResult.AuthenticationRequired(entry.revision, "RADIO_AUTH")
            RadioRead.Unavailable -> return WriteResult.Retryable(entry.revision, "RADIO_READ_UNAVAILABLE")
        }
        if (value.action == CREATE) {
            val sent = desired(value)
            val prepared = value.copy(beforeIds = fresh.map { it.id }, sent = sent, candidateId = null)
            db.outboxDao().put(entry.copy(payload = gson.toJson(prepared), state = OutboxProcessor.SENDING))
            val answer = perform(entry, operation, prepared)
            if (answer is WriteResult.Retryable && answer.code != "NETWORK_BEFORE_DISPATCH" && answer.code != "SERVER_UNAVAILABLE")
                return WriteResult.Uncertain(entry.revision, "RADIO_CREATE_UNRESOLVED")
            if (answer !is WriteResult.Confirmed) return answer
            val after = read(entry.serverId) as? RadioRead.Fresh ?: return WriteResult.Uncertain(entry.revision, "RADIO_CREATE_UNRESOLVED")
            val matches = candidates(prepared, after.stations)
            if (matches.size != 1) return WriteResult.Uncertain(entry.revision, "RADIO_CREATE_UNRESOLVED")
            confirmedCreates[entry.revision] = matches.single()
            return WriteResult.Confirmed(entry.revision)
        }
        val current = fresh.firstOrNull { it.id == value.serverId }
        if (value.action == DELETE && current == null) return WriteResult.Confirmed(entry.revision)
        if (value.action == UPDATE) {
            if (current != null && same(current, desired(value))) return WriteResult.Confirmed(entry.revision)
            if (current == null || value.baseline == null || !same(current, value.baseline)) return WriteResult.Refused(entry.revision, CONFLICT_CODE)
        }
        return perform(entry, operation, value)
    }

    override suspend fun reconcile(entry: OutboxEntry): WriteResult? {
        val value = parse(entry)
        if (value.action != CREATE) return send(entry)
        val after = read(entry.serverId) as? RadioRead.Fresh ?: return null
        val matches = candidates(value, after.stations)
        // Even a single new exact match could be another client's station. Ask the user.
        val candidate = matches.singleOrNull()?.id
        if (candidate != value.candidateId) {
            db.outboxDao().put(entry.copy(payload = gson.toJson(value.copy(candidateId = candidate)), state = OutboxProcessor.UNCERTAIN))
        }
        return null
    }

    private fun candidates(value: RadioIntent, stations: List<RadioStationValue>): List<RadioStationValue> {
        val before = value.beforeIds ?: return emptyList()
        val sent = value.sent ?: return emptyList()
        return stations.filter { it.id !in before && same(it, sent) }
    }

    private suspend fun perform(entry: OutboxEntry, operation: WriteOperation, value: RadioIntent): WriteResult {
        val params = mutableListOf<Pair<String, String>>()
        if (operation != WriteOperation.CREATE_INTERNET_RADIO_STATION) params += "id" to (value.serverId ?: return WriteResult.Refused(entry.revision, "MISSING_RADIO_ID"))
        if (operation != WriteOperation.DELETE_INTERNET_RADIO_STATION) {
            params += "name" to value.name; params += "streamUrl" to value.stream
            val homepage = if (value.homepage.isNullOrBlank() && needsHomepage(entry.serverId)) " " else value.homepage
            if (homepage != null) params += "homepageUrl" to homepage
        }
        val result = write(entry.serverId, entry.revision, operation, params)
        if (result is WriteResult.Refused && result.code == "NOT_SUPPORTED") recordUnsupported(entry.serverId, operation.path)
        return result
    }

    override suspend fun confirmed(entry: OutboxEntry) {
        val value = parse(entry)
        val station = if (value.action == CREATE) confirmedCreates.remove(entry.revision) else desired(value)
        if (value.action == DELETE) {
            value.serverId?.let { db.internetRadioStationDao().deleteById(entry.serverId, it) }
        } else if (station != null) {
            if (value.action == CREATE) putMapping(entry.serverId, value.key, station.id)
            db.internetRadioStationDao().insertFor(entry.serverId, cache(station))
        }
    }

    /**
     * Drops a station change that is in conflict with the server (or refused), for exactly [revision]: the
     * station then shows the server version. Any other state (waiting, sending, uncertain) is left alone.
     */
    suspend fun discard(server: String, epoch: Long, key: String, revision: String): Boolean {
        var discarded = false
        changes.commitIfCurrentSuspending(server, epoch) {
            db.withTransaction {
                val row = db.outboxDao().get(server, operation(key)) ?: return@withTransaction
                if (row.kind != kind || row.revision != revision) return@withTransaction
                if (row.state != CONFLICT && row.state != OutboxProcessor.REFUSED) return@withTransaction
                discarded = db.outboxDao().acknowledge(server, row.operationId, row.revision) == 1
            }
        }
        return discarded
    }

    /**
     * Drops a queued station change in any state on the person's request (the list of waiting changes): the station
     * list is the server's again, as the overlay is built from the rows alone. The exact revision, inside the epoch
     * fence; never while it is being sent. A station whose creation was uncertain may exist on the server: the
     * next fresh list shows it.
     */
    suspend fun discard(entry: OutboxEntry, epoch: Long): Boolean =
        OutboxStore(db, changes).discard(entry.serverId, epoch, entry.operationId, entry.revision, kind)

    /** The candidate is accepted only for the exact revision after another fresh verification. */
    suspend fun resolveCandidate(server: String, epoch: Long, key: String, revision: String): Boolean {
        var resolved = false
        changes.commitIfCurrentSuspending(server, epoch) {
            val row = db.outboxDao().get(server, operation(key)) ?: return@commitIfCurrentSuspending
            if (row.kind != kind || row.revision != revision || row.state != OutboxProcessor.UNCERTAIN) return@commitIfCurrentSuspending
            val value = parse(row)
            val candidate = value.candidateId ?: return@commitIfCurrentSuspending
            val fresh = read(server) as? RadioRead.Fresh ?: return@commitIfCurrentSuspending
            val matches = candidates(value, fresh.stations)
            val station = matches.singleOrNull()?.takeIf { it.id == candidate } ?: return@commitIfCurrentSuspending
            db.withTransaction {
                val current = db.outboxDao().get(server, operation(key)) ?: return@withTransaction
                if (current.revision != revision || current.state != OutboxProcessor.UNCERTAIN) return@withTransaction
                putMapping(server, key, station.id)
                db.internetRadioStationDao().insertFor(server, cache(station))
                if (value.deleteAfterCreate || !same(station, desired(value))) {
                    val followUp = value.copy(serverId = station.id, action = if (value.deleteAfterCreate) DELETE else UPDATE,
                        baseline = station, beforeIds = null, sent = null, candidateId = null, deleteAfterCreate = false)
                    db.outboxDao().put(current.copy(revision = UUID.randomUUID().toString(), payload = gson.toJson(followUp), state = OutboxProcessor.PENDING))
                } else db.outboxDao().acknowledge(server, current.operationId, revision)
                resolved = true
            }
        }
        return resolved
    }

    private suspend fun putMapping(server: String, key: String, id: String) {
        val op = mapping(key)
        db.outboxDao().put(OutboxEntry(server, op, UUID.randomUUID().toString(), MAPPING, op,
            gson.toJson(RadioMapping(id)), 0, 0, 0, MAPPING))
    }
    private fun cache(station: RadioStationValue) = InternetRadioStationCache(id = station.id, name = station.name,
        streamUrl = station.stream, homePageUrl = station.homepage, source = InternetRadioStationCache.SOURCE_SUBSONIC)

    fun overlay(server: String, input: List<InternetRadioStation>): List<InternetRadioStation> = overlay(db, server, input)

    companion object {
        /** Called off the main thread for saved and refreshed station lists. */
        @JvmStatic fun overlay(db: AppDatabase, server: String, input: List<InternetRadioStation>): List<InternetRadioStation> {
            val stations = input.associateBy { it.id }.toMutableMap()
            for (row in db.outboxDao().forKindSync(server, KIND)) {
                val value = try { Gson().fromJson(row.payload, RadioIntent::class.java) } catch (_: Exception) { continue }
                val id = value.serverId ?: value.key
                val station = InternetRadioStation(id = id, name = value.name, streamUrl = value.stream, homePageUrl = value.homepage)
                station.pendingState = if (value.action == DELETE || value.deleteAfterCreate) "delete:${row.state}" else row.state
                station.pendingRevision = row.revision
                station.pendingKey = value.key
                station.pendingCandidate = value.candidateId
                stations[id] = station
            }
            return stations.values.sortedBy { it.name.orEmpty().lowercase() }
        }

        const val KIND = "radio-write"
        private const val MAPPING = "radio-mapping"
        private const val CREATE = "create"
        private const val UPDATE = "update"
        private const val DELETE = "delete"
        private const val CONFLICT = "conflict"
        private const val CONFLICT_CODE = "RADIO_CONFLICT"
    }
}
