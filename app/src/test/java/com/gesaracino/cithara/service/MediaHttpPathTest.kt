@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.service

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.offline.Download
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.diagnostics.ServerLog
import com.gesaracino.cithara.diagnostics.ServerLogEntry
import com.gesaracino.cithara.subsonic.media.MediaAnswerException
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.StallDetectingDataSource
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * What the HTTP source of songs and downloads must keep doing, whichever client is behind it: ranges and seeking,
 * resuming a download, time-outs, cancelling, the stall detection, its request headers and how a failure is told.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
@OptIn(UnstableApi::class)
class MediaHttpPathTest {
    private val x = DownloadHarness()
    private val web = MockWebServer()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val audio = ByteArray(60_000) { (it % 251).toByte() }.also { "ID3".toByteArray().copyInto(it) }
    private var agentBefore: String? = null

    /** Answers a request; by default the whole song, or the range asked for. */
    @Volatile private var answer: (RecordedRequest) -> MockResponse = ::ranged

    @Before
    fun setUp() {
        agentBefore = System.getProperty("http.agent")
        System.setProperty("http.agent", "synthetic-agent/1")
        OfflineModeState().establish(online = true)
        x.setUp()
        x.recordRefusals()
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return answer(request)
            }
        }
        web.start()
        val entry = x.server("S", address())
        x.insert(entry)
        x.signIn(entry)
    }

    @After
    fun tearDown() {
        agentBefore?.let { System.setProperty("http.agent", it) } ?: System.clearProperty("http.agent")
        x.restoreRefusalReporter()
        x.tearDown()
        web.close()
    }

    @Test
    fun aRangeIsAskedForAndReadFromThere() {
        assertArrayEquals(audio.copyOfRange(100, audio.size), read(spec(position = 100)))
        assertArrayEquals(audio.copyOfRange(100, 300), read(spec(position = 100, length = 200)))
        assertEquals(listOf("bytes=100-", "bytes=100-299"), requests.map { it.headers["Range"] })
    }

    @Test
    fun aRangeThatStartsAtTheEndIsTheEmptyAnswerTheMediaGuardRefuses() {
        // The HTTP source takes the 416 as "nothing left"; the guard above it refuses an empty answer.
        answer = { MockResponse.Builder().code(416).addHeader("Content-Range", "bytes */${audio.size}").build() }
        val refused = runCatching { read(spec(position = audio.size.toLong())) }.exceptionOrNull()
        assertTrue("$refused", refused is MediaAnswerException && refused.message.orEmpty().contains("no data"))
    }

    @Test
    fun aServerThatIgnoresTheRangeIsReadFromTheAskedPosition() {
        answer = { whole() }
        assertArrayEquals(audio.copyOfRange(5000, audio.size), read(spec(position = 5000)))
    }

    @Test
    fun theRangeGoesAlongOverARedirect() {
        answer = { if (it.requestUrl!!.encodedPath == "/moved") ranged(it) else redirect("/moved") }
        assertArrayEquals(audio.copyOfRange(100, audio.size), read(spec(position = 100)))
        assertEquals(listOf("bytes=100-", "bytes=100-"), requests.map { it.headers["Range"] })
    }

    @Test
    fun seekingInAPartlyCachedSongFillsOnlyTheHoles() {
        val factory = DownloadUtil.getCacheDataSourceFactory(x.context)
        val uri = Uri.parse(address() + "/rest/stream?id=seek")
        fun part(position: Long, length: Long = C.LENGTH_UNSET.toLong()) =
            read(DataSpec.Builder().setUri(uri).setPosition(position).setLength(length).build(), factory.createDataSource())

        assertArrayEquals("after a seek", audio.copyOfRange(40_000, audio.size), part(40_000))
        assertArrayEquals("back to the start", audio.copyOfRange(0, 1000), part(0, 1000))
        assertArrayEquals("the whole song", audio, part(0))
        assertEquals(listOf("bytes=40000-", "bytes=0-999", "bytes=1000-39999"), requests.map { it.headers["Range"] })
    }

    @Test
    fun aPartlyDownloadedSongResumesWhereItStopped() {
        answer = {
            MockResponse.Builder().code(200).addHeader("Content-Type", "audio/mpeg")
                .chunkedBody(Buffer().write(audio), 1000).socketPolicy(SocketPolicy.DisconnectDuringResponseBody).build()
        }
        x.run()
        x.download("S", "42")
        x.until("broken off") { x.state("S", "42") == Download.STATE_FAILED }
        x.idle()
        requests.clear()

        answer = ::ranged
        x.download("S", "42")
        x.until("completed") { x.state("S", "42") == Download.STATE_COMPLETED }
        val from = requests.single().headers["Range"].orEmpty().removePrefix("bytes=").substringBefore("-").toLongOrNull()
        assertTrue("the rest only was asked for, was from $from", from != null && from > 0)
        val stored = read(spec(uri = x.request("S", "42").uri), DownloadUtil.getUpstreamDataSourceFactory(x.context).createDataSource())
        assertArrayEquals(audio, stored)
        assertEquals("and read from the phone", 1, requests.size)
    }

    @Test
    fun theRequestAsksForNoCompressionAndKeepsThePlatformUserAgent() {
        read(spec())
        assertEquals("identity", requests.single().headers["Accept-Encoding"])
        assertEquals("synthetic-agent/1", requests.single().headers["User-Agent"])
    }

    @Test
    fun aServerThatDoesNotAnswerTimesOutAfterEightSeconds() {
        answer = { MockResponse.Builder().socketPolicy(SocketPolicy.NoResponse).build() }
        val start = System.nanoTime()
        val failure = failure(spec())
        val seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start)
        assertTimedOut(failure)
        assertTrue("after $seconds s", seconds in 7..12)
        // Only the song's own requests: the app may ask the signed-in server other things meanwhile.
        assertEquals("asked once", listOf("/rest/stream"), requests.map { it.requestUrl!!.encodedPath }.filter { "stream" in it })
    }

    @Test
    fun anAnswerThatStopsFlowingTimesOut() {
        answer = {
            MockResponse.Builder().code(200).addHeader("Content-Type", "audio/mpeg").body(Buffer().write(audio))
                .throttleBody(20_000, 12, TimeUnit.SECONDS).build()
        }
        val start = System.nanoTime()
        val failure = failure(spec())
        assertTimedOut(failure)
        assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start) in 7..20)
    }

    @Test
    fun cancellingEndsAWaitingRequestAtOnce() {
        answer = { MockResponse.Builder().socketPolicy(SocketPolicy.NoResponse).build() }
        val thrown = AtomicReference<Throwable>()
        val ended = CountDownLatch(1)
        val source = DownloadUtil.getHttpDataSourceFactory().createDataSource()
        val loader = Thread {
            thrown.set(runCatching { source.open(spec()) }.exceptionOrNull())
            ended.countDown()
        }
        loader.start()
        x.until("asked") { requests.isNotEmpty() }
        loader.interrupt()
        assertTrue("ended at once", ended.await(3, TimeUnit.SECONDS))
        assertTrue("${thrown.get()}", thrown.get()?.cause is InterruptedIOException)
    }

    @Test
    fun aStalledStreamIsReconnectedFromWhereItStopped() {
        answer = {
            val response = ranged(it).newBuilder()
            if (requests.size == 1) response.throttleBody(2000, 200, TimeUnit.MILLISECONDS)
            response.build()
        }
        val source = StallDetectingDataSource(
            DownloadUtil.getHttpDataSourceFactory().createDataSource(),
            bitrateKbps = 320, durationSeconds = 2, windowMs = 500, clock = { System.nanoTime() / 1_000_000 },
        )
        val out = ByteArrayOutputStream()
        val stalled = runCatching { read(spec(), source, out) }.exceptionOrNull()
        assertTrue("$stalled", stalled is StallDetectingDataSource.StalledStreamException)
        out.write(read(spec(position = out.size().toLong()), source))
        assertArrayEquals(audio, out.toByteArray())
        assertEquals(2, requests.size)
        assertTrue("the rest only", requests[1].headers["Range"].orEmpty().matches(Regex("bytes=[1-9][0-9]*-")))
    }

    @Test
    fun aRefusedConnectionIsNamedInTheServerLogWithoutTheAddress() {
        App.getInstance().preferences.edit().putBoolean("server_log_enabled", true).commit()
        ServerLog.clear()
        val closed = ServerSocket(0).use { it.localPort }
        val refused = x.server("S", "http://localhost:$closed")
        x.signIn(refused)
        assertEquals(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            failure(spec(uri = Uri.parse(refused.address + "/rest/stream?id=1"))).reason,
        )
        val results = entries()
        assertEquals(listOf("No answer: connection refused"), results.map { it.result })
        assertEquals(listOf("-"), results.map { it.address })
        assertTrue(results.none { closed.toString() in it.toString() || "localhost" in it.toString() })
        ServerLog.clear()
    }

    /**
     * Ran out of time. The player treats "time-out" and "connection failed" alike; OkHttp's source reports the
     * second while it waits for the first answer.
     */
    private fun assertTimedOut(failure: HttpDataSource.HttpDataSourceException) {
        assertTrue(
            "${failure.reason}",
            failure.reason == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                failure.reason == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        )
        assertTrue("$failure", generateSequence<Throwable>(failure) { it.cause }.any { it is SocketTimeoutException })
    }

    private fun entries(): List<ServerLogEntry> {
        val got = AtomicReference<List<ServerLogEntry>>()
        ServerLog.entries { got.set(it) }
        x.until("the server log") { got.get() != null }
        return got.get()
    }

    private fun address() = "http://localhost:${web.port}"

    private fun spec(position: Long = 0, length: Long = C.LENGTH_UNSET.toLong(), uri: Uri = Uri.parse(address() + "/rest/stream?id=1")) =
        DataSpec.Builder().setUri(uri).setPosition(position).setLength(length).build()

    private fun read(
        spec: DataSpec,
        source: DataSource = DownloadUtil.getHttpDataSourceFactory().createDataSource(),
        out: ByteArrayOutputStream = ByteArrayOutputStream(),
    ): ByteArray {
        try {
            source.open(spec)
            val buffer = ByteArray(1000)
            while (true) {
                val count = source.read(buffer, 0, buffer.size)
                if (count == C.RESULT_END_OF_INPUT) return out.toByteArray()
                out.write(buffer, 0, count)
            }
        } finally {
            source.close()
        }
    }

    private fun failure(spec: DataSpec) =
        runCatching { read(spec) }.exceptionOrNull() as? HttpDataSource.HttpDataSourceException
            ?: throw AssertionError("no HTTP failure")

    private fun redirect(location: String) = MockResponse.Builder().code(302).addHeader("Location", location).build()

    private fun whole() =
        MockResponse.Builder().code(200).addHeader("Content-Type", "audio/mpeg").body(Buffer().write(audio)).build()

    private fun ranged(request: RecordedRequest): MockResponse {
        val range = request.headers["Range"]?.removePrefix("bytes=") ?: return whole()
        val from = range.substringBefore("-").toInt()
        val to = range.substringAfter("-").toIntOrNull() ?: (audio.size - 1)
        return MockResponse.Builder().code(206).addHeader("Content-Type", "audio/mpeg")
            .addHeader("Content-Range", "bytes $from-$to/${audio.size}")
            .body(Buffer().write(audio.copyOfRange(from, to + 1))).build()
    }
}
