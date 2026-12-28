package com.gesaracino.cithara.testutil.network

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.lifecycle.asLiveData
import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.network.NetworkCallbackConnectivityMonitor
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.OfflineMode
import com.gesaracino.cithara.core.network.Reachability
import com.gesaracino.cithara.core.network.ServerCondition
import com.gesaracino.cithara.core.network.ServerReachability
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * The offline-mode state of the process (`NetworkGraph`: the connectivity monitor and the server reachability), set up and
 * put back by a test that needs it, so that the test gives the same result alone, in a family and in the whole suite.
 *
 * Both sources are process-wide and outlive a test. The connectivity monitor reads the platform once, when the first code
 * to need it builds it, and keeps that reading (a Robolectric test gets no network callback); every later test then sees
 * what the first one left. A test that depends on the answer ("the device is online and the server is not known to be down")
 * must therefore state it, not inherit it.
 *
 * Use it in a test class as
 *
 * ```
 * private val offlineMode = OfflineModeState()
 * @Before fun online() = offlineMode.establish(online = true)
 * @After fun restore() = offlineMode.restore()
 * ```
 *
 * `@Before` and `@After` run inside the class's rules (for example `SubsonicClientRule`), so [restore] runs first.
 * [establish] sets, for the test: the connectivity shadow, the monitor if it exists, and the reachability of the active
 * server (unknown, which counts as reachable, with no condition and no last answer). [restore] puts back what was there.
 * Both also give the process new `LiveData` of the offline state, see [renewLiveData].
 * Nothing here is a production seam: the monitor's and the reachability's own private writers are called, the way
 * `SubsonicClientRule` already writes the reachability.
 */
class OfflineModeState {
    private var previousCapabilities: NetworkCapabilities? = null
    private var previousConnected: Boolean? = null
    private var previousReachability: Reachability? = null
    private var previousLastReached: Long? = null
    private var previousCondition: ServerCondition? = null
    private var established = false

    /** Makes the device [online] (a network that declares internet) or not, and the server's reachability unknown. */
    fun establish(online: Boolean = true) {
        check(!established) { "establish() was called twice without restore()" }
        established = true

        val manager = manager()
        previousCapabilities = manager.getNetworkCapabilities(manager.activeNetwork)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities(online))

        monitor()?.let { monitor ->
            previousConnected = connectedOf(monitor)
            setConnected(monitor, online)
        }

        val reachability = NetworkGraph.serverReachability
        previousReachability = reachability.state.value
        previousLastReached = reachability.lastReachedAtMillis
        previousCondition = reachability.condition.value
        setReachability(reachability, Reachability.UNKNOWN, null, ServerCondition())

