@file:kotlin.OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@file:OptIn(markerClass = [UnstableApi::class])

package com.gesaracino.cithara.library.queue

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.PendingChangeRules
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

/**
 * What the read that precedes a queue save makes of an answer: a conclusive refusal is kept and not asked again, a
 * sign-in answer pauses, anything unclear waits. The production reader, handler, processor, write client and Room run
 * against a local mock server that counts the requests.
 */
@RunWith(AndroidJUnit4::class)
class QueueReadRefusalTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    private lateinit var database: AppDatabase
    private val changes = ServerChangeCounter()
    private lateinit var outbox: QueueSnapshotOutbox
    private lateinit var processor: OutboxProcessor
    private lateinit var store: OutboxStore

    /** The answer to the queue read while set; else the stored queue. */
    @Volatile private var readAnswer: (() -> MockResponse)? = null
    @Volatile private var queue = "old"
    private val requests = CopyOnWriteArrayList<String>()
    private var skew = 0L

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                when (request.requestUrl!!.pathSegments.last()) {
                    "getPlayQueue" -> {
                        requests += READ
                        readAnswer?.invoke() ?: json(ok(""","playQueue":{"entry":[{"id":"$queue"}],"current":"$queue","position":0}"""))
                    }
                    "savePlayQueue" -> {
                        requests += SAVE
                        queue = request.requestUrl!!.queryParameter("id")!!
                        json(ok(""))
                    }
                    else -> page(500)
                }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        database = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        database.serverDao().insertNew(
            Server(SERVER, SERVER, "synthetic", "synthetic", mock.url("/").toString().trimEnd('/'), 0, false, null))
        val factory = LibraryRemoteDataSourceFactory(database.serverDao())
        store = OutboxStore(database, changes)
        outbox = QueueSnapshotOutbox(database, changes, QueueSnapshotReader(factory), OutboxWriteClient(factory), {}, { true }, {})
        processor = OutboxProcessor(database.outboxDao(), store, changes, listOf(outbox),
            clock = { System.currentTimeMillis() + skew })
    }

    @After
    fun tearDown() {
        mock.shutdown()
        database.close()
    }

    private fun ok(extra: String) = """{"subsonic-response":{"status":"ok","version":"1.16.1"$extra}}"""

    private fun failed(code: Int) =
        """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"No"}}}"""

    private fun json(body: String, status: Int = 200) =
        MockResponse.Builder().code(status).addHeader("Content-Type", "application/json").body(body).build()

    private fun page(status: Int) =
        MockResponse.Builder().code(status).addHeader("Content-Type", "text/plain").body("error page").build()

    private fun save(id: String) = runBlocking {
        assertTrue(outbox.enqueue(SERVER, changes.current(SERVER), QueueSnapshot(listOf(id), id, 0)))
    }

    /** A delivery pass, past every waiting time. */
    private fun pass() = runBlocking {
        skew += 3_600_000
        processor.run(SERVER)
        Unit
    }

    private fun row() = database.outboxDao().forKindSync(SERVER, QueueSnapshotOutbox.KIND).singleOrNull()

    private fun count(operation: String) = requests.count { it == operation }

    /** A new change, with no baseline and no request left from the case before. */
    private fun startOver() {
        row()?.let { runBlocking { database.outboxDao().acknowledge(SERVER, it.operationId, it.revision) } }
        requests.clear()
        save("new")
    }

    @Test
    fun aRefusedReadIsKeptAndNotAskedAgain() {
        val answers = listOf(403, 400, 413, 422).map { "$it" to page(it) } +
            listOf(10, 20, 30, 43, 50, 60, 70).map { "error $it" to json(failed(it)) } +
            listOf("403 with error 0" to json(failed(0), 403), "403 with error 50" to json(failed(50), 403),
                "403 with error 43" to json(failed(43), 403), "500 with error 50" to json(failed(50), 500))
        for ((label, answer) in answers) {
            readAnswer = { answer }
            startOver()
            repeat(3) { pass() }
            assertEquals("$label: requests of three passes", listOf(READ), requests.toList())
            assertEquals("$label: state", "refused", row()!!.state)
            assertTrue("$label: Retry is offered", PendingChangeRules.retrySafe(row()!!.kind, null))
        }
    }

    @Test
    fun aSignInAnswerPauses() {
        val answers = listOf("401" to page(401), "403 with error 41" to json(failed(41), 403),
            "403 with error 44" to json(failed(44), 403)) + listOf(40, 41, 42, 44).map { "error $it" to json(failed(it)) }
        for ((label, answer) in answers) {
            readAnswer = { answer }
            startOver()
            pass()
            pass()
            assertEquals("$label: state", "auth", row()!!.state)
            assertEquals("$label: nothing written", 0, count(SAVE))
        }
    }

    @Test
    fun anUnclearOrPassingAnswerWaitsAndIsAskedAgain() {
        val cut = MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()
        val answers = listOf(404, 408, 410, 421, 425, 429, 500, 501, 502, 503, 504).map { "$it" to page(it) } +
            listOf("error 0" to json(failed(0)), "malformed" to json("<html></html>"), "cut" to cut,
                "404 with error 0" to json(failed(0), 404))
        for ((label, answer) in answers) {
            readAnswer = { answer }
            startOver()
            pass()
            val first = count(READ)
            assertEquals("$label: state", "retry", row()!!.state)
            pass()
            assertTrue("$label: asked again", count(READ) > first)
            assertEquals("$label: nothing written", 0, count(SAVE))
        }
    }

    @Test
    fun retryAsksOnceMoreAndSendsWhenTheReadIsAllowedAgain() {
        readAnswer = { page(403) }
        save("new")
        pass()
        assertTrue(retry())
        pass()
        pass()
        assertEquals(listOf(READ, READ), requests.toList())
        assertEquals("refused", row()!!.state)

        readAnswer = null
        assertTrue(retry())
        pass()
        assertEquals(listOf(READ, READ, READ, SAVE, READ), requests.toList())
        assertNull(row())
        assertEquals("new", queue)
    }

    @Test
    fun discardDropsARefusedSave() {
        readAnswer = { page(403) }
        save("new")
        pass()
        assertTrue(runBlocking { outbox.discard(row()!!, changes.current(SERVER)) })
        pass()
        assertNull(row())
        assertEquals(listOf(READ), requests.toList())
    }

    @Test
    fun eachSaveDuringPlaybackAsksOnce() {
        readAnswer = { json(failed(50)) }
        for (round in 1..3) {
            save("song$round")
            pass()
            pass()
            assertEquals("after save $round", round, requests.size)
            assertEquals("refused", row()!!.state)
        }
        assertEquals(0, count(SAVE))
    }

    private fun retry(): Boolean = runBlocking {
        val row = row()!!
        store.retry(SERVER, row.operationId, row.revision, System.currentTimeMillis())
    }

    private companion object {
        const val SERVER = "a"
        const val READ = "getPlayQueue"
        const val SAVE = "savePlayQueue"
    }
}
