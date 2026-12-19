package com.gesaracino.cithara.subsonic

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.Reachability
import com.gesaracino.cithara.core.network.ServerReachability
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.utils.CacheUtil
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import retrofit2.Response
import java.net.InetAddress

/**
 * The car's folder levels offline are answered by the phone's HTTP cache: a folder level opened
 * before (by the phone or the car, which send the same URLs) is served with no request, and one
 * never opened comes back as OkHttp's synthetic failure, again with no request. Both when the phone
 * has no network and when only the server is away. The real client (`RetrofitClient` with its
 * interceptors) runs over a mock server that counts requests; connectivity and reachability are set
 * the way `ApiCacheKeyTest` does.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class FolderCacheOfflineTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @Before
    fun startServer() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }

    private fun connectivity(online: Boolean) {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = ShadowNetworkCapabilities.newInstance()
        if (online) shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
        assertEquals(online, CacheUtil.isConnected())
    }

    private fun noNetwork() = connectivity(false)

    /** The phone has a network and the server is marked unreachable. */
    private fun serverAway() {
        connectivity(true)
        ServerReachability::class.java.getDeclaredMethod("set", Reachability::class.java)
            .apply { isAccessible = true }
            .invoke(NetworkGraph.serverReachability, Reachability.UNREACHABLE)
    }

    private fun enqueueJson(body: String) {
        mock.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build())
    }

    private val directory =
        """{"subsonic-response":{"status":"ok","version":"1.16.1","directory":{"id":"d1","name":"Album","child":[""" +
            """{"id":"s1","title":"Song","isDir":false}]}}}"""

    private val indexes =
        """{"subsonic-response":{"status":"ok","version":"1.16.1","indexes":{"index":[{"name":"A","artist":[""" +
            """{"id":"ar1","name":"Ada"}]}]}}}"""

    private fun assertFromCache(response: Response<ApiResponse>, requestsBefore: Int) {
        assertEquals(200, response.code())
        assertNull("the network answered", response.raw().networkResponse)
        assertNotNull("the cache did not answer", response.raw().cacheResponse)
        assertEquals("the mock server saw a request", requestsBefore, mock.requestCount)
    }

    private fun assertMissWithoutRequest(response: Response<ApiResponse>, requestsBefore: Int) {
        assertEquals("the synthetic failure of only-if-cached", 504, response.code())
        assertTrue(!response.isSuccessful)
        assertNull(response.raw().cacheResponse)
        assertEquals("the mock server saw a request", requestsBefore, mock.requestCount)
    }

    private fun offlineCases(goOffline: () -> Unit) {
        val client = subsonic.signIn()
        enqueueJson(directory)
        assertEquals(200, client.browsingClient.getMusicDirectory("d1").execute().code())
        enqueueJson(indexes)
        assertEquals(200, client.browsingClient.getIndexes("f1", null).execute().code())
        assertEquals(2, mock.requestCount)

        goOffline()

        assertFromCache(client.browsingClient.getMusicDirectory("d1").execute(), 2)
        assertFromCache(client.browsingClient.getIndexes("f1", null).execute(), 2)
        // a level never opened: nothing cached, nothing sent
        assertMissWithoutRequest(client.browsingClient.getMusicDirectory("never-opened").execute(), 2)
        assertMissWithoutRequest(client.browsingClient.getIndexes("f2", null).execute(), 2)
    }

    @SpecRequirement("APP-CACHE-001")
    @Test
    fun withNoNetworkAFolderLevelOpenedBeforeIsServedFromTheCacheAndAnotherIsAMissWithNoRequest() {
        offlineCases { noNetwork() }
    }

    @SpecRequirement("APP-CACHE-001")
    @Test
    fun withTheServerAwayAFolderLevelOpenedBeforeIsServedFromTheCacheAndAnotherIsAMissWithNoRequest() {
        offlineCases { serverAway() }
    }
}
