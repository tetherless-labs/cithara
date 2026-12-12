package com.gesaracino.cithara.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Device connectivity, injectable so JVM tests can fake it. */
interface ConnectivityMonitor {
    /**
     * True when a default network exists and declares `NET_CAPABILITY_INTERNET`.
     *
     * This does not require `NET_CAPABILITY_VALIDATED`: a LAN-only
     * Wi-Fi network (Navidrome on the LAN, no internet) is never validated, yet the server is
     * reachable. Whether the server answers is tracked separately by [ServerReachability], so
     * connectivity here only means "there is a usable network".
     */
    val isConnected: StateFlow<Boolean>
}

/** What kind of network the default network is. */
enum class NetworkTransport { WIFI, CELLULAR, ETHERNET, OTHER }

/**
 * The default network as the monitor last read it: which one ([networkHandle]), what it is
 * ([transport]), whether the system validated internet access on it ([validated]), whether it is
 * behind a captive portal ([captivePortal]) and whether it is metered ([metered]).
 */
data class NetworkSnapshot(
    val networkHandle: Long,
    val transport: NetworkTransport,
    val validated: Boolean,
    val captivePortal: Boolean,
    val metered: Boolean,
)

/**
 * [ConnectivityMonitor] backed by a default network callback, registered once for the process
 * lifetime (it is never unregistered). Needs `ACCESS_NETWORK_STATE`. It does not require
 * `NET_CAPABILITY_VALIDATED`, see [ConnectivityMonitor.isConnected]. Every change of
 * [isConnected], the first reading included, is also reported to [reconnects] (see [ReconnectCounter]).
 *
 * [onNetworkRegained] is called on the callback thread, after [isConnected] changed, when the
 * device goes from not connected to connected and when the default network changes (another
 * `networkHandle`) while connected. It is not called for the other capability changes of the same
 * network. It is the only trigger of the probe after a network change (see
 * [ServerReachability.recheckAfterNetworkChange]).
 */
class NetworkCallbackConnectivityMonitor(
    context: Context,
    private val reconnects: ReconnectCounter = ReconnectCounter(),
    private val onNetworkRegained: (NetworkSnapshot) -> Unit = {},
) : ConnectivityMonitor {
    private val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val writeLock = Any()
    private val _isConnected = MutableStateFlow(readNow()).also { reconnects.connectedChanged(it.value) }
    override val isConnected: StateFlow<Boolean> = _isConnected

    private val _snapshot = MutableStateFlow(readSnapshotNow())

    /** The default network now, or null when there is none or it cannot reach the internet. */
    val snapshot: StateFlow<NetworkSnapshot?> = _snapshot

    private var current: Network? = null

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            current = network
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            current = network
            val usable = isUsable(capabilities)
            val regained = synchronized(writeLock) {
                val wasConnected = _isConnected.value
                val previousHandle = _snapshot.value?.networkHandle
                val next = if (usable) snapshotOf(network, capabilities) else null
                _snapshot.value = next
                setConnected(usable)
                next.takeIf { usable && (!wasConnected || next?.networkHandle != previousHandle) }
            }
            regained?.let(onNetworkRegained)
        }

        override fun onLost(network: Network) {
            if (network == current) {
                current = null
                synchronized(writeLock) {
                    _snapshot.value = null
                    setConnected(false)
                }
            }
        }
    }

    init {
        try {
            manager?.registerDefaultNetworkCallback(callback)
        } catch (e: RuntimeException) {
            // Registration can fail on a few devices; the value then stays at its initial reading.
        }
    }

    /** The one place [_isConnected] is written: the flow and the [reconnects] mirror change together. */
    private fun setConnected(value: Boolean) {
        synchronized(writeLock) {
            _isConnected.value = value
            reconnects.connectedChanged(value)
        }
    }

    private fun readNow(): Boolean = readDeviceConnected(manager)

    private fun readSnapshotNow(): NetworkSnapshot? = readSnapshot(manager)

    /** Helpers shared with callers that must not build the monitor. */
    companion object {
        /**
         * A one-off synchronous read of [snapshot]: the default network now, or null when there is
         * none or it cannot reach the internet. Registers nothing and keeps nothing, so it is safe
         * where the monitor must not be built (see `NetworkGraph.connectivitySnapshot`).
         */
        fun readSnapshot(context: Context): NetworkSnapshot? =
            readSnapshot(context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)

        private fun readSnapshot(manager: ConnectivityManager?): NetworkSnapshot? {
            val m = manager ?: return null
            val network = m.activeNetwork ?: return null
            val caps = m.getNetworkCapabilities(network) ?: return null
            return if (isUsable(caps)) snapshotOf(network, caps) else null
        }

        /**
         * A one-off synchronous read of the same condition as [isConnected] (a default network that
         * declares `NET_CAPABILITY_INTERNET`). Registers nothing and keeps nothing, so it is safe
         * where the monitor must not be built.
         */
        fun readDeviceConnected(context: Context): Boolean =
            readDeviceConnected(context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)

        private fun readDeviceConnected(manager: ConnectivityManager?): Boolean {
            val m = manager ?: return false
            val network = m.activeNetwork ?: return false
            val caps = m.getNetworkCapabilities(network) ?: return false
            return isUsable(caps)
        }

        private fun isUsable(caps: NetworkCapabilities) =
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)

        private fun snapshotOf(network: Network, caps: NetworkCapabilities) = NetworkSnapshot(
            networkHandle = network.networkHandle,
            transport = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransport.WIFI
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransport.CELLULAR
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkTransport.ETHERNET
                else -> NetworkTransport.OTHER
            },
            validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            captivePortal = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
            metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
        )
    }
}
