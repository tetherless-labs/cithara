package com.gesaracino.cithara.library.radio

import androidx.annotation.Keep
import androidx.room.withTransaction
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.OutboxDelivery
import com.gesaracino.cithara.library.outbox.OutboxHandler
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.PreparedWriteAnswer
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.outbox.provesNotCarriedOut
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.subsonic.capability.AnswerEvidence
import com.gesaracino.cithara.subsonic.capability.CapabilityState
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.google.gson.Gson
import java.util.UUID

@Keep
private data class RadioIntent(
    val key: String, val serverId: String?, val action: String,
    val name: String, val stream: String, val homepage: String?,
    val baseline: RadioStationValue? = null, val beforeIds: List<String>? = null,
    val sent: RadioStationValue? = null, val candidateId: String? = null,
    val deleteAfterCreate: Boolean = false,
    /** Why the last delivery attempt did not deliver (a [RadioDeliveryReason]); cleared when a new revision is saved. */
    val reason: String? = null,
    /**
     * Whether the change's request was dispatched: false until the pre-dispatch write (made for exactly the claimed
     * revision) records true; a change saved over one that was dispatched, or over one being sent, keeps true. Null: a
     * payload saved before the marker existed, which says nothing. Only false is proof that nothing was sent, and true is
     * never proof that the server applied the change.
     */
    val dispatched: Boolean? = null,
    /**
     * True while every dispatch of an edit or deletion was answered as not carried out: the server does not hold the
     * change, although [dispatched] says that a request left.
     */
    val notCarriedOut: Boolean? = null,
)
/**
 * Why a queued station change is not delivered, kept in the payload of its row (so it survives a restart) and shown by
 * the overlay as [InternetRadioStation.pendingReason]. Only these names are stored: never a server message, an
 * address or a credential. A row without a reason (waiting, conflict, uncertain, or not tried yet) has none.
 */
object RadioDeliveryReason {
    /** The server has no internet radio (documented API version or documented server limit). Nothing was sent. */
    const val NOT_SUPPORTED = "not-supported"
    /** The station list, read before every change, was refused with "not authorized" (Subsonic error 50). Nothing was sent. */
    const val PERMISSION_BEFORE_SEND = "permission-before-send"
    /** The station list, read before every change, was refused for another reason than a permission. Nothing was sent. */
    const val REFUSED_BEFORE_SEND = "refused-before-send"
    /** The change itself was refused with "not authorized" (Subsonic error 50). The request was sent. */
    const val PERMISSION_AFTER_SEND = "permission-after-send"
    /**
     * The server is not answering normally (an error, a missing route, an unreadable answer, 421, 425, 429, a redirect, a
     * bodiless 502, 503 or 504); the change is not delivered yet and will be tried again. It may come from the station list read
     * before the change or from the write itself, so this does not say whether the request was sent.
     */
    const val SERVER_PROBLEM = "server-problem"
    /** The server could not be reached; it will be tried again. Nothing was sent. */
    const val UNREACHABLE = "unreachable"
    /** The request was sent and answered as "sign in" (HTTP 401 or an authentication error): the server did nothing. */
    const val AUTHENTICATION_AFTER_SEND = "authentication-after-send"
    /** The server refused the change for another reason. The request was sent. */
    const val REFUSED_AFTER_SEND = "refused-after-send"
    /** The change cannot be sent as it is (no station id, or an unknown action): a local data error. Nothing was sent. */
    const val NOT_SENT_INVALID = "not-sent-invalid"

    /**
     * The reason of a stored row as the app reads it. A development build once stored "server-unavailable" (a removed
     * state in which nothing was sent): it is read as [SERVER_PROBLEM], which says the same to the user and to Keep.
     */
    @JvmStatic
    fun normalize(reason: String?): String? = if (reason == LEGACY_SERVER_UNAVAILABLE) SERVER_PROBLEM else reason
    private const val LEGACY_SERVER_UNAVAILABLE = "server-unavailable"

    /** True when the request of the change reached the server and was refused (the other reasons say nothing about it). */
    @JvmStatic
    fun requestWasSent(reason: String?): Boolean = reason == PERMISSION_AFTER_SEND || reason == REFUSED_AFTER_SEND || reason == AUTHENTICATION_AFTER_SEND
}

