package com.gesaracino.cithara.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.dao.QueueDao
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.subsonic.RetrofitClient
import kotlinx.coroutines.runBlocking
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.api.bookmarks.BookmarksClient
import com.gesaracino.cithara.subsonic.models.PlayQueue
import com.gesaracino.cithara.subsonic.protocol.WriteTransport
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.whenever
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * PLAYLIST-003 (F-07, OS-REQ-001, SUB-QUEUE-001, Q-04, U-06): the play queue save of
 * [QueueRepository].
 *
 * - The cap: a queue of more than 1,000 ids is cut to a window of 1,000 around the current one,
 *   in queue order, with the current id always inside ([QueueRepository.windowAround]).
 * - The transport: the save is a form POST with every id in the body when the server declares
 *   `formPost`, and the GET of before when it does not. The transport is fixed per test on the
 *   B02 writer, with each test selecting the server capability.
 * - The load: an answer without a queue (`[]`, `{}`, missing) is a null value, not an error.
 *
 * Nothing here prints or asserts a credential value.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class QueueRepositoryPlayQueueTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val instantTaskExecutor = androidx.arch.core.executor.testing.InstantTaskExecutorRule()

    /** What `getPlayQueue` answers with: the JSON of the `playQueue` member, or null for none. */
    @Volatile
    private var playQueueMember: String? = null

    private val queueDao: QueueDao = mock(QueueDao::class.java)

    private val database: AppDatabase = mock(AppDatabase::class.java).also {
        whenever(it.queueDao()).thenReturn(queueDao)
    }

    @Before
    fun startServer() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val member = playQueueMember?.let { ",\"playQueue\":$it" } ?: ""
                return MockResponse.Builder().addHeader("Content-Type", "application/json")
                    .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"$member}}""").build()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }

    // ---- the harness

    private fun sendWindow(ids: List<String>, current: String, position: Long, post: Boolean) {
        val client = subsonic.client()
        val writer = OutboxWriteClient({ client }, { post }, { RetrofitClient(it).retrofit })
        val params = ids.map { "id" to it } + listOf("current" to current, "position" to position.toString())
        assertTrue(runBlocking { writer.send("synthetic", "revision", WriteOperation.SAVE_PLAY_QUEUE, params) } is WriteResult.Confirmed)
    }

    private fun newRepository(): QueueRepository = mockStatic(AppDatabase::class.java).use { db ->
        db.`when`<AppDatabase> { AppDatabase.getInstance() }.thenReturn(database)
        QueueRepository()
    }

    private fun takeRequest(): RecordedRequest {
        val request = mock.takeRequest(10, TimeUnit.SECONDS)
        assertNotNull("the repository sent no request", request)
        return request!!
    }

    /** The ids a `savePlayQueue` request carries, from the body of a POST or the query of a GET. */
    private fun sentIds(request: RecordedRequest): List<String> =
        if (request.method == "POST") {
            request.body.snapshot().utf8().split('&').filter { it.startsWith("id=") }.map { it.removePrefix("id=") }
        } else {
            request.requestUrl!!.queryParameterValues("id").filterNotNull()
        }

    // ---- the window rule

    @Test
    fun aQueueUpToTheCapIsSentWhole() {
        val ids = manyIds(1000)

        assertSame(ids, QueueRepository.windowAround(ids, ids[10], 1000))
        assertEquals(listOf("a", "b"), QueueRepository.windowAround(listOf("a", "b"), "b", 1000))
        assertEquals(emptyList<String>(), QueueRepository.windowAround(emptyList(), null, 1000))
    }

    private fun assertWindow(size: Int, currentIndex: Int, expectedStart: Int) {
        val ids = manyIds(size)
        val current = ids[currentIndex]

        val window = QueueRepository.windowAround(ids, current, 1000)

        assertEquals(1000, window.size)
        assertTrue("the current id is inside the window", current in window)
        assertEquals("consecutive, in queue order", ids.subList(expectedStart, expectedStart + 1000), window)
    }

    @Test
    fun theWindowOfA1500QueueWithTheCurrentAtTheStartIsTheFirst1000() = assertWindow(1500, 0, 0)

    @Test
    fun theWindowKeepsTheFirst1000WhileTheCurrentIsInTheFirst500() = assertWindow(1500, 499, 0)

    @Test
    fun theWindowOfA1500QueueWithTheCurrentInTheMiddleHas500Before() = assertWindow(1500, 750, 250)

    @Test
    fun theWindowOfA1500QueueWithTheCurrentAtTheEndIsTheLast1000() = assertWindow(1500, 1499, 500)

    @Test
    fun theWindowOfA1500QueueWithTheCurrentNearTheEndIsTheLast1000() = assertWindow(1500, 1100, 500)

    @Test
    fun aQueueOfOneOverTheCapDropsOneEndAndKeepsTheCurrent() {
        assertWindow(1001, 0, 0)
        assertWindow(1001, 1000, 1)
        assertWindow(1001, 500, 0)
        assertWindow(1001, 501, 1)
    }

    @Test
    fun theWindowKeepsDuplicatesInOrderAndCentresOnTheFirstOccurrenceOfTheCurrent() {
        val ids = manyIds(1500).toMutableList()
        ids[900] = ids[700]
        val window = QueueRepository.windowAround(ids, ids[700], 1000)

        assertEquals(ids.subList(200, 1200), window)
    }

    @Test
    fun whenTheCurrentIsNotInAQueueOverTheCapTheFirst1000AreSent() {
        val ids = manyIds(1500)

        assertEquals(ids.subList(0, 1000), QueueRepository.windowAround(ids, "elsewhere", 1000))
        assertEquals(ids.subList(0, 1000), QueueRepository.windowAround(ids, null, 1000))
    }

    @Test
    fun theWindowIsACopyThatDoesNotChangeTheQueue() {
        val ids = manyIds(1500)
        val before = ArrayList(ids)

        QueueRepository.windowAround(ids, ids[0], 1000)

        assertEquals(before, ids)
    }

    // ---- the save reaches the server through the transport

    private fun savedQueueIsCapped(post: Boolean, size: Int, currentIndex: Int, expectedStart: Int) {
        val ids = manyIds(size)
        val window = QueueRepository.windowAround(ids, ids[currentIndex], QueueRepository.MAX_SAVED_ENTRIES)
        sendWindow(window, ids[currentIndex], 93_500L, post)

        val request = takeRequest()
        val sent = sentIds(request)
        assertEquals(1000, sent.size)
        assertTrue("the current id is among the ids sent", ids[currentIndex] in sent)
        assertEquals("in queue order, a window around the current id", ids.subList(expectedStart, expectedStart + 1000), sent)
        if (post) {
            assertEquals("POST", request.method)
            assertTrue(request.headers["Content-Type"]!!.startsWith("application/x-www-form-urlencoded"))
            assertNull("the URL carries no parameter", request.requestUrl!!.query)
        } else {
            assertEquals("GET", request.method)
        }
        RequestAssertions.of(request)
            .method(if (post) "POST" else "GET")
            .path("/rest/savePlayQueue")
            .onlyParameters("u", "v", "c", "f", "t", "s", "id", "current", "position")
            .parameter("current", ids[currentIndex])
            .parameter("position", "93500")
    }

    @Test
    @SpecRequirement("SUB-QUEUE-001", "OS-REQ-001")
    fun a1500EntryQueueIsSentAs1000IdsAroundTheCurrentInTheBodyOfAFormPost() =
        savedQueueIsCapped(post = true, size = 1500, currentIndex = 750, expectedStart = 250)

    @Test
    @SpecRequirement("SUB-QUEUE-001", "OS-REQ-001")
    fun a1500EntryQueueWithTheCurrentAtTheStartIsSentAs1000IdsFromTheStart() =
        savedQueueIsCapped(post = true, size = 1500, currentIndex = 0, expectedStart = 0)

    @Test
    @SpecRequirement("SUB-QUEUE-001", "OS-REQ-001")
    fun a1500EntryQueueWithTheCurrentAtTheEndIsSentAs1000IdsUpToTheEnd() =
        savedQueueIsCapped(post = true, size = 1500, currentIndex = 1499, expectedStart = 500)

    @Test
    @SpecRequirement("SUB-QUEUE-001", "OS-REQ-001")
    fun a1500EntryQueueIsSentAs1000IdsAroundTheCurrentInTheUrlOfAGetWhenFormPostIsNotDeclared() =
        savedQueueIsCapped(post = false, size = 1500, currentIndex = 750, expectedStart = 250)

    private fun shortQueueIsSentWhole(post: Boolean) {
        val ids = listOf("s3", "s1", "s2", "s1")
        sendWindow(QueueRepository.windowAround(ids, "s2", QueueRepository.MAX_SAVED_ENTRIES), "s2", 0L, post)

        val request = takeRequest()
        assertEquals(if (post) "POST" else "GET", request.method)
        assertEquals(ids, sentIds(request))
        RequestAssertions.of(request).parameter("current", "s2").parameter("position", "0")
    }

    @Test
    @SpecRequirement("SUB-QUEUE-001", "OS-REQ-001")
    fun aShortQueueIsSentWholeAsAFormPostWhenFormPostIsDeclared() = shortQueueIsSentWhole(post = true)

    @Test
    @SpecRequirement("SUB-QUEUE-001", "OS-REQ-001")
    fun aShortQueueIsSentWholeAsAGetWhenFormPostIsNotDeclared() = shortQueueIsSentWhole(post = false)

    @Test
    @SpecRequirement("SUB-QUEUE-001", "OS-REQ-001")
    fun theAutomaticSaveCapsTheLocalQueueToo() {
        val ids = manyIds(1500)
        val rows = ids.mapIndexed { i, id -> Queue(id, i, 0, 0, null, "s") }
        // The automatic save sends nothing for an item that has no place in the saved rows.
        assertEquals(-1, SavedQueueRows.occurrence(rows, "not-in-queue", -1))
        val saved = SavedQueueRows.snapshot(rows, ids[1400], SavedQueueRows.occurrence(rows, ids[1400], -1), 1_000L)
        sendWindow(saved.ids, saved.current!!, saved.position!!, true)
        val request = takeRequest()
        assertEquals("POST", request.method)
        assertEquals(ids.subList(500, 1500), sentIds(request))
        RequestAssertions.of(request).parameter("current", ids[1400]).parameter("position", "1000")
    }

    // ---- the load

    private fun load(member: String?): PlayQueue? {
        playQueueMember = member
        subsonic.signIn()
        var result: PlayQueue? = PlayQueue()
        val live = newRepository().getPlayQueue()
        val latch = java.util.concurrent.CountDownLatch(1)
        live.observeForever { result = it; latch.countDown() }
        assertTrue("getPlayQueue never answered", latch.await(10, TimeUnit.SECONDS))
        takeRequest()
        return result
    }

    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun aMissingQueueLoadsAsNoQueue() = assertNull(load(null))

    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun anEmptyArrayLoadsAsNoQueue() = assertNull(load("[]"))

    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun anEmptyObjectLoadsAsNoQueue() = assertNull(load("{}"))

    @Test
    @SpecRequirement("SUB-QUEUE-001")
    fun aSavedQueueWithAStringPositionLoads() {
        val queue = load("""{"current":"s2","position":"4000","entry":[{"id":"s1","isDir":false},{"id":"s2","isDir":false}]}""")!!

        assertEquals("s2", queue.current)
        assertEquals(4000L, queue.position)
        assertEquals(listOf("s1", "s2"), queue.entries!!.map { it.id })
    }

    private companion object {
        /** [count] ids of 32 characters, each different and in no sorted order, so an order that changed is seen. */
        fun manyIds(count: Int): List<String> = (0 until count).map { "song-%05d-0123456789abcdefghijkl".format((it * 7919) % 100003) }
    }
}