        check(NetworkGraph.isDeviceConnected() == online) { "the device is not ${if (online) "online" else "offline"} after establish" }
        if (NetworkGraph.isOfflineModeBuilt()) {
            check(!NetworkGraph.offlineMode.current() == online) { "offline mode is not ${if (online) "off" else "on"} after establish" }
        }
        awaitSettled()
        renewLiveData()
    }

    /** Puts back the state that [establish] found. Safe to call when [establish] failed half way. */
    fun restore() {
        if (!established) return
        established = false
        val failures = mutableListOf<Throwable>()
        fun step(action: () -> Unit) = try {
            action()
        } catch (t: Throwable) {
            failures += t
        }

        step {
            val reachability = NetworkGraph.serverReachability
            setReachability(
                reachability,
                previousReachability ?: Reachability.UNKNOWN,
                previousLastReached,
                previousCondition ?: ServerCondition(),
            )
        }
        step {
            monitor()?.let { monitor ->
                // A monitor built during the test, after the platform had its previous state back or not: read it as a new one would.
                setConnected(monitor, previousConnected ?: NetworkCallbackConnectivityMonitor.readDeviceConnected(App.getContext()))
            }
        }
        step {
            val manager = manager()
            shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, previousCapabilities)
        }
        step { awaitSettled() }
        step { renewLiveData() }
        previousCapabilities = null
        previousConnected = null
        previousReachability = null
        previousLastReached = null
        previousCondition = null
        if (failures.isNotEmpty()) throw failures.first().also { first -> failures.drop(1).forEach(first::addSuppressed) }
    }

    /**
     * For the tear-down of a harness whose test can have left the server recorded as unreachable: leaves its reachability
     * as a new process has it, with nothing to put back. The main looper is not run (what a test still has queued there
     * may belong to a service it has destroyed), so the `LiveData` are renewed instead.
     */
    fun forgetServer() {
        setReachability(NetworkGraph.serverReachability, Reachability.UNKNOWN, null, ServerCondition())
        awaitSettled(runMainLooper = false)
        renewLiveData()
    }

    /**
     * Waits for the confirming ping that a failed request can have started (`ServerReachability.suspect`). It runs on
     * its own and records its outcome when it ends: a reset made before that is undone by it.
     */
    fun awaitConfirmingProbe() {
        val job = ServerReachability::class.java.getDeclaredField("confirmJob").apply { isAccessible = true }
            .get(NetworkGraph.serverReachability) as Job? ?: return
        val deadline = System.nanoTime() + SETTLE_TIMEOUT_MS * 1_000_000
        while (!job.isCompleted) {
            check(System.nanoTime() < deadline) { "the confirming ping did not end in $SETTLE_TIMEOUT_MS ms" }
            Thread.sleep(5)
        }
    }

    /**
     * Whether the check that follows a network's return (`ServerReachability.recheckAfterNetworkChange`) is still to
     * end. It first waits a real moment on a parked coroutine, so no thread shows that it is coming.
     */
    fun isNetworkRecheckPending(): Boolean =
        (ServerReachability::class.java.getDeclaredField("networkJob").apply { isAccessible = true }
            .get(NetworkGraph.serverReachability) as Job?)?.isActive == true

    /**
     * Waits until the published offline state (`OfflineMode.isOffline` and `status`) has caught up with the sources. They are `stateIn` flows on the application scope, so a write to the
     * monitor or the reachability reaches them a moment later; a test that read them in that moment would see the state
     * the previous test left. A bounded wait on the condition itself, with the main looper run so that a scope on the main
     * dispatcher can deliver; no fixed delay.
     */
    private fun awaitSettled(runMainLooper: Boolean = true) {
        if (!NetworkGraph.isOfflineModeBuilt()) return
        val mode = NetworkGraph.offlineMode
        val deadline = System.nanoTime() + SETTLE_TIMEOUT_MS * 1_000_000
        while (true) {
            if (runMainLooper) shadowOf(android.os.Looper.getMainLooper()).idle()
            if (mode.isOffline.value == mode.current() && mode.status.value == mode.currentStatus()) return
            check(System.nanoTime() < deadline) { "the published offline state did not follow its sources in $SETTLE_TIMEOUT_MS ms" }
            Thread.sleep(5)
        }
    }

    /**
     * `isOfflineLiveData()`, `statusLiveData()` and `reconnectsLiveData()` are one each per process and collect on the
     * main looper. Robolectric empties that looper between tests: a delivery still queued there is lost, the collector
     * never runs again, and the `LiveData` keeps its last value ("offline", for one) for every later test. That cannot
     * be seen from the `LiveData` while the value happens to be right, so each is replaced by a new one, which reads the
     * current state when it is first observed. In the app nothing empties the main looper.
     */
    private fun renewLiveData() {
        if (!NetworkGraph.isOfflineModeBuilt()) return
        val mode = NetworkGraph.offlineMode
        fun renew(name: String, source: StateFlow<Any>) =
            OfflineMode::class.java.getDeclaredField("$name\$delegate")
                .apply { isAccessible = true }
                .set(mode, lazy { source.asLiveData() })
        renew("liveData", mode.isOffline)
        renew("statusLiveData", mode.status)
        renew("reconnectsLiveData", mode.reconnects)
    }

    private fun manager() = App.getContext().getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private fun capabilities(online: Boolean): NetworkCapabilities {
        val capabilities = ShadowNetworkCapabilities.newInstance()
        if (online) shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        return capabilities
    }

    /** The connectivity monitor of the process, or null when nothing has built it yet (then it will read the shadow). */
    private fun monitor(): NetworkCallbackConnectivityMonitor? {
        val delegate = NetworkGraph::class.java.getDeclaredField("connectivityMonitor\$delegate")
            .apply { isAccessible = true }
            .get(NetworkGraph) as Lazy<*>
        return if (delegate.isInitialized()) delegate.value as NetworkCallbackConnectivityMonitor else null
    }

    private fun connectedOf(monitor: NetworkCallbackConnectivityMonitor): Boolean = monitor.isConnected.value

    /** The monitor's own writer: the flow and the reconnect counter change together. */
    private fun setConnected(monitor: NetworkCallbackConnectivityMonitor, value: Boolean) {
        NetworkCallbackConnectivityMonitor::class.java.getDeclaredMethod("setConnected", Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }
            .invoke(monitor, value)
    }

    /** The reachability's own writer for the state, and the two other fields, as `SubsonicClientRule` does. */
    @Suppress("UNCHECKED_CAST")
    private fun setReachability(reachability: ServerReachability, state: Reachability, lastReached: Long?, condition: ServerCondition) {
        val type = ServerReachability::class.java
        type.getDeclaredMethod("set", Reachability::class.java).apply { isAccessible = true }.invoke(reachability, state)
        type.getDeclaredField("lastReachedAtMillis").apply { isAccessible = true }.set(reachability, lastReached)
        (type.getDeclaredField("_condition").apply { isAccessible = true }.get(reachability) as MutableStateFlow<ServerCondition>).value = condition
    }

    private companion object {
        const val SETTLE_TIMEOUT_MS = 5_000L
    }
}
