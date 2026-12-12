package com.gesaracino.cithara.library.rating

import androidx.annotation.Keep
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.asLiveData
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.OutboxHandler
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.google.gson.Gson

/** Item type is part of the key: identical IDs in different catalogues do not collide. */
@Keep
enum class RatingItemType { SONG, ALBUM, ARTIST }

@Keep
data class RatingIntent(val itemType: RatingItemType, val itemId: String, val desired: Int)
data class RatingState(val desired: Int, val confirmed: Int?, val state: String, val revision: String) {
    val refused: Boolean get() = state == OutboxProcessor.REFUSED
    val pending: Boolean get() = !refused && state != CONFIRMED

    /** The rating waits for a new sign-in (the server refused the saved credentials); it is still [pending]. */
    val signInNeeded: Boolean get() = state == OutboxProcessor.AUTH
    companion object { const val CONFIRMED = "confirmed" }
    val visible: Int? get() = if (pending) desired else confirmed
}

/** A durable overlay: sync reads may refresh Room, but cannot overwrite pending intent. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class RatingOutbox(
    private val db: AppDatabase,
    private val store: OutboxStore,
    private val changes: ServerChangeCounter,
    private val writer: suspend (String, String, WriteOperation, List<Pair<String, String>>) -> WriteResult,
    private val zeroUnsupported: (String) -> Boolean,
) : OutboxHandler {
    constructor(db: AppDatabase, store: OutboxStore, changes: ServerChangeCounter, writer: OutboxWriteClient) : this(
        db, store, changes, writer::send,
        { server -> ServerPolicies.isActive(ServerPolicies.AMPACHE_ZERO_VALUED_PARAMETERS_DROPPED, ServerProfileStore().get(server), false) },
    )

    override val kind = KIND
    private val gson = Gson()
    private fun parse(payload: String): RatingIntent = gson.fromJson(payload, RatingIntent::class.java)
    private fun key(type: RatingItemType, id: String) = "rating:${type.name}:$id"

    /** The pending value and the outbox row commit in one transaction, behind the server and epoch fence. */
    suspend fun enqueue(serverId: String, epoch: Long, type: RatingItemType, id: String, desired: Int, now: Long): Boolean {
        require(id.isNotBlank() && desired in 0..5)
        val operation = key(type, id)
        val value = RatingIntent(type, id, desired)
        return store.enqueue(serverId, epoch, operation, kind, operation, gson.toJson(value), now,
            projection = { db.userItemStateDao().setPending(serverId, type.name, id, desired) })
    }

    /** Java screens can observe pending, refused and the last confirmed value without coroutines. */
    fun observe(serverId: String, type: RatingItemType, id: String): LiveData<RatingState?> {
        return observe(serverId, changes.current(serverId), type, id)
    }

    /** Observe only the server generation captured by the screen that requested this state. */
    fun observe(serverId: String, epoch: Long, type: RatingItemType, id: String): LiveData<RatingState?> {
        val rows = db.userItemStateDao().observe(serverId, type.name, id).asLiveData()
        val epochs = changes.counts.asLiveData()
        val purges = changes.purgeCompletions.asLiveData()
        val output = MediatorLiveData<RatingState?>()
        fun publish() {
            val state = rows.value?.let {
                RatingState(it.pendingRating ?: it.rating ?: 0, it.confirmedRating,
                    it.outboxState ?: RatingState.CONFIRMED, it.outboxRevision ?: "")
            }
            if (!changes.deliverIfCurrent(serverId, epoch, Runnable { output.value = state })) output.value = null
        }
        output.addSource(rows) { publish() }
        output.addSource(epochs) { publish() }
        output.addSource(purges) { publish() }
        return output
    }

    /** A zero rating on a server that cannot clear ratings is refused before it is sent ("ZERO_UNSUPPORTED"). */
    fun isUnsupportedZero(serverId: String, desired: Int): Boolean = desired == 0 && zeroUnsupported(serverId)

    override suspend fun send(entry: OutboxEntry): WriteResult {
        val intent = parse(entry.payload)
        if (isUnsupportedZero(entry.serverId, intent.desired)) return WriteResult.Refused(entry.revision, "ZERO_UNSUPPORTED")
        val result = writer(entry.serverId, entry.revision, WriteOperation.SET_RATING,
            listOf("id" to intent.itemId, "rating" to intent.desired.toString()))
        // Assigning a value is safe to retry after an uncertain result.
        return if (result is WriteResult.Uncertain) WriteResult.Retryable(entry.revision, result.code) else result
    }

    override suspend fun reconcile(entry: OutboxEntry): WriteResult = WriteResult.Retryable(entry.revision, "RETRY_ASSIGNMENT")

    override suspend fun confirmed(entry: OutboxEntry) {
        val intent = parse(entry.payload)
        db.userItemStateDao().confirm(entry.serverId, intent.itemType.name, intent.itemId, intent.desired, System.currentTimeMillis())
    }

    /**
     * Drops a queued rating on the person's request: the pending value is cleared with the row, so the
     * stars show the confirmed value again, as after a refusal. The exact revision, inside the epoch fence.
     */
    suspend fun discard(entry: OutboxEntry, epoch: Long): Boolean {
        val intent = try { parse(entry.payload) } catch (_: RuntimeException) { null } ?: return false
        return store.discard(entry.serverId, epoch, entry.operationId, entry.revision, KIND) {
            db.userItemStateDao().updatePending(entry.serverId, intent.itemType.name, intent.itemId, null)
        }
    }

    companion object { const val KIND = "rating" }
}
