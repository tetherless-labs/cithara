package com.gesaracino.cithara.library.queue

import androidx.annotation.Keep
import androidx.lifecycle.LiveData
import androidx.lifecycle.asLiveData
import androidx.room.withTransaction
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.OutboxDelivery
import com.gesaracino.cithara.library.outbox.OutboxHandler
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.outbox.provesNotCarriedOut
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.google.gson.Gson
import java.util.UUID
import java.util.function.Supplier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

@Keep
private data class QueueIntent(
    val desired: QueueSnapshot, val approved: QueueSnapshot? = null, val conflict: QueueSnapshot? = null,
    /**
     * Whether the server may hold the effect of a request of this change: false until one is about to be sent, and
     * again when the answer says that it was not carried out. Null: a row of an older version, which says nothing.
     */
    val dispatched: Boolean? = null,
)
@Keep
data class QueueConflict(val revision: String, val epoch: Long, val serverItems: Int, val deviceItems: Int)

/** A latest-only snapshot, guarded by a fresh comparison with the last acknowledged server state. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class QueueSnapshotOutbox(
    private val db: AppDatabase,
    private val changes: ServerChangeCounter,
    private val read: suspend (String) -> QueueRead,
    private val write: suspend (String, String, WriteOperation, List<Pair<String, String>>) -> WriteResult,
    private val schedule: () -> Unit,
    private val scope: CoroutineScope = AppCoroutines.applicationScope,
    // "Play queue sync" (queue_syncing). Off: saved snapshots wait, and go out if it is turned back on.
    private val enabled: () -> Boolean = { true },
    // The send asked for by an edit, which waits for the end of a series of edits.
    private val scheduleAfterEdit: () -> Unit = schedule,
) : OutboxHandler {
    constructor(db: AppDatabase, changes: ServerChangeCounter, reader: QueueSnapshotReader,
        writer: OutboxWriteClient, schedule: () -> Unit, enabled: () -> Boolean = { true },
        scheduleAfterEdit: () -> Unit = schedule) :
        this(db, changes, reader::read, writer::send, schedule, enabled = enabled, scheduleAfterEdit = scheduleAfterEdit)

    override val kind = KIND
    override fun isReady() = enabled()
    override fun refusalState(code: String): String = if (code == CONFLICT_CODE) CONFLICT else OutboxProcessor.REFUSED
    private val gson = Gson()
    private val verified = mutableMapOf<String, QueueSnapshot>()
    private fun intent(row: OutboxEntry) = gson.fromJson(row.payload, QueueIntent::class.java)
    private fun snapshot(row: OutboxEntry) = gson.fromJson(row.payload, QueueSnapshot::class.java)

    suspend fun enqueue(server: String, epoch: Long, desired: QueueSnapshot): Boolean = save(server, epoch) { desired }

    /**
     * Runs [desired], which reads or changes the saved queue and returns what the server is to get (null: nothing), and
     * writes that to the outbox, in one transaction under the commit fence: the saved queue and its entry are written
     * together or not at all, and neither for a library that was replaced since [epoch]. [desired] runs inside the
     * fence, so it must not call back into the outbox.
     *
     * [edit]: a change of the queue and not a save during playback. It writes an entry only while sync is on and there
     * is something to keep up to date, a queue already exchanged with the server or a change that waits. Otherwise the
     * first save during playback writes the first one, and that can replace the queue the server holds.
     */
    suspend fun save(server: String, epoch: Long, edit: Boolean = false, desired: () -> QueueSnapshot?): Boolean {
        var saved = false
        changes.commitIfCurrentSuspending(server, epoch) {
            db.withTransaction {
                val snapshot = desired() ?: return@withTransaction
                require(snapshot.ids.none { it.isBlank() } && snapshot.position != null && snapshot.position >= 0)
                if (db.serverDao().getById(server) == null) return@withTransaction
                val old = db.outboxDao().get(server, OPERATION)
                val previous = old?.takeIf { it.kind == kind }?.let(::intent)
                if (edit && (!enabled() || (previous == null && db.outboxDao().get(server, BASELINE) == null))) return@withTransaction
                val conflict = if (old?.state == CONFLICT) previous?.conflict else null
                // `approved` is the server queue the person accepted ("Keep device copy"): the baseline this snapshot may
                // overwrite. A snapshot that replaces one being sent keeps it, since that send may not be confirmed; if it
                // is, [confirmedAfterReplacement] replaces it by the confirmed value.
                val approved = if (old?.state == OutboxProcessor.SENDING) previous?.approved else null
                // A request of the replaced change may have arrived, or may be sent now.
                val dispatched = when {
                    previous == null -> false
                    old?.state == OutboxProcessor.SENDING -> true
                    else -> previous.dispatched
                }
                val value = QueueIntent(snapshot, approved = approved, conflict = conflict, dispatched = dispatched)
                val now = System.currentTimeMillis()
                db.outboxDao().put(OutboxEntry(server, OPERATION, UUID.randomUUID().toString(), kind,
                    OPERATION, gson.toJson(value), now, now, 0, if (conflict != null) CONFLICT else OutboxProcessor.PENDING))
                saved = true
            }
        }
        if (saved) if (edit) scheduleAfterEdit() else schedule()
        return saved
    }

    /** [save] for the queue's own thread. */
    fun saveBlocking(server: String, epoch: Long, edit: Boolean, desired: Supplier<QueueSnapshot?>) {
        kotlinx.coroutines.runBlocking { save(server, epoch, edit) { desired.get() } }
    }

    /**
     * The person emptied the whole queue ([write]): the change that waits is dropped with it, in the same transaction.
     * Not one in conflict, whose question stays, and not one being sent. Nothing else that empties the queue drops a
     * change: no entry is written for an empty queue, and the server keeps the one it holds.
     */
    fun clearBlocking(server: String, epoch: Long, write: Runnable) {
        kotlinx.coroutines.runBlocking {
            changes.commitIfCurrentSuspending(server, epoch) {
                db.withTransaction {
                    write.run()
                    val row = db.outboxDao().get(server, OPERATION) ?: return@withTransaction
                    if (row.kind == kind && row.state != CONFLICT && row.state != OutboxProcessor.SENDING) {
                        db.outboxDao().acknowledge(server, OPERATION, row.revision)
                    }
                }
            }
        }
    }

    fun observeConflict(server: String): LiveData<QueueConflict?> =
        combine(db.outboxDao().observe(server, OPERATION), changes.counts, changes.purgeCompletions) { row, _, _ -> row }.map { row ->
            val epoch = changes.current(server)
            var conflict: QueueConflict? = null
            changes.commitIfCurrentSuspending(server, epoch) {
                val fresh = db.outboxDao().get(server, OPERATION)
                if (row != null && fresh?.revision == row.revision && fresh.kind == kind && fresh.state == CONFLICT) {
                    val value = intent(fresh)
                    val remote = value.conflict
                    if (remote != null) conflict = QueueConflict(fresh.revision, epoch, remote.ids.size, value.desired.ids.size)
                }
            }
            conflict
        }.asLiveData()

    /** The choice applies only to the exact revision shown; stale dialogs cannot clear newer work. */
    suspend fun resolve(server: String, epoch: Long, revision: String, keepDevice: Boolean): Boolean {
        var changed = false
        changes.commitIfCurrentSuspending(server, epoch) {
            db.withTransaction {
                val row = db.outboxDao().get(server, OPERATION) ?: return@withTransaction
                if (row.kind != kind || row.state != CONFLICT || row.revision != revision) return@withTransaction
                val value = intent(row)
                val remote = value.conflict ?: return@withTransaction
                if (keepDevice) {
                    db.outboxDao().put(row.copy(revision = UUID.randomUUID().toString(),
                        payload = gson.toJson(value.copy(approved = remote, conflict = null)), state = OutboxProcessor.PENDING))
                } else {
                    putBaseline(server, remote)
                    db.outboxDao().acknowledge(server, OPERATION, revision)
                }
                changed = true
            }
        }
        if (changed && keepDevice) schedule()
        return changed
    }

    /**
     * Drops the queued snapshot on the person's request. A snapshot in conflict is dropped as "Keep server copy"
     * does (the server's queue becomes the baseline); any other is just removed and the baseline stays. Playback
     * is not touched. The exact revision, inside the epoch fence; never while it is being sent.
     */
    suspend fun discard(entry: OutboxEntry, epoch: Long): Boolean {
        if (entry.kind != kind || entry.operationId != OPERATION) return false
        if (entry.state == CONFLICT) return resolve(entry.serverId, epoch, entry.revision, keepDevice = false)
        var discarded = false
        changes.commitIfCurrentSuspending(entry.serverId, epoch) {
            db.withTransaction {
                val row = db.outboxDao().get(entry.serverId, OPERATION) ?: return@withTransaction
                if (row.kind != kind || row.revision != entry.revision || row.state == OutboxProcessor.SENDING || row.state == CONFLICT) return@withTransaction
                discarded = db.outboxDao().acknowledge(entry.serverId, OPERATION, entry.revision) == 1
            }
        }
        return discarded
    }

    fun resolveAsync(server: String, epoch: Long, revision: String, keepDevice: Boolean, completed: (Boolean) -> Unit) {
        scope.launch {
            val success = try {
                resolve(server, epoch, revision, keepDevice)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            android.os.Handler(android.os.Looper.getMainLooper()).post { completed(success) }
        }
    }

    override suspend fun send(entry: OutboxEntry): WriteResult = checkNotNull(inspectAndSend(entry, unconfirmed = false))
    override suspend fun reconcile(entry: OutboxEntry): WriteResult? = inspectAndSend(entry, unconfirmed = true)

    /**
     * Null, only for an [unconfirmed] save: the read gave no queue (it failed or was refused), so nothing was learnt
     * and the save stays unconfirmed. Such a row has no timed wake-up: it is read again at the next event. A waiting
     * save that may have arrived is not refused by a refused read, which says nothing about it: it becomes unconfirmed.
     * A failed read leaves it waiting, to be tried again like any other.
     */
    private suspend fun inspectAndSend(entry: OutboxEntry, unconfirmed: Boolean): WriteResult? {
        val value = intent(entry)
        val mayHaveArrived = value.dispatched != false
        val current = when (val answer = read(entry.serverId)) {
            is QueueRead.Fresh -> answer.snapshot
            QueueRead.Authentication -> return WriteResult.AuthenticationRequired(entry.revision, "QUEUE_AUTH")
            // A failed or refused read says nothing about a save that may have arrived.
            is QueueRead.Refused -> return when {
                unconfirmed -> null
                mayHaveArrived -> WriteResult.Uncertain(entry.revision, "QUEUE_UNCONFIRMED")
                else -> WriteResult.Refused(entry.revision, answer.code)
            }
            QueueRead.Unavailable -> return if (unconfirmed) null else WriteResult.Retryable(entry.revision, "QUEUE_READ_UNAVAILABLE")
        }
        if (current.sameContent(value.desired)) {
            verified[entry.revision] = current
            return WriteResult.Confirmed(entry.revision)
        }
        val baseline = db.outboxDao().get(entry.serverId, BASELINE)?.let(::snapshot)
        val expected = value.approved ?: baseline
        if (expected == null) {
            // The first sync has nothing to compare with (a new install, an update or an edited server): the
            // server's queue is the starting point, not a conflict. The phone's queue then replaces it.
            putWhileClaimed(entry) { putBaseline(entry.serverId, current) }
        } else if (current != expected) {
            return conflict(entry, value, current)
        }
        val params = value.desired.ids.map { "id" to it } +
            listOfNotNull(value.desired.current?.let { "current" to it }, value.desired.position?.let { "position" to it.toString() })
        // Marked before anything is sent, for exactly the claimed revision.
        val sending = value.copy(dispatched = true)
        db.outboxDao().updatePayload(entry.serverId, OPERATION, entry.revision, gson.toJson(sending))
        val outcome = write(entry.serverId, entry.revision, WriteOperation.SAVE_PLAY_QUEUE, params)
        if (!mayHaveArrived && outcome.provesNotCarriedOut())
            db.outboxDao().updatePayload(entry.serverId, OPERATION, entry.revision, gson.toJson(value))
        if (outcome !is WriteResult.Confirmed) return outcome
        return when (val after = read(entry.serverId)) {
            is QueueRead.Fresh -> if (after.snapshot.sameContent(value.desired)) {
                verified[entry.revision] = after.snapshot
                WriteResult.Confirmed(entry.revision)
            } else conflict(entry, sending, after.snapshot)
            else -> WriteResult.Uncertain(entry.revision, "QUEUE_CONFIRMATION_UNAVAILABLE")
        }
    }

    private suspend fun conflict(entry: OutboxEntry, value: QueueIntent, remote: QueueSnapshot): WriteResult {
        // Persist the conflict before returning, so interruption cannot accidentally replay it. For the claimed revision only.
        putWhileClaimed(entry) {
            db.outboxDao().updatePayload(entry.serverId, OPERATION, entry.revision, gson.toJson(value.copy(approved = null, conflict = remote)))
            db.outboxDao().updateDelivery(entry.serverId, OPERATION, entry.revision, CONFLICT, entry.attempts, entry.nextAttemptAt)
        }
        return WriteResult.Refused(entry.revision, CONFLICT_CODE)
    }

    /**
     * A local write made while the row is sent, which runs outside the commit fence: it takes the fence for the claim's
     * epoch and writes only while the row still has the claimed revision, so after a purge or a replacement of the row it
     * writes nothing. (Recording the baseline of a confirmed send whose row was replaced is the job of [confirmedAfterReplacement]; nothing is recorded yet.)
     */
    private suspend fun putWhileClaimed(entry: OutboxEntry, write: suspend () -> Unit) {
        val epoch = OutboxDelivery.current(entry.serverId)?.epoch ?: changes.current(entry.serverId)
        changes.commitIfCurrentSuspending(entry.serverId, epoch) {
            db.withTransaction {
                if (db.outboxDao().get(entry.serverId, OPERATION)?.revision == entry.revision) write()
            }
        }
    }

    override suspend fun confirmed(entry: OutboxEntry) {
        putBaseline(entry.serverId, checkNotNull(verified.remove(entry.revision)))
    }

    /**
     * The server confirmed the queue of [entry] but a newer snapshot replaced its row while it was sent. The confirmed
     * queue is the baseline the newer snapshot is compared with (so it does not end in a false conflict, and the person
     * is not asked), and the newer row's `approved` (the older server state) no longer holds. Under the commit fence.
     */
    override suspend fun confirmedAfterReplacement(entry: OutboxEntry) {
        val confirmed = verified.remove(entry.revision) ?: return
        putBaseline(entry.serverId, confirmed)
        val newer = db.outboxDao().get(entry.serverId, OPERATION)?.takeIf { it.kind == kind && it.revision != entry.revision } ?: return
        val value = intent(newer)
        if (value.approved != null) {
            db.outboxDao().updatePayload(entry.serverId, OPERATION, newer.revision, gson.toJson(value.copy(approved = null)))
        }
    }

    private suspend fun putBaseline(server: String, value: QueueSnapshot) {
        db.outboxDao().put(OutboxEntry(server, BASELINE, UUID.randomUUID().toString(), BASELINE,
            BASELINE, gson.toJson(value), 0, 0, 0, BASELINE))
    }

    companion object {
        const val KIND = "play-queue-snapshot"
        const val OPERATION = "play-queue-snapshot"
        const val BASELINE = "play-queue-baseline"
        const val CONFLICT = "conflict"
        private const val CONFLICT_CODE = "QUEUE_CONFLICT"
    }
}
