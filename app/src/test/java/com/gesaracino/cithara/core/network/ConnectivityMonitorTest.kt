package com.gesaracino.cithara.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowConnectivityManager
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * [NetworkCallbackConnectivityMonitor] under Robolectric. The initial read comes from the shadow
 * `ConnectivityManager`; the shadow cannot make the system call the default network callback by
 * itself, so the callback that the monitor registered is taken from the shadow and called directly,
 * which is what the system does.
 */
@RunWith(AndroidJUnit4::class)
class ConnectivityMonitorTest {
    private lateinit var context: Context
    private lateinit var manager: ConnectivityManager
    private lateinit var shadow: ShadowConnectivityManager
    private val regained = mutableListOf<NetworkSnapshot>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        shadow = shadowOf(manager)
    }

    private fun caps(
        internet: Boolean = true,
        validated: Boolean = true,
        captivePortal: Boolean = false,
        notMetered: Boolean = true,
        transport: Int = NetworkCapabilities.TRANSPORT_WIFI,
    ): NetworkCapabilities {
        val c = ShadowNetworkCapabilities.newInstance()
        val s = shadowOf(c)
        if (internet) s.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        if (validated) s.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        if (captivePortal) s.addCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL)
        if (notMetered) s.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        s.addTransportType(transport)
        return c
    }

    private fun network(id: Int): Network = ShadowNetwork.newInstance(id)

    private fun monitorWithActive(capabilities: NetworkCapabilities?): NetworkCallbackConnectivityMonitor {
        if (capabilities != null) {
            shadow.setNetworkCapabilities(manager.activeNetwork, capabilities)
        } else {
            shadow.setActiveNetworkInfo(null)
        }
        return NetworkCallbackConnectivityMonitor(context) { regained += it }
    }

    private fun callbackOf(): ConnectivityManager.NetworkCallback = shadow.networkCallbacks.first()

    @Test
    fun theInitialReadFollowsTheActiveNetwork() {
        assertTrue(monitorWithActive(caps()).isConnected.value)
    }

    @Test
    fun theInitialReadWithoutADefaultNetworkIsNotConnected() {
        val monitor = monitorWithActive(null)
        assertFalse(monitor.isConnected.value)
        assertNull(monitor.snapshot.value)
    }

    @Test
    fun aNetworkWithoutInternetIsNotConnectedAndRegainsNothing() {
        val monitor = monitorWithActive(null)
        val n = network(11)
        callbackOf().onAvailable(n)
        callbackOf().onCapabilitiesChanged(n, caps(internet = false))
        assertFalse(monitor.isConnected.value)
        assertNull(monitor.snapshot.value)
        assertTrue(regained.isEmpty())
    }

    @Test
    fun goingFromNotConnectedToConnectedCallsTheListenerOnce() {
        val monitor = monitorWithActive(null)
        val n = network(12)
        callbackOf().onAvailable(n)
        callbackOf().onCapabilitiesChanged(n, caps())
        // Later capability changes of the same network are not a new network.
        callbackOf().onCapabilitiesChanged(n, caps(validated = false))
        callbackOf().onCapabilitiesChanged(n, caps())
        assertTrue(monitor.isConnected.value)
        assertEquals(1, regained.size)
    }

    @Test
    fun aNewDefaultNetworkWhileConnectedCallsTheListenerOnce() {
        val monitor = monitorWithActive(null)
        val wifi = network(21)
        val cellular = network(22)
        callbackOf().onAvailable(wifi)
        callbackOf().onCapabilitiesChanged(wifi, caps())
        assertEquals(1, regained.size)

        callbackOf().onAvailable(cellular)
        callbackOf().onCapabilitiesChanged(cellular, caps(transport = NetworkCapabilities.TRANSPORT_CELLULAR))
        callbackOf().onCapabilitiesChanged(cellular, caps(transport = NetworkCapabilities.TRANSPORT_CELLULAR))

        assertEquals(2, regained.size)
        assertEquals(NetworkTransport.CELLULAR, regained.last().transport)
        assertEquals(cellular.networkHandle, regained.last().networkHandle)
        assertTrue(monitor.isConnected.value)
    }

    @Test
    fun theLossOfANetworkThatIsNotTheCurrentOneChangesNothing() {
        val monitor = monitorWithActive(null)
        val current = network(31)
        val other = network(32)
        callbackOf().onAvailable(current)
        callbackOf().onCapabilitiesChanged(current, caps())

        callbackOf().onLost(other)

        assertTrue(monitor.isConnected.value)
        assertEquals(current.networkHandle, monitor.snapshot.value?.networkHandle)
    }

    @Test
    fun theLossOfTheCurrentNetworkIsNotConnectedAndTheNextOneRegainsAgain() {
        val monitor = monitorWithActive(null)
        val n = network(41)
        callbackOf().onAvailable(n)
        callbackOf().onCapabilitiesChanged(n, caps())

        callbackOf().onLost(n)
        assertFalse(monitor.isConnected.value)
        assertNull(monitor.snapshot.value)

        callbackOf().onAvailable(n)
        callbackOf().onCapabilitiesChanged(n, caps())
        assertEquals(2, regained.size)
    }

    @Test
    fun theSnapshotCarriesTheCapabilities() {
        val monitor = monitorWithActive(null)
        val n = network(51)
        callbackOf().onAvailable(n)
        callbackOf().onCapabilitiesChanged(
            n, caps(validated = false, captivePortal = true, notMetered = false, transport = NetworkCapabilities.TRANSPORT_CELLULAR),
        )

        val snapshot = monitor.snapshot.value!!
        assertEquals(n.networkHandle, snapshot.networkHandle)
        assertEquals(NetworkTransport.CELLULAR, snapshot.transport)
        assertFalse(snapshot.validated)
        assertTrue(snapshot.captivePortal)
        assertTrue(snapshot.metered)

        callbackOf().onCapabilitiesChanged(n, caps())
        val after = monitor.snapshot.value!!
        assertTrue(after.validated)
        assertFalse(after.captivePortal)
        assertFalse(after.metered)
        assertEquals(NetworkTransport.WIFI, after.transport)
    }
}
