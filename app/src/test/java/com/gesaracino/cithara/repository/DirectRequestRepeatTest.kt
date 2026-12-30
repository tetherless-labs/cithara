package com.gesaracino.cithara.repository

import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.interfaces.ScanCallback
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.RetrofitClient
import com.gesaracino.cithara.subsonic.api.mediaannotation.MediaAnnotationService
import com.gesaracino.cithara.subsonic.capability.ServerOperations
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.feedback.LegacyActionMessages
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * BS-002-016: a command that goes straight to the server (share link, library scan, episode download, "now playing") is
 * sent once; the HTTP client's own repeat never sends it a second time. The requests are counted at the server, through
 * the app's own repositories and clients.
 *
 * The client repeats by itself when a connection that was used before breaks, and for an answer that asks for it. A
 * share link gets a client of its own for each call, so only the second case reaches it.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class DirectRequestRepeatTest {
    /** Answers per operation, in order; `ok` when none is left. */
    private class Server : Dispatcher() {
        val web = MockWebServer()
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        private val answers = HashMap<String, ConcurrentLinkedQueue<MockResponse>>()

        fun answer(operation: String, response: MockResponse) {
            answers.getOrPut(operation) { ConcurrentLinkedQueue() }.add(response)
        }

        fun forgetAnswers(operation: String) {
            answers.remove(operation)
        }

        fun of(operation: String) = requests.filter { it.requestUrl!!.pathSegments.last() == operation }

        override fun dispatch(request: RecordedRequest): MockResponse {
            requests += request
            return answers[request.requestUrl!!.pathSegments.last()]?.poll() ?: ok()
        }
    }

    private val server = Server()

    @get:Rule
    val subsonic = SubsonicClientRule({ "http://127.0.0.1:${server.web.port}" })

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    @get:Rule
    val specification = SpecificationRule()

    private val capabilities by lazy { ServerOperations.forServer("srv-a", ServerProfileStore(FakeSharedPreferences())) }

    @Before
    fun setUp() {
        server.web.dispatcher = server
        server.web.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
    }

    @After
    fun tearDown() {
        server.web.shutdown()
    }

    // --- share link ---

    private fun createShare(): ActionResult {
        var result: ActionResult? = null
        var posted = false
        SharingRepository(capabilities).createShare("al-1", "Album", null) { result = it }.observeForever { posted = true }
        waitFor("the share answer") { posted }
        return result!!
    }

    /** The server made the share and the answer was lost, right after another share was made. */
    @Test
    fun aShareLinkWithALostAnswerIsSentOnceAndTheUserIsToldItWasNotConfirmed() {
        server.answer("createShare", ok(SHARE))
        assertEquals("set-up: the first share", ActionResult.DONE, createShare())
        server.answer("createShare", lost())

        val result = createShare()

        assertEquals("one request for each of the two shares", 2, server.of("createShare").size)
        assertEquals(ActionResult.FAILED, result)
        assertEquals(R.string.share_failed, LegacyActionMessages.shareText(result))
    }

    @Test
    @KnownDeviation("BS-002-016", "createShare after a 408: the server got it more than once expected:<1> but was:<2>")
    fun aShareLinkAnsweredWith408IsNotRepeatedByTheClient() {
        server.answer("createShare", MockResponse.Builder().code(408).build())

        createShare()

        assertTrue("set-up: the request arrived", server.of("createShare").isNotEmpty())
        assertEquals("createShare after a 408: the server got it more than once", 1, server.of("createShare").size)
    }

    @Test
    @KnownDeviation("BS-002-016", "createShare after a 503: the server got it more than once expected:<1> but was:<2>")
    fun aShareLinkAnsweredWith503ToRepeatAtOnceIsNotRepeatedByTheClient() {
        server.answer("createShare", MockResponse.Builder().code(503).addHeader("Retry-After", "0").build())

        createShare()

        assertTrue("set-up: the request arrived", server.of("createShare").isNotEmpty())
        assertEquals("createShare after a 503: the server got it more than once", 1, server.of("createShare").size)
    }

    /** The one request rule is about the client's own repeat: what the person asks for again is sent. */
    @Test
    fun aNewTapAfterA408OrA503SendsANewRequest() {
        val answers = listOf(MockResponse.Builder().code(408).build(),
            MockResponse.Builder().code(503).addHeader("Retry-After", "0").build())
        for (answer in answers) {
            repeat(2) { server.answer("createShare", answer) }
            assertEquals("set-up: the first tap", ActionResult.FAILED, createShare())
            server.forgetAnswers("createShare")
            server.answer("createShare", ok(SHARE))
            val before = server.of("createShare").size

            val second = createShare()

            assertEquals("one more request after ${answer.status}", before + 1, server.of("createShare").size)
            assertEquals(ActionResult.DONE, second)
        }
    }

    // --- library scan ---

    private enum class Scan { ACCEPTED, FAILED }

    private fun scan(command: (ScanRepository, ScanCallback) -> Unit): Scan {
        var end: Scan? = null
        command(ScanRepository(capabilities), object : ScanCallback {
            override fun onSuccess(isScanning: Boolean, count: Long?) { end = Scan.ACCEPTED }
            override fun onRequested() { end = Scan.ACCEPTED }
            override fun onFailed(result: ActionResult) { end = Scan.FAILED }
        })
        waitFor("the scan answer") { end != null }
        return end!!
    }

    private fun startScan() = scan { repository, callback -> repository.startScan(callback) }

    /** The first request of the scan's client, so that the connection of the next one has been used before. */
    private fun readScanStatus(answer: MockResponse = ok(SCAN_STATUS)): Scan {
        server.answer("getScanStatus", answer)
        return scan { repository, callback -> repository.getScanStatus(callback) }
    }

    @Test
    @KnownDeviation("BS-002-016", "startScan after a lost answer: the server got it more than once expected:<1> but was:<2>")
    fun aScanWithALostAnswerOnAUsedConnectionIsSentOnce() {
        assertEquals("set-up: the status", Scan.ACCEPTED, readScanStatus())
        server.answer("startScan", lost())

        startScan()

        assertTrue("set-up: a used connection", server.of("startScan").first().sequenceNumber > 0)
        assertEquals("startScan after a lost answer: the server got it more than once", 1, server.of("startScan").size)
    }

    /** The server closed the connection after an answer, so the request that follows cannot reach it on that one. */
    @Test
    fun aScanAfterTheServerClosedTheConnectionReachesItAtMostOnce() {
        val closing = ok(SCAN_STATUS).newBuilder().socketPolicy(SocketPolicy.DisconnectAtEnd).build()
        assertEquals("set-up: the status", Scan.ACCEPTED, readScanStatus(closing))

        val end = startScan()

        val received = server.of("startScan").size
        assertTrue("the server got the scan request $received times", received <= 1)
        assertEquals("what is said fits what arrived", if (received == 1) Scan.ACCEPTED else Scan.FAILED, end)
    }

    // --- episode download on the server ---

    private fun downloadEpisode(id: String): PodcastRepository.Result {
        var result: PodcastRepository.Result? = null
        PodcastRepository(capabilities).downloadPodcastEpisode(id) { result = it }
        waitFor("the episode answer") { result != null }
        return result!!
    }

    @Test
    @KnownDeviation("BS-002-016", "downloadPodcastEpisode after a lost answer: the server got it more than once expected:<1> but was:<2>")
    fun anEpisodeDownloadWithALostAnswerOnAUsedConnectionIsSentOnce() {
        assertEquals("set-up: the first command", PodcastRepository.Result.Kind.OK, downloadEpisode("e1").kind)
        server.answer("downloadPodcastEpisode", lost())

        downloadEpisode("e2")

        val second = server.of("downloadPodcastEpisode").filter { it.requestUrl!!.queryParameter("id") == "e2" }
        assertTrue("set-up: a used connection", second.first().sequenceNumber > 0)
        assertEquals("downloadPodcastEpisode after a lost answer: the server got it more than once", 1, second.size)
    }

    // --- now playing ---

    /**
     * Gives the app's "now playing" a client that the test can watch: built as the app builds it. Its callbacks report
     * nothing, so the end of a call is seen at the client itself.
     */
    private fun watchNowPlaying(): () -> Unit {
        val client = App.getSubsonicClientInstance(false)
        val retrofit = RetrofitClient(client).retrofit
        val annotation = client.mediaAnnotationClient
        annotation.javaClass.getDeclaredField("mediaAnnotationService").apply { isAccessible = true }
            .set(annotation, retrofit.create(MediaAnnotationService::class.java))
        val calls = (retrofit.callFactory() as OkHttpClient).dispatcher
        return { waitFor("now playing to end") { calls.runningCallsCount() + calls.queuedCallsCount() == 0 } }
    }

    private fun nowPlayingRequests(id: String) = server.of("scrobble").filter { it.requestUrl!!.queryParameter("id") == id }

    @Test
    @KnownDeviation("BS-002-016", "now playing after a lost answer: the server got it more than once expected:<1> but was:<2>")
    fun nowPlayingWithALostAnswerOnAUsedConnectionIsSentOnce() {
        val ended = watchNowPlaying()
        SongRepository().nowPlaying("song-1")
        ended()
        server.answer("scrobble", lost())

        SongRepository().nowPlaying("song-2")
        ended()

        assertEquals("set-up: the first notice", 1, nowPlayingRequests("song-1").size)
        assertTrue("set-up: a used connection", nowPlayingRequests("song-2").first().sequenceNumber > 0)
        assertEquals("now playing after a lost answer: the server got it more than once", 1, nowPlayingRequests("song-2").size)
    }

    @Test
    fun nowPlayingAfterTheServerClosedTheConnectionReachesItAtMostOnce() {
        val ended = watchNowPlaying()
        server.answer("scrobble", ok().newBuilder().socketPolicy(SocketPolicy.DisconnectAtEnd).build())
        SongRepository().nowPlaying("song-1")
        ended()

        SongRepository().nowPlaying("song-2")
        ended()

        assertEquals("set-up: the first notice", 1, nowPlayingRequests("song-1").size)
        val received = nowPlayingRequests("song-2").size
        assertTrue("the server got the notice $received times", received <= 1)
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.nanoTime() < deadline) { "Timed out waiting for $what" }
            Thread.sleep(5)
        }
    }

    private companion object {
        const val SCAN_STATUS = ""","scanStatus":{"scanning":false,"count":0}"""
        const val SHARE = ""","shares":{"share":[{"id":"s1","url":"http://example.test/share/s1"}]}"""

        fun ok(extra: String = "") = MockResponse.Builder().addHeader("Content-Type", "application/json")
            .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"$extra}}""").build()

        /** The server reads the request, then closes the connection without an answer. */
        fun lost() = MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()
    }
}
