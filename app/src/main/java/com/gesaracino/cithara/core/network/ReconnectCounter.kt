package com.gesaracino.cithara.core.network

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Counts the moments the app leaves offline mode, without ever losing one (P7-D3).
 *
 * A [StateFlow] (and a `LiveData`) keeps only the latest value, so an offline period that starts
 * and ends before a collector runs is invisible to it: the collector sees `false`, then `false`.
 * This class instead sees every write, because the two sources of the offline state report each
 * write to it, synchronously, under the same lock that orders the writes:
 * [ServerReachability] (every `recordReachable`, `recordUnreachable` and server-switch reset) and
 * [ConnectivityMonitor] (every network callback, see [NetworkCallbackConnectivityMonitor]).
 *
 * It mirrors the two values and computes the same offline state as [OfflineMode]
 * (`!connected || reachability == UNREACHABLE`). Each write that changes it from true to false adds
 * one to [count]. Not counted: the first value, online to online, anything while still offline.
 * A server switch that resets UNREACHABLE to UNKNOWN does change the state from true to false, so
 * it counts as a reconnect (the new server gets a fresh load, which is wanted).
 *
 * A consumer reacts to "the count is higher than the one I last saw". Several increases can reach
 * it as one (it then reloads once), but an increase is never lost. Both starting values are
 * "online" ([ConnectivityMonitor] reports its first reading right after creation, which can only
 * start an offline period).
 */
class ReconnectCounter {
    private val lock = Any()
    private var connected = true
    private var reachability = Reachability.UNKNOWN
    private val _count = MutableStateFlow(0L)

    /** The number of reconnects so far. Only ever increases. */
    val count: StateFlow<Long> = _count

    /** The device connectivity changed to [value]. Call it in the same lock as the write. */
    fun connectedChanged(value: Boolean) = update { connected = value }

    /** The reachability of the active server changed to [value]. Call it in the same lock as the write. */
    fun reachabilityChanged(value: Reachability) = update { reachability = value }

    private inline fun update(change: () -> Unit) {
        synchronized(lock) {
            val wasOffline = offline()
            change()
            if (wasOffline && !offline()) _count.value = _count.value + 1
        }
    }

    private fun offline() = !connected || reachability == Reachability.UNREACHABLE
}
