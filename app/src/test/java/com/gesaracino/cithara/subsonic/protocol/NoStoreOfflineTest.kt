package com.gesaracino.cithara.subsonic.protocol

import android.content.Context
import android.net.ConnectivityManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import retrofit2.Call
import java.io.IOException
import java.net.InetAddress

/**
 * COR-02: `getPlayQueue`, `startScan` and `getScanStatus` are never answered from the HTTP cache,
 * also when the phone looks offline (`CacheUtil.offlineInterceptor` asks for only-if-cached for the
 * other GETs). A cached queue would stand in for the offline sentence of Load queue, and a cached
 * `startScan` would report a scan that was never sent.
 *
 * The mock server marks every answer cacheable; the control request (`getMusicFolders`, a normal
 * GET) shows the cache is live, so the three assertions mean something.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class NoStoreOfflineTest {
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

    private fun cacheable() = MockResponse.Builder()
        .addHeader("Content-Type", "application/json")
        .addHeader("Cache-Control", "public, max-age=600")
        .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
        .build()

    private fun goOffline() {
        val manager = App.getContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, null)
    }

    /** True when the call, made offline, was answered from the cache. */
    private fun servedFromCache(call: () -> Call<ApiResponse>): Boolean {
        mock.enqueue(cacheable())
        assertTrue(call().execute().isSuccessful) // online: fills the cache if the request allows it
        goOffline()
        return try {
            call().clone().execute().raw().cacheResponse != null
        } catch (e: IOException) {
            false // no answer at all: the caller says its offline sentence
        }
    }

    @Test
    fun aNormalGetIsStillServedFromTheCacheOffline() {
        val c = subsonic.client()
        assertTrue(servedFromCache { c.browsingClient.getMusicFolders() })
    }

    @Test
    fun getPlayQueueIsNotServedFromTheCacheOffline() {
        val c = subsonic.client()
        assertFalse(servedFromCache { c.bookmarksClient.getPlayQueue() })
    }

    @Test
    fun startScanIsNotServedFromTheCacheOffline() {
        val c = subsonic.client()
        assertFalse(servedFromCache { c.mediaLibraryScanningClient.startScan() })
    }

    @Test
    fun getScanStatusIsNotServedFromTheCacheOffline() {
        val c = subsonic.client()
        assertFalse(servedFromCache { c.mediaLibraryScanningClient.getScanStatus() })
    }

    @Test
    fun theThreeRequestsCarryNoStore() {
        val c = subsonic.client()
        for (call in listOf(
            c.bookmarksClient.getPlayQueue(),
            c.mediaLibraryScanningClient.startScan(),
            c.mediaLibraryScanningClient.getScanStatus(),
        )) {
            assertTrue(call.request().cacheControl.noStore)
            assertNotNull(call.request().header("Cache-Control"))
            assertNull(call.request().header("Pragma"))
        }
    }
}
