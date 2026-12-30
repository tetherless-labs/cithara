package com.gesaracino.cithara.subsonic

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.testutil.subsonic.HttpCacheOwner
import com.gesaracino.cithara.testutil.subsonic.StoredRead
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.testutil.subsonic.isDeviceOnline
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/** How long a stored list is shown offline, and which lists a full store gives up first. */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class StoredListAgeTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    /** The `Age` the server gives its answers, so that the cache counts them as stored that long ago. */
    @Volatile private var ageSeconds = 0L

    @Before
    fun startServer() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val folder = url.queryParameter("id")
                if (folder != null && folder.startsWith("filler-")) {
                    return StoredRead.response("getMusicDirectory", folder + "x".repeat(FILLER_BYTES))
                }
                val headers = if (ageSeconds > 0) listOf("Age" to ageSeconds.toString()) else emptyList()
                return StoredRead.response(url.pathSegments.last(), "a", headers)
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stopServer() = mock.shutdown()

    @Test
    fun aListThreeWeeksOldIsStillShownOffline() {
        ageSeconds = TimeUnit.DAYS.toSeconds(21)
        val client = subsonic.client()
        StoredRead.ALL.forEach { assertEquals(it.operation, "a", it.read(client)) }
        val asked = mock.requestCount

        isDeviceOnline(false)
        StoredRead.ALL.forEach { assertEquals(it.operation, "a", it.stored(client)) }
        HttpCacheOwner.endProcess()
        val next = subsonic.client()
        StoredRead.ALL.forEach { assertEquals("${it.operation}, next start", "a", it.stored(next)) }
        assertEquals("a request was sent", asked, mock.requestCount)
    }

    @Test
    fun whenTheStoreIsFullTheListsNotUsedForLongestGoFirst() {
        val client = subsonic.client()
        val cache = (RetrofitClient(client).retrofit.callFactory() as OkHttpClient).cache!!
        val unused = StoredRead.of("getShares")
        val used = StoredRead.of("getPodcasts")
        assertEquals("a", unused.read(client))
        assertEquals("a", used.read(client))

        // As many large answers as still fit beside the two lists.
        val fitting = (cache.maxSize() / FILLER_BYTES).toInt() - 1
        for (filler in 1..fitting) storeFiller(client, filler)
        cache.flush()
        assertTrue("the store is full already", cache.size() < cache.maxSize())

        // One of the two lists is used again: it is now newer in use than every large answer.
        isDeviceOnline(false)
        assertEquals("a", used.stored(client))
        isDeviceOnline(true)

        for (filler in fitting + 1..fitting + 3) storeFiller(client, filler)
        cache.flush()
        assertTrue("the store holds more than its size", cache.size() <= cache.maxSize())

        isDeviceOnline(false)
        assertNull("the list not used for longest is still there", unused.stored(client))
        assertNull("the oldest large answer is still there", filler(client, 1).execute().body())
        assertEquals("the list used since was removed", "a", used.stored(client))
        assertTrue("the newest answer was removed", filler(client, fitting + 3).execute().body() != null)
    }

    private fun filler(client: Subsonic, number: Int) = client.browsingClient.getMusicDirectory("filler-$number")

    private fun storeFiller(client: Subsonic, number: Int) {
        assertEquals(200, filler(client, number).execute().code())
    }

    private companion object {
        const val FILLER_BYTES = 1_000_000
    }
}
