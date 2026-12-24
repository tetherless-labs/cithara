@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.library.bookmark

import android.app.Application
import android.content.SharedPreferences
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.LibraryRuntime
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.ServerIdentity
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.ResumeBookmarkSync
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.testutil.library.LibraryWork
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.util.Preferences
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLooper

/**
 * A resume position is saved in two steps: first in the preferences, then as an outbox entry. These tests hold the state
 * that is left when the process ends between the two, and check what the next start of the app does with it (002-1: the
 * two steps are not one transaction; this protects the recovery that covers the gap).
 *
 * The end of the process itself cannot happen on the JVM. The first step is made here with the same two calls that
 * `ResumeBookmarkSync.savePosition` makes for it, and the second step is left out. A real end of the process between the
 * steps is checked on an emulator (`E2E024ResumeProcessEndTest` with `tools/api-compat/e2e-process-kill.sh`).
 *
 * The next start is `LibraryRuntime.start`, the call that `App.onCreate` makes, with its once-per-process flag set back.
 * Nothing here calls the recovery itself.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class ResumePositionRecoveryAtStartTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    /** One server of its own for each entry, so that a request shows where it went. */
    private class Host {
        val web = MockWebServer()
        val writes = CopyOnWriteArrayList<String>()
        @Volatile var hold: CountDownLatch? = null
        @Volatile var unavailable = false

        init {
            web.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val url = request.requestUrl!!
                    val operation = url.encodedPath.substringAfterLast('/').removeSuffix(".view")
                    if (operation == "createBookmark" || operation == "deleteBookmark") {
                        val position = url.queryParameter("position")?.let { " $it" }.orEmpty()
                        writes += "$operation ${url.queryParameter("id")}$position"
                        hold?.await(30, TimeUnit.SECONDS)
                        if (unavailable) return MockResponse.Builder().code(503).build()
                    }
                    return MockResponse.Builder().code(200).addHeader("Content-Type", "application/json")
                        .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""").build()
                }
            }
            web.start()
        }

        fun createBookmarks() = writes.filter { it.startsWith("createBookmark") }
    }

    // New ids for each test: entries of an earlier test cannot answer for this one.
    private val a = "resume-a-" + UUID.randomUUID()
    private val b = "resume-b-" + UUID.randomUUID()
    private lateinit var hostA: Host
    private lateinit var hostB: Host
    private val started = mutableListOf<Job>()
    private val network = OfflineModeState()

    @Before fun setUp() {
        App.getInstance().preferences.edit().clear().commit()
        io { LibraryGraph.database.clearAllTables() }
        // Built once per JVM, with flows on the application scope: before anything that [processEnds] would cancel.
        NetworkGraph.offlineMode
        network.establish(online = true) // an earlier test of the same JVM may have left the process offline
        hostA = Host()
        hostB = Host()
        addServer(a, hostA, "listener-one")
        addServer(b, hostB, "listener-two")
        signIn(a)
    }

    @After fun tearDown() {
        hostA.hold?.countDown()
        processEnds()
        observedServer(null)
        LibraryWork.end(a, b)
        App.getInstance().preferences.edit().clear().commit()
        hostA.web.close()
        hostB.web.close()
        network.restore()
        // The connectivity monitor keeps its reading for the whole JVM, and this class may have been the first to build
        // it, with Robolectric's default of no network. Leave it online for the classes that follow.
        OfflineModeState().establish(online = true)
    }

    @Test fun theNextStartQueuesAndSendsOnceAPositionWhoseSecondStepNeverRan() {
        firstStepOnly(a, "42", 61_000)
        assertEquals("the state at the end of the process: saved, not queued", emptyList<String>(), rows(a))
        assertEquals(61_000L, saved(a, "42")?.position)
        assertEquals(true, saved(a, "42")?.pending)

        hostA.hold = CountDownLatch(1)
        startOfTheApp()
        // The delivery is held, so the entry can be read before the answer removes it.
        assertEquals("the start queued the saved position", listOf("bookmark-position 61000"), rows(a))
        until("the position reached the server") { hostA.createBookmarks().isNotEmpty() }
        assertEquals(listOf("bookmark-position 61000"), rows(a))
        assertEquals("nothing for the other server", emptyList<String>(), rows(b))
        hostA.hold!!.countDown()
        until("the entry is confirmed") { rows(a).isEmpty() }
        assertEquals(false, saved(a, "42")?.pending)

        processEnds()
        startOfTheApp()
        assertEquals("a later start queues nothing", emptyList<String>(), rows(a))
        assertEquals(listOf("createBookmark 42 61000"), hostA.createBookmarks())
        assertEquals(emptyList<String>(), hostB.writes.toList())
    }

    @Test fun aSecondStartAddsNoSecondEntryWhileTheFirstStillWaits() {
        hostA.unavailable = true
        firstStepOnly(a, "42", 61_000)
        startOfTheApp()
        assertEquals("the start queued the saved position", listOf("bookmark-position 61000"), rows(a))
        until("the first attempt failed") { entries(a).singleOrNull()?.state == "retry" }
        val revision = entries(a).single().revision

        processEnds()
        startOfTheApp()

        assertEquals(listOf("bookmark-position 61000"), rows(a))
        assertEquals("the same entry, not a new one", revision, entries(a).single().revision)
    }

    @Test fun ofTwoSavedPositionsOnlyTheNewestIsQueuedAndSent() {
        firstStepOnly(a, "42", 61_000)
        firstStepOnly(a, "42", 75_000)
        assertEquals(emptyList<String>(), rows(a))

        hostA.hold = CountDownLatch(1)
        startOfTheApp()
        assertEquals("the start queued the newest position", listOf("bookmark-position 75000"), rows(a))
        until("the position reached the server") { hostA.createBookmarks().isNotEmpty() }
        assertEquals(listOf("bookmark-position 75000"), rows(a))
        hostA.hold!!.countDown()
        until("the entry is confirmed") { rows(a).isEmpty() }
        assertEquals(listOf("createBookmark 42 75000"), hostA.createBookmarks())
    }

    @Test fun aPositionOfAServerThatIsNotSignedInWaitsForItsOwnServer() {
        firstStepOnly(a, "42", 61_000)
        signIn(b)
        startOfTheApp()

        assertEquals(emptyList<String>(), rows(a))
        assertEquals(emptyList<String>(), rows(b))
        assertEquals(emptyList<String>(), hostA.writes.toList())
        assertEquals(emptyList<String>(), hostB.writes.toList())
        assertEquals(true, saved(a, "42")?.pending)

        // A switch back to its server is the other moment at which the running app recovers it.
        signIn(a)
        until("the position reached its own server") { hostA.createBookmarks().isNotEmpty() }
        until("the entry is confirmed") { rows(a).isEmpty() }
        assertEquals(listOf("createBookmark 42 61000"), hostA.createBookmarks())
        assertEquals(emptyList<String>(), hostB.writes.toList())
    }

    @Test fun aStartDoesNotBringBackAPositionCompletedBeforeTheProcessEnded() {
        firstStepOnly(a, "42", 61_000)
        hostA.unavailable = true
        ResumeBookmarkSync.complete("42", "42", true)
        drainLocal(a)
        assertEquals(listOf("bookmark-delete 0"), rows(a))

        startOfTheApp()

        assertEquals(listOf("bookmark-delete 0"), rows(a))
        val visible = io { LibraryGraph.bookmarkDeletion.visiblePoints(a, Preferences.getContinueListeningFor(a)) }
        assertEquals("the completed position is not listed again", emptyList<String>(), visible.map { it.id })
        assertEquals(emptyList<String>(), hostA.createBookmarks())
    }

    @Test fun aStartDoesNotBringBackAPositionWithoutABookmarkThatWasCompleted() {
        firstStepOnly(a, "42", 61_000)
        ResumeBookmarkSync.complete("42", null, false)
        drainLocal(a)
        assertEquals(null, saved(a, "42"))

        startOfTheApp()

        assertEquals(emptyList<String>(), rows(a))
        assertEquals(emptyList<String>(), hostA.writes.toList())
    }

    // ---- the app --------------------------------------------------------------------------------------------------------------

    /**
     * What `App.onCreate` does last in a new process. Returns once the start has passed the recovery of the active server:
     * it assigns playlist rows without a server right after it, in the same sequence.
     */
    private fun startOfTheApp() {
        val barrier = addPlaylistWithoutServer()
        val scope = AppCoroutines.applicationScope.coroutineContext[Job]!!
        val before = scope.children.toSet()
        val flag = LibraryRuntime::class.java.getDeclaredField("started").apply { isAccessible = true }
        (flag.get(LibraryRuntime) as AtomicBoolean).set(false)
        LibraryRuntime.start(app)
        started += scope.children.filter { it !in before }
        awaitAssigned(barrier)
    }

    /** What the start above launched stops, as it does when the process ends. What is stored stays. */
    private fun processEnds() {
        runBlocking { withTimeout(20_000) { started.forEach { it.cancelAndJoin() } } }
        started.clear()
    }

    /** The first step of `ResumeBookmarkSync.savePosition`, without the second. */
    private fun firstStepOnly(server: String, song: String, position: Long) = io {
        Preferences.recoverResumeServerChange(server, ServerIdentity.fingerprint(LibraryGraph.database.serverDao().getById(server)!!))
        Preferences.saveResumePointFor(server, song, position, "title", "album", "artist", null, null, "music", 900_000, song)
    }

    private fun addServer(id: String, host: Host, user: String) = io {
        LibraryGraph.database.serverDao().insertNew(
            Server(id, id, user, UUID.randomUUID().toString(), "http://localhost:${host.web.port}", 0L, false, null),
        )
    }

    /** Returns once the process-wide collector that runs since `App.onCreate` has handled the switch. */
    private fun signIn(id: String) {
        val server = io { LibraryGraph.database.serverDao().getById(id)!! }
        val barrier = addPlaylistWithoutServer()
        Preferences.setServer(server.address)
        Preferences.setUser(server.username)
        Preferences.setPassword(server.password)
        App.getSubsonicClientInstance(true)
        observedServer(id)
        awaitAssigned(barrier)
    }

    /** The process-wide observer keeps the preferences of the first application it saw, which Robolectric replaces. */
    private fun observedServer(id: String?) {
        Preferences.setServerId(id)
        val observer = ActiveServer::class.java.declaredMethods.first { it.name.contains("getObserver") }
            .apply { isAccessible = true }.invoke(ActiveServer)!!
        val preferences = observer.javaClass.declaredFields.first { SharedPreferences::class.java.isAssignableFrom(it.type) }
            .apply { isAccessible = true }.get(observer) as SharedPreferences
        preferences.edit().putString(Preferences.SERVER_ID, id).commit()
        ShadowLooper.idleMainLooper()
    }

    private fun addPlaylistWithoutServer(): String {
        val id = "barrier-" + UUID.randomUUID()
        io { LibraryGraph.database.playlistDao().insertFor("", Playlist(id)) }
        return id
    }

    private fun awaitAssigned(playlist: String) = until("the start work of the server ran") {
        io {
            LibraryGraph.database.openHelper.readableDatabase
                .query("SELECT server_id FROM playlist WHERE id = ?", arrayOf<Any?>(playlist))
                .use { it.moveToFirst() && it.getString(0).isNotEmpty() }
        }
    }

    // ---- what is stored -------------------------------------------------------------------------------------------------------

    private fun entries(server: String): List<OutboxEntry> = io { LibraryGraph.database.outboxDao().forServer(server) }

    private fun rows(server: String) = entries(server).map { "${it.kind} ${JSONObject(it.payload).optLong("position")}" }

    private fun saved(server: String, song: String) = Preferences.resumePointForBookmark(server, song, song)

    private fun drainLocal(server: String) = io { withTimeout(20_000) { ResumeBookmarkSync.local.enqueue(server) {}.join() } }

    private fun <T> io(body: suspend () -> T): T = runBlocking(Dispatchers.IO) { body() }

    private fun until(what: String, done: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!done()) {
            check(System.nanoTime() < deadline) { "timed out: $what" }
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
    }
}
