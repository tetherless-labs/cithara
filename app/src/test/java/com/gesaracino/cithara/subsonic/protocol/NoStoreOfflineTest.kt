package com.gesaracino.cithara.subsonic.protocol

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.repository.PodcastRepository
import com.gesaracino.cithara.repository.SystemRepository
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.capability.ServerOperations
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import retrofit2.Call
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * COR-02 and the live checks: `getPlayQueue`, `startScan`, `getScanStatus`, `ping` and `downloadPodcastEpisode` are
 * never answered from the HTTP cache, also when the phone looks offline (`CacheUtil.offlineInterceptor` asks for
 * only-if-cached for the other GETs). A cached queue would stand in for the offline sentence of Load queue, a cached
 * `startScan` or download would report a command that was never sent, and a cached `ping` would say the server is
 * there and the sign-in is good.
 *
 * Each URL has a stored answer: a plain GET of the same URL through the same client, which the control shows would be
 * replayed offline. Offline the server refuses the connection, so a request that is sent fails at once. The other
 * controls (`getMusicFolders` and the now-playing `scrobble`, normal GETs) show that the cache is live.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class NoStoreOfflineTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    private var serverUp = true

    @Before
    fun startServer() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = cacheable()
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stopServer() {
        refuseConnections()
    }

    private fun cacheable() = MockResponse.Builder()
        .addHeader("Content-Type", "application/json")
        .addHeader("Cache-Control", "public, max-age=600")
        .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
        .build()

    /** From here a request that is sent fails at once. */
    private fun refuseConnections() {
        if (serverUp) mock.shutdown()
        serverUp = false
    }

    private fun goOffline() {
        val manager = App.getContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, null as NetworkCapabilities?)
    }

    /** The same URL through the same client, as a normal GET: without the request's Cache-Control. */
    private fun plain(call: Call<ApiResponse>): okhttp3.Call {
        val factory = call.javaClass.getDeclaredField("callFactory").apply { isAccessible = true }.get(call) as okhttp3.Call.Factory
        return factory.newCall(call.request().newBuilder().removeHeader("Cache-Control").build())
    }

    private fun store(call: () -> Call<ApiResponse>) {
        plain(call()).execute().use { it.body.string() }
    }

    private fun assertStoredAnswerWouldBeReplayed(call: () -> Call<ApiResponse>) {
        plain(call()).execute().use {
            assertNotNull("control: the stored answer is replayed", it.cacheResponse)
            assertNull("control: without the server", it.networkResponse)
        }
    }

    /** Online the call reaches the server although an answer is stored; offline the stored answer is not its answer. */
    private fun assertNeverAnsweredByAStoredAnswer(call: () -> Call<ApiResponse>) {
        store(call)
        val before = mock.requestCount
        val online = call().execute()
        assertTrue(online.isSuccessful)
        assertNotNull("online, the server answers", online.raw().networkResponse)
        assertEquals(before + 1, mock.requestCount)

        goOffline()
        refuseConnections()
        assertStoredAnswerWouldBeReplayed(call)
        assertThrows("offline there is no answer at all", IOException::class.java) { call().execute() }
    }

    /** True when the call, made offline, was answered from the cache. */
    private fun servedFromCache(call: () -> Call<ApiResponse>): Boolean {
        assertTrue(call().execute().isSuccessful) // online: fills the cache if the request allows it
        goOffline()
        refuseConnections()
        return try {
            call().execute().raw().cacheResponse != null
        } catch (e: IOException) {
            false // no answer at all: the caller says its offline sentence
        }
    }

    @Test
    fun aNormalGetIsStillServedFromTheCacheOffline() {
        val c = subsonic.client()
        assertTrue(servedFromCache { c.browsingClient.getMusicFolders() })
    }

    /** The now-playing report stays a plain GET. */
    @Test
    fun theNowPlayingScrobbleIsStillServedFromTheCacheOffline() {
        val c = subsonic.client()
        assertTrue(servedFromCache { c.mediaAnnotationClient.scrobble("s1", false) })
    }

    @Test
    fun getPlayQueueIsNotServedFromTheCacheOffline() {
        val c = subsonic.client()
        assertNeverAnsweredByAStoredAnswer { c.bookmarksClient.getPlayQueue() }
    }

    @Test
    fun startScanIsNotServedFromTheCacheOffline() {
        val c = subsonic.client()
        assertNeverAnsweredByAStoredAnswer { c.mediaLibraryScanningClient.startScan() }
    }

    @Test
    fun getScanStatusIsNotServedFromTheCacheOffline() {
        val c = subsonic.client()
        assertNeverAnsweredByAStoredAnswer { c.mediaLibraryScanningClient.getScanStatus() }
    }

    @Test
    fun pingIsNotServedFromTheCacheOffline() {
        val c = subsonic.client()
        assertNeverAnsweredByAStoredAnswer { c.systemClient.ping() }
    }

    @Test
    fun downloadPodcastEpisodeIsNotServedFromTheCacheOffline() {
        val c = subsonic.client()
        assertNeverAnsweredByAStoredAnswer { c.podcastClient.downloadPodcastEpisode("e1") }
    }

    @Test
    fun theLiveRequestsCarryNoStore() {
        val c = subsonic.client()
        for (call in listOf(
            c.bookmarksClient.getPlayQueue(),
            c.mediaLibraryScanningClient.startScan(),
            c.mediaLibraryScanningClient.getScanStatus(),
            c.systemClient.ping(),
            c.podcastClient.downloadPodcastEpisode("e1"),
        )) {
            assertTrue(call.request().cacheControl.noStore)
            assertNotNull(call.request().header("Cache-Control"))
            assertNull(call.request().header("Pragma"))
        }
        for (call in listOf(c.systemClient.ping(), c.podcastClient.downloadPodcastEpisode("e1"))) {
            assertTrue(call.request().cacheControl.noCache)
        }
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.nanoTime() < deadline) { "Timed out: $what" }
            Thread.sleep(10)
        }
    }

    /** The answer [SystemRepository.ping] gives its caller, null for none. */
    private fun ping(): SubsonicResponse? {
        var ended = false
        var answer: SubsonicResponse? = null
        SystemRepository().ping().observeForever { answer = it; ended = true }
        await("the ping ends") { ended }
        return answer
    }

    private fun signInNeeded() = NetworkGraph.serverReachability.condition.value.signInNeeded

    private fun signedInWithAStoredPing(): Subsonic {
        val client = subsonic.signIn()
        store { client.systemClient.ping() }
        NetworkGraph.serverReachability.recordSignInRefused()
        return client
    }

    @Test
    fun aPingTheServerAnswersClearsTheSignInFlag() {
        signedInWithAStoredPing()
        assertNotNull(ping())
        assertFalse(signInNeeded())
    }

    /** An ok answer stored before the sign-in was refused says nothing about it now. */
    @Test
    fun aStoredPingDoesNotClearTheSignInFlagOffline() {
        val client = signedInWithAStoredPing()
        goOffline()
        refuseConnections()
        assertStoredAnswerWouldBeReplayed { client.systemClient.ping() }

        assertNull(ping())
        assertTrue(signInNeeded())
    }

    /** The command's caller is told there was no answer, not that the download started. */
    @Test
    fun aStoredAnswerDoesNotReportAPodcastDownloadOffline() {
        val client = subsonic.signIn()
        store { client.podcastClient.downloadPodcastEpisode("e1") }
        goOffline()
        refuseConnections()
        assertStoredAnswerWouldBeReplayed { client.podcastClient.downloadPodcastEpisode("e1") }

        val capabilities = ServerOperations.forServer(subsonic.serverId)
        var result: PodcastRepository.Result? = null
        PodcastRepository(capabilities).downloadPodcastEpisode("e1") { result = it }
        await("the download ends") { result != null }

        assertEquals(PodcastRepository.Result.Kind.NETWORK_ERROR, result!!.kind)
    }
}
