package com.gesaracino.cithara.library.remote

import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetAddress

/** Proves sync reads reach the network even when a fresh HTTP cache entry is available. */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(RobolectricTestRunner::class)
class LibraryCatalogueRemoteRequestTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = "catalogue-sync-test")

    @Before
    fun startServer() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        repeat(4) { index ->
            val payload = if (index % 2 == 0) "\"genres\":{}" else "\"playlists\":{}"
            mock.enqueue(
                MockResponse.Builder()
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cache-Control", "public, max-age=3600")
                    .body("""{"subsonic-response":{"status":"ok","version":"1.16.1",$payload}}""")
                    .build(),
            )
        }
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }

    @Test
    fun eachForcedSyncReadReachesNetworkInsideTheHttpCacheWindowWithoutFolderParameter() = runBlocking {
        val remote = LibraryRemoteDataSource(SubsonicLibraryApi(subsonic.client()))

        repeat(2) {
            assertTrue(remote.getGenres() is RemoteResult.Success)
            assertTrue(remote.getPlaylists() is RemoteResult.Success)
        }

        // Every read has returned, so the server has counted every request there is: none has to be waited for.
        assertEquals("one request per read", 4, mock.requestCount)
        val requests = List(4) { mock.takeRequest() }
        assertEquals(2, requests.count { it.requestUrl!!.encodedPath.endsWith("getGenres") })
        assertEquals(2, requests.count { it.requestUrl!!.encodedPath.endsWith("getPlaylists") })
        requests.forEach { request ->
            assertEquals(null, request.requestUrl!!.queryParameter("musicFolderId"))
            assertTrue(request.headers["Cache-Control"].orEmpty().contains("no-cache"))
        }
    }
}
