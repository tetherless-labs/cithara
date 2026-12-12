package com.gesaracino.cithara.library.sync

import androidx.lifecycle.LiveData
import androidx.lifecycle.asLiveData
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** An incrementing event for consumers of server data not covered by repository flows. */
class ServerChangeCounter(
    private val scope: CoroutineScope = AppCoroutines.applicationScope,
) {
    private class ServerState {
        val commits = kotlinx.coroutines.sync.Mutex()
        @Volatile var epoch = 0L
        @Volatile var purges = 0
    }
    private val states = java.util.concurrent.ConcurrentHashMap<String, ServerState>()
    private fun state(serverId: String): ServerState = states.computeIfAbsent(serverId) { ServerState() }
    private val delivery = Any()
    private val deferred = mutableListOf<Triple<String, Long, Boolean>>()
    private val commitOwners = ThreadLocal<Set<ServerState>>()
    private val sequence = java.util.concurrent.atomic.AtomicLong()
    private val mutable = MutableStateFlow<Map<String, Long>>(emptyMap())
    val counts: StateFlow<Map<String, Long>> = mutable
    private val mutablePurgeStarts = MutableStateFlow(0L)
    /** Wakes guarded readers even when this server had no published count before a purge. */
    val purgeStarts: StateFlow<Long> = mutablePurgeStarts
    private val mutablePurgeCompletions = MutableStateFlow(0L)
    /** Wakes guarded readers after the final overlapping purge has opened its gate. */
    val purgeCompletions: StateFlow<Long> = mutablePurgeCompletions
    private val liveData by lazy { counts.asLiveData() }
    fun countsLiveData(): LiveData<Map<String, Long>> = liveData
    fun current(serverId: String): Long = state(serverId).epoch

    /** Background-only bridge for Java DAOs, which perform synchronous transactions. */
    fun commitIfCurrent(serverId: String, capturedCount: Long, commit: Runnable): Boolean =
        kotlinx.coroutines.runBlocking { commitIfCurrentSuspending(serverId, capturedCount) { commit.run() } }

    /** Serializes a suspending Room transaction without holding a thread-owned lock. */
    suspend fun commitIfCurrentSuspending(serverId: String, capturedCount: Long, commit: suspend () -> Unit): Boolean {
        val state = state(serverId)
        state.commits.lock()
        try {
            if (state.purges != 0 || state.epoch != capturedCount) return false
            withContext(commitOwners.asContextElement(commitOwners.get().orEmpty() + state)) { commit() }
            return true
        } finally { state.commits.unlock() }
    }

    /** Results and epoch reservations share only this short boundary, never the Room lock. */
    fun deliverIfCurrent(serverId: String, capturedCount: Long, action: Runnable): Boolean {
        val state = state(serverId)
        val outer = !Thread.holdsLock(delivery)
        try {
            return synchronized(delivery) {
                if (state.purges != 0 || state.epoch != capturedCount) false else { action.run(); true }
            }
        } finally {
            if (outer) {
                flushDeferred()
            }
        }
    }

    private fun flushDeferred() {
        val pending = synchronized(delivery) { deferred.toList().also { deferred.clear() } }
        pending.forEach { (serverId, epoch, remove) -> scope.launch { publishAfterCommits(serverId, state(serverId), epoch, remove) } }
    }

    private fun reserve(state: ServerState): Long = synchronized(delivery) {
        sequence.updateAndGet { previous ->
            check(previous != Long.MAX_VALUE) { "server epoch exhausted" }
            previous + 1
        }.also { state.epoch = it }
    }

    private suspend fun publishAfterCommits(serverId: String, state: ServerState, epoch: Long, remove: Boolean) {
        state.commits.lock()
        state.commits.unlock()
        synchronized(delivery) {
            if (state.purges > 0) mutable.update { it - serverId }
            else if (state.epoch == epoch) mutable.update { counts ->
                if (remove) counts - serverId else counts + (serverId to epoch)
            }
        }
        flushDeferred()
    }

    suspend fun changedSuspending(serverId: String) = withContext(NonCancellable) {
        val state = state(serverId)
        val epoch = reserve(state)
        publishAfterCommits(serverId, state, epoch, false)
    }

    suspend fun forgetSuspending(serverId: String) = withContext(NonCancellable) {
        val state = state(serverId)
        check(!Thread.holdsLock(delivery) && state !in commitOwners.get().orEmpty()) {
            "forget cannot run inside a guarded callback"
        }
        val epoch = reserve(state)
        publishAfterCommits(serverId, state, epoch, true)
    }

    /** Close the server fence before deleting rows and drain commits already in progress. */
    suspend fun beginPurge(serverId: String) = withContext(NonCancellable) {
        val state = state(serverId)
        check(!Thread.holdsLock(delivery) && state !in commitOwners.get().orEmpty())
        val epoch = synchronized(delivery) { reserve(state).also { state.purges++; mutablePurgeStarts.value = it } }
        publishAfterCommits(serverId, state, epoch, true)
    }

    /** Keep overlapping purges closed; the final exit invalidates every purge-window capture. */
    suspend fun endPurge(serverId: String) = withContext(NonCancellable) {
        val state = state(serverId)
        synchronized(delivery) {
            check(state.purges > 0) { "purge was not started" }
            reserve(state)
            state.purges--
            if (state.purges == 0) mutablePurgeCompletions.value = state.epoch
        }
    }

    // A callback may request a change while holding the delivery boundary. Reserve immediately,
    // then wait in the application scope so it cannot invert the delivery/commit lock order.
    fun changed(serverId: String) = changeOrForget(serverId, false)
    fun forget(serverId: String) = changeOrForget(serverId, true)
    private fun changeOrForget(serverId: String, remove: Boolean) {
        val state = state(serverId)
        val inDelivery = Thread.holdsLock(delivery)
        val inCommit = state in commitOwners.get().orEmpty()
        // A synchronous purge barrier cannot complete inside a callback whose own completion it
        // must await. Reject it instead of allowing callers to purge before the barrier completes.
        check(!remove || (!inDelivery && !inCommit)) { "forget cannot run inside a guarded callback" }
        val epoch = reserve(state)
        if (inDelivery) deferred.add(Triple(serverId, epoch, remove))
        else if (inCommit) scope.launch { publishAfterCommits(serverId, state, epoch, remove) }
        else kotlinx.coroutines.runBlocking { publishAfterCommits(serverId, state, epoch, remove) }
    }
}
