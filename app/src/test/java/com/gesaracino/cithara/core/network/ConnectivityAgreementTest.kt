package com.gesaracino.cithara.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.subsonic.utils.CacheUtil
import com.gesaracino.cithara.ui.dialog.ConnectionAlertDialog
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.DynamicMediaSourceFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * OUX-4.03 (CON-13): the subsystems that ask "is there a network?" agree, for each kind of network.
 * They all read the same definition, `NetworkCallbackConnectivityMonitor.readSnapshot` (a default network
 * that declares `NET_CAPABILITY_INTERNET`), through the monitor's flows ([OfflineMode]) or through
 * `NetworkGraph.connectivitySnapshot()` (the HTTP cache rule, the download check, the media source
 * factory and the launch notice).
 *
 * ```
 * network                         usable  OfflineMode  HTTP cache  download  media source  launch notice
 *                                 (net)   .current()   only-if-    check     has network   shows (cellular
 *                                         (reachab.    cached      "no net"                 only)
 *                                          UNKNOWN)
 * LAN-only Wi-Fi (not validated)  yes     online       no          no        yes           no
 * captive portal Wi-Fi            yes     online       no          no        yes           no
 * USB tether / Ethernet           yes     online       no          no        yes           no
 * VPN only (no other transport)   yes     online       no          no        yes           no
 * cellular                        yes     online       no          no        yes           yes
 * Wi-Fi without INTERNET          no      offline      yes         yes       no            no
 * none                            no      offline      yes         yes       no            no
 * ```
 *
 * Where they differ, and why:
 * - Nothing differs about a network any more. Before this task the cache rule listed transports
 *   (cellular, Wi-Fi, Ethernet, Bluetooth), so a VPN-only or USB network read as "no network" there while
 *   the offline state said online: the HTTP cache answered `only-if-cached` over a working network. The
 *   download check and the media source factory counted any active network, so Wi-Fi without
 *   `NET_CAPABILITY_INTERNET` was "connected" for them and "no network" for the others: now it is "no
 *   network" for all.
 * - A captive portal and a LAN-only Wi-Fi are never "validated" and are usable: the server may be on the
 *   LAN, so they count as a network. Whether the server answers is [ServerReachability]'s business.
 * - The test calls the real decisions: `ConnectionAlertDialog.shouldShow` (the launch notice, with its setting on),
 *   `DynamicMediaSourceFactory.hasNetwork` and `CacheUtil.offlineInterceptor` (does a plain `getAlbum` read get
 *   `only-if-cached`?).
 * - The launch notice is not a connectivity question: it says "you're on mobile data", so it is shown for
 *   the cellular transport only (an Ethernet or VPN-only network does not use mobile data).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class ConnectivityAgreementTest(
    private val name: String,
    private val capabilities: List<Int>,
    private val transports: List<Int>,
    private val usable: Boolean,
    private val transport: NetworkTransport?,
) {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun theSubsystemsAgree() {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        if (capabilities.isEmpty() && transports.isEmpty()) {
            shadowOf(manager).setActiveNetworkInfo(null)
        } else {
            val caps = ShadowNetworkCapabilities.newInstance()
            capabilities.forEach { shadowOf(caps).addCapability(it) }
            transports.forEach { shadowOf(caps).addTransportType(it) }
            shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, caps)
        }

        val monitor = NetworkCallbackConnectivityMonitor(context)
        val mode = OfflineMode(
            monitor,
            MutableStateFlow(Reachability.UNKNOWN),
            TestScope(UnconfinedTestDispatcher()).backgroundScope,
        )
        val downloadSaysNoNetwork = DownloadUtil::class.java.getDeclaredMethod("hasNoNetwork")
            .apply { isAccessible = true }
            .invoke(null) as Boolean

        assertEquals("$name: the monitor", usable, monitor.isConnected.value)
        assertEquals("$name: the snapshot's transport", transport, monitor.snapshot.value?.transport)
        assertEquals("$name: OfflineMode.current()", !usable, mode.current())
        assertEquals("$name: the snapshot read by the point callers", usable, NetworkGraph.connectivitySnapshot() != null)
        assertEquals("$name: the HTTP cache rule", usable, CacheUtil.isConnected())
        assertEquals("$name: the download check", !usable, downloadSaysNoNetwork)
        // The real decisions, not a comparison of the snapshot with itself.
        assertEquals(
            "$name: the launch notice (ConnectionAlertDialog.shouldShow)",
            transport == NetworkTransport.CELLULAR,
            ConnectionAlertDialog.shouldShow(true, NetworkGraph.connectivitySnapshot(), true),
        )
        assertEquals(
            "$name: the media source factory",
            usable,
            DynamicMediaSourceFactory(context).hasNetwork(),
        )
        assertEquals("$name: the HTTP cache asks only-if-cached for a plain read", !usable, cacheOnlyForAlbumRead())
    }

    /** Whether `CacheUtil.offlineInterceptor` turns a plain GET of a read that is not server-only (`getAlbum`) into `only-if-cached`. */
    private fun cacheOnlyForAlbumRead(): Boolean {
        val original = Request.Builder().url("http://server.test/rest/getAlbum.view?id=1").get().build()
        var sent: Request? = null
        val chain = mock<Interceptor.Chain>()
        whenever(chain.request()).thenReturn(original)
        whenever(chain.proceed(any())).thenAnswer { invocation ->
            val request = invocation.getArgument<Request>(0)
            sent = request
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK").build()
        }
        CacheUtil(60, 60 * 60).offlineInterceptor.intercept(chain)
        return sent!!.header("Cache-Control")?.contains("only-if-cached") == true
    }

    companion object {
        private const val INTERNET = NetworkCapabilities.NET_CAPABILITY_INTERNET
        private const val VALIDATED = NetworkCapabilities.NET_CAPABILITY_VALIDATED
        private const val PORTAL = NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun networks(): List<Array<Any?>> = listOf(
            arrayOf("LAN-only Wi-Fi", listOf(INTERNET), listOf(NetworkCapabilities.TRANSPORT_WIFI), true, NetworkTransport.WIFI),
            arrayOf("captive portal", listOf(INTERNET, PORTAL), listOf(NetworkCapabilities.TRANSPORT_WIFI), true, NetworkTransport.WIFI),
            arrayOf("USB tether", listOf(INTERNET, VALIDATED), listOf(NetworkCapabilities.TRANSPORT_USB), true, NetworkTransport.OTHER),
            arrayOf("VPN only", listOf(INTERNET, VALIDATED), listOf(NetworkCapabilities.TRANSPORT_VPN), true, NetworkTransport.OTHER),
            arrayOf("cellular", listOf(INTERNET, VALIDATED), listOf(NetworkCapabilities.TRANSPORT_CELLULAR), true, NetworkTransport.CELLULAR),
            arrayOf("Wi-Fi without INTERNET", emptyList<Int>(), listOf(NetworkCapabilities.TRANSPORT_WIFI), false, null),
            arrayOf("none", emptyList<Int>(), emptyList<Int>(), false, null),
        )
    }
}
