package com.gesaracino.cithara.library.favorites

import android.util.Log
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.dao.FavoriteDao
import com.gesaracino.cithara.interfaces.StarCallback
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncScopes
import com.gesaracino.cithara.util.FavoriteRegistry
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/**
 * A [StarCallback] that is also told what the server's answer meant ([ApiOutcome]). A sender that
 * can classify its answer (`FavoriteRepository`) calls [onOutcome] and nothing else on a callback of
 * this type, so the outbox decides on the meaning of the answer (SYNC-001). The three plain
 * callbacks stay for senders that cannot tell (the unit-test fakes of the outbox).
 */
interface StarOutcomeCallback : StarCallback {
    fun onOutcome(outcome: ApiOutcome)
}

/**
 * What the outbox does with a queued star or unstar for each [ApiOutcome], and what the
 * notification heart does with the same answer (SYNC-001, F-10, SUB-ERR-001). One table, so the two
 * cannot drift apart.
 *
 * A row is deleted only when the server accepted it ([ApiOutcome.Ok]) or the item is gone
 * ([ApiOutcome.NotFound], error 70). Every other answer keeps the row.
 */
internal object FavoriteOutcomePolicy {
    /** How many times one row may be answered with a failure in one process run, and which delays apply. */
    enum class Budget(val maxAttempts: Int) {
        /**
         * Failures that may pass: no answer, a server or gateway fault, a rate limit, an error 0. The same cap as the
         * outbox's wake-ups (8 attempts, about 45 minutes on the same backoff), so a like and a rating behind the same
         * gateway error get the same automatic window (COR-42).
         */
        TRANSIENT(8),

        /**
         * Failures that probably will not pass: error 60 and any other Subsonic code that is not a refusal. A short try-again
         * limit. The outbox keeps a conclusive refusal (a 4xx, error 50, an operation the server lacks) as refused instead.
         */
        PERMANENT(3),
    }

    /**
     * [delete]: remove the row. [stopPass]: send nothing more in this pass. [budget]: the failure
     * counts against the row's attempts (null: it does not). [error]: what the pass reports for the
     * row, retryable exactly when [budget] is [Budget.TRANSIENT] or null (a stop that waits for the
     * network).
     */
    data class Decision(
        val delete: Boolean = false,
        val stopPass: Boolean = false,
        val budget: Budget? = null,
        val error: RemoteError? = null,
    )

    private val DELETE = Decision(delete = true)

    fun decide(outcome: ApiOutcome): Decision = when (outcome) {
        ApiOutcome.Ok, ApiOutcome.NotFound -> DELETE
        // Sign-in errors say nothing about this like, and each further request would be one more
        // failed sign-in: stop, keep the row, count nothing. Not retryable by the pass: the
        // credentials (or the limiter, Navidrome answers 40 for 20 s) decide, and the next trigger asks again.
        ApiOutcome.WrongCredentials -> Decision(stopPass = true, error = RemoteError.Subsonic(40))
        is ApiOutcome.MethodRefused -> Decision(stopPass = true, error = RemoteError.Subsonic(outcome.code))
        is ApiOutcome.AuthConflict -> Decision(stopPass = true, error = RemoteError.Subsonic(outcome.code))
        // OkHttp's offline answer: the server was never asked. Wait for the network, count nothing.
        ApiOutcome.CacheOnly -> Decision(stopPass = true, error = RemoteError.NotNetworkFresh)
        // No answer: the server is out of reach, the other rows would fail the same way.
        is ApiOutcome.Network -> Decision(stopPass = true, budget = Budget.TRANSIENT, error = RemoteError.Network)
        is ApiOutcome.Http -> when {
            outcome.status == 429 -> Decision(stopPass = true, budget = Budget.TRANSIENT, error = RemoteError.Http(429))
            outcome.status in 500..599 -> Decision(budget = Budget.TRANSIENT, error = RemoteError.Http(outcome.status))
            // A redirect was not delivered: the saved address needs fixing, the like waits (it may pass once it is).
            // Reported as a network failure, which the work retries; the other rows would be redirected too.
            outcome.status in 300..399 -> Decision(stopPass = true, budget = Budget.TRANSIENT, error = RemoteError.Network)
            outcome.status == 408 -> Decision(budget = Budget.TRANSIENT, error = RemoteError.Network)
            else -> Decision(budget = Budget.PERMANENT, error = RemoteError.Http(outcome.status))
        }
        // An unusable answer is often a proxy's or portal's page: it may pass.
        ApiOutcome.Malformed -> Decision(budget = Budget.TRANSIENT, error = RemoteError.Network)
        // 404 without an envelope, 501: the server does not know the operation.
        ApiOutcome.NotSupported -> Decision(budget = Budget.PERMANENT, error = RemoteError.Malformed)
        ApiOutcome.NotAuthorized -> Decision(budget = Budget.PERMANENT, error = RemoteError.Subsonic(50))
        ApiOutcome.MissingParameter -> Decision(budget = Budget.PERMANENT, error = RemoteError.Subsonic(10))
        is ApiOutcome.VersionMismatch -> Decision(budget = Budget.PERMANENT, error = RemoteError.Subsonic(outcome.code))
        // A plain error 0 is what LMS answers while its sign-in is throttled: it may pass.
        is ApiOutcome.ServerError ->
            if (outcome.code == 0) Decision(budget = Budget.TRANSIENT, error = RemoteError.Network)
            else Decision(budget = Budget.PERMANENT, error = RemoteError.Subsonic(outcome.code))
    }

