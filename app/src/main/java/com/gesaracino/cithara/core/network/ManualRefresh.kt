package com.gesaracino.cithara.core.network

import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.function.Consumer

/**
 * The step before every user-forced refresh (a pull, "Try again" on a list): says whether the
 * forced pass, which keeps the offline gate of the automatic ones, may ask the server.
 *
 * - Device not connected: not online, at once, no probe.
 * - Device connected and the server marked [Reachability.UNREACHABLE]: one [ProbeProfile.USER] probe
 *   starts, in the application scope so it outlives the screen (single-flight: pulls on several
 *   screens share it). The answer waits for it, at most [graceMillis].
 *   - The probe ends within the grace: the answer is the app's state after it. If the server
 *     answered, the answer is online and the caller runs its normal forced refresh; `onBackOnline`
 *     is not called. If not, the answer is offline.
 *   - The grace ends first: not online. When the probe ends later with the app online, every caller
 *     that passed `onBackOnline` is told once, on the main thread, and runs its forced refresh
 *     quietly (no spinner, no outcome message).
 *
 *   A failed probe schedules nothing and calls nothing: this is user-triggered, one per pull, never
 *   polling. A server that is really down and refuses connections still answers within
 *   milliseconds; only a probe that gets no answer makes the offline answer wait up to the grace.
 * - Otherwise online, at once.
 *
 * Kotlin callers use [prepare]; Java screens and ViewModels use [prepareThen].
 */
class ManualRefresh(
    private val offlineMode: OfflineMode,
    private val reachability: ServerReachability,
    private val scope: CoroutineScope,
    private val dispatchers: DispatcherProvider,
    private val graceMillis: Long = PROBE_GRACE_MILLIS,
) {
    /**
     * True when the app is online, so the forced pass may ask the server. With the server marked
     * unreachable it waits for the probe it started (or joined), at most the grace; every other
     * case answers at once. [onBackOnline] runs on the main thread, at most once, only when the
     * grace ended first and the probe then brings the app online. A caller cancelled while waiting
     * leaves the probe running and calls nothing.
     */
    suspend fun prepare(onBackOnline: (() -> Unit)? = null): Boolean = prepare(graceMillis, onBackOnline)

    /**
     * True when a pull started now would probe first: the device is connected and the server is
     * marked unreachable. Lets a screen that caps the wait of its spinner decide at pull start.
     */
    fun willProbeFirst(): Boolean =
        offlineMode.isDeviceConnected() && reachability.state.value == Reachability.UNREACHABLE

    /**
     * [prepare] with the wait for this call chosen by the caller (a negative wait counts as 0).
     * Everything else is as in [prepare]: the probe is the same single-flight one.
     */
    suspend fun prepare(waitMillis: Long, onBackOnline: (() -> Unit)?): Boolean {
        if (!offlineMode.isDeviceConnected()) return false
        if (reachability.state.value == Reachability.UNREACHABLE) {
            val probe = scope.launch(dispatchers.main) { reachability.probeNow(ProbeProfile.USER) }
            if (withTimeoutOrNull(waitMillis.coerceAtLeast(0L)) { probe.join() } != null) return !offlineMode.current()
            scope.launch(dispatchers.main) {
                probe.join()
                if (onBackOnline != null && !offlineMode.current()) onBackOnline()
            }
            return false
        }
        return !offlineMode.current()
    }

    /**
     * [prepare] for Java: delivers the answer to [onReady] once, on the main thread (after up to
     * the grace when the server is marked unreachable), and [onBackOnline], when given, on the
     * main thread if the probe brings the app online after the grace.
     */
    fun prepareThen(onReady: Consumer<Boolean>, onBackOnline: Runnable?) = prepareThen(onReady, onBackOnline, graceMillis)

    /** [prepareThen] that waits [waitMillis] for the probe, for this call only (negative counts as 0). */
    fun prepareThen(onReady: Consumer<Boolean>, onBackOnline: Runnable?, waitMillis: Long) {
        scope.launch(dispatchers.main) {
            onReady.accept(prepare(waitMillis, onBackOnline?.let { { it.run() } }))
        }
    }

    companion object {
        /** How long a pull on an unreachable server waits for its probe before it answers offline. */
        const val PROBE_GRACE_MILLIS = 1_500L
    }
}