/**
 * Whether a creation's request may have been dispatched: its marker is true, or absent (a row of an older version, which
 * says nothing), or the dispatched station is recorded. Only the marker false is proof that nothing was sent.
 */
private fun mayHaveBeenDispatched(value: RadioIntent) = value.sent != null || (value.action == "create" && value.dispatched != false)

/**
 * Whether the server may hold the effect of an edit or deletion: a request of it left, or may have (a row of an older
 * version says nothing), and no answer says that it was not carried out. Such a change is never refused because of a
 * read. A creation is not covered here: one that may have arrived is not sent again but looked for in the list.
 */
private fun mayHaveArrived(value: RadioIntent) = value.action != "create" && value.dispatched != false && value.notCarriedOut != true

/**
 * The one rule of "Keep on this device", for the button and for [RadioOutbox.keepOnDevice]: a new station may be kept
 * only when no attempt can have created it on the server. A refused creation whose request was dispatched ([sent])
 * qualifies only when its reason guarantees that the server did not create the station (a permission refusal or a
 * refusal after sending); one with no reason is an old row whose write may have been read as "not supported" while the
 * server created the station, so it is treated as sent, in every state. A creation that was never dispatched, one
 * waiting for sign-in (a dispatched one only when the answer said "sign in") qualify; one waiting on a server problem qualifies only when it was never dispatched.
 */
object RadioKeepOnDevice {
    /**
     * [state] is the outbox state (without a deletion prefix); [action] is `create`, `update` or `delete`. [sent] is
     * [mayHaveBeenDispatched]: false only for a creation that was provably never dispatched.
     */
    @JvmStatic
    fun allowed(action: String?, state: String?, reason: String?, sent: Boolean): Boolean {
        if (action != "create") return false
        // A dispatched creation with no reason is a row of an older version: the server may have created the station, in any state.
        if (sent && reason == null) return false
        return when (state) {
            OutboxProcessor.REFUSED -> !sent || reason == RadioDeliveryReason.PERMISSION_AFTER_SEND || reason == RadioDeliveryReason.REFUSED_AFTER_SEND
            // A dispatched creation waiting for sign-in needs the reason that says the server did nothing.
            OutboxProcessor.AUTH -> !sent || reason == RadioDeliveryReason.AUTHENTICATION_AFTER_SEND
            // The reason says that no write was dispatched (the list read failed), which only a creation that was provably
            // never dispatched can say: a dispatched or legacy one (an edit clears its reason, a failed read stores a new one)
            // may have been created by the attempt that was sent before.
            OutboxProcessor.RETRY -> !sent && RadioDeliveryReason.normalize(reason) == RadioDeliveryReason.SERVER_PROBLEM
            else -> false
        }
    }
}

@Keep
private data class RadioMapping(val serverId: String)

