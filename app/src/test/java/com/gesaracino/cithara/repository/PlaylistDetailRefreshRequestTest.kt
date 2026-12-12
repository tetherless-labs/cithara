package com.gesaracino.cithara.repository

import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetAddress
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalOkHttpApi::class)
@RunWith(RobolectricTestRunner::class)
class PlaylistDetailRefreshRequestTest {
    private val server = MockWebServer()
    @get:Rule val subsonic = SubsonicClientRule.forMockServer(server, serverId = "playlist-detail-refresh-test")
    @Before fun start() {
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        repeat(2) {
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json")
                .addHeader("Cache-Control", "public, max-age=3600")
                .body("""{"subsonic-response":{"status":"ok","version":"1.16.1","playlist":{"id":"p","songCount":0,"duration":0}}}""").build())
        }
    }
    @After fun close() { server.shutdown() }

    @Test fun explicitRefreshReachesNetworkInsideHttpCacheWindow() {
        val client = subsonic.client().playlistClient
        assertTrue(client.getPlaylist("p").execute().isSuccessful)
        assertTrue(client.getPlaylistForRefresh("p").execute().isSuccessful)
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        val refreshed = server.takeRequest(5, TimeUnit.SECONDS)
        assertNotNull(refreshed)
        assertTrue(refreshed!!.headers["Cache-Control"].orEmpty().contains("no-cache"))
    }
}
