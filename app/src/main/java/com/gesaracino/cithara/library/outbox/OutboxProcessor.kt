package com.gesaracino.cithara.library.outbox

import com.gesaracino.cithara.database.outbox.OutboxDao
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.plays.PlayReportOutbox
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Feature-specific payload decoding, confirmation, and reconciliation policy. */
interface OutboxHandler {
    val kind: String
    /** Paused features leave their durable rows untouched until a later trigger. */
    fun isReady(): Boolean = true
    /** Feature-specific refusal states remain visible and are never retried automatically. */
    fun refusalState(code: String): String = OutboxProcessor.REFUSED
    /**
     * Called for a claimed row ([OutboxStore.claim]) with no lock held and no transaction open: it may take as long as
     * the processor's bound. Every request goes through the claim's [OutboxDelivery] (the captured client, started
     * under the epoch check); anything it writes to Room must be conditional on the exact revision.
     */
    suspend fun send(entry: OutboxEntry): WriteResult
    /** A fresh authoritative read may resolve uncertainty; null leaves it unresolved. Runs like [send]. */
    suspend fun reconcile(entry: OutboxEntry): WriteResult? = null
    /** Features may commit their confirmed projection here, under the commit fence and in the acknowledging transaction. */
    suspend fun confirmed(entry: OutboxEntry) {}
    /**
     * The server confirmed [entry] but its row was replaced (or removed) while it was sent, so [confirmed] does not run.
     * Called under the commit fence. A handler whose confirmed answer changes what a later revision is compared with
     * (a baseline, a mapping) records that effect here; the default records nothing.
     */
    suspend fun confirmedAfterReplacement(entry: OutboxEntry) {}
    /**
     * True when a row found `sending` at the start of a pass (the process died) provably never dispatched its request,
     * so it goes back to `pending` instead of `uncertain`. Only a persisted marker written before the dispatch can say
     * so; the default (and a row without the marker) is false: the request may have been sent.
     */
    fun neverDispatched(entry: OutboxEntry): Boolean = false
}

