package com.gesaracino.cithara.core.network

import androidx.lifecycle.LiveData
import androidx.lifecycle.asLiveData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * The one answer to "is the app offline?": the device has no usable connection, or the active
 * server is unreachable. The user only ever hears "Offline mode".
 *
 *
 * - Kotlin: collect [isOffline].
 * - Java: observe [isOfflineLiveData], or read [current] (always exact, never lagging).
 * - [Reachability.UNKNOWN] counts as reachable.
 * - "Back online" is **not** inferred from [isOffline] or [isOfflineLiveData]: both keep only the
 *   latest value, so an offline period that ends before the collector runs is never seen. Use
 *   [reconnects] / [reconnectsLiveData] (see [ReconnectCounter]); react when the count rose.
 */
class OfflineMode(
    private val connectivity: ConnectivityMonitor,
    private val reachability: StateFlow<Reachability>,
    scope: CoroutineScope,
    reconnectCounter: ReconnectCounter = ReconnectCounter(),
    private val condition: StateFlow<ServerCondition> = MutableStateFlow(ServerCondition()),
) {
    /** True while in offline mode. */
    val isOffline: StateFlow<Boolean> =
        combine(connectivity.isConnected, reachability) { connected, r -> compute(connected, r) }
            .stateIn(scope, SharingStarted.Eagerly, current())

    private val liveData: LiveData<Boolean> by lazy { isOffline.asLiveData() }

    /** [isOffline] as a [LiveData], for Java callers. */
    fun isOfflineLiveData(): LiveData<Boolean> = liveData

    /**
     * The detail beside [isOffline], in this precedence: [ConnectionStatus.NoNetwork], then
     * [ConnectionStatus.Unreachable] (with its cause), [ConnectionStatus.SignInNeeded],
     * [ConnectionStatus.ServerProblem], else [ConnectionStatus.Online]. Only the first two are
     * offline; the formula of [isOffline] and [current] is unchanged.
     */
    val status: StateFlow<ConnectionStatus> =
        combine(connectivity.isConnected, reachability, condition) { connected, r, c -> statusOf(connected, r, c) }
            .stateIn(scope, SharingStarted.Eagerly, currentStatus())

    private val statusLiveData: LiveData<ConnectionStatus> by lazy { status.asLiveData() }

    /** [status] as a [LiveData], for Java callers. */
    fun statusLiveData(): LiveData<ConnectionStatus> = statusLiveData

    /** The [ConnectionStatus] right now, computed from the sources (never lagging). */
    fun currentStatus(): ConnectionStatus = statusOf(connectivity.isConnected.value, reachability.value, condition.value)

    /**
     * How many times the app left offline mode (true to false of the offline state, each counted
     * where the sources are written, so none is lost). The first value and online to online do not
     * count. `reconnectCounter` must be the one given to the two sources.
     */
    val reconnects: StateFlow<Long> = reconnectCounter.count

    private val reconnectsLiveData: LiveData<Long> by lazy { reconnects.asLiveData() }

    /** [reconnects] as a [LiveData], for Java callers. A new observer gets the current count. */
    fun reconnectsLiveData(): LiveData<Long> = reconnectsLiveData

    /** The count of [reconnects] right now: the baseline for a consumer created now. */
    fun currentReconnects(): Long = reconnects.value

    /**
     * Whether the device has a usable network right now. While offline, false means the cause is
     * the device, true means the server did not answer.
     */
    fun isDeviceConnected(): Boolean = connectivity.isConnected.value

    /** The offline state right now, computed from the sources. */
    fun current(): Boolean = compute(connectivity.isConnected.value, reachability.value)

    private fun statusOf(connected: Boolean, r: Reachability, c: ServerCondition): ConnectionStatus = when {
        !connected -> ConnectionStatus.NoNetwork
        r == Reachability.UNREACHABLE -> ConnectionStatus.Unreachable(c.cause ?: FailureCause.OTHER)
        c.signInNeeded -> ConnectionStatus.SignInNeeded
        c.problem != null -> ConnectionStatus.ServerProblem(c.problem)
        else -> ConnectionStatus.Online
    }

    private fun compute(connected: Boolean, r: Reachability) = !connected || r == Reachability.UNREACHABLE
}