    /**
     * Whether the notification heart reports [outcome] as the server's final no instead of queueing
     * the tap: the item is gone (70), this user may not do it (50: the like could never be
     * delivered, so the heart must not show it as liked), the request is wrong (10, 20, 30) or the
     * server gave another code that is not 0. Sign-in errors, error 0, HTTP errors and a missing
     * answer queue it (the outbox keeps those rows). [ApiOutcome.Ok] is not a refusal.
     */
    fun isFinalRefusal(outcome: ApiOutcome): Boolean = when (outcome) {
        ApiOutcome.NotFound, ApiOutcome.NotAuthorized, ApiOutcome.MissingParameter, is ApiOutcome.VersionMismatch -> true
        is ApiOutcome.ServerError -> outcome.code != 0
        else -> false
    }

    /**
     * The code to keep on a row the server DEFINITIVELY refused, or null when the answer is not one. A like follows the
     * classification of every other write ([OutboxWriteClient.classify], one source): every answer it calls a refusal is
     * definitive, with its classified reason as the code. That is Subsonic 50, 10, 20, 30 and 43, HTTP 403 and the other
     * conclusive 4xx (not 408 or 429), and an operation the server does not support. Never a lack of answer or an
     * exhausted budget. Not definitive: error 70 (the item is gone: the row is removed), every sign-in answer (they pause
     * the like), and the answers that may pass (error 0 and other codes, 5xx, 408, 429, no network), which keep the
     * bounded budget. Error 60 (the trial is over) is a refusal like any other: the server said so, and only a change on
     * the server cures it (the person can Try again after that).
     */
    fun definitiveRefusal(outcome: ApiOutcome): String? =
        if (outcome == ApiOutcome.NotFound) null
        else (OutboxWriteClient.classify("", outcome) as? WriteResult.Refused)?.code

    /** The delay before a row that failed [attempts] times in a row may be sent again: 30 s, 1, 2, 4, 8 min, never over 15 min. */
    fun delayMillis(attempts: Int): Long {
        val doublings = (attempts - 1).coerceIn(0, 30)
        return minOf(BASE_DELAY_MILLIS shl doublings, MAX_DELAY_MILLIS)
    }

    const val BASE_DELAY_MILLIS = 30_000L
    const val MAX_DELAY_MILLIS = 900_000L
}

