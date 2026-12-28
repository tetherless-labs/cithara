package com.gesaracino.cithara.library.sync

import android.util.Log
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

/**
 * Revalidates the cached flows that are on screen when the app leaves offline mode (P6-T4).
 *
 * A cached flow wraps itself with [track]: while it is collected, its [SyncKey] is registered
 * (ref-counted, so several collectors of one key count once) together with the function that
 * refreshes it. One collector on [reconnects] reacts to every rise of the count, that is every
 * transition **offline to online** (not the first value, not online to online), and refreshes each
 * key that is registered at that moment, once, in [scope]. Without collectors nothing happens.
 *
 * The count, not the offline value, is watched on purpose (P7-D3): a state flow keeps only the
 * latest value, so an offline period that ends before this collector runs would never be seen. The
 * baseline is the count at construction, so a reconnect right after it counts even if the collector
 * has not started yet. Rises that reach the collector together make one pass.
 *
 * Revalidation rule (DV-9), per key:
 * - the last attempt failed ([lastAttemptFailed]): refresh with `force = true`, which goes past
 *   the 30 s failure cool-down that would otherwise skip a reconnect that comes quickly
 * - otherwise `force = false`: TTL and change tokens decide, usually nothing happens
 *
 * A key whose forced pass is running when the reconnect arrives is left out: that pass is reading it, and its own first
 * answer is often the reconnect (a pull). Deciding later from the recorded state would read it again if the pass ended
 * in between; a pass that ended before is recorded, so the rule above sees its result.
 *
 * Every refresh still runs through [SyncCoordinator] single-flight, so a ViewModel hook that
 * forces the same key at the same moment joins the same request. The user is told nothing more
 * than "Offline mode" (M-1, M-2): this class has no UI.
 *
 * @param reconnects `NetworkGraph.offlineMode.reconnects` (counts every end of offline mode, where
 *   offline is: no connectivity OR server unreachable)
 * @param stateOf reads the sync state of a key (`SyncStateStore::get`)
 * @param isBeingRead `SyncCoordinator::isForcedPassRunning`
 */
class ReconnectRevalidator(
    reconnects: StateFlow<Long>,
    private val scope: CoroutineScope,
    private val stateOf: suspend (SyncKey) -> LibrarySyncStateEntity?,
    private val isBeingRead: (SyncKey) -> Boolean = { false },
) {
    private class Entry(var count: Int, var refresh: suspend (force: Boolean) -> Any?)

    private val lock = Any()
    private val entries = HashMap<SyncKey, Entry>()
    private val changeJobs = mutableMapOf<String, MutableSet<Job>>()

    init {
        // The baseline is read now, not when the collector starts, so a reconnect right after
        // construction counts even if the collector is scheduled late.
        var seen = reconnects.value
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            reconnects.collect { count ->
                if (count > seen) {
                    seen = count
                    onBackOnline()
                }
            }
        }
    }

    /**
     * [upstream] while it is collected is registered under [key]. [refresh] is called with the
     * `force` decided by the revalidation rule. It registers when collection starts and
     * unregisters when it ends, however it ends.
     */
    fun <T> track(key: SyncKey, upstream: Flow<T>, refresh: suspend (force: Boolean) -> Any?): Flow<T> = flow {
        register(key, refresh)
        try {
            emitAll(upstream)
        } finally {
            unregister(key)
        }
    }

    private fun register(key: SyncKey, refresh: suspend (Boolean) -> Any?) {
        synchronized(lock) {
            val entry = entries[key]
            if (entry == null) {
                entries[key] = Entry(1, refresh)
            } else {
                entry.count++
                entry.refresh = refresh
            }
        }
    }

    private fun unregister(key: SyncKey) {
        synchronized(lock) {
            val entry = entries[key] ?: return
            if (--entry.count <= 0) entries.remove(key)
        }
    }

    /** Force every currently registered key for this server, asynchronously. */
    fun onServerChanged(serverId: String) {
        val targets = synchronized(lock) { entries.filterKeys { it.serverId == serverId }.map { it.key to it.value.refresh } }
        targets.forEach { (key, refresh) ->
            synchronized(lock) {
                val job = scope.launch(start = CoroutineStart.LAZY) {
                    try { refresh(true) } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { Log.d(TAG, "revalidation failed for ${key.resource} (${e.javaClass.simpleName})") }
                }
                changeJobs.getOrPut(serverId) { mutableSetOf() }.add(job)
                job.invokeOnCompletion { synchronized(lock) { changeJobs[serverId]?.remove(job) } }
                job.start()
            }
        }
    }

    /** Drain scheduled change refreshes before their server's cache is purged. */
    suspend fun cancelServerChanges(serverId: String) {
        val jobs = synchronized(lock) { changeJobs.remove(serverId)?.toList().orEmpty() }
        jobs.forEach { it.cancel() }
        jobs.joinAll()
    }

    private fun onBackOnline() {
        // Asked at once, not in the coroutine below: what runs now may have ended by then.
        val targets = synchronized(lock) { entries.map { (key, entry) -> key to entry.refresh } }
            .filterNot { (key, _) -> isBeingRead(key) }
        if (targets.isEmpty()) return
        scope.launch {
            val plan = targets.map { (key, refresh) -> Triple(key, refresh, shouldForce(key)) }
            Log.d(TAG, "back online: keys=${plan.size} forced=${plan.count { it.third }} normal=${plan.count { !it.third }}")
            for ((key, refresh, force) in plan) {
                scope.launch {
                    try {
                        refresh(force)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.d(TAG, "revalidation failed for ${key.resource} (${e.javaClass.simpleName})")
                    }
                }
            }
        }
    }

    /** A state that cannot be read counts as "not failed": the normal, TTL-aware check. */
    private suspend fun shouldForce(key: SyncKey): Boolean =
        try {
            stateOf(key).lastAttemptFailed()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }

    companion object {
        private const val TAG = "ReconnectRevalidator"

        /** Default for callers that never see offline mode (tests): the count never rises, no pass ever runs. */
        val NEVER_RECONNECTS: StateFlow<Long> = MutableStateFlow(0L)
    }
}
