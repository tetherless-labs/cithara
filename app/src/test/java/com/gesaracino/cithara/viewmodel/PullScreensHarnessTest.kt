package com.gesaracino.cithara.viewmodel

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.network.NetworkCallbackConnectivityMonitor
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.Reachability
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.util.concurrent.atomic.AtomicInteger

/**
 * What the harness of the pull tests promises them about the work the app starts by itself: none of it changes the
 * server's state under a test at a moment the test cannot see.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(RobolectricTestRunner::class)
class PullScreensHarnessTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = "pull-harness-${servers.incrementAndGet()}")

    private val server by lazy { PullScreensHarness(mock, subsonic) }

    @Before
    fun setUp() = server.setUp()

    @After
    fun tearDown() = server.tearDown()

    /**
     * The app asks for the server's profile a second after the server became active. An answer to that would end the
     * unreachable state a test made, and the screens would be read again in the middle of it.
     */
    @Test
    fun theProfilePingOfTheAppDoesNotEndTheUnreachableState() {
        server.markServerUnreachable()

        server.await("the app asks for the profile") { server.profilePings() > 0 }
        server.awaitQuiet()

        assertEquals(Reachability.UNREACHABLE, NetworkGraph.serverReachability.state.value)
    }

    /** The check after a network's return waits a real moment, in which no thread works: quiet is only after it. */
    @Test
    fun theAppIsNotQuietWhileTheCheckAfterANetworksReturnIsStillToCome() {
        deviceNetwork(false)
        server.markServerUnreachable()

        deviceNetwork(true)
        server.awaitQuiet()

        assertEquals(Reachability.REACHABLE, NetworkGraph.serverReachability.state.value)
    }

    /** Through the callback the app registers, which is what schedules the check. */
    private fun deviceNetwork(has: Boolean) {
        val manager = App.getContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = ShadowNetworkCapabilities.newInstance()
        if (has) shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        val network = manager.activeNetwork!!
        shadowOf(manager).setNetworkCapabilities(network, capabilities)
        NetworkGraph.networkSnapshot // builds the monitor
        val monitor = (NetworkGraph::class.java.getDeclaredField("connectivityMonitor\$delegate")
            .apply { isAccessible = true }.get(NetworkGraph) as Lazy<*>).value
        val callback = NetworkCallbackConnectivityMonitor::class.java.getDeclaredField("callback")
            .apply { isAccessible = true }.get(monitor) as ConnectivityManager.NetworkCallback
        callback.onCapabilitiesChanged(network, capabilities)
    }

    private companion object {
        val servers = AtomicInteger()
    }
}