/**
 * Replays the stars and unstars that were queued in the `favorite` table while the server could not
 * be reached (D-5). It replaces the replay that `HomeViewModel` ran in its constructor, with the
 * same rules:
 * - the newest row per item wins (items are told apart by [Favorite.toString]), older rows are
 *   deleted
 * - a row is sent through [FavoriteSender]
 *
 * and these differences:
 * - only rows belonging to the active server are considered; legacy rows without a server remain
 *   unresolved because their original destination is unknown
 * - nothing runs on the main thread except handing the requests over: the table is read and written
 *   on the IO dispatcher
 * - one pass at a time per server, through [SyncCoordinator]; a concurrent [flush] joins the
 *   running pass
 * - the pass stops sending when the active server changes
 *
 * The answer decides what happens to a row (SYNC-001, [FavoriteOutcomePolicy]): it is deleted when
 * the server accepted it or the item is gone (error 70) and kept otherwise. Rows are sent one at a
 * time, so a sign-in error (40 to 44), a rate limit, a failed request or the offline answer stops
 * the pass at once. A failed row is held back for a growing delay (30 s, 1, 2, 4, 8 min, at most
 * 15 min) and given up on after [FavoriteOutcomePolicy.Budget] attempts: 8 for failures that may
 * pass, 3 for the others. The count lives in memory, per process run and per row (the row's
 * timestamp is its key), so there is no schema change and a restart tries again. Scheduling is
 * unchanged: a pass that holds a row back for a retryable reason reports a retryable failure, which
 * the existing `favorite-outbox` work retries as before.
 *
 * @param onFlushed called once at the end of a pass that deleted at least one row because the
 *   server answered it (P5-T1 uses it to refresh the starred data)
 * @param answerTimeoutMillis how long a pass waits for the answer to one request. A request
 *   normally answers through Retrofit's own timeouts. This only bounds the case where the sender
 *   never calls back (a decision that was superseded while the request was in flight). Such a row
 *   is kept, and the next pass sends it again.
 * @param nowMillis a monotonic clock in milliseconds, for the delays
 */
