package com.gesaracino.cithara.library.outbox

import androidx.room.withTransaction
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.plays.PlayReportOutbox
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import java.util.UUID
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext

/** Transactional foundation; feature code owns the versioned payload and conflict policy. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class OutboxStore(
    private val db: AppDatabase,
    private val changes: ServerChangeCounter,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val onEnqueued: () -> Unit = {},
) {
    /**
     * Capture the epoch before preparing the edit. The projection and intent commit together,
     * or neither does. Each replacement receives a new revision, even for the same operation ID.
     * Projection must use this database and must not perform network work.
     */
    suspend fun enqueue(
        serverId: String, epoch: Long, operationId: String, kind: String,
        orderingKey: String, payload: String, createdAt: Long,
        preparePayload: (suspend (OutboxEntry?) -> String)? = null,
        projection: suspend () -> Unit,
    ): Boolean {
        require(serverId.isNotBlank() && operationId.isNotBlank() && kind.isNotBlank())
        var saved = false
        changes.commitIfCurrentSuspending(serverId, epoch) {
            db.withTransaction {
                if (db.serverDao().getById(serverId) != null) {
                    val prepared = preparePayload?.invoke(db.outboxDao().get(serverId, operationId)) ?: payload
                    projection()
                    db.outboxDao().put(OutboxEntry(serverId, operationId, UUID.randomUUID().toString(),
                        kind, orderingKey, prepared, createdAt, createdAt, 0, "pending"))
                    saved = true
                }
            }
        }
        if (saved) onEnqueued()
        return saved
    }

    /**
     * Puts the server's rows paused for authentication (`auth`) back to `pending` and requests
     * delivery. Called when the active server's sign-in flag clears (an authenticated answer: a
     * ping answered `ok`, a successful sync, a successful sign-in) and once at process start
     * (`OutboxAuthResume`). A server that still refuses sends the rows back to `auth`. It requests
     * delivery only when a row resumed: likes and plays have no `auth` state, so when the flag
     * clears `OutboxAuthResume` requests their delivery itself.
     */
    suspend fun resumeAuthentication(serverId: String, now: Long) {
        val epoch = changes.current(serverId)
        var resumed = 0
        changes.commitIfCurrentSuspending(serverId, epoch) {
            resumed = db.outboxDao().resumeAuthentication(serverId, now)
        }
        if (resumed > 0) onEnqueued()
    }

    /**
     * Makes the server's backed-off rows (`retry`) due at [now]: called when the server is reachable
     * again, so they are not left waiting for a delay that was earned while it was out of reach.
     * Runs in the server's epoch fence, like every write to the table. The processor still sends the
     * rows of one ordering key in order. One row keeps its time: the single retry of an uncertain play
     * (`play-report` due exactly [PlayReportOutbox.RETRY_DELAY_MILLIS] after it was queued) waits its hour
     * even when the connection comes back sooner. Returns how many rows were made due; requests no
     * delivery (the caller does, after this).
     */
    suspend fun makeRetryDue(serverId: String, now: Long): Int {
        val epoch = changes.current(serverId)
        var due = 0
        changes.commitIfCurrentSuspending(serverId, epoch) {
            due = db.outboxDao().makeRetryDue(serverId, now, PlayReportOutbox.KIND, PlayReportOutbox.RETRY_DELAY_MILLIS)
        }
        return due
    }

    /**
     * A person asked to send a stuck change again (OUX-3.09): a refused, `auth` or uncertain row of exactly
     * this [revision] becomes pending and due now, in the server's epoch fence, and delivery is requested.
     * False when the row is gone, was replaced, or is in another state. Whether a new attempt is safe is the
     * caller's decision ([PendingChangeRules.retrySafe]).
     */
    suspend fun retry(serverId: String, operationId: String, revision: String, now: Long): Boolean {
        val epoch = changes.current(serverId)
        var requeued = false
        changes.commitIfCurrentSuspending(serverId, epoch) {
            requeued = db.outboxDao().requeue(serverId, operationId, revision, now, UUID.randomUUID().toString()) == 1
        }
        if (requeued) onEnqueued()
        return requeued
    }

    /**
     * Drops a queued change on the person's request, in the server's epoch fence: the owning outbox's [projection]
     * (the pending value it showed) is reverted and the row removed in one transaction, as a refusal reverts it.
     * Only the exact [revision] of a row of [kind] is dropped, and never while it is being sent (its answer would
     * undo the revert); an uncertain row can be dropped, the next read of the server settles what it did.
     * False when nothing was dropped.
     */
    suspend fun discard(
        serverId: String, epoch: Long, operationId: String, revision: String, kind: String,
        projection: suspend (OutboxEntry) -> Unit = {},
    ): Boolean {
        var discarded = false
        changes.commitIfCurrentSuspending(serverId, epoch) {
            db.withTransaction {
                val row = db.outboxDao().get(serverId, operationId) ?: return@withTransaction
                if (row.revision != revision || row.kind != kind || row.state == OutboxProcessor.SENDING) return@withTransaction
                projection(row)
                discarded = db.outboxDao().acknowledge(serverId, operationId, revision) == 1
            }
        }
        return discarded
    }

    /** Called inside the delivery fence: projection and revision acknowledgement commit together. */
    suspend fun confirm(entry: OutboxEntry, projection: suspend () -> Unit) {
        db.withTransaction {
            if (db.outboxDao().get(entry.serverId, entry.operationId)?.revision == entry.revision) {
                projection()
                db.outboxDao().acknowledge(entry.serverId, entry.operationId, entry.revision)
            }
        }
    }

    /**
     * Start delivery only inside this fence, re-reading the exact row before obtaining a
     * server-scoped client. The callback must await completion; replacement/deletion waits for it.
     * The bounded callback may acknowledge or reschedule through the DAO or a Room transaction,
     * but must not reacquire the server fence. A timeout is uncertain and stays pending.
     * Acknowledgement is revision-specific.
     */
    suspend fun deliverIfCurrent(entry: OutboxEntry, epoch: Long, send: suspend (OutboxEntry) -> Unit): Boolean {
        var delivered = false
        changes.commitIfCurrentSuspending(entry.serverId, epoch) {
            withContext(dispatchers.io) {
                val current = db.outboxDao().get(entry.serverId, entry.operationId)
                if (current?.revision == entry.revision && db.serverDao().getById(entry.serverId) != null) {
                    withTimeout(120_000L) { send(current) }
                    delivered = true
                }
            }
        }
        return delivered
    }
}
