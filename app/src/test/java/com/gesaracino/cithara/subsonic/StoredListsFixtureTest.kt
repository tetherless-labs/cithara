package com.gesaracino.cithara.subsonic

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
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
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

/**
 * A store of lists written by the HTTP client is read back by the app's client. The fixture under `http-cache/today` was
 * written by [writeStore] with the client version named in its README, so that a later version can be compared with it.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class StoredListsFixtureTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @Before
    fun startServer() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // Asked as a proxy, so the request line holds the whole address.
                val operation = request.requestLine.substringBefore('?').substringAfterLast('/')
                return StoredRead.response(operation, "stored", listOf("Vary" to "Origin", "Vary" to "Accept-Encoding"))
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        // The phone that wrote a store has run the one-time eviction.
        File(App.getContext().noBackupFilesDir, "okhttp-api-cache-credential-free").createNewFile()
    }

    @After
    fun stopServer() = mock.shutdown()

    /** A client of the server at [ADDRESS]; the address is never resolved. */
    private fun client() = subsonic.client(subsonic.server().copy(address = ADDRESS))

    private fun assertAllStored() {
        isDeviceOnline(false)
        val client = client()
        StoredRead.ALL.forEach { assertEquals(it.operation, "stored", it.stored(client)) }
    }

    /**
     * Reads every stored list once, so that the HTTP cache of the app holds them under [ADDRESS]. The mock server is
     * the proxy of the clients built here, and no name is resolved.
     */
    private fun writeStore() {
        val before = ProxySelector.getDefault()
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI?) = listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", mock.port)))
            override fun connectFailed(uri: URI?, address: SocketAddress?, failure: IOException?) = Unit
        })
        try {
            val client = client()
            StoredRead.ALL.forEach { assertEquals(it.operation, "stored", it.read(client)) }
        } finally {
            ProxySelector.setDefault(before)
        }
    }

    /**
     * Copies the fixture into the app's cache folder. The cache counts the age of an entry from the two times it
     * recorded; they are set to now, or the fixture would be too old to show a month after it was written.
     */
    private fun installFixture() {
        val fixture = File(javaClass.classLoader!!.getResource("http-cache/today/journal")!!.toURI()).parentFile!!
        val files = fixture.listFiles()!!.filter { it.name == "journal" || it.extension == "0" || it.extension == "1" }
        assertTrue("the fixture is not complete", files.size == 2 * StoredRead.ALL.size + 1)
        val now = System.currentTimeMillis().toString()
        for (file in files) {
            val target = File(App.getContext().cacheDir, file.name)
            if (!file.name.endsWith(".0")) {
                file.copyTo(target)
                continue
            }
            val text = file.readText()
            val dated = TIMES.replace(text) { it.groupValues[1] + now }
            assertEquals("the size of an entry changed", text.length, dated.length)
            target.writeText(dated)
        }
    }

    @Test
    fun aStoreWrittenByTheClientOfTheFixtureIsReadBack() {
        installFixture()

        assertAllStored()
        HttpCacheOwner.endProcess()
        assertAllStored()
        assertEquals("a request was sent", 0, mock.requestCount)
    }

    /** The writer of the fixture, used here so that it goes on working; also after the cache was closed and opened. */
    @Test
    fun aStoreTheClientWritesNowIsReadBackAfterItIsClosed() {
        writeStore()
        val asked = mock.requestCount
        HttpCacheOwner.endProcess()

        assertAllStored()
        assertEquals("a request was sent", asked, mock.requestCount)
    }

    private companion object {
        const val ADDRESS = "http://music.example:4533"
        val TIMES = Regex("""(OkHttp-(?:Sent|Received)-Millis: )\d+""")
    }
}