class FavoriteOutboxProcessor(
    private val favoriteDao: FavoriteDao,
    private val sender: FavoriteSender,
    private val coordinator: SyncCoordinator,
    private val onFlushed: () -> Unit,
    private val activeServerId: StateFlow<String?> = ActiveServer.serverId,
    private val scope: CoroutineScope = AppCoroutines.applicationScope,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val answerTimeoutMillis: Long = ANSWER_TIMEOUT_MILLIS,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val serverSend: (suspend (String, Favorite, Long) -> ApiOutcome)? = null,
    private val changes: ServerChangeCounter? = null,
    private val isOffline: () -> Boolean = { false },
    /** Called with the server id when a flush ends (COR-34): the likes' share of the wake-up is set or dropped there. */
    private val onFlushEnded: (String) -> Unit = {},
    /**
     * Called with the server id and the row when the server confirmed a star (not an unstar) of an album or an artist and
     * the row was removed. A star made offline found no songs in the saved library when it was saved, so the download
     * starts here, once the server has it (Q-8). Only called while [serverId] is still the active server.
     */
    private val onStarConfirmed: (String, Favorite) -> Unit = { _, _ -> },
    /**
     * Keeps a row the server definitively refused ([FavoriteOutcomePolicy.definitiveRefusal]), with the server id, the epoch,
     * the row and the code; true when it was kept (false: the row is gone or a newer like of the item exists). The refused
     * row is then never sent again by itself. Without it (the unit-test fakes) a refusal is a failure with a budget.
     */
    private val refuse: (suspend (String, Long, Favorite, String) -> Boolean)? = null,
) {
    /** What the process has seen of one row's failures. Not persisted. */
    private data class RowState(
        val serverId: String,
        val attempts: Int,
        val notBefore: Long,
        val budget: FavoriteOutcomePolicy.Budget,
        val error: RemoteError,
        /** An exhausted row that a cleared gateway error lets through once: the next pass sends it and keeps its count. */
        val sendOnce: Boolean = false,
    ) {
        val exhausted: Boolean get() = attempts >= budget.maxAttempts
    }

    private val rowStates = ConcurrentHashMap<Long, RowState>()

    /**
     * Runs one pass for the active server and returns when every request it sent has been
     * answered (or timed out). Concurrent calls for the same server share one pass.
     */
    suspend fun flush(): SyncOutcome {
        val serverId = activeServerId.value ?: return SyncOutcome.Skipped(NO_SERVER)
        // Offline mode means the server is out of reach: nothing is sent, nothing is counted. The
        // reconnect (and the next like or start) sends the rows.
        if (isOffline()) return SyncOutcome.Skipped(OFFLINE)
        val key = SyncKey(serverId, SyncResource.FAVORITE_OUTBOX, SyncScopes.ALL)
        val outcome = coordinator.run(key) { pass(serverId) }
        try {
            onFlushEnded(serverId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "wake-up not updated: ${e.javaClass.simpleName}")
        }
        return outcome
    }

    /**
     * In how many milliseconds the soonest row of [serverId] that failed in this process may be sent again, or null when
     * none waits for a delay: a row that used up its attempts (it waits for a reconnect, a restart or "Try again", which
     * start the count again) is not counted, so the wake-up this feeds is bounded. Zero or more.
     */
    fun nextRetryInMillis(serverId: String): Long? {
        val now = nowMillis()
        // A state whose time has passed has no time to wait for (COR-42): the pass that sent it, or the wake-up that
        // found the server silent, has moved it on. Counting it would re-arm the wake-up at once, without end.
        return rowStates.values
            .filter { it.serverId == serverId && !it.exhausted && it.notBefore > now }
            .minOfOrNull { it.notBefore - now }
    }

    /**
     * A wake-up asked the server and it did not answer (COR-42): nothing was sent. Each row of [serverId] that waits
     * for its time, and is due, counts the attempt and moves on by its next backoff, so the wake-ups follow the
     * backoff and end at the attempt cap.
     */
    fun postponeUnanswered(serverId: String) {
        val now = nowMillis()
        for ((timestamp, state) in rowStates.entries.toList()) {
            if (state.serverId != serverId || state.exhausted || state.notBefore > now) continue
            val attempts = state.attempts + 1
            rowStates.replace(timestamp, state, state.copy(attempts = attempts, notBefore = now + FavoriteOutcomePolicy.delayMillis(attempts)))
        }
    }

    /** Forgets the failure state of rows of [serverId] that are gone (discarded, purged, superseded). */
    suspend fun forgetRowsWithoutRow(serverId: String) {
        val rows = withContext(dispatchers.io) { favoriteDao.getForServer(serverId) }
        retainStates(serverId, rows)
    }

    private fun retainStates(serverId: String, rows: List<Favorite>) {
        val keep = rows.mapTo(HashSet()) { it.timestamp }
        rowStates.entries.removeAll { (timestamp, state) -> state.serverId == serverId && timestamp !in keep }
    }

    /**
     * The server is reachable again: the in-memory failure budgets and delays start over, and a
     * flush is started. Rows given up on earlier in this process are sent again.
     */
    fun onReconnect() {
        rowStates.clear()
        requestFlush()
    }

    /**
     * A request got a 2xx again after a gateway error (COR-46): the rows are sent now, but the attempt counts are kept
     * (G-01). A row below its cap is due at once and counts its next failure as usual; a row that used up its attempts is
     * sent once and keeps its count, so no new wake-up window opens. Without this, a proxy that answers 502 to writes
     * alone would restart the 8 attempts at every wake-up ping that gets a 200, and the retries would never end.
     */
    fun onGatewayCleared() {
        val now = nowMillis()
        for ((timestamp, state) in rowStates.entries.toList()) {
            rowStates.replace(
                timestamp,
                state,
                if (state.exhausted) state.copy(sendOnce = true) else state.copy(notBefore = minOf(state.notBefore, now)),
            )
        }
        requestFlush()
    }

    /** Starts a [flush] in the application scope and returns at once. */
    fun requestFlush() {
        scope.launch {
            try {
                flush()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "favorite flush failed: ${e.javaClass.simpleName}")
            }
        }
    }

    private suspend fun pass(serverId: String): SyncOutcome {
        val epoch = changes?.current(serverId) ?: 0L
        val all = withContext(dispatchers.io) { favoriteDao.getForServer(serverId) }
        retainStates(serverId, all)
        // A refused row is never sent by itself: only "Try again" or a newer like of the item hands it back.
        val rows = all.filter { it.refusalCode == null }
        if (rows.isEmpty()) return SyncOutcome.Skipped(EMPTY)

        val toSend = newestPerItem(rows)
        // A refused row is superseded by a newer like of its item (cleaned below once that one is handled).
        val superseded = all.filter { row -> toSend.none { it === row } }

        var changed = false
        var aborted = false
        // What the pass reports, in this order: a sign-in error that ended it, a failure that may
        // pass (the work retries), a failure that will not, rows held back with nothing new.
        var signInError: RemoteError? = null
        var retryable: RemoteError? = null
        var failed: RemoteError? = null
        var heldBack: String? = null
        val handled = HashSet<String>()
        val confirmedStars = LinkedHashMap<String, Favorite>()

        // One row at a time: the answer to a row decides whether the next one is sent.
        for (row in toSend) {
            if (activeServerId.value != serverId) {
                aborted = true
                break
            }
            // Older rows of an item whose newest row was handled are redundant whatever the answer.
            handled += row.itemKey()

            val state = rowStates[row.timestamp]
            if (state != null) {
                if (state.exhausted && !state.sendOnce) {
                    heldBack = RETRY_LIMIT
                    continue
                }
                if (!state.exhausted && nowMillis() < state.notBefore) {
                    if (state.budget == FavoriteOutcomePolicy.Budget.TRANSIENT) retryable = retryable ?: state.error
                    else heldBack = heldBack ?: BACKOFF
                    continue
                }
            }

            val answer = sendAndAwait(serverId, row, epoch)
            if (answer == null) {
                // No classified answer (a plain `onError`, or none in time): kept, nothing counted.
                retryable = retryable ?: RemoteError.Network
                continue
            }
            val refusalCode = if (refuse != null) FavoriteOutcomePolicy.definitiveRefusal(answer) else null
            if (refusalCode != null) {
                // A conclusive refusal: kept, durable, shown, never resent by itself. Not a failure of the pass and
                // not a reason to stop: the other rows are unaffected. The writer applies it to this exact row only.
                if (checkNotNull(refuse)(serverId, epoch, row, refusalCode)) {
                    rowStates.remove(row.timestamp); changed = true
                }
                continue
            }
            val decision = FavoriteOutcomePolicy.decide(answer)
            if (decision.delete) {
                val deleted = if (changes == null) {
                    withContext(dispatchers.io) { favoriteDao.delete(row) }
                    FavoriteRegistry.acknowledge(serverId, row.timestamp, answer == ApiOutcome.Ok)
                    true
                } else changes.commitIfCurrentSuspending(serverId, epoch) {
                    // A read started before this acknowledgement may contain the old server value;
                    // invalidate it before removing its pending overlay.
                    FavoriteMutationVersion.changed(serverId)
                    withContext(dispatchers.io) { favoriteDao.delete(row) }
                    FavoriteRegistry.acknowledge(serverId, row.timestamp, answer == ApiOutcome.Ok)
                }
                if (deleted) {
                    rowStates.remove(row.timestamp); changed = true
                    // Only a real acceptance: a "gone" answer (70) has nothing to download.
                    // The hook waits for the end of the pass: each confirmation above bumps the favourite
                    // version, and a lookup started now would be discarded as "favorite-changed" by the next one.
                    if (answer == ApiOutcome.Ok && row.toStar && (row.albumId != null || row.artistId != null) &&
                        activeServerId.value == serverId
                    ) {
                        confirmedStars.putIfAbsent(row.itemKey(), row)
                    }
                }
                continue
            }
            val error = checkNotNull(decision.error) { "a kept row has an error" }
            // A failure while offline mode is on says nothing about the row: the server was not (or
            // could not be) reached. Keep it, count nothing, and stop: the reconnect sends it.
            val budget = if (isOffline() && decision.budget == FavoriteOutcomePolicy.Budget.TRANSIENT) null else decision.budget
            if (budget == null) {
                if (error.retryable) retryable = retryable ?: error else signInError = signInError ?: error
            } else if (state != null && state.sendOnce) {
                // The one send a cleared gateway error allowed an exhausted row: its count stays, nothing is armed.
                rowStates[row.timestamp] = state.copy(sendOnce = false)
                if (budget == FavoriteOutcomePolicy.Budget.PERMANENT) failed = failed ?: error else heldBack = RETRY_LIMIT
            } else {
                val attempts = (state?.attempts ?: 0) + 1
                val next = RowState(serverId, attempts,nowMillis() + FavoriteOutcomePolicy.delayMillis(attempts), budget, error)
                rowStates[row.timestamp] = next
                when {
                    budget == FavoriteOutcomePolicy.Budget.PERMANENT -> failed = failed ?: error
                    next.exhausted -> heldBack = RETRY_LIMIT
                    else -> retryable = retryable ?: error
                }
            }
            if (decision.stopPass) break
        }
        val cleanSuperseded: suspend () -> Unit = {
            withContext(dispatchers.io) {
                superseded.filter { it.itemKey() in handled }.forEach {
                    favoriteDao.delete(it)
                    FavoriteRegistry.discardQueued(serverId, it.timestamp)
                    rowStates.remove(it.timestamp)
                }
            }
        }
        if (changes == null) cleanSuperseded()
        else changes.commitIfCurrentSuspending(serverId, epoch) { cleanSuperseded() }

        // Every row of the pass is processed: no more confirmations of this pass can move the favourite version.
        if (activeServerId.value == serverId) {
            for (row in confirmedStars.values) {
                try {
                    onStarConfirmed(serverId, row)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "starred download not started: ${e.javaClass.simpleName}")
                }
            }
        }

        if (changed && (changes == null || changes.current(serverId) == epoch)) onFlushed()
        // A newer intent may have committed while an older row was in flight. A trigger that
        // joined this pass cannot schedule another one, so drain those newly committed rows here.
        if (serverSend != null && !aborted && activeServerId.value == serverId) {
            val newestSeen = rows.maxOf { it.timestamp }
            val later = withContext(dispatchers.io) { favoriteDao.getForServer(serverId) }
            if (later.any { it.refusalCode == null && it.timestamp > newestSeen }) return pass(serverId)
        }
        return when {
            aborted -> SyncOutcome.Skipped(SERVER_CHANGED)
            signInError != null -> SyncOutcome.Failed(signInError)
            retryable != null -> SyncOutcome.Failed(retryable)
            failed != null -> SyncOutcome.Failed(failed)
            heldBack != null -> SyncOutcome.Skipped(heldBack)
            else -> SyncOutcome.Success
        }
    }

    /**
     * Hands one row over on the main thread, like every other star request of the app, and waits
     * for the answer. `null` when the sender gave no classified answer or none in time.
     */
    private suspend fun sendAndAwait(serverId: String, row: Favorite, epoch: Long): ApiOutcome? {
        serverSend?.let { return it(serverId, row, epoch) }
        val answered = CompletableDeferred<ApiOutcome?>()
        withContext(dispatchers.main) { send(row, answered) }
        return withTimeoutOrNull(answerTimeoutMillis) { answered.await() }
    }

    /**
     * The newest row of each item, oldest first. Ties go to the row that comes first, as in the
     * replay this class replaces.
     */
    private fun newestPerItem(rows: List<Favorite>): List<Favorite> {
        val newest = LinkedHashMap<String, Favorite>()
        for (row in rows) {
            val key = row.itemKey()
            val current = newest[key]
            if (current == null || row.timestamp > current.timestamp) newest[key] = row
        }
        return newest.values.sortedBy { it.timestamp }
    }

    /**
     * Completes [answered] with the outcome the sender classified. The three plain callbacks are
     * for a sender that cannot classify: `onSuccess` is [ApiOutcome.Ok], `onRefused` is the old
     * "refused, so gone" ([ApiOutcome.NotFound]) and `onError` is `null`, an unclassified failure
     * that is kept and counts nothing. `FavoriteRepository` only ever calls [StarOutcomeCallback.onOutcome].
     */
    private fun send(row: Favorite, answered: CompletableDeferred<ApiOutcome?>) {
        val callback = object : StarOutcomeCallback {
            override fun onOutcome(outcome: ApiOutcome) {
                answered.complete(outcome)
            }

            override fun onSuccess() {
                answered.complete(ApiOutcome.Ok)
            }

            override fun onRefused() {
                answered.complete(ApiOutcome.NotFound)
            }

            override fun onError() {
                answered.complete(null)
            }
        }
        val song = row.songId
        val album = row.albumId
        val artist = row.artistId
        when {
            song != null -> if (row.toStar) sender.star(song, null, null, callback) else sender.unstar(song, null, null, callback)
            album != null -> if (row.toStar) sender.star(null, album, null, callback) else sender.unstar(null, album, null, callback)
            artist != null -> if (row.toStar) sender.star(null, null, artist, callback) else sender.unstar(null, null, artist, callback)
            // A row without an id can never be sent. The old replay left it in the table too.
            else -> answered.complete(null)
        }
    }

    companion object {
        private const val TAG = "FavoriteOutbox"
        private const val NO_SERVER = "no-server"
        private const val EMPTY = "empty"
        private const val OFFLINE = "offline"
        private const val SERVER_CHANGED = "server-changed"
        private const val RETRY_LIMIT = "retry-limit"
        private const val BACKOFF = "backoff"
        const val ANSWER_TIMEOUT_MILLIS = 60_000L
    }
}

/** The item type is part of the key; IDs may contain any text. */
internal fun Favorite.itemKey(): String = when {
    songId != null -> "song:$songId"
    albumId != null -> "album:$albumId"
    artistId != null -> "artist:$artistId"
    else -> "invalid:$timestamp"
}
