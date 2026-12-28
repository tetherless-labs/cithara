package com.gesaracino.cithara.core.network

import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.function.Consumer

/**
 * The check before a play request while the server is marked unreachable (`PlayRequest`: the
 * player's Play button and the Retry of a playback failure). It belongs to playback: a pull to
 * refresh does not use it ([ManualRefresh]).
 *
 * - Device not connected: not online, at once, no probe.
 * - Device connected and the server marked [Reachability.UNREACHABLE]: one [ProbeProfile.USER] probe
 *   starts, in the application scope so it outlives the screen (single-flight: presses share it,
 *   and any other user probe). The answer waits for it, at most [graceMillis]. If it ends within
 *   the grace, the answer is the app's state after it; if the grace ends first, not online, and
 *   the probe goes on by itself.
 * - Otherwise online, at once.
 *
 * A failed probe schedules nothing: it is user-triggered, one per press, never polling.
 */
class PlayServerCheck(
    private val offlineMode: OfflineMode,
    private val reachability: ServerReachability,
    private val scope: CoroutineScope,
    private val dispatchers: DispatcherProvider,
    private val graceMillis: Long = GRACE_MILLIS,
) {
    /**
     * True when a play request sent now should be checked first: the device is connected and the
     * server is marked unreachable.
     */
    fun isNeeded(): Boolean =
        offlineMode.isDeviceConnected() && reachability.state.value == Reachability.UNREACHABLE

    /**
     * True when the app is online. With the server marked unreachable it waits for the probe it
     * started (or joined), at most the grace; every other case answers at once. A caller cancelled
     * while waiting leaves the probe running.
     */
    suspend fun check(): Boolean {
        if (!offlineMode.isDeviceConnected()) return false
        if (reachability.state.value == Reachability.UNREACHABLE) {
            val probe = scope.launch(dispatchers.main) { reachability.probeNow(ProbeProfile.USER) }
            if (withTimeoutOrNull(graceMillis) { probe.join() } == null) return false
        }
        return !offlineMode.current()
    }

    /** [check] for Java and callbacks: delivers the answer to [onReady] once, on the main thread. */
    fun checkThen(onReady: Consumer<Boolean>) {
        scope.launch(dispatchers.main) { onReady.accept(check()) }
    }

    companion object {
        /** How long a play request on an unreachable server waits for its probe. */
        const val GRACE_MILLIS = 1_500L
    }
}