/** A bounded pass over durable intents. Unknown feature kinds remain untouched. */
class OutboxProcessor(
    private val dao: OutboxDao,
    private val store: OutboxStore,
    private val changes: ServerChangeCounter,
    handlers: List<OutboxHandler>,
    private val clock: () -> Long = System::currentTimeMillis,
    private val timeoutMillis: Long = 110_000L,
    /** Called with the server id when a write is classified as needing authentication (the sign-in flag). */
    private val onAuthenticationRequired: (String) -> Unit = {},
    /**
     * Called at the end of every pass with the time of the next wake-up of the server (see [announceWakeUp]: the earliest
     * backed-off row below the attempt limit, or a held uncertain-play retry), or null when there is none (the wake-up
     * is set or cancelled there). A failure here never fails the pass.
     */
    private val onHeldRetry: suspend (Long?) -> Unit = {},
) {
    private val handlers = handlers.associateBy { it.kind }
    private val mutex = Mutex()

    /** Check known work before building the network monitor at process start. */
    suspend fun hasKnownWork(serverId: String): Boolean = dao.forServer(serverId).any {
        it.kind in handlers && it.state in setOf(PENDING, RETRY, SENDING, UNCERTAIN)
    }

    /** True when a known retryable row still needs a future worker pass. */
    suspend fun run(serverId: String): Boolean = mutex.withLock {
        // A previous process may have died after dispatch. Never turn this into an automatic replay.
        for (row in dao.forServer(serverId).filter { it.kind in handlers && it.state == SENDING }) {
            val unsent = handlers[row.kind]?.neverDispatched(row) == true
            dao.updateDelivery(serverId, row.operationId, row.revision, if (unsent) PENDING else UNCERTAIN, row.attempts, row.nextAttemptAt)
        }
        val blocked = mutableSetOf<String>()
        var retry = false
        for (row in dao.forServer(serverId)) {
            if (row.orderingKey in blocked) continue
            val handler = handlers[row.kind]
            if (handler == null || !handler.isReady()) { blocked.add(row.orderingKey); continue }
            if (row.state == RETRY && row.nextAttemptAt > clock()) { retry = true; blocked.add(row.orderingKey); continue }
            if (row.state != PENDING && row.state != RETRY && row.state != UNCERTAIN) { blocked.add(row.orderingKey); continue }
            var confirmed = false
            val epoch = changes.current(serverId)
            // Claim (short, under the server's commit fence), send (no lock, no transaction), commit (short, under the fence).
            val claim = store.claim(row, epoch) { handler.isReady() }
            if (claim == null) { blocked.add(row.orderingKey); continue }
            val entry = claim.entry
            val result: WriteResult? = withContext(claim.delivery + store.handlerDispatcher) {
                if (claim.reconciling) withTimeoutOrNull(timeoutMillis) { handler.reconcile(entry) }
                else withTimeoutOrNull(timeoutMillis) { handler.send(entry) } ?: WriteResult.Uncertain(entry.revision, "TIMEOUT")
            }
            store.commit(claim) { current ->
                if (current?.revision != entry.revision) {
                    // The row was replaced (or removed) while it was sent: its newer revision stays as saved and nothing of
                    // this answer is applied to it. A confirmed server effect is the handler's to record.
                    if (result is WriteResult.Confirmed && result.revision == entry.revision) handler.confirmedAfterReplacement(entry)
                    return@commit
                }
                // An answer that resolves nothing (a reconcile that read nothing useful) leaves the outcome unknown.
                if (result == null || result.revision != entry.revision) {
                    dao.updateDelivery(serverId, entry.operationId, entry.revision, UNCERTAIN, entry.attempts, entry.nextAttemptAt)
                    return@commit
                }
                when (result) {
                    is WriteResult.Confirmed -> { store.confirm(entry) { handler.confirmed(entry) }; confirmed = true }
                    is WriteResult.Retryable -> {
                        val attempts = entry.attempts + 1
                        dao.updateDelivery(serverId, entry.operationId, entry.revision, RETRY, attempts, result.notBefore ?: (clock() + backoffMillis(attempts)))
                        retry = true
                    }
                    is WriteResult.AuthenticationRequired ->
                        if (store.credentialsReplaced(claim)) {
                            // The request was made with credentials that are no longer the server's (the person signed in
                            // again meanwhile): its refusal says nothing about the new ones. Send again, now.
                            dao.updateDelivery(serverId, entry.operationId, entry.revision, if (claim.reconciling) UNCERTAIN else PENDING, entry.attempts, clock())
                            retry = true
                        } else {
                            dao.updateDelivery(serverId, entry.operationId, entry.revision, AUTH, entry.attempts, entry.nextAttemptAt)
                            onAuthenticationRequired(serverId)
                        }
                    is WriteResult.Refused -> dao.updateDelivery(serverId, entry.operationId, entry.revision, handler.refusalState(result.code), entry.attempts, entry.nextAttemptAt)
                    is WriteResult.Uncertain -> dao.updateDelivery(serverId, entry.operationId, entry.revision, UNCERTAIN, entry.attempts, entry.nextAttemptAt)
                }
            }
            if (!confirmed) blocked.add(row.orderingKey)
        }
        announceHeldRetry(serverId)
        retry
    }

    /**
     * Tells [onHeldRetry] when the next wake-up of [serverId] is due (COR-34): the earliest time of a `retry` row that
     * failed fewer than [WAKE_UP_MAX_ATTEMPTS] times (the backoff from 30 s to 15 min makes that about 45 minutes of
     * retries), or of a held uncertain-play retry, whatever its attempts. Null (cancel) when none. A pass calls it at
     * its end; the likes call it when their own pass ends, so the two queues share the one wake-up.
     */
    suspend fun announceWakeUp(serverId: String) = announceHeldRetry(serverId)

    /**
     * A wake-up asked the server and it did not answer (COR-42): nothing was sent. Each backed-off row of [serverId]
     * that is due and below [WAKE_UP_MAX_ATTEMPTS] counts the attempt and moves on by its next backoff, so the wake-ups
     * follow the rows' backoff and end at the attempt cap. The held uncertain play is left alone (it is sent at the
     * next wake-up or trigger that finds the server answering). Then the next wake-up is announced.
     */
    suspend fun postponeUnanswered(serverId: String) {
        mutex.withLock {
            val now = clock()
            for (row in dao.dueBackedOff(serverId, PlayReportOutbox.KIND, PlayReportOutbox.RETRY_DELAY_MILLIS, WAKE_UP_MAX_ATTEMPTS, now)) {
                if (row.kind !in handlers) continue
                val attempts = row.attempts + 1
                dao.updateDelivery(serverId, row.operationId, row.revision, RETRY, attempts, now + backoffMillis(attempts))
            }
        }
        announceHeldRetry(serverId)
    }

    private suspend fun announceHeldRetry(serverId: String) {
        try {
            val now = clock()
            val wake = dao.earliestRetryWakeUp(serverId, PlayReportOutbox.KIND, PlayReportOutbox.RETRY_DELAY_MILLIS, WAKE_UP_MAX_ATTEMPTS, now)
            val hold = dao.earliestHeldRetry(serverId, PlayReportOutbox.KIND, PlayReportOutbox.RETRY_DELAY_MILLIS, now)
            // Only the exact one-hour hold fires at its time; any other wake-up is at least [MIN_WAKE_UP_DELAY_MILLIS] away,
            // so a wake-up that finds nothing to send can never re-arm at once.
            onHeldRetry(if (wake == null || wake == hold) wake else maxOf(wake, now + MIN_WAKE_UP_DELAY_MILLIS))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The hold is still woken by the next trigger; a pass is never failed for it.
        }
    }

    companion object {
        /** A `retry` row that failed this many times is no longer woken by itself; a reconnect, an app start or "Try again" sends it. */
        const val WAKE_UP_MAX_ATTEMPTS = 8

        /** No wake-up is armed closer than this to the moment it is worked out, except the exact one-hour hold. */
        const val MIN_WAKE_UP_DELAY_MILLIS = 30_000L

        /** The delay after the [attempts]th failure: 30 s, 1, 2, 4, 8 min, never over 15 min. Shared with the likes' table. */
        fun backoffMillis(attempts: Int): Long = (30_000L shl (attempts - 1).coerceIn(0, 5)).coerceAtMost(900_000L)

        const val PENDING = "pending"
        const val SENDING = "sending"
        const val RETRY = "retry"
        const val AUTH = "auth"
        const val REFUSED = "refused"
        const val UNCERTAIN = "uncertain"
    }
}
