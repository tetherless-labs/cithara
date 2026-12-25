@file:kotlin.OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@file:OptIn(markerClass = [UnstableApi::class])

package com.gesaracino.cithara.library.outbox

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.queue.QueueSnapshot
import com.gesaracino.cithara.library.queue.QueueSnapshotOutbox
import com.gesaracino.cithara.library.queue.QueueSnapshotReader
import com.gesaracino.cithara.library.radio.RadioOutbox
import com.gesaracino.cithara.library.radio.RadioSnapshotReader
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.InternetRadioStationCache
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
 * A change whose write is not confirmed, and whose check of the server then fails or is refused: such a read says nothing
 * about the write, so the change stays unconfirmed until the server can be read again, and the write is not repeated.
 * The production handlers, readers, processor, write client and Room run against a local mock server.
 */
@RunWith(AndroidJUnit4::class)
class UnconfirmedChangeRefusedReadTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    /** The answer to every read while set; else what the server holds. */
    @Volatile private var readAnswer: (() -> MockResponse)? = null
    /** The answer to a write; the write is applied before it is given. */
    @Volatile private var writeAnswer: () -> MockResponse = { json(ok()) }
    /** Refuses the reads from the moment a write arrives. */
    @Volatile private var refuseAfterWrite = false
    @Volatile private var queue = "old"
    @Volatile private var stations = listOf("r1" to "original")
    private val reads = CopyOnWriteArrayList<String>()
    private val writes = CopyOnWriteArrayList<String>()

    private lateinit var db: AppDatabase
    private val changes = ServerChangeCounter()
    private var skew = 0L

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                return when (val operation = url.pathSegments.last()) {
                    "getPlayQueue" -> read(operation) {
                        json(ok(""","playQueue":{"entry":[{"id":"$queue"}],"current":"$queue","position":0}"""))
                    }
                    "getInternetRadioStations" -> read(operation) {
                        val list = stations.joinToString(",") { (id, name) ->
                            """{"id":"$id","name":"$name","streamUrl":"https://$id.stream.test"}"""
                        }
                        json(ok(""","internetRadioStations":{"internetRadioStation":[$list]}"""))
                    }
                    else -> {
                        writes += operation
                        when (operation) {
                            "savePlayQueue" -> queue = url.queryParameter("id")!!
                            "createInternetRadioStation" -> stations = stations + ("r2" to url.queryParameter("name")!!)
                            "updateInternetRadioStation" -> stations = listOf("r1" to url.queryParameter("name")!!)
                            "deleteInternetRadioStation" -> stations = emptyList()
                        }
                        if (refuseAfterWrite) readAnswer = { page(403) }
                        writeAnswer()
                    }
                }
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        open()
    }

    private fun open() {
        db = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        db.serverDao().insertNew(
            Server(SERVER, SERVER, "synthetic", "synthetic", mock.url("/").toString().trimEnd('/'), 0, false, null))
        db.internetRadioStationDao().insertFor(SERVER,
            InternetRadioStationCache(id = "r1", name = "original", streamUrl = "https://r1.stream.test"))
        queueOutbox = QueueSnapshotOutbox(db, changes, QueueSnapshotReader(factory), OutboxWriteClient(factory), {}, { true }, {})
        radio = RadioOutbox(db, changes, RadioSnapshotReader(factory), OutboxWriteClient(factory))
    }

    @After
    fun tearDown() {
        mock.shutdown()
        db.close()
    }

    private fun read(operation: String, held: () -> MockResponse): MockResponse {
        reads += operation
        return readAnswer?.invoke() ?: held()
    }

    private fun ok(extra: String = "") = """{"subsonic-response":{"status":"ok","version":"1.16.1"$extra}}"""

    private fun failed(code: Int) =
        json("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"No"}}}""")

    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    private fun page(status: Int) =
        MockResponse.Builder().code(status).addHeader("Content-Type", "text/plain").body("error page").build()

    private val refusals: List<Pair<String, () -> MockResponse>> =
        listOf(403, 400, 413).map { status -> "$status" to { page(status) } } +
            listOf(50, 60, 43, 10, 20, 30).map { code -> "error $code" to { failed(code) } }

    private val noConnection: () -> MockResponse =
        { MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build() }

    private val failures: List<Pair<String, () -> MockResponse>> = listOf(
        "500" to { page(500) },
        "404" to { page(404) },
        "no connection" to noConnection,
    )

    private val factory get() = LibraryRemoteDataSourceFactory(db.serverDao())

    private lateinit var queueOutbox: QueueSnapshotOutbox
    private lateinit var radio: RadioOutbox

    /** A delivery pass, past every waiting time. */
    private suspend fun pass(handler: OutboxHandler) {
        skew += 3_600_000
        OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(handler),
            { System.currentTimeMillis() + skew }).run(SERVER)
    }

    private fun row(kind: String) = db.outboxDao().forKindSync(SERVER, kind).singleOrNull()

    /** Nothing saved, sent or learnt from the case before. */
    private fun startOver() {
        db.close()
        open()
        readAnswer = null
        writeAnswer = { json(ok()) }
        refuseAfterWrite = false
        queue = "old"
        stations = listOf("r1" to "original")
        reads.clear()
        writes.clear()
    }

    /** A pass for each of [answers] to the read; after each the change is still unconfirmed and written once. */
    private suspend fun staysUnconfirmed(label: String, handler: OutboxHandler, vararg answers: () -> MockResponse) {
        for (answer in answers) {
            readAnswer = answer
            val asked = reads.size
            pass(handler)
            // A cut connection is one the HTTP client may try again within the same read.
            if (answer === noConnection) assertTrue("$label: the server was read", reads.size > asked)
            else assertEquals("$label: the server was read", asked + 1, reads.size)
            assertEquals("$label: state", "uncertain", row(handler.kind)!!.state)
        }
        assertEquals("$label: writes", 1, writes.size)
    }

    @Test
    fun aQueueSaveWhoseConfirmationIsRefusedStaysUnconfirmedAndIsSettledByTheNextRead() = runBlocking {
        for ((label, refusal) in refusals) {
            startOver()
            refuseAfterWrite = true
            assertEquals(true, queueOutbox.enqueue(SERVER, changes.current(SERVER), QueueSnapshot(listOf("new"), "new", 0)))
            pass(queueOutbox)
            assertEquals("$label: state after the write", "uncertain", row(QueueSnapshotOutbox.KIND)!!.state)
            refuseAfterWrite = false
            staysUnconfirmed(label, queueOutbox, refusal, { failed(50) })

            readAnswer = null
            pass(queueOutbox)
            assertNull("$label: settled", row(QueueSnapshotOutbox.KIND))
            assertEquals("$label: writes", listOf("savePlayQueue"), writes.toList())
        }
    }

    @Test
    fun anUnconfirmedStationEditStaysUnconfirmedWhileTheListIsRefused() = runBlocking {
        for ((label, refusal) in refusals) {
            startOver()
            writeAnswer = { page(500) }
            check(radio.edit(SERVER, changes.current(SERVER), "r1", "edited", "https://r1.stream.test", null))
            pass(radio)
            assertEquals("$label: state after the write", "uncertain", row(RadioOutbox.KIND)!!.state)
            staysUnconfirmed(label, radio, refusal, { failed(50) })

            readAnswer = null
            pass(radio)
            assertNull("$label: settled", row(RadioOutbox.KIND))
            assertEquals("$label: writes", listOf("updateInternetRadioStation"), writes.toList())
        }
    }

    @Test
    fun anUnconfirmedStationDeletionStaysUnconfirmedWhileTheListIsRefused() = runBlocking {
        for ((label, refusal) in refusals) {
            startOver()
            writeAnswer = { page(404) }
            check(radio.delete(SERVER, changes.current(SERVER), "r1"))
            pass(radio)
            assertEquals("$label: state after the write", "uncertain", row(RadioOutbox.KIND)!!.state)
            staysUnconfirmed(label, radio, refusal, { failed(50) })

            readAnswer = null
            pass(radio)
            assertNull("$label: settled", row(RadioOutbox.KIND))
            assertEquals("$label: writes", listOf("deleteInternetRadioStation"), writes.toList())
        }
    }

    @Test
    fun anUnconfirmedNewStationStaysUnconfirmedWhileTheListIsRefused() = runBlocking {
        for ((label, refusal) in refusals) {
            startOver()
            refuseAfterWrite = true
            val key = radio.create(SERVER, changes.current(SERVER), "new", "https://r2.stream.test", null)!!
            pass(radio)
            assertEquals("$label: state after the write", "uncertain", row(RadioOutbox.KIND)!!.state)
            refuseAfterWrite = false
            staysUnconfirmed(label, radio, refusal, { failed(50) })

            readAnswer = null
            pass(radio)
            // A new station is never linked by itself: the read offers it, and the person accepts.
            assertEquals("$label: state", "uncertain", row(RadioOutbox.KIND)!!.state)
            check(radio.resolveCandidate(SERVER, changes.current(SERVER), key, row(RadioOutbox.KIND)!!.revision))
            assertNull("$label: settled", row(RadioOutbox.KIND))
            assertEquals("$label: writes", listOf("createInternetRadioStation"), writes.toList())
        }
    }

    /** A failed read, then a refused one: a passing failure must not open the way to "not accepted". */
    @Test
    fun anUnconfirmedChangeStaysUnconfirmedAfterAFailedReadAndThenARefusedOne() = runBlocking {
        val cases = listOf<Triple<String, String, suspend () -> OutboxHandler>>(
            Triple("queue save", "savePlayQueue") {
                check(queueOutbox.enqueue(SERVER, changes.current(SERVER), QueueSnapshot(listOf("new"), "new", 0)))
                queueOutbox
            },
            Triple("station edit", "updateInternetRadioStation") {
                check(radio.edit(SERVER, changes.current(SERVER), "r1", "edited", "https://r1.stream.test", null))
                radio
            },
            Triple("station deletion", "deleteInternetRadioStation") {
                check(radio.delete(SERVER, changes.current(SERVER), "r1"))
                radio
            },
        )
        for ((change, operation, save) in cases) {
            for ((failure, answer) in failures) {
                val label = "$change, $failure"
                startOver()
                writeAnswer = { page(500) }
                val handler = save()
                pass(handler)
                assertEquals("$label: state after the write", "uncertain", row(handler.kind)!!.state)

                staysUnconfirmed(label, handler, answer, { page(403) })

                readAnswer = null
                pass(handler)
                assertNull("$label: settled", row(handler.kind))
                assertEquals("$label: writes", listOf(operation), writes.toList())
            }
        }
    }

    /** The control: the process ended before anything was sent, so the read decides as on a first attempt. */
    @Test
    fun aStationEditThatWasProvablyNotSentFollowsTheAnswerToTheRead() = runBlocking {
        val cases = failures.map { it to "retry" } + (("403" to { page(403) }) to "refused")
        for ((read, expected) in cases) {
            val (label, answer) = read
            startOver()
            check(radio.edit(SERVER, changes.current(SERVER), "r1", "edited", "https://r1.stream.test", null))
            val waiting = row(RadioOutbox.KIND)!!
            db.outboxDao().updateDelivery(SERVER, waiting.operationId, waiting.revision, OutboxProcessor.SENDING, 0, 0)
            readAnswer = answer

            pass(radio)

            assertEquals("$label: state", expected, row(RadioOutbox.KIND)!!.state)
            assertEquals("$label: writes", emptyList<String>(), writes.toList())
        }
    }

    private companion object {
        const val SERVER = "a"
    }
}
