package com.gesaracino.cithara.library.plays

import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.service.MediaManager
import com.gesaracino.cithara.subsonic.RetrofitClient
import com.gesaracino.cithara.subsonic.api.mediaannotation.MediaAnnotationService
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import kotlinx.coroutines.runBlocking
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
import org.robolectric.shadows.ShadowToast
import java.net.InetAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * BS-002-015: a "now playing" notice that cannot be delivered is dropped. No message, nothing saved, not sent later,
 * and the play report of the same song goes as usual.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
@kotlin.OptIn(ExperimentalOkHttpApi::class)
class NowPlayingDroppedTest {
    private class Server : Dispatcher() {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        val notices = ConcurrentLinkedQueue<MockResponse>()

        fun nowPlaying() = requests.filter { it.requestUrl!!.queryParameter("submission") == "false" }
        fun reports() = requests.filter { it.requestUrl!!.queryParameter("submission") == "true" }

        override fun dispatch(request: RecordedRequest): MockResponse {
            requests += request
            val notice = request.requestUrl!!.queryParameter("submission") == "false"
            return (if (notice) notices.poll() else null) ?: ok()
        }
    }

    private val server = Server()
    private var web = MockWebServer()
    private var port = 0

    @get:Rule
    val subsonic = SubsonicClientRule({ "http://127.0.0.1:$port" })

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var database: AppDatabase
    private var databaseBefore: AppDatabase? = null
    private lateinit var calls: okhttp3.Dispatcher

    @Before
    fun setUp() {
        startServer(0)
        port = web.port
        subsonic.signIn()
        // The app's own database, so that anything it saved would be found here.
        database = TestDatabases.buildProduction(context, DATABASE)
        databaseBefore = appDatabase()
        appDatabase(database)
        database.serverDao().insertNew(
            Server(subsonic.serverId, "Rule server", "synthetic", "", "https://example.test", 0, false, null))
    }

    @After
    fun tearDown() {
        appDatabase(databaseBefore)
        database.close()
        context.deleteDatabase(DATABASE)
        web.shutdown()
    }

    private fun startServer(at: Int) {
        web = MockWebServer()
        web.dispatcher = server
        web.start(InetAddress.getByName("127.0.0.1"), at)
    }

    private fun appDatabase(): AppDatabase? =
        AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.get(null) as AppDatabase?

    private fun appDatabase(value: AppDatabase?) {
        AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, value)
    }

    /** The app's "now playing" on a client built as the app builds it, so that the end of the call can be seen. */
    private fun watchNowPlaying(change: OkHttpClient.Builder.() -> Unit = {}) {
        val client = App.getSubsonicClientInstance(false)
        val app = RetrofitClient(client).retrofit
        val http = (app.callFactory() as OkHttpClient).newBuilder().apply(change).build()
        val annotation = client.mediaAnnotationClient
        annotation.javaClass.getDeclaredField("mediaAnnotationService").apply { isAccessible = true }
            .set(annotation, app.newBuilder().client(http).build().create(MediaAnnotationService::class.java))
        calls = http.dispatcher
    }

    /** A song starts: the route of the player service, with scrobbling on. */
    private fun songStarts(id: String) {
        val item = MediaItem.Builder().setMediaId(id)
            .setMediaMetadata(MediaMetadata.Builder().setExtras(Bundle().apply { putString("id", id) }).build())
            .build()
        MediaManager.scrobble(item, false)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (calls.runningCallsCount() + calls.queuedCallsCount() > 0) {
            check(System.nanoTime() < deadline) { "Timed out waiting for now playing to end" }
            Thread.sleep(5)
        }
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    private fun assertDroppedWithoutATrace(label: String, settings: Map<String, *>) = runBlocking {
        assertEquals("$label: no message", 0, ShadowToast.shownToastCount())
        assertEquals("$label: nothing waits to be sent", emptyList<Any>(), database.outboxDao().forServer(subsonic.serverId))
        assertEquals("$label: no saved play", emptyList<Any>(), database.pendingPlayDao().getForServer(subsonic.serverId))
        assertEquals("$label: no setting changed", settings, App.getInstance().preferences.all)
    }

    /** After the failure the song is listened to: its report goes once and the notice is not sent again. */
    private fun assertThePlayReportGoesAndTheNoticeDoesNot(label: String, noticesBefore: Int) = runBlocking {
        val client = App.getSubsonicClientInstance(false)
        val changes = ServerChangeCounter()
        val store = OutboxStore(database, changes, clientForServer = { client })
        val writer = OutboxWriteClient({ client }, { false }, { RetrofitClient(it).retrofit })
        val plays = PlayReportOutbox(database, store, changes, writer::send, { true }, {})
        val before = server.reports().size

        assertTrue("$label: the play is queued",
            plays.enqueue(subsonic.serverId, changes.current(subsonic.serverId), "song-1", 555))
        OutboxProcessor(database.outboxDao(), store, changes, listOf(plays), { 1_000_000L }).run(subsonic.serverId)

        assertEquals("$label: the play report", 1, server.reports().size - before)
        assertEquals("$label: its time", "555", server.reports().last().requestUrl!!.queryParameter("time"))
        assertEquals("$label: delivered", emptyList<Any>(), database.outboxDao().forServer(subsonic.serverId))
        assertEquals("$label: the notice is not sent later", noticesBefore, server.nowPlaying().size)
    }

    private fun failNotice(label: String, notice: MockResponse, change: OkHttpClient.Builder.() -> Unit = {}) {
        watchNowPlaying(change)
        server.notices.add(notice)
        val settings = HashMap(App.getInstance().preferences.all)
        val before = server.nowPlaying().size

        songStarts("song-1")

        assertTrue("$label: set-up, the notice arrived", server.nowPlaying().size > before)
        assertDroppedWithoutATrace(label, settings)
        assertThePlayReportGoesAndTheNoticeDoesNot(label, server.nowPlaying().size)
    }

    @Test
    fun aNoticeAnsweredWithAServerErrorIsDropped() {
        failNotice("HTTP 500", MockResponse.Builder().code(500).body("boom").build())
    }

    @Test
    fun aNoticeTheServerRefusesIsDropped() {
        failNotice("error 50", MockResponse.Builder().addHeader("Content-Type", "application/json").body(
            """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":50,"message":"no"}}}""").build())
    }

    @Test
    fun aNoticeThatIsNotAnsweredInTimeIsDropped() {
        // The app's limit is 20 seconds; the rule does not depend on its length.
        failNotice("time-out", MockResponse.Builder().socketPolicy(SocketPolicy.NoResponse).build()) {
            readTimeout(500, TimeUnit.MILLISECONDS)
        }
    }

    @Test
    fun aNoticeThatFindsNoServerIsDropped() {
        watchNowPlaying()
        val settings = HashMap(App.getInstance().preferences.all)
        web.shutdown()

        songStarts("song-1")

        assertDroppedWithoutATrace("refused connection", settings)
        startServer(port)
        assertThePlayReportGoesAndTheNoticeDoesNot("refused connection", 0)
    }

    private companion object {
        const val DATABASE = "now-playing-dropped-test"

        fun ok() = MockResponse.Builder().addHeader("Content-Type", "application/json")
            .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""").build()
    }
}