/** Server-scoped station intents; unknown creation outcomes are never replayed automatically. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class RadioOutbox(
    private val db: AppDatabase,
    private val changes: ServerChangeCounter,
    private val read: suspend (String) -> RadioRead,
    private val write: suspend (String, String, WriteOperation, List<Pair<String, String>>) -> WriteResult,
    private val needsHomepage: (String) -> Boolean,
    /** The evaluator for a server's radio operations (see [RadioCapabilities]). */
    private val capabilities: (String) -> OperationCapabilities = { RadioCapabilities.forServer(it) },
    /** When given, the write whose answer also carries its evidence; [write] is then not used. */
    private val writeWithEvidence: (suspend (String, String, WriteOperation, List<Pair<String, String>>) -> PreparedWriteAnswer)? = null,
    /** Bumped inside the commit fence by every writer of the radio cache or mapping; the list read compares it (OBR-004). */
    val radioRevision: RadioRevision = RadioRevision(),
) : OutboxHandler {
    constructor(db: AppDatabase, changes: ServerChangeCounter, reader: RadioSnapshotReader,
        writer: OutboxWriteClient, radioRevision: RadioRevision = RadioRevision()) : this(db, changes, reader::read, writer::send,
        { server -> ServerPolicies.isActive(ServerPolicies.AMPACHE_RADIO_STATION_NEEDS_HOMEPAGE_URL, ServerProfileStore().get(server), false) },
        { server -> RadioCapabilities.forServer(server) }, writer::sendAnswer, radioRevision)

    override val kind = KIND
    override fun refusalState(code: String): String = if (code == CONFLICT_CODE) CONFLICT else OutboxProcessor.REFUSED
    private val gson = Gson()
    private val confirmedCreates = mutableMapOf<String, RadioStationValue>()
    private fun parse(row: OutboxEntry): RadioIntent = gson.fromJson(row.payload, RadioIntent::class.java)
        .let { it.copy(reason = RadioDeliveryReason.normalize(it.reason)) }
    private fun operation(key: String) = "radio:$key"
    private fun mapping(key: String) = "radio-map:$key"
    private fun normalHomepage(value: String?) = value?.trim()?.takeIf { it.isNotEmpty() }
    private fun same(station: RadioStationValue, value: RadioStationValue) =
        station.name == value.name && station.stream == value.stream && normalHomepage(station.homepage) == normalHomepage(value.homepage)
    private fun desired(value: RadioIntent) = RadioStationValue(value.serverId.orEmpty(), value.name, value.stream, normalHomepage(value.homepage))

    suspend fun create(server: String, epoch: Long, name: String, stream: String, homepage: String?): String? {
        val temp = "pending_radio_${UUID.randomUUID()}"
        return if (enqueue(server, epoch, RadioIntent(temp, null, CREATE, name, stream, homepage, dispatched = false))) temp else null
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
                // A creation that was provably never dispatched (marker false) is unsent in every state, a claimed one included:
                // its pre-dispatch write is conditional on this revision, so replacing or dropping the row stops it.
                val unsent = previous?.action == CREATE && previous.dispatched == false
                if (previous?.action == CREATE && incoming.action == DELETE &&
                    (unsent || old.state in setOf(OutboxProcessor.PENDING, OutboxProcessor.RETRY, OutboxProcessor.AUTH, OutboxProcessor.REFUSED))) {
                    db.outboxDao().acknowledge(server, old.operationId, old.revision)
                    saved = true
                    return@withTransaction
                }
                val resolvedId = mapped ?: previous?.serverId ?: incoming.serverId
                val value = when {
                    previous?.action == CREATE && incoming.action == UPDATE -> {
                        val merged = previous.copy(name = incoming.name, stream = incoming.stream, homepage = incoming.homepage, reason = null)
                        // An older row that is sent again anyway: the record of the earlier request must not hold the new one back.
                        if (previous.dispatched == null && old?.state in SENT_AGAIN_STATES) merged.copy(sent = null, beforeIds = null) else merged
                    }
                    previous?.action == CREATE && incoming.action == DELETE -> previous.copy(deleteAfterCreate = true, reason = null)
                    incoming.action == CREATE -> incoming
                    else -> {
                        val baseline = previous?.baseline ?: resolvedId?.let { id -> db.internetRadioStationDao().getById(server, id) }
                            ?.let { cache -> RadioStationValue(cache.id, cache.name.orEmpty(), cache.streamUrl.orEmpty(), cache.homePageUrl) }
                        // A request of the replaced change may have been sent, or may be sent now.
                        val dispatched = if (previous == null) false else if (old.state == OutboxProcessor.SENDING) true else previous.dispatched
                        val notCarriedOut = previous?.notCarriedOut?.takeIf { old?.state != OutboxProcessor.SENDING }
                        if (incoming.action == DELETE && baseline != null) incoming.copy(key = key, serverId = resolvedId,
                            name = baseline.name, stream = baseline.stream, homepage = baseline.homepage, baseline = baseline,
                            dispatched = dispatched, notCarriedOut = notCarriedOut)
                        else incoming.copy(key = key, serverId = resolvedId, baseline = baseline, dispatched = dispatched,
                            notCarriedOut = notCarriedOut)
                    }
                }
                val uncertainCreate = previous?.action == CREATE && !unsent && old?.state in setOf(OutboxProcessor.SENDING, OutboxProcessor.UNCERTAIN)
                val state = if (uncertainCreate) OutboxProcessor.UNCERTAIN else OutboxProcessor.PENDING
                val now = System.currentTimeMillis()
                db.outboxDao().put(OutboxEntry(server, operation(key), UUID.randomUUID().toString(), kind,
                    operation(key), gson.toJson(value), now, now, 0, state))
                saved = true
            }
        }
        return saved
    }

    /**
     * A new station that a version without the dispatch mark sent and left waiting for sign-in: that version also said
     * "sign in" for an HTTP 403, so the server may hold the station. It recorded [RadioIntent.sent] only immediately
     * before the request. Not a row that waited to be tried again (the request never left) or was refused.
     */
    private fun leftUnknownByAnOlderVersion(value: RadioIntent, state: String?) =
        value.action == CREATE && value.dispatched == null && value.sent != null && state !in SENT_AGAIN_STATES

    override suspend fun send(entry: OutboxEntry): WriteResult {
        if (!leftUnknownByAnOlderVersion(parse(entry), entry.state)) return checkNotNull(deliver(entry, unconfirmed = false))
        // Looked for in a fresh list like any unconfirmed creation, and not sent again.
        reconcile(entry)
        return WriteResult.Uncertain(entry.revision, "RADIO_CREATE_UNRESOLVED")
    }

    /**
     * Null, only for an [unconfirmed] edit or deletion that may have been sent: the read gave no station list (it failed
     * or was refused), so nothing was learnt and the change stays unconfirmed. Such a row has no timed wake-up: it is
     * read again at the next event. A waiting one that may have arrived is not refused by a refused list, which says
     * nothing about it: it becomes unconfirmed. A failed read leaves it waiting, to be tried again like any other.
     */
    private suspend fun deliver(entry: OutboxEntry, unconfirmed: Boolean): WriteResult? {
        var value = parse(entry)
        // The change is being sent again: the reason of the last attempt no longer holds, for the list and the Radio tab alike.
        if (value.reason != null) {
            value = value.copy(reason = null)
            db.outboxDao().updatePayload(entry.serverId, entry.operationId, entry.revision, gson.toJson(value))
        }
        val operation = when (value.action) {
            CREATE -> WriteOperation.CREATE_INTERNET_RADIO_STATION
            UPDATE -> WriteOperation.UPDATE_INTERNET_RADIO_STATION
            DELETE -> WriteOperation.DELETE_INTERNET_RADIO_STATION
            else -> return finish(entry, value, WriteResult.Refused(entry.revision, "INVALID_RADIO_ACTION"), RadioDeliveryReason.NOT_SENT_INVALID)
        }
        // Only the documented API version or a documented server limit refuses a change; nothing negative is ever recorded.
        if (capabilities(entry.serverId).state(operation.path) == CapabilityState.NOT_SUPPORTED)
            return finish(entry, value, WriteResult.Refused(entry.revision, "NOT_SUPPORTED"), RadioDeliveryReason.NOT_SUPPORTED)
        val listed = read(entry.serverId)
        // A sign-in answer is handled as on a first attempt.
        if (mayHaveArrived(value) && listed !is RadioRead.Fresh && listed != RadioRead.Authentication) {
            if (unconfirmed) return null
            // A refused list; a read that failed is handled below.
            if (listed != RadioRead.Unavailable && listed != RadioRead.ServerProblem)
                return WriteResult.Uncertain(entry.revision, "RADIO_UNCONFIRMED")
        }
        val fresh = when (listed) {
            is RadioRead.Fresh -> listed.stations
            RadioRead.Authentication -> return finish(entry, value, WriteResult.AuthenticationRequired(entry.revision, "RADIO_AUTH"), null)
            // The reason of a refused list says that nothing was sent: only for a change no attempt has sent.
            RadioRead.NotAuthorized -> return finish(entry, value, WriteResult.Refused(entry.revision, LIST_NOT_AUTHORIZED),
                RadioDeliveryReason.PERMISSION_BEFORE_SEND.takeIf { value.dispatched == false })
            RadioRead.Refused -> return finish(entry, value, WriteResult.Refused(entry.revision, LIST_REFUSED),
                RadioDeliveryReason.REFUSED_BEFORE_SEND.takeIf { value.dispatched == false })
            // No internet radio on this server: refused. The write operation itself is not recorded: the server was never asked for it.
            RadioRead.Unsupported -> return finish(entry, value, WriteResult.Refused(entry.revision, "NOT_SUPPORTED"), RadioDeliveryReason.NOT_SUPPORTED)
            RadioRead.Unavailable -> return finish(entry, value, WriteResult.Retryable(entry.revision, "RADIO_READ_UNAVAILABLE"), RadioDeliveryReason.UNREACHABLE)
            RadioRead.ServerProblem -> return finish(entry, value, WriteResult.Retryable(entry.revision, "RADIO_SERVER_PROBLEM"), RadioDeliveryReason.SERVER_PROBLEM)
        }
        if (value.action == CREATE) {
            val sent = desired(value)
            val prepared = value.copy(beforeIds = fresh.map { it.id }, sent = sent, candidateId = null, reason = null, dispatched = true)
            // The dispatch marker, written for exactly this revision before anything is sent: if the row was replaced or
            // dropped since the claim (an edit merged into the creation, a deletion), nothing is dispatched.
            if (db.outboxDao().updatePayload(entry.serverId, entry.operationId, entry.revision, gson.toJson(prepared)) != 1)
                return WriteResult.Retryable(entry.revision, "REPLACED")
            val answer = perform(entry, operation, prepared)
            val result = answer.result
            // Only an answer that says the request was not handled lets a creation be sent again. HTTP 403 alone does not
            // say whether the station was created, so it is neither refused (which offers "Keep on this device") nor resent.
            val unresolved = result is WriteResult.Retryable && result.code !in NOT_HANDLED_CODES ||
                result is WriteResult.Refused && result.code == "HTTP_403"
            if (unresolved) return finish(entry, prepared, WriteResult.Uncertain(entry.revision, "RADIO_CREATE_UNRESOLVED"), null)
            if (result !is WriteResult.Confirmed) return finish(entry, prepared, result, writeReason(answer))
            val after = read(entry.serverId) as? RadioRead.Fresh ?: return finish(entry, prepared, WriteResult.Uncertain(entry.revision, "RADIO_CREATE_UNRESOLVED"), null)
            val matches = candidates(prepared, after.stations)
            if (matches.size != 1) return finish(entry, prepared, WriteResult.Uncertain(entry.revision, "RADIO_CREATE_UNRESOLVED"), null)
            confirmedCreates[entry.revision] = matches.single()
            return WriteResult.Confirmed(entry.revision)
        }
        val current = fresh.firstOrNull { it.id == value.serverId }
        if (value.action == DELETE && current == null) return WriteResult.Confirmed(entry.revision)
        if (value.action == UPDATE) {
            if (current != null && same(current, desired(value))) return WriteResult.Confirmed(entry.revision)
            if (current == null || value.baseline == null || !same(current, value.baseline))
                return finish(entry, value, WriteResult.Refused(entry.revision, CONFLICT_CODE), null)
        }
        // Marked before anything is sent, so that a later read that is refused does not settle the change.
        val arrivedBefore = mayHaveArrived(value)
        val prepared = value.copy(dispatched = true, notCarriedOut = null)
        db.outboxDao().updatePayload(entry.serverId, entry.operationId, entry.revision, gson.toJson(prepared))
        val answer = perform(entry, operation, prepared)
        // Every such answer also has a reason, so [finish] saves this with it.
        val answered = if (!arrivedBefore && answer.result.provesNotCarriedOut()) prepared.copy(notCarriedOut = true) else prepared
        return finish(entry, answered, answer.result, writeReason(answer))
    }

    /**
     * Keeps [reason] in the payload of the row of exactly this revision (the row is still being sent, and a newer
     * revision is not touched), so that it survives a restart, then returns [result]. A confirmed change has no row left.
     * [stored] is the payload the row holds now.
     */
    private suspend fun finish(entry: OutboxEntry, stored: RadioIntent, result: WriteResult, reason: String?): WriteResult {
        if (result !is WriteResult.Confirmed && stored.reason != reason) {
            db.outboxDao().updatePayload(entry.serverId, entry.operationId, entry.revision, gson.toJson(stored.copy(reason = reason)))
        }
        return result
    }

    /** What a refused or retried write says about the change: a refusal says the request was sent; a retry says it was not delivered (yet). */
    private fun writeReason(answer: PerformedWrite): String? = when (val result = answer.result) {
        is WriteResult.Refused -> when {
            result.code == "MISSING_RADIO_ID" -> RadioDeliveryReason.NOT_SENT_INVALID
            answer.evidence is AnswerEvidence.Authorization -> RadioDeliveryReason.PERMISSION_AFTER_SEND
            else -> RadioDeliveryReason.REFUSED_AFTER_SEND
        }
        is WriteResult.AuthenticationRequired -> RadioDeliveryReason.AUTHENTICATION_AFTER_SEND
        is WriteResult.Retryable -> if (result.code in UNREACHABLE_CODES) RadioDeliveryReason.UNREACHABLE else RadioDeliveryReason.SERVER_PROBLEM
        else -> null
    }

    override suspend fun reconcile(entry: OutboxEntry): WriteResult? {
        val value = parse(entry)
        // A creation that was never dispatched is simply sent; a dispatched or legacy one is never resent blindly.
        if (value.action != CREATE || value.dispatched == false) return deliver(entry, unconfirmed = true)
        val after = read(entry.serverId) as? RadioRead.Fresh ?: return null
        val matches = candidates(value, after.stations)
        // Even a single new exact match could be another client's station. Ask the user.
        val candidate = matches.singleOrNull()?.id
        if (candidate != value.candidateId) {
            // Exactly this revision (the row is claimed, not locked); the commit puts the row back to `uncertain`.
            db.outboxDao().updatePayload(entry.serverId, entry.operationId, entry.revision, gson.toJson(value.copy(candidateId = candidate)))
        }
        return null
    }

    private fun candidates(value: RadioIntent, stations: List<RadioStationValue>): List<RadioStationValue> {
        val before = value.beforeIds ?: return emptyList()
        val sent = value.sent ?: return emptyList()
        return stations.filter { it.id !in before && same(it, sent) }
    }

    private class PerformedWrite(val result: WriteResult, val evidence: AnswerEvidence?)

    private suspend fun perform(entry: OutboxEntry, operation: WriteOperation, value: RadioIntent): PerformedWrite {
        val params = mutableListOf<Pair<String, String>>()
        if (operation != WriteOperation.CREATE_INTERNET_RADIO_STATION) params += "id" to (value.serverId
            ?: return PerformedWrite(WriteResult.Refused(entry.revision, "MISSING_RADIO_ID"), null))
        if (operation != WriteOperation.DELETE_INTERNET_RADIO_STATION) {
            params += "name" to value.name; params += "streamUrl" to value.stream
            val homepage = if (value.homepage.isNullOrBlank() && needsHomepage(entry.serverId)) " " else value.homepage
            if (homepage != null) params += "homepageUrl" to homepage
        }
        val answer = writeWithEvidence?.invoke(entry.serverId, entry.revision, operation, params)
            ?: PreparedWriteAnswer(write(entry.serverId, entry.revision, operation, params))
        val evidence = answer.evidence
        val result = answer.result
        // Only an answered success is remembered, for this operation alone: a write answer never proves that the operation
        // is missing. A capability learnt from the answer belongs to the library the claim was made for: not recorded
        // after it changed.
        if (result is WriteResult.Confirmed && evidence is AnswerEvidence.Ok)
            OutboxDelivery.recordIfCurrent(entry.serverId) { capabilities(entry.serverId).record(operation.path, evidence) }
        return PerformedWrite(result, evidence)
    }

    override fun neverDispatched(entry: OutboxEntry): Boolean =
        try { parse(entry).let { it.action == CREATE && it.dispatched == false } } catch (_: Exception) { false }

    /**
     * The server confirmed [entry] but a newer revision replaced its row while it was sent. The confirmed effect is
     * recorded under the commit fence:
     * - a creation confirmed with a unique new match (identity unambiguous: [confirmedCreates] is set only then): the
     *   mapping and the cache entry, and the newer revision, which was merged into the creation, becomes the update or
     *   deletion of the new station that the person asked for, as [resolveCandidate] does. A creation not confirmed that
     *   way never gets here, and its newer row stays on the reconcile path;
     * - an update: the cache entry, and the newer update's baseline becomes the confirmed value, so it does not end in a
     *   false conflict with what this device just wrote.
     */
    override suspend fun confirmedAfterReplacement(entry: OutboxEntry) {
        val value = parse(entry)
        val server = entry.serverId
        radioRevision.bump(server)
        val newer = db.outboxDao().get(server, operation(value.key))?.takeIf { it.kind == kind && it.revision != entry.revision }
        val newerValue = newer?.let { try { parse(it) } catch (_: Exception) { null } }
        when (value.action) {
            CREATE -> {
                val station = confirmedCreates.remove(entry.revision) ?: return
                putMapping(server, value.key, station.id)
                db.internetRadioStationDao().insertFor(server, cache(station))
                if (newer == null || newerValue?.action != CREATE) return
                if (newerValue.deleteAfterCreate || !same(station, desired(newerValue))) {
                    val followUp = newerValue.copy(serverId = station.id, action = if (newerValue.deleteAfterCreate) DELETE else UPDATE,
                        baseline = station, beforeIds = null, sent = null, candidateId = null, deleteAfterCreate = false, reason = null, dispatched = false)
                    db.outboxDao().put(newer.copy(revision = UUID.randomUUID().toString(), payload = gson.toJson(followUp), state = OutboxProcessor.PENDING))
                } else db.outboxDao().acknowledge(server, newer.operationId, newer.revision)
            }
            UPDATE -> {
                val confirmed = desired(value)
                db.internetRadioStationDao().insertFor(server, cache(confirmed))
                if (newer != null && newerValue?.action == UPDATE) {
                    db.outboxDao().updatePayload(server, newer.operationId, newer.revision, gson.toJson(newerValue.copy(baseline = confirmed)))
                }
            }
        }
    }

    override suspend fun confirmed(entry: OutboxEntry) {
        val value = parse(entry)
        radioRevision.bump(entry.serverId)
        val station = if (value.action == CREATE) confirmedCreates.remove(entry.revision) else desired(value)
        if (value.action == DELETE) {
            value.serverId?.let { db.internetRadioStationDao().deleteById(entry.serverId, it) }
        } else if (station != null) {
            if (value.action == CREATE) putMapping(entry.serverId, value.key, station.id)
            db.internetRadioStationDao().insertFor(entry.serverId, cache(station))
        }
    }

    /**
     * Drops a station change that is in conflict with the server, refused, waiting for sign-in or waiting to be tried
     * again after the server did not answer, for exactly [revision]: the station then shows the server version.
     * Any other state (waiting, sending, uncertain) is left alone.
     */
    suspend fun discard(server: String, epoch: Long, key: String, revision: String): Boolean {
        var discarded = false
        changes.commitIfCurrentSuspending(server, epoch) {
            db.withTransaction {
                val row = db.outboxDao().get(server, operation(key)) ?: return@withTransaction
                if (row.kind != kind || row.revision != revision) return@withTransaction
                if (row.state !in DISCARDABLE_STATES) return@withTransaction
                radioRevision.bump(server)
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
        OutboxStore(db, changes).discard(entry.serverId, epoch, entry.operationId, entry.revision, kind) { radioRevision.bump(entry.serverId) }

    /**
     * Turns a new station that no attempt can have created on the server into a station of this device, for exactly
     * [revision], and drops its queued change, in one transaction inside the server's commit fence. A change being sent
     * is `sending` and is left alone ([RadioKeepOnDevice]), so the two never overlap. Only a created station that is refused (any reason), waits for
     * sign-in, or waits to be tried again because the server did not answer normally is kept, as [RadioKeepOnDevice]
     * decides: a refused creation that was dispatched needs a reason that guarantees the server did not create it. A waiting, sending, uncertain or conflicting
     * change, an edit and a deletion are left alone. A local station with the same name, stream and home page is
     * reused; otherwise one is added. Returns whether the station was kept.
     */
    suspend fun keepOnDevice(server: String, epoch: Long, key: String, revision: String): Boolean {
        var kept = false
        changes.commitIfCurrentSuspending(server, epoch) {
            db.withTransaction {
                val row = db.outboxDao().get(server, operation(key)) ?: return@withTransaction
                if (row.kind != kind || row.revision != revision) return@withTransaction
                val value = try { parse(row) } catch (_: Exception) { return@withTransaction }
                if (value.action != CREATE || value.deleteAfterCreate) return@withTransaction
                if (!RadioKeepOnDevice.allowed(value.action, row.state, value.reason, mayHaveBeenDispatched(value))) return@withTransaction
                val homepage = normalHomepage(value.homepage)
                val stations = db.internetRadioStationDao()
                val existing = stations.getLocal().any {
                    it.name == value.name && it.streamUrl == value.stream && normalHomepage(it.homePageUrl) == homepage
                }
                radioRevision.bump(server)
                if (!existing) {
                    stations.insert(InternetRadioStationCache(id = "local_${UUID.randomUUID()}", name = value.name, streamUrl = value.stream,
                        homePageUrl = homepage, source = InternetRadioStationCache.SOURCE_LOCAL))
                }
                if (db.outboxDao().acknowledge(server, row.operationId, row.revision) != 1) error("the change disappeared")
                db.outboxDao().get(server, mapping(key))?.let { db.outboxDao().acknowledge(server, it.operationId, it.revision) }
                kept = true
            }
        }
        return kept
    }

    /**
     * The candidate is accepted only for the exact revision after another fresh verification. The verification (a
     * station-list read, bounded at [READ_TIMEOUT_MILLIS]) is sent with no lock held; the candidate is adopted inside
     * the commit fence only if the epoch and the row's revision are unchanged (T2). The read runs under the epoch
     * check of an [OutboxDelivery], so an answer of a replaced library records no capability.
     */
    suspend fun resolveCandidate(server: String, epoch: Long, key: String, revision: String): Boolean {
        var resolved = false
        val row = db.outboxDao().get(server, operation(key)) ?: return false
        if (row.kind != kind || row.revision != revision || row.state != OutboxProcessor.UNCERTAIN) return false
        val value = parse(row)
        val candidate = value.candidateId ?: return false
        val fresh = try {
            kotlinx.coroutines.withTimeoutOrNull(READ_TIMEOUT_MILLIS) {
                kotlinx.coroutines.withContext(OutboxDelivery(server, epoch, null, changes)) { read(server) }
            }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null } as? RadioRead.Fresh ?: return false
        val matches = candidates(value, fresh.stations)
        val station = matches.singleOrNull()?.takeIf { it.id == candidate } ?: return false
        changes.commitIfCurrentSuspending(server, epoch) {
            db.withTransaction {
                val current = db.outboxDao().get(server, operation(key)) ?: return@withTransaction
                if (current.revision != revision || current.state != OutboxProcessor.UNCERTAIN) return@withTransaction
                radioRevision.bump(server)
                putMapping(server, key, station.id)
                db.internetRadioStationDao().insertFor(server, cache(station))
                if (value.deleteAfterCreate || !same(station, desired(value))) {
                    val followUp = value.copy(serverId = station.id, action = if (value.deleteAfterCreate) DELETE else UPDATE,
                        baseline = station, beforeIds = null, sent = null, candidateId = null, deleteAfterCreate = false, reason = null, dispatched = false)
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
        /** The bound of the station-list read of [resolveCandidate]. */
        const val READ_TIMEOUT_MILLIS = 110_000L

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
                station.pendingReason = RadioDeliveryReason.normalize(value.reason)
                station.pendingAction = value.action
                station.pendingSent = mayHaveBeenDispatched(value)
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
        /** The states in which an older new station is sent again, although it was recorded as sent. */
        private val SENT_AGAIN_STATES = setOf(OutboxProcessor.RETRY, OutboxProcessor.REFUSED)
        private val DISCARDABLE_STATES = setOf(CONFLICT, OutboxProcessor.REFUSED, OutboxProcessor.AUTH, OutboxProcessor.RETRY)
        private const val CONFLICT_CODE = "RADIO_CONFLICT"
        private const val LIST_NOT_AUTHORIZED = "RADIO_NOT_AUTHORIZED"
        private const val LIST_REFUSED = "RADIO_READ_REFUSED"
        private val UNREACHABLE_CODES = setOf("NETWORK_BEFORE_DISPATCH", "SERVER_UNAVAILABLE", "OFFLINE")
        private val NOT_HANDLED_CODES = setOf("NETWORK_BEFORE_DISPATCH", "SERVER_UNAVAILABLE", "HTTP_421", "HTTP_425")
    }
}
