package com.gesaracino.cithara.library.plays

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.SubsonicPreferences
import com.google.gson.JsonParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.net.InetAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** What a play report puts on the wire, through the production write client and saved rows. */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
@kotlin.OptIn(ExperimentalOkHttpApi::class)
class PlayReportOutboxWireTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val file = "play-report-wire-test"
    private val io = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.IO
        override val io: CoroutineDispatcher = Dispatchers.IO
    }

    /** One synthetic server: it counts a play when a report reaches it, whatever it answers then. */
    private class Remote : Dispatcher() {
        val web = MockWebServer()
        val pings = CopyOnWriteArrayList<RecordedRequest>()
        val reports = CopyOnWriteArrayList<RecordedRequest>()
        val pingAnswers = ConcurrentLinkedQueue<MockResponse>()
        val reportAnswers = ConcurrentLinkedQueue<MockResponse>()
        @Volatile var onPing: () -> Unit = {}

        fun start() = apply {
            web.dispatcher = this
            web.start(InetAddress.getByName("127.0.0.1"), 0)
        }

        override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl!!.pathSegments.last()) {
            "ping" -> { pings += request; onPing(); pingAnswers.poll() ?: ok() }
            "scrobble" -> { reports += request; reportAnswers.poll() ?: ok() }
            else -> MockResponse.Builder().code(404).build()
        }
    }

    private val remote = Remote()
    private val other = Remote()
    private val target = AtomicReference<Subsonic>()
    private val answeredByCache = AtomicBoolean(false)
    private var now = 1_000_000L
    private lateinit var db: AppDatabase
    private lateinit var changes: ServerChangeCounter
    private lateinit var store: OutboxStore
    private lateinit var writer: OutboxWriteClient

    @Before fun setUp() {
        remote.start()
        other.start()
        target.set(client(remote))
        context.deleteDatabase(file)
        open()
        db.serverDao().insertNew(Server("a", "a", "synthetic", "", "https://example.test", 0, false, null))
    }

    @After fun tearDown() {
        db.close()
        context.deleteDatabase(file)
        remote.web.shutdown()
        other.web.shutdown()
    }

    private fun client(of: Remote) = Subsonic(SubsonicPreferences().apply {
        serverUrl = "http://127.0.0.1:${of.web.port}"
        username = "synthetic"
    })

    private fun retrofit(client: Subsonic): Retrofit {
        val http = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                // Stands for an answer that the app's HTTP cache gives by itself: no network response.
                if (answeredByCache.get() && chain.request().url.pathSegments.last() == "ping") {
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(OK_BODY.toResponseBody("application/json".toMediaType())).build()
                } else chain.proceed(chain.request())
            }.build()
        return Retrofit.Builder().baseUrl(client.url).client(http).addConverterFactory(GsonConverterFactory.create()).build()
    }

    private fun open() {
        db = TestDatabases.buildProduction(context, file)
        changes = ServerChangeCounter()
        store = OutboxStore(db, changes, clientForServer = { target.get() })
        writer = OutboxWriteClient({ target.get() }, { false }, ::retrofit, io)
    }

    private fun restart() {
        db.close()
        open()
    }

    private fun plays() = PlayReportOutbox(db, store, changes, writer::send, { true }, {})

    private fun processor(plays: PlayReportOutbox = plays()) =
        OutboxProcessor(db.outboxDao(), store, changes, listOf(plays), { now })

    private suspend fun enqueue() = assertTrue(plays().enqueue("a", changes.current("a"), "song", 555))

    /** [count] passes, each after the longest backoff has passed. */
    private suspend fun passes(count: Int) = processor().let { processor ->
        repeat(count) { processor.run("a"); now += 3_600_000L }
    }

    private suspend fun rows() = db.outboxDao().forServer("a")
    private suspend fun state() = rows().singleOrNull()?.state ?: "gone"
    /** The saved note on whether the report was sent: "false", "true" or "none". */
    private suspend fun mark() = JsonParser.parseString(rows().single().payload).asJsonObject.get("sent")?.asString ?: "none"

    // ---- the check before the report ------------------------------------------------------------------------------

    @Test fun onlyAnOkAnswerToTheCheckLetsTheReportGo() = runBlocking {
        val later = linkedMapOf(
            "500" to page(500), "502" to page(502), "503" to page(503), "504" to page(504), "403" to page(403),
            "404" to page(404), "408" to page(408), "429" to page(429), "501" to page(501),
            "303" to redirect(303), "302" to redirect(302), "not Subsonic" to page(200), "lost" to lost(),
            "error 0" to failed(0), "error 10" to failed(10), "error 20" to failed(20), "error 30" to failed(30),
            "error 43" to failed(43), "error 50" to failed(50), "error 60" to failed(60), "error 70" to failed(70),
        )
        for ((label, answer) in later) {
            db.outboxDao().forServer("a").forEach { db.outboxDao().acknowledge("a", it.operationId, it.revision) }
            remote.pingAnswers += answer
            enqueue()
            processor().run("a")
            assertEquals(label, "retry", state())
            assertEquals(label, "false", mark())
            assertEquals("$label: no report", 0, remote.reports.size)
        }
        assertEquals("a redirect is not followed", 0, other.pings.size)
        assertEquals("one check for each play", later.size, remote.pings.size)
    }

    @Test fun aSignInAnswerToTheCheckAsksForSignInAndSendsNoReport() = runBlocking {
        val refused = linkedMapOf("401" to page(401), "40" to failed(40), "41" to failed(41), "42" to failed(42), "44" to failed(44))
        for ((label, answer) in refused) {
            db.outboxDao().forServer("a").forEach { db.outboxDao().acknowledge("a", it.operationId, it.revision) }
            remote.pingAnswers += answer
            enqueue()
            processor().run("a")
            assertEquals(label, "auth", state())
            assertEquals(label, "false", mark())
            assertEquals("$label: no report", 0, remote.reports.size)
        }
    }

    @Test fun theCheckGoesToTheNetworkAndItsOkSendsTheReportOnce() = runBlocking {
        enqueue()
        passes(3)
        assertEquals("gone", state())
        assertEquals(1, remote.pings.size)
        assertEquals(1, remote.reports.size)
        assertTrue(remote.pings.single().headers["Cache-Control"].orEmpty().contains("no-store"))
        assertEquals("555", remote.reports.single().requestUrl!!.queryParameter("time"))
    }

    @Test fun anAnswerToTheCheckFromACacheIsNotAccepted() = runBlocking {
        answeredByCache.set(true)
        enqueue()
        passes(3)
        assertEquals("retry", state())
        assertEquals("no report", 0, remote.reports.size)
        answeredByCache.set(false)
        passes(2)
        assertEquals("gone", state())
        assertEquals(1, remote.reports.size)
    }

    @Test fun aCheckThatIsNotAnsweredInItsOwnTimeKeepsThePlayForLater() = runBlocking {
        val release = CountDownLatch(1)
        remote.onPing = { release.await(10, TimeUnit.SECONDS) }
        enqueue()
        processor(PlayReportOutbox(db, store, changes, writer::send, { true }, {}, pingTimeoutMillis = 300)).run("a")
        release.countDown()
        assertEquals("retry", state())
        assertEquals("false", mark())
        assertEquals("no report", 0, remote.reports.size)
        remote.onPing = {}
        now += 3_600_000L
        passes(2)
        assertEquals("gone", state())
        assertEquals(1, remote.reports.size)
    }

    // ---- the report -----------------------------------------------------------------------------------------------

    @Test fun aReportWithAnUnknownOutcomeIsNeverSentAgain() = runBlocking {
        val unknown = linkedMapOf(
            "500" to page(500), "502" to page(502), "503" to page(503), "504" to page(504), "303" to redirect(303),
            "408" to page(408), "lost" to lost(), "not Subsonic" to page(200), "error 0" to failed(0),
            "502 with an answer" to failed(0, 502),
        )
        for ((label, answer) in unknown) {
            db.outboxDao().forServer("a").forEach { db.outboxDao().acknowledge("a", it.operationId, it.revision) }
            val before = remote.reports.size
            remote.reportAnswers += answer
            enqueue()
            passes(3)
            restart()
            passes(3)
            assertEquals("$label: counted", 1, remote.reports.size - before)
            assertEquals(label, "uncertain", state())
        }
    }

    @Test fun aReportThatWasNotHandledIsMarkedNotSentAndGoesLater() = runBlocking {
        val notHandled = linkedMapOf("429" to page(429), "301" to redirect(301), "302" to redirect(302),
            "307" to redirect(307), "308" to redirect(308))
        for ((label, answer) in notHandled) {
            val before = remote.reports.size
            remote.reportAnswers += answer
            enqueue()
            processor().run("a")
            assertEquals(label, "retry", state())
            assertEquals(label, "false", mark())
            now += 3_600_000L
            passes(2)
            assertEquals(label, "gone", state())
            assertEquals("$label: the refused one and one more", 2, remote.reports.size - before)
        }
        assertEquals(0, other.reports.size)
    }

    @Test fun aSignInAnswerToTheReportIsMarkedNotSentAndTheReportGoesAfterSignIn() = runBlocking {
        val refused = linkedMapOf("401" to page(401), "40" to failed(40), "41" to failed(41), "42" to failed(42), "44" to failed(44))
        for ((label, answer) in refused) {
            val before = remote.reports.size
            remote.reportAnswers += answer
            enqueue()
            processor().run("a")
            assertEquals(label, "auth", state())
            assertEquals(label, "false", mark())
            store.resumeAuthentication("a", now)
            passes(2)
            assertEquals(label, "gone", state())
            assertEquals(label, 2, remote.reports.size - before)
        }
    }

    @Test fun aRefusedReportStaysRefused() = runBlocking {
        val refusals = linkedMapOf("403" to page(403), "10" to failed(10),
            "20" to failed(20), "30" to failed(30), "43" to failed(43), "50" to failed(50), "60" to failed(60), "70" to failed(70))
        for ((label, answer) in refusals) {
            db.outboxDao().forServer("a").forEach { db.outboxDao().acknowledge("a", it.operationId, it.revision) }
            val before = remote.reports.size
            remote.reportAnswers += answer
            enqueue()
            passes(3)
            assertEquals(label, "refused", state())
            assertEquals(label, 1, remote.reports.size - before)
        }
    }

    /** A proxy can answer 404, 410 or 501 after the server applied the report: it is not confirmed and never sent again. */
    @Test fun aReportAnswered404Or410Or501IsNotConfirmedAndNotSentAgain() = runBlocking {
        for (status in listOf(404, 410, 501)) {
            db.outboxDao().forServer("a").forEach { db.outboxDao().acknowledge("a", it.operationId, it.revision) }
            val before = remote.reports.size
            remote.reportAnswers += page(status)
            enqueue()
            passes(3)
            assertEquals("$status", "uncertain", state())
            assertEquals("$status", 1, remote.reports.size - before)
        }
    }

    @Test fun aServerThatIsDownBehindAProxyKeepsThePlayAndReceivesItOnceWhenItIsBack() = runBlocking {
        repeat(30) { remote.pingAnswers += page(502) }
        enqueue()
        passes(30)
        assertEquals("retry", state())
        assertEquals("no report during the outage", 0, remote.reports.size)
        passes(3)
        assertEquals("gone", state())
        assertEquals(1, remote.reports.size)
    }

    @Test fun theHttpClientPutsOneReportOnTheWire() = runBlocking {
        for ((label, answer) in linkedMapOf(
            "503 that asks to repeat at once" to MockResponse.Builder().code(503).addHeader("Retry-After", "0").build(),
            "connection lost" to lost(),
        )) {
            db.outboxDao().forServer("a").forEach { db.outboxDao().acknowledge("a", it.operationId, it.revision) }
            val before = remote.reports.size
            remote.reportAnswers += answer
            enqueue()
            passes(3)
            assertEquals(label, 1, remote.reports.size - before)
            assertEquals(label, "uncertain", state())
        }
    }

    // ---- the end of the process -----------------------------------------------------------------------------------

    /** Runs one pass that stops for good when [operation] is reached: after it was sent, or before. */
    private suspend fun passThatEndsAt(operation: String, sendFirst: Boolean) = kotlinx.coroutines.coroutineScope {
        val reached = CompletableDeferred<Unit>()
        val plays = PlayReportOutbox(db, store, changes, { server, revision, write, parameters ->
            if (write.path == operation) {
                if (sendFirst) writer.send(server, revision, write, parameters)
                reached.complete(Unit)
                awaitCancellation()
            }
            writer.send(server, revision, write, parameters)
        }, { true }, {})
        val running = async(Dispatchers.IO) { processor(plays).run("a") }
        withTimeout(10_000) { reached.await() }
        running.cancelAndJoin()
    }

    @Test fun aProcessThatEndsDuringTheCheckSendsThePlayLaterExactlyOnce() = runBlocking {
        enqueue()
        passThatEndsAt("ping", sendFirst = true)
        assertEquals("sending", state())
        assertEquals("false", mark())
        restart()
        passes(3)
        assertEquals("gone", state())
        assertEquals(1, remote.reports.size)
    }

    @Test fun aProcessThatEndsAfterTheReportWasMarkedSentNeverSendsItAgain() = runBlocking {
        enqueue()
        passThatEndsAt("scrobble", sendFirst = false)
        assertEquals("sending", state())
        assertEquals("true", mark())
        restart()
        passes(3)
        assertEquals("uncertain", state())
        assertEquals(0, remote.reports.size)
    }

    @Test fun aProcessThatEndsDuringTheCheckAfterASignInRefusalStillSendsThePlayOnce() = runBlocking {
        remote.reportAnswers += failed(40)
        enqueue()
        processor().run("a")
        store.resumeAuthentication("a", now)
        passThatEndsAt("ping", sendFirst = true)
        restart()
        passes(3)
        assertEquals("gone", state())
        assertEquals("the refused one and one more", 2, remote.reports.size)
    }

    // ---- what changes while the play is being sent ----------------------------------------------------------------

    @Test fun theClientOfTheClaimIsUsedWhenTheServerChangesBetweenTheCheckAndTheReport() = runBlocking {
        remote.onPing = { target.set(client(other)) }
        enqueue()
        processor().run("a")
        assertEquals(1, remote.reports.size)
        assertEquals("nothing goes elsewhere", 0, other.pings.size + other.reports.size)
    }

    @Test fun nothingIsSentWhenTheLibraryIsReplacedDuringTheCheck() = runBlocking {
        remote.onPing = { runBlocking { changes.beginPurge("a"); changes.endPurge("a") } }
        enqueue()
        processor().run("a")
        assertEquals(0, remote.reports.size)
        // The row of this test survives the change of epoch: it was never sent, so it may still go.
        assertEquals("false", mark())
        remote.onPing = {}
        passes(2)
        assertEquals(1, remote.reports.size)
    }

    @Test fun aRowRemovedDuringTheCheckIsNotReported() = runBlocking {
        remote.onPing = {
            runBlocking { db.outboxDao().forServer("a").forEach { db.outboxDao().acknowledge("a", it.operationId, it.revision) } }
        }
        enqueue()
        processor().run("a")
        assertEquals(1, remote.pings.size)
        assertEquals(0, remote.reports.size)
    }

    @Test fun twoPassesAtOnceSendOneReport() = runBlocking {
        val release = CountDownLatch(1)
        val arrived = CountDownLatch(1)
        remote.onPing = { arrived.countDown(); release.await(10, TimeUnit.SECONDS) }
        enqueue()
        val processor = processor()
        val first = async(Dispatchers.IO) { processor.run("a") }
        assertTrue(arrived.await(10, TimeUnit.SECONDS))
        val second = async(Dispatchers.IO) { processor.run("a") }
        release.countDown()
        first.await()
        second.await()
        assertEquals(1, remote.pings.size)
        assertEquals(1, remote.reports.size)
        assertEquals("gone", state())
    }

    private companion object {
        const val OK_BODY = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""

        fun ok() = MockResponse.Builder().addHeader("Content-Type", "application/json").body(OK_BODY).build()
        fun failed(code: Int, status: Int = 200) = MockResponse.Builder().code(status).addHeader("Content-Type", "application/json")
            .body("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code}}}""").build()
        fun page(status: Int) = MockResponse.Builder().code(status).addHeader("Content-Type", "text/html")
            .body("<html>gateway</html>").build()
        fun lost() = MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()
    }

    /** A redirect to the second server: it must receive nothing. */
    private fun redirect(status: Int) = MockResponse.Builder().code(status)
        .addHeader("Location", "http://127.0.0.1:${other.web.port}/rest/elsewhere").build()
}
