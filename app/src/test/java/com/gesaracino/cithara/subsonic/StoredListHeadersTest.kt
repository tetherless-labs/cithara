package com.gesaracino.cithara.subsonic

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.Reachability
import com.gesaracino.cithara.core.network.ServerReachability
import com.gesaracino.cithara.testutil.subsonic.HttpCacheOwner
import com.gesaracino.cithara.testutil.subsonic.StoredRead
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.testutil.subsonic.isDeviceOnline
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

/**
 * What the headers of an answer do to a stored list: every list that only the HTTP cache holds, read with the app's
 * client, offline by a phone without a network and by one whose server counts as not reachable.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class StoredListHeadersTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @Volatile private var version = "a"
    @Volatile private var headers = emptyList<Pair<String, String>>()

    /** The version mark the server gives its answers, or null; a request that carries it is answered 304. */
    @Volatile private var etag: String? = null

    private val requests = CopyOnWriteArrayList<RecordedRequest>()

    @Before
    fun startServer() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                val mark = etag
                if (mark != null && request.headers["If-None-Match"] == mark) {
                    return MockResponse.Builder().code(304).addHeader("ETag", mark).build()
                }
                val all = if (mark == null) headers else headers + ("ETag" to mark)
                return StoredRead.response(request.requestUrl!!.pathSegments.last(), version, all)
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stopServer() = mock.shutdown()

    private fun reads(client: Subsonic) = StoredRead.ALL.associate { it.operation to it.read(client) }

    private fun stored(client: Subsonic) = StoredRead.ALL.associate { it.operation to it.stored(client) }

    private fun all(mark: String?) = StoredRead.ALL.associate { it.operation to mark }

    private fun serverAway() {
        isDeviceOnline(true)
        ServerReachability::class.java.getDeclaredMethod("set", Reachability::class.java)
            .apply { isAccessible = true }
            .invoke(NetworkGraph.serverReachability, Reachability.UNREACHABLE)
    }

    /** Opens every list once, then reads them offline in both ways, also in a new process. */
    private fun assertOffline(expected: String?) {
        val client = subsonic.signIn()
        assertEquals("the lists were not read", all("a"), reads(client))
        val asked = mock.requestCount

        isDeviceOnline(false)
        assertEquals("no network", all(expected), stored(client))
        serverAway()
        assertEquals("server not reachable", all(expected), stored(client))

        HttpCacheOwner.endProcess()
        val next = subsonic.signIn()
        isDeviceOnline(false)
        assertEquals("no network, next start", all(expected), stored(next))
        serverAway()
        assertEquals("server not reachable, next start", all(expected), stored(next))
        assertEquals("a request was sent", asked, mock.requestCount)
    }

    // ---- what is kept and shown

    /** Navidrome 0.64.2 sends these two `Vary` headers with its answers. */
    @Test
    fun everyListStoredWithTheVaryHeaderOfNavidromeIsShownOfflineWithoutARequest() {
        headers = listOf("Vary" to "Origin", "Vary" to "Accept-Encoding")

        assertOffline("a")
    }

    // ---- a server that restricts the use of a copy

    @Test
    fun aListWithNoCacheIsNeverShownOffline() {
        headers = listOf("Cache-Control" to "no-cache")

        assertOffline(null)
    }

    @Test
    fun aListThatMustBeRevalidatedAndDeclaresNoValidityIsNotShownOffline() {
        headers = listOf("Cache-Control" to "must-revalidate")

        assertOffline(null)
    }

    @Test
    fun aListThatMustBeRevalidatedIsNotShownOfflineOnceItsValidityHasEnded() {
        headers = listOf("Cache-Control" to "max-age=60, must-revalidate", "Age" to "3600")

        assertOffline(null)
    }

    /** While the declared validity lasts, `must-revalidate` does not forbid the copy. */
    @Test
    fun aListThatMustBeRevalidatedIsShownOfflineWhileItsValidityLasts() {
        headers = listOf("Cache-Control" to "max-age=3600, must-revalidate")

        assertOffline("a")
    }

    /** The control of the two cases above: without `must-revalidate`, an ended validity does not hide the list. */
    @Test
    fun aListWhoseValidityHasEndedIsStillShownOffline() {
        headers = listOf("Cache-Control" to "max-age=60", "Age" to "3600")

        assertOffline("a")
    }

    // ---- an automatic read of a list the server declared valid, or gave a version mark

    @Test
    fun whileTheValidityLastsAnOpeningUsesTheCopyAndAPullAsks() {
        headers = listOf("Cache-Control" to "max-age=3600")
        val client = subsonic.signIn()
        assertEquals(all("a"), reads(client))
        version = "b"
        var asked = mock.requestCount

        assertEquals("the copy", all("a"), reads(client))
        assertEquals("an opening sent a request", asked, mock.requestCount)

        for (read in StoredRead.ALL.filter { it.pull != null }) {
            assertEquals("${read.operation}: what the pull shows", "b", read.pulled(client))
            assertEquals("${read.operation}: the pull did not ask", ++asked, mock.requestCount)
            assertTrue(requests.last().headers["Cache-Control"].orEmpty().contains("no-cache"))
        }
    }

    @Test
    fun afterTheValidityTheServerIsAskedAndNotChangedShowsTheCopyWhichStaysReadable() {
        headers = listOf("Cache-Control" to "max-age=60", "Age" to "3600")
        etag = "\"one\""

        assertTheServerIsAskedAndTheCopyShown()
    }

    @Test
    fun aListWithAVersionMarkAndNoValidityIsAskedForAtEveryOpening() {
        etag = "\"one\""

        assertTheServerIsAskedAndTheCopyShown()
    }

    private fun assertTheServerIsAskedAndTheCopyShown() {
        val client = subsonic.signIn()
        assertEquals(all("a"), reads(client))
        assertTrue("the first requests had no copy to ask about", requests.all { it.headers["If-None-Match"] == null })
        var asked = mock.requestCount

        for (opening in 1..2) {
            for (read in StoredRead.ALL) {
                val response = read.call(client).execute()
                assertEquals("${read.operation}: the server was not asked", ++asked, mock.requestCount)
                assertEquals("${read.operation}: asked about the copy", etag, requests.last().headers["If-None-Match"])
                assertEquals("${read.operation}: not changed", 304, response.raw().networkResponse?.code)
            }
        }
        assertEquals("the copy", all("a"), reads(client))
        asked = mock.requestCount

        isDeviceOnline(false)
        assertEquals("offline after the 304", all("a"), stored(client))
        HttpCacheOwner.endProcess()
        assertEquals("offline after the 304, next start", all("a"), stored(subsonic.signIn()))
        assertEquals("a request was sent", asked, mock.requestCount)
    }
}
