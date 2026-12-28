package com.gesaracino.cithara.core.network

import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.util.ConnectionUtil
import com.gesaracino.cithara.util.Preferences
import androidx.lifecycle.LiveData
import androidx.lifecycle.asLiveData
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.HttpUrl
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import com.gesaracino.cithara.subsonic.base.ApiResponse
import kotlin.coroutines.resume

/**
 * Lazy process-wide wiring of the network state. Nothing is created before first use, which must
 * come after `App.onCreate`.
 */
object NetworkGraph {
    /** Counts the offline to online transitions at the sources, shared by the two of them. */
    internal val reconnectCounter: ReconnectCounter by lazy { ReconnectCounter() }

    /**
     * The same count as `OfflineMode.reconnects`: it is the counter that both sources of the offline
     * state write to. It creates nothing: neither the connectivity monitor, nor the reachability,
     * nor [offlineMode] (so it is safe to read at app start, where [offlineMode] must not be built).
     * A source that does not exist yet adds nothing to it; in the app both exist as soon as a screen
     * or an API call has run.
     */
    @JvmStatic
    val reconnects: StateFlow<Long>
        get() = reconnectCounter.count

    /** Reachability of the active server, fed by the Subsonic interceptor. */
    @JvmStatic
    val serverReachability: ServerReachability by lazy {
        ServerReachability(
            ActiveServer.serverId,
            AppCoroutines.applicationScope,
            ::probeActiveServer,
            reconnects = reconnectCounter,
            isDeviceConnected = ::isDeviceConnected,
            // An authenticated answer verifies a session that was opened offline.
            onSignedIn = Preferences::markSessionVerified,
            // A session opened offline is asked about when the network returns (see recheckAfterNetworkChange).
            isSessionUnverified = Preferences::isSessionUnverified,
        )
    }

    /** Offline mode: no connectivity or server unreachable. */
    @JvmStatic
    val offlineMode: OfflineMode
        get() = offlineModeLazy.value

    /** Whether [offlineMode] has been built; asking builds nothing (so a caller can tell "no evidence yet"). */
    @JvmStatic
    fun isOfflineModeBuilt(): Boolean = offlineModeLazy.isInitialized()

    /** The step before every user-forced refresh: it asks only whether the device has a network. */
    @JvmStatic
    val manualRefresh: ManualRefresh by lazy {
        ManualRefresh(offlineMode)
    }

    /** The check before a play request while the server is marked unreachable. */
    @JvmStatic
    val playServerCheck: PlayServerCheck by lazy {
        PlayServerCheck(offlineMode, serverReachability, AppCoroutines.applicationScope, DefaultDispatcherProvider)
    }

    /**
     * The default network now (transport, validated, captive portal), or null when there is none.
     * Built with [offlineMode], so nothing exists at app start.
     */
    @JvmStatic
    val networkSnapshot: StateFlow<NetworkSnapshot?>
        get() = connectivityMonitor.snapshot

    /**
     * The default network right now, or null when there is none or it cannot reach the internet:
     * the one answer to "is there a network, and which kind?" for every subsystem that asks at a
     * moment and is not a collector (the HTTP cache rule, the download check, the media source
     * factory, the launch notice). Collectors observe [networkSnapshot] instead.
     *
     * It is a synchronous read of the platform's default network through
     * [NetworkCallbackConnectivityMonitor.readSnapshot], the very function that fills
     * [networkSnapshot] and `ConnectivityMonitor.isConnected`: one definition of "a usable network"
     * and of the transport, so these callers and [offlineMode] cannot disagree on a network (they
     * can differ by the milliseconds a platform callback takes). It registers nothing and builds
     * nothing: it works before the monitor exists (app start, where [offlineMode] must not be built,
     * see `LibraryRuntime.startPlayFlushOnReconnect`), in a service that started alone, and in a
     * Robolectric test, where the platform shadow cannot call a registered callback and a monitor
     * built by some earlier code would show a network that the test has since changed. The callers
     * asked the platform at each call before, so it costs nothing new.
     */
    @JvmStatic
    fun connectivitySnapshot(): NetworkSnapshot? =
        NetworkCallbackConnectivityMonitor.readSnapshot(App.getContext())

    private val networkSnapshotLiveData: LiveData<NetworkSnapshot?> by lazy { networkSnapshot.asLiveData() }

    /** [networkSnapshot] as a [LiveData], for the offline sheet. */
    @JvmStatic
    fun networkSnapshotLiveData(): LiveData<NetworkSnapshot?> = networkSnapshotLiveData

    // The only trigger of a probe after a network change: one, debounced, only if the server
    // is marked unreachable. Built with offlineMode, so nothing exists at app start.
    private val connectivityMonitor: NetworkCallbackConnectivityMonitor by lazy {
        NetworkCallbackConnectivityMonitor(App.getContext(), reconnectCounter) {
            serverReachability.recheckAfterNetworkChange()
        }
    }

    // Kept as a Lazy so isDeviceConnected() can ask whether it exists without building it.
    private val offlineModeLazy = lazy {
        OfflineMode(
            connectivityMonitor,
            serverReachability.state,
            AppCoroutines.applicationScope,
            reconnectCounter,
            serverReachability.condition,
        )
    }

    /**
     * Whether the device has a usable network, for [ServerReachabilityInterceptor], which is built
     * with the first API client, at app start, where [offlineMode] and its connectivity monitor
     * must not be built (see `LibraryRuntime.startPlayFlushOnReconnect`). So: if [offlineMode]
     * already exists, its monitor's value (exact, and what the offline state itself uses);
     * otherwise a one-off synchronous `ConnectivityManager` read of the same condition, which
     * registers nothing and builds nothing.
     */
    @JvmStatic
    fun isDeviceConnected(): Boolean =
        if (offlineModeLazy.isInitialized()) {
            offlineModeLazy.value.isDeviceConnected()
        } else {
            NetworkCallbackConnectivityMonitor.readDeviceConnected(App.getContext())
        }

    /**
     * True for a request to the signed-in server's address. A client pinned to another server is
     * ignored.
     */
    internal fun isActiveServerUrl(url: HttpUrl): Boolean =
        ConnectionUtil.isUnderAddress(url.toString(), Preferences.getServer())

    /**
     * `ping` through the session client. Read-only: it touches none of the ping counters of
     * `MainActivity.pingServer()`. Cancelling the coroutine cancels the HTTP call.
     */
    private suspend fun probeActiveServer(profile: ProbeProfile) {
        val call = App.getSubsonicClientInstance(false).systemClient.ping(profile)
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback<ApiResponse> {
                override fun onResponse(c: Call<ApiResponse>, r: Response<ApiResponse>) {
                    if (r.isSuccessful) PingSignInState.record(r.body()?.subsonicResponse, c.request().url)
                    cont.resume(Unit)
                }
                override fun onFailure(c: Call<ApiResponse>, t: Throwable) = cont.resume(Unit)
            })
        }
    }
}
