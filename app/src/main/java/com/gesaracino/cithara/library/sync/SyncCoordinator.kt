package com.gesaracino.cithara.library.sync

import android.util.Log
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.library.remote.RemoteError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.joinAll
import java.util.concurrent.CancellationException

/**
 * Runs sync jobs single-flight per [SyncKey] and lets a server's jobs be cancelled as a group.
 *
 * Every job runs in [scope], not in the caller's coroutine. Cancelling one caller therefore never
 * cancels a job that other callers are awaiting. The in-flight map and [running] are updated
 * under one lock, and a key is removed when its job completes in any way (success, failure,
 * cancellation, or a scope that was already cancelled).
 *
 * @param onRetryableFailure called once per completed job whose outcome is `Failed` with a
 *   retryable error (P6-T2, D-3: it queues the catch-up). Callers joined to the same job do not
 *   call it again. It is not called for success, skips, non-retryable failures or a cancelled job,
 *   and an exception it throws is logged and changes nothing.
 * @param onOutcome called once per completed job that fetched: `Success`, or `Failed` with any
 *   error. Not called for a skip or a cancelled job; an exception it throws is logged and changes
 *   nothing. The sign-in flag follows it (a `Failed` with `AUTH` sets it, a `Success` clears it).
 */
class SyncCoordinator(
    private val scope: CoroutineScope = AppCoroutines.applicationScope,
    private val onRetryableFailure: (SyncKey, RemoteError) -> Unit = { _, _ -> },
    private val onOutcome: (SyncKey, SyncOutcome) -> Unit = { _, _ -> },
) {

    private val lock = Any()
    private val jobs = HashMap<SyncKey, Pass>()
    private val changeFences = HashMap<String, CompletableDeferred<Boolean>>()
    private val serverCancelEpoch = HashMap<String, Long>()
    private val _running = MutableStateFlow<Set<SyncKey>>(emptySet())

    /** Whether a forced pass of [key] is in flight right now. */
    fun isForcedPassRunning(key: SyncKey): Boolean =
        synchronized(lock) { jobs[key]?.let { it.forced && !it.job.isCompleted } == true }

    /** Keys of the jobs in flight right now. */
    val running: StateFlow<Set<SyncKey>> = _running

    /**
     * Single-flight: a second call for a running key awaits the same result (its own [block] is
     * not run). Exceptions other than cancellation thrown by the block are logged and returned as
     * [SyncOutcome.Failed] with [RemoteError.Malformed]. Nothing is thrown and [scope] stays usable.
     *
     * Cancellation:
     * - When the job is cancelled (by [cancelServer]), callers awaiting it receive
     *   `SyncOutcome.Skipped("cancelled")` instead of a `CancellationException`.
     * - When the caller's **own** coroutine is cancelled, it gets the normal `CancellationException`,
     *   and the job keeps running for other callers.
     */
    suspend fun run(key: SyncKey, block: suspend () -> SyncOutcome): SyncOutcome =
        run(key, force = false, block = block)

    /**
     * Like [run], for a caller that asks for a forced pass ([force] true) and says who asked
     * ([origin]).
     *
     * A forced call must never be satisfied by a pass that skipped because the data was fresh or in
     * cool-down. When it joins a running pass that was **not** forced and that pass ends as
     * [SyncOutcome.Skipped] (any reason except "cancelled"), the forced caller runs its own [block]
     * once, single-flight again: callers that joined the same skipped pass share that new pass, and
     * it never runs beside another pass of the key. A forced call that joins a forced pass, or a
     * non-forced pass that fetched (success or failure), takes that outcome and does not run again.
     * A forced caller cancelled by a successfully committed server change retries after that
     * change's fence; a cancellation caused by purge, or by an aborted change, remains terminal.
     * With [force] false this is exactly the single-flight [run].
     *
     * A caller that the user asked for ([RefreshOrigin.USER]) is also not satisfied by an automatic
     * pass, forced or not, that ended `Skipped("offline")`: that gate is not the user's (ADR-006 006-2), so
     * the caller runs its own [block] in the same way.
     */
    suspend fun run(
        key: SyncKey,
        force: Boolean,
        origin: RefreshOrigin = RefreshOrigin.AUTOMATIC,
        block: suspend () -> SyncOutcome,
    ): SyncOutcome {
        // The pass this caller already joined and whose skip does not answer it.
        var skippedPass: Pass? = null
        val initialCancelEpoch = synchronized(lock) { serverCancelEpoch[key.serverId] ?: 0L }
        while (true) {
            val (fence, pass) = synchronized(lock) {
                if ((serverCancelEpoch[key.serverId] ?: 0L) != initialCancelEpoch ||
                    skippedPass?.terminalCancellation == true) return SyncOutcome.Skipped(CANCELLED)
                val fence = changeFences[key.serverId]
                fence to if (fence == null) {
                    jobs[key]?.takeUnless { it === skippedPass || it.job.isCompleted } ?: start(key, force, origin, block)
                } else null
            }
            if (fence != null) {
                if (!fence.await()) return SyncOutcome.Skipped(CANCELLED)
                continue
            }
            val activePass = checkNotNull(pass)
            val outcome = try {
                activePass.job.await()
            } catch (e: CancellationException) {
                // Our own cancellation propagates. Otherwise the job itself was cancelled.
                currentCoroutineContext().ensureActive()
                SyncOutcome.Skipped(CANCELLED)
            }
            if (force && outcome is SyncOutcome.Skipped && outcome.reason == CANCELLED) {
                // Only a completed change fence authorizes a retry. Purge and an aborted fence
                // remain terminal, including a purge that interrupted the detector.
                val change = synchronized(lock) { activePass.changeFence }
                if (change != null && change.await() && synchronized(lock) { !activePass.terminalCancellation }) {
                    skippedPass = activePass
                    continue
                }
            }
            if (outcome is SyncOutcome.Skipped && outcome.reason != CANCELLED) {
                val notForced = force && !activePass.forced
                val heldBackForTheApp = origin == RefreshOrigin.USER && activePass.origin != RefreshOrigin.USER &&
                    outcome.reason == OFFLINE_REASON
                if (notForced || heldBackForTheApp) {
                    skippedPass = activePass
                    continue
                }
            }
            return outcome
        }
    }

    /**
     * Stop new passes and cancel and drain all old passes before committing a server change.
     * The detector runs independently of coordinator jobs, so it can cancel the pass that asked
     * for the check without awaiting itself. No pass can start until [block] has completed.
     */
    suspend fun withServerChangeFence(serverId: String, block: suspend () -> Unit) {
        var own: CompletableDeferred<Boolean>? = null
        var oldJobs: List<Deferred<SyncOutcome>> = emptyList()
        while (own == null) {
            val waiting = synchronized(lock) {
                changeFences[serverId] ?: run {
                    CompletableDeferred<Boolean>().also { fence ->
                        changeFences[serverId] = fence
                        own = fence
                        val passes = jobs.filterKeys { it.serverId == serverId }.values.toList()
                        passes.filter { !it.terminalCancellation && !it.job.isCancelled }.forEach { it.changeFence = fence }
                        oldJobs = passes.map { it.job }
                    }
                    null
                }
            }
            waiting?.await()
        }
        oldJobs.forEach { it.cancel() }
        var committed = false
        try {
            oldJobs.joinAll()
            block()
            committed = true
        } finally {
            withContext(NonCancellable) {
                oldJobs.joinAll()
                synchronized(lock) { if (changeFences[serverId] === own) changeFences.remove(serverId) }
                own.complete(committed)
            }
        }
    }

    /** Creates and starts the pass of [key]. Must be called with [lock] held. */
    private fun start(key: SyncKey, force: Boolean, origin: RefreshOrigin, block: suspend () -> SyncOutcome): Pass {
        val job = scope.async(start = CoroutineStart.LAZY) { execute(key, block) }
        val pass = Pass(job, force, origin)
        jobs[key] = pass
        _running.value = jobs.keys.toSet()
        job.invokeOnCompletion { remove(key, pass) }
        job.start()
        return pass
    }

    /**
     * Cancels and joins every job whose key has [serverId]. Returns only after those jobs have
     * finished, so callers can purge the server's data without a job still writing to it.
     */
    suspend fun cancelServer(serverId: String) {
        val targets = synchronized(lock) {
            serverCancelEpoch[serverId] = (serverCancelEpoch[serverId] ?: 0L) + 1
            jobs.filterKeys { it.serverId == serverId }.values.map { pass ->
                pass.terminalCancellation = true
                pass.job.cancel()
                pass.job
            }
        }
        targets.joinAll()
    }

    private suspend fun execute(key: SyncKey, block: suspend () -> SyncOutcome): SyncOutcome {
        val outcome = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Log the exception type only: messages may carry URLs.
            Log.e(TAG, "Sync job failed for ${key.resource}: ${e.javaClass.simpleName}")
            SyncOutcome.Failed(RemoteError.Malformed)
        }
        // A cancelled job can still end with a Failed (a block that turns the cancelled socket into
        // an error): its callers get "cancelled", so it is not a failure to catch up on.
        if (outcome is SyncOutcome.Failed && outcome.error.retryable && currentCoroutineContext().isActive) {
            notifyRetryable(key, outcome.error)
        }
        if (outcome !is SyncOutcome.Skipped && currentCoroutineContext().isActive) {
            try {
                onOutcome(key, outcome)
            } catch (e: Exception) {
                Log.e(TAG, "Outcome hook failed for ${key.resource}: ${e.javaClass.simpleName}")
            }
        }
        return outcome
    }

    private fun notifyRetryable(key: SyncKey, error: RemoteError) {
        try {
            onRetryableFailure(key, error)
        } catch (e: Exception) {
            Log.e(TAG, "Retryable-failure hook failed for ${key.resource}: ${e.javaClass.simpleName}")
        }
    }

    private fun remove(key: SyncKey, pass: Pass) {
        synchronized(lock) {
            if (jobs[key] === pass) {
                jobs.remove(key)
                _running.value = jobs.keys.toSet()
            }
        }
    }

    /** A running pass of one key, whether it was started by a forced call, and who asked for it. */
    private class Pass(val job: Deferred<SyncOutcome>, val forced: Boolean, val origin: RefreshOrigin) {
        // Set only while holding lock, before a change fence cancels this pass.
        var changeFence: Deferred<Boolean>? = null
        var terminalCancellation = false
    }

    private companion object {
        const val TAG = "SyncCoordinator"
        const val CANCELLED = "cancelled"
        const val OFFLINE_REASON = "offline"
    }
}
