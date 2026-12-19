package com.gesaracino.cithara.library.outbox

import androidx.room.withTransaction
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.plays.PlayReportOutbox
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import java.util.UUID
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.Subsonic
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** Transactional foundation; feature code owns the versioned payload and conflict policy. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class OutboxStore(
    private val db: AppDatabase,
    private val changes: ServerChangeCounter,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val onEnqueued: () -> Unit = {},
    /**
     * Where a claim captures the server client (production: the factory that builds it from the server row). Null in
     * unit tests with stand-in handlers: the claim then carries no client.
     */
    private val clientForServer: (suspend (String) -> Subsonic?)? = null,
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

    /** Called inside the commit fence: projection and revision acknowledgement commit together. */
    suspend fun confirm(entry: OutboxEntry, projection: suspend () -> Unit) {
        db.withTransaction {
            if (db.outboxDao().get(entry.serverId, entry.operationId)?.revision == entry.revision) {
                projection()
                db.outboxDao().acknowledge(entry.serverId, entry.operationId, entry.revision)
            }
        }
    }

    /** Where a handler call runs: the dispatcher the delivery used before claim and commit existed. */
    internal val handlerDispatcher get() = dispatchers.io

    /**
     * The first of the three steps of a delivery (claim, send, commit): short, local, under the server's commit fence.
     * It re-reads the exact row and refuses when it was replaced, is not waiting, its server is gone, the epoch changed,
     * or [ready] says the feature is paused. Otherwise it captures the server client and the identity of the server's
     * credentials, and marks the row `sending`, revision-conditionally. The mark covers a reconcile as well as a send:
     * several reconciles write to the server, and a row being reconciled must not be discarded meanwhile. Returns null
     * when nothing was claimed. The caller then sends with no lock held, inside [OutboxClaim.delivery], and ends with [commit].
     */
    suspend fun claim(entry: OutboxEntry, epoch: Long, ready: () -> Boolean = { true }): OutboxClaim? {
        var claim: OutboxClaim? = null
        changes.commitIfCurrentSuspending(entry.serverId, epoch) {
            withContext(dispatchers.io) {
                val current = db.outboxDao().get(entry.serverId, entry.operationId)
                    ?.takeIf { it.revision == entry.revision && it.state in CLAIMABLE } ?: return@withContext
                val server = db.serverDao().getById(entry.serverId) ?: return@withContext
                if (!ready()) return@withContext
                val client = clientForServer?.let { it(entry.serverId) ?: return@withContext }
                if (db.outboxDao().updateDelivery(entry.serverId, current.operationId, current.revision,
                        OutboxProcessor.SENDING, current.attempts, current.nextAttemptAt) != 1) return@withContext
                claim = OutboxClaim(current, current.state == OutboxProcessor.UNCERTAIN,
                    OutboxDelivery(entry.serverId, epoch, client, changes), credentialsOf(server))
            }
        }
        return claim
    }

    /**
     * The last step: [apply] runs under the server's commit fence, short and local, with the row as it is now (null when
     * it is gone). False, with [apply] not run and nothing written, when the epoch changed or a purge is open: the rows
     * and projections the answer belongs to are gone, so the answer is discarded. Not cancellable: the answer is in hand.
     */
    suspend fun commit(claim: OutboxClaim, apply: suspend (OutboxEntry?) -> Unit): Boolean = withContext(NonCancellable) {
        val delivery = claim.delivery
        changes.commitIfCurrentSuspending(delivery.serverId, delivery.epoch) {
            withContext(dispatchers.io) { apply(db.outboxDao().get(delivery.serverId, claim.entry.operationId)) }
        }
    }

    /**
     * True when the server's credentials are no longer the ones the claim captured (the person signed in again, or edited
     * the account, while the request was out). Call it under [commit].
     */
    suspend fun credentialsReplaced(claim: OutboxClaim): Boolean =
        db.serverDao().getById(claim.delivery.serverId)?.let(::credentialsOf) != claim.credentials

    /** The identity of what the client authenticates with: the same fields the server client is built from. */
    internal data class Credentials(val address: String, val username: String, val password: String, val lowSecurity: Boolean) {
        override fun toString() = "Credentials" // never print a password
    }
    private fun credentialsOf(server: Server) = Credentials(server.address, server.username, server.password, server.isLowSecurity)

    private companion object {
        val CLAIMABLE = setOf(OutboxProcessor.PENDING, OutboxProcessor.RETRY, OutboxProcessor.UNCERTAIN)
    }
}

/** A row claimed for delivery (see [OutboxStore.claim]). */
class OutboxClaim internal constructor(
    /** The row as claimed, with the state it had before the claim marked it `sending`. */
    val entry: OutboxEntry,
    /** The row was `uncertain`: the handler reconciles instead of sending, and a result that applies nothing restores `uncertain`. */
    val reconciling: Boolean,
    /** The context of the handler call: the captured client and the claim's epoch. */
    val delivery: OutboxDelivery,
    internal val credentials: OutboxStore.Credentials,
)
