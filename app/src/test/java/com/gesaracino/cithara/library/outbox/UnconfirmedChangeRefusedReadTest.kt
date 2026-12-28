@file:kotlin.OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@file:OptIn(markerClass = [UnstableApi::class])

package com.gesaracino.cithara.library.outbox

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.outbox.OutboxEntry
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
 * That holds however the change came to wait again: after a sign-in, after the person's Retry, or after an answer that
 * does not say whether the write was handled. A waiting change whose read only fails keeps waiting and is tried again by
 * itself; a refused read makes it unconfirmed. A change that provably was not carried out follows the answer to the read.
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
    /** False: a write is answered but not carried out. */
    @Volatile private var applyWrites = true
    /** Run once, when the next read arrives and before it is answered. */
    @Volatile private var onRead: (suspend () -> Unit)? = null
    /** Refuses the reads from the moment a write arrives. */
    @Volatile private var refuseAfterWrite = false
    @Volatile private var queue = "old"
    @Volatile private var stations = listOf("r1" to "original")
    private val reads = CopyOnWriteArrayList<String>()
    private val writes = CopyOnWriteArrayList<String>()

    private lateinit var db: AppDatabase
    private val changes = ServerChangeCounter()
    private var skew = 0L
    /** The wake-up the last delivery pass asked for; null when none. */
    private var wakeUp: Long? = null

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
                        if (applyWrites) when (operation) {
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
        onRead?.let { onRead = null; runBlocking { it() } }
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
            { System.currentTimeMillis() + skew }, onHeldRetry = { wakeUp = it }).run(SERVER)
    }

    private fun row(kind: String) = db.outboxDao().forKindSync(SERVER, kind).singleOrNull()

    /** Nothing saved, sent or learnt from the case before. */
    private fun startOver() {
        db.close()
        open()
        readAnswer = null
        writeAnswer = { json(ok()) }
        applyWrites = true
        onRead = null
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

    /** A kind of change: how it is saved, saved again, and which write delivers it. */
    private inner class Change(
        val label: String,
        val write: String,
        val handler: () -> OutboxHandler,
        val save: suspend () -> Unit,
        val saveNewer: suspend () -> Unit,
        val newerWrite: String,
    ) {
        val row get() = row(handler().kind)
    }

    private val queueSave = Change("queue save", "savePlayQueue", { queueOutbox },
        { check(queueOutbox.enqueue(SERVER, changes.current(SERVER), QueueSnapshot(listOf("new"), "new", 0))) },
        { check(queueOutbox.enqueue(SERVER, changes.current(SERVER), QueueSnapshot(listOf("newer"), "newer", 0))) },
        "savePlayQueue")
    private val stationEdit = Change("station edit", "updateInternetRadioStation", { radio },
        { check(radio.edit(SERVER, changes.current(SERVER), "r1", "edited", "https://r1.stream.test", null)) },
        { check(radio.edit(SERVER, changes.current(SERVER), "r1", "edited again", "https://r1.stream.test", null)) },
        "updateInternetRadioStation")
    private val stationDeletion = Change("station deletion", "deleteInternetRadioStation", { radio },
        { check(radio.delete(SERVER, changes.current(SERVER), "r1")) },
        { check(radio.delete(SERVER, changes.current(SERVER), "r1")) },
        "deleteInternetRadioStation")
    /** A deletion saved over an edit of the same station. */
    private val deletionAfterEdit = Change("deletion after edit", "updateInternetRadioStation", { radio },
        stationEdit.save, stationDeletion.save, "deleteInternetRadioStation")

    private val changesOfEveryKind get() = listOf(queueSave, stationEdit, stationDeletion)

    private val readsRefused: List<Pair<String, () -> MockResponse>> = listOf(
        "403" to { page(403) },
        "error 50" to { failed(50) },
    )

    /** Reads that fail, with the reason a waiting station change then shows. */
    private val readsFailed: List<Triple<String, () -> MockResponse, String>> = listOf(
        Triple("500", { page(500) }, "server-problem"),
        Triple("404", { page(404) }, "server-problem"),
        Triple("no connection", noConnection, "unreachable"),
    )

    private val readsThatSettleNothing get() = readsRefused + readsFailed.map { it.first to it.second }

    private fun now() = System.currentTimeMillis()

    private suspend fun signIn() = OutboxStore(db, changes).resumeAuthentication(SERVER, now())

    private suspend fun retryByThePerson(change: Change) {
        val row = change.row!!
        check(OutboxStore(db, changes).retry(SERVER, row.operationId, row.revision, now()))
    }

    /** The change is sent, the answer does not settle it, and it comes to wait again by [way]. */
    private suspend fun sentAndWaitingAgain(change: Change, way: String) {
        change.save()
        val status = way.toIntOrNull()
        writeAnswer = { page(status ?: 500) }
        pass(change.handler())
        assertEquals("$way: state after the write", if (status != null) "retry" else "uncertain", change.row!!.state)
        when (way) {
            "sign in" -> {
                readAnswer = { page(401) }
                pass(change.handler())
                assertEquals("$way: state after the read", "auth", change.row!!.state)
                signIn()
                assertEquals("$way: state", "pending", change.row!!.state)
            }
            "Retry" -> {
                retryByThePerson(change)
                assertEquals("$way: state", "pending", change.row!!.state)
            }
        }
    }

    /** The list of waiting changes shows the change as not confirmed, with Retry. */
    private suspend fun shownAsNotConfirmed(label: String) {
        val listed = UnsentChangesList(db = { db }).list(SERVER).single()
        assertEquals("$label: shown", PendingChangeState.UNCERTAIN, listed.state)
        assertTrue("$label: Retry is offered", listed.canRetry)
    }

    /** The list is read, refused, and then read normally; the change is written once. */
    private suspend fun refusedThenSettled(label: String, change: Change, answer: () -> MockResponse) {
        staysUnconfirmed(label, change.handler(), answer, { page(403) })
        shownAsNotConfirmed(label)

        readAnswer = null
        pass(change.handler())
        assertNull("$label: settled", change.row)
        assertEquals("$label: writes", listOf(change.write), writes.toList())
    }

    private suspend fun aReadNeverMakesItNotAccepted(change: Change) {
        for (way in listOf("sign in", "Retry", "303", "502", "503", "504")) {
            for ((read, answer) in readsRefused) {
                val label = "${change.label}, $way, then $read"
                startOver()
                sentAndWaitingAgain(change, way)

                refusedThenSettled(label, change, answer)
            }
            for ((read, answer, reason) in readsFailed) {
                val label = "${change.label}, $way, then $read"
                startOver()
                sentAndWaitingAgain(change, way)
                val attempts = change.row!!.attempts
                wakeUp = null

                readAnswer = answer
                pass(change.handler())

                // A failed read costs an attempt and arms the wake-up, as for any waiting change.
                assertEquals("$label: state", "retry", change.row!!.state)
                assertEquals("$label: attempts", attempts + 1, change.row!!.attempts)
                assertTrue("$label: wake-up", checkNotNull(wakeUp) { "$label: no wake-up" } >= change.row!!.nextAttemptAt)
                if (change.handler() === radio)
                    assertTrue("$label: reason", change.row!!.payload.contains("\"reason\":\"$reason\""))

                refusedThenSettled(label, change, { page(403) })
            }
        }
    }

    @Test
    fun aQueueSaveThatWaitsAgainIsNotRefusedByARead() = runBlocking {
        aReadNeverMakesItNotAccepted(queueSave)
    }

    @Test
    fun aStationEditThatWaitsAgainIsNotRefusedByARead() = runBlocking {
        aReadNeverMakesItNotAccepted(stationEdit)
    }

    @Test
    fun aStationDeletionThatWaitsAgainIsNotRefusedByARead() = runBlocking {
        aReadNeverMakesItNotAccepted(stationDeletion)
    }

    /** A gateway that did not pass the write on: the next normal read shows that, and the change is sent. */
    @Test
    fun aChangeTheServerDoesNotHoldIsSentAgainOnlyAfterAListShowsIt() = runBlocking {
        for (change in changesOfEveryKind) {
            startOver()
            applyWrites = false
            sentAndWaitingAgain(change, "503")
            staysUnconfirmed(change.label, change.handler(), { page(403) })

            applyWrites = true
            writeAnswer = { json(ok()) }
            readAnswer = null
            pass(change.handler())
            assertNull("${change.label}: settled", change.row)
            assertEquals("${change.label}: writes", listOf(change.write, change.write), writes.toList())
        }
    }

    @Test
    fun aNewerChangeSavedOverOneThatMayHaveArrivedIsNotRefusedByARead() = runBlocking {
        for (change in changesOfEveryKind + deletionAfterEdit) {
            for (over in listOf("retry", "uncertain", "sending", "being read")) {
                val label = "${change.label} over a row $over"
                startOver()
                applyWrites = false
                change.save()
                if (over == "sending") {
                    // Saved while the write is out: the answer then applies to nothing.
                    writeAnswer = { runBlocking { change.saveNewer() }; page(503) }
                    pass(change.handler())
                } else if (over == "being read") {
                    // Saved during the read that precedes the write, which is still sent afterwards.
                    onRead = change.saveNewer
                    writeAnswer = { page(503) }
                    pass(change.handler())
                    assertEquals("$label: sent", listOf(change.write), writes.toList())
                } else {
                    writeAnswer = { page(if (over == "retry") 503 else 500) }
                    pass(change.handler())
                    change.saveNewer()
                }
                assertEquals("$label: state", "pending", change.row!!.state)

                staysUnconfirmed(label, change.handler(), { page(403) }, { failed(50) })

                applyWrites = true
                writeAnswer = { json(ok()) }
                readAnswer = null
                pass(change.handler())
                assertNull("$label: settled", change.row)
                assertEquals("$label: writes", listOf(change.write, change.newerWrite), writes.toList())
            }
        }
    }

    @Test
    fun aChangeThatWasNeverSentIsRefusedByARefusedRead() = runBlocking {
        for (change in changesOfEveryKind + deletionAfterEdit) {
            for (saves in listOf(1, 2)) {
                val label = "${change.label}, saved $saves times"
                startOver()
                change.save()
                if (saves == 2) change.saveNewer()
                readAnswer = { page(403) }

                pass(change.handler())

                assertEquals("$label: state", "refused", change.row!!.state)
                assertEquals("$label: writes", emptyList<String>(), writes.toList())
            }
        }
    }

    /** Answers to a write that say the server did not carry it out. */
    @Test
    fun aChangeThatWasNotCarriedOutFollowsARefusedRead() = runBlocking {
        val answers = listOf<Triple<String, String, () -> MockResponse>>(
            Triple("401", "auth") { page(401) },
            Triple("421", "retry") { page(421) },
            Triple("425", "retry") { page(425) },
            Triple("429", "retry") { page(429) },
            Triple("307", "retry") { page(307) },
            Triple("403", "refused") { page(403) },
            Triple("error 50", "refused") { failed(50) },
        )
        for (change in changesOfEveryKind) {
            for ((write, state, answer) in answers) {
                for (newer in listOf(false, true)) {
                    val label = "${change.label}, write answered $write" + if (newer) ", then saved again" else ""
                    startOver()
                    applyWrites = false
                    change.save()
                    writeAnswer = answer
                    pass(change.handler())
                    assertEquals("$label: state after the write", state, change.row!!.state)
                    when {
                        newer -> change.saveNewer()
                        state == "auth" -> signIn()
                        state == "refused" -> retryByThePerson(change)
                    }
                    readAnswer = { page(403) }

                    pass(change.handler())

                    assertEquals("$label: state", "refused", change.row!!.state)
                    assertEquals("$label: writes", listOf(change.write), writes.toList())
                }
            }
        }
    }

    /** The first attempt may have arrived, so a later refused write does not show that the change is not on the server. */
    @Test
    fun aRefusedSecondWriteDoesNotUndoThatTheFirstMayHaveArrived() = runBlocking {
        for (change in changesOfEveryKind) {
            startOver()
            applyWrites = false
            sentAndWaitingAgain(change, "503")
            writeAnswer = { page(403) }
            pass(change.handler())
            assertEquals("${change.label}: state after the refusal", "refused", change.row!!.state)
            retryByThePerson(change)

            readAnswer = { page(403) }
            pass(change.handler())

            assertEquals("${change.label}: state", "uncertain", change.row!!.state)
            assertEquals("${change.label}: writes", listOf(change.write, change.write), writes.toList())
        }
    }

    /** The write client proves that nothing left the phone: the row was never sent. */
    @Test
    fun aQueueSaveWhoseWriteNeverLeftFollowsARefusedRead() = runBlocking {
        val notSent = QueueSnapshotOutbox(db, changes, QueueSnapshotReader(factory)::read,
            { _, revision, _, _ -> WriteResult.Retryable(revision, "NETWORK_BEFORE_DISPATCH") }, {})
        check(notSent.enqueue(SERVER, changes.current(SERVER), QueueSnapshot(listOf("new"), "new", 0)))
        pass(notSent)
        assertEquals("retry", row(QueueSnapshotOutbox.KIND)!!.state)
        readAnswer = { page(403) }

        pass(notSent)

        assertEquals("refused", row(QueueSnapshotOutbox.KIND)!!.state)
    }

    private suspend fun stored(operation: String, kind: String, state: String, payload: String) =
        db.outboxDao().put(OutboxEntry(SERVER, operation, "stored", kind, operation, payload, 1, 1, 0, state))

    @Test
    fun aStoredRowThatSaysNothingAboutSendingIsNotRefusedByARead() = runBlocking {
        val baseline = """"baseline":{"id":"r1","name":"original","stream":"https://r1.stream.test"}"""
        val rows = listOf(
            Triple(queueSave, QueueSnapshotOutbox.OPERATION, """{"desired":{"ids":["new"],"current":"new","position":0}}"""),
            Triple(stationEdit, "radio:r1",
                """{"key":"r1","serverId":"r1","action":"update","name":"edited","stream":"https://r1.stream.test",$baseline}"""),
            Triple(stationDeletion, "radio:r1",
                """{"key":"r1","serverId":"r1","action":"delete","name":"original","stream":"https://r1.stream.test",$baseline}"""),
        )
        for ((change, operation, payload) in rows) {
            startOver()
            stored(operation, change.handler().kind, "pending", payload)

            staysUnconfirmedWithoutAWrite(change.label, change.handler(), { page(403) }, { failed(50) })

            readAnswer = null
            pass(change.handler())
            assertNull("${change.label}: settled", change.row)
            assertEquals("${change.label}: writes", listOf(change.write), writes.toList())
        }
    }

    private suspend fun staysUnconfirmedWithoutAWrite(label: String, handler: OutboxHandler, vararg answers: () -> MockResponse) {
        for (answer in answers) {
            readAnswer = answer
            pass(handler)
            assertEquals("$label: state", "uncertain", row(handler.kind)!!.state)
            assertEquals("$label: writes", emptyList<String>(), writes.toList())
        }
    }

    /**
     * A new station as version 4.33.0 stored it: no mark of the dispatch and no reason. It recorded [sent] only
     * immediately before the request, and said "sign in" also for an HTTP 403, which does not say whether the station was
     * created.
     */
    private suspend fun newStationStoredByAnOlderVersion(state: String = "auth", sent: Boolean = true) {
        val dispatch = """"beforeIds":["r1"],"sent":{"id":"","name":"new","stream":"https://r2.stream.test"},"""
        stored("radio:$OLD_KEY", RadioOutbox.KIND, state,
            """{"key":"$OLD_KEY","action":"create","name":"new","stream":"https://r2.stream.test",""" +
                (if (sent) dispatch else "") + """"deleteAfterCreate":false}""")
    }

    private suspend fun renameOlderStation() =
        check(radio.edit(SERVER, changes.current(SERVER), OLD_KEY, "renamed", "https://r2.stream.test", null))

    @Test
    fun aNewStationAnOlderVersionLeftWaitingForSignInIsNotCreatedAgain() = runBlocking {
        newStationStoredByAnOlderVersion()
        stations = stations + ("r2" to "new")
        signIn()

        pass(radio)

        assertEquals("writes", emptyList<String>(), writes.toList())
        assertEquals("reads", listOf("getInternetRadioStations"), reads.toList())
        assertEquals("uncertain", row(RadioOutbox.KIND)!!.state)
        val listed = UnsentChangesList(db = { db }).list(SERVER).single()
        assertEquals(PendingChangeState.UNCERTAIN, listed.state)
        check(radio.resolveCandidate(SERVER, changes.current(SERVER), OLD_KEY, row(RadioOutbox.KIND)!!.revision))
        assertNull("settled", row(RadioOutbox.KIND))
        assertEquals("writes", emptyList<String>(), writes.toList())
    }

    @Test
    fun theOlderNewStationIsNotCreatedAgainWhenTheListCannotBeReadOrDoesNotHaveIt() = runBlocking {
        for ((read, answer) in readsThatSettleNothing + ("a list without it" to null)) {
            startOver()
            newStationStoredByAnOlderVersion()
            signIn()
            readAnswer = answer

            pass(radio)
            assertEquals("$read: state", "uncertain", row(RadioOutbox.KIND)!!.state)
            readAnswer = null
            pass(radio)

            assertEquals("$read: state", "uncertain", row(RadioOutbox.KIND)!!.state)
            assertEquals("$read: writes", emptyList<String>(), writes.toList())
        }
    }

    @Test
    fun theOlderNewStationIsNotCreatedAgainAfterAnEdit() = runBlocking {
        for (moment in listOf("before the sign-in", "after the sign-in")) {
            startOver()
            newStationStoredByAnOlderVersion()
            if (moment == "after the sign-in") signIn()
            renameOlderStation()
            signIn()

            pass(radio)

            assertEquals("$moment: writes", emptyList<String>(), writes.toList())
            assertEquals("$moment: state", "uncertain", row(RadioOutbox.KIND)!!.state)
        }
    }

    @Test
    fun theOlderNewStationThePersonDeletesIsDropped() = runBlocking {
        for (moment in listOf("before the sign-in", "after the sign-in")) {
            startOver()
            newStationStoredByAnOlderVersion()
            if (moment == "after the sign-in") signIn()
            check(radio.delete(SERVER, changes.current(SERVER), OLD_KEY))
            signIn()

            pass(radio)

            assertNull("$moment: dropped", row(RadioOutbox.KIND))
            assertEquals("$moment: writes", emptyList<String>(), writes.toList())
        }
    }

    @Test
    fun aNewStationAnOlderVersionNeverSentIsCreatedOnce() = runBlocking {
        for (state in listOf("pending", "retry", "auth")) {
            startOver()
            newStationStoredByAnOlderVersion(state, sent = false)
            signIn()

            pass(radio)

            assertEquals("$state: writes", listOf("createInternetRadioStation"), writes.toList())
            assertNull("$state: settled", row(RadioOutbox.KIND))
        }
    }

    /**
     * That version waited to try again, with the request recorded, when it never left the phone; and it sent a refused
     * station again once the person corrected it.
     */
    @Test
    fun anOlderNewStationThatDidNotArriveOrWasRefusedIsSentAsBefore() = runBlocking {
        for ((state, renamed) in listOf("retry" to false, "retry" to true, "refused" to true)) {
            val label = state + if (renamed) ", then renamed" else ""
            startOver()
            newStationStoredByAnOlderVersion(state)
            if (renamed) renameOlderStation()

            pass(radio)

            assertEquals("$label: writes", listOf("createInternetRadioStation"), writes.toList())
            assertNull("$label: settled", row(RadioOutbox.KIND))
            assertEquals("$label: station", if (renamed) "renamed" else "new", stations.last().second)
        }
    }

    /** The control: this version says "sign in" only when the server did nothing, so the creation is sent. */
    @Test
    fun aNewStationThatWasAnsweredSignInIsSentAfterTheSignIn() = runBlocking {
        applyWrites = false
        writeAnswer = { page(401) }
        radio.create(SERVER, changes.current(SERVER), "new", "https://r2.stream.test", null)!!
        pass(radio)
        assertEquals("auth", row(RadioOutbox.KIND)!!.state)
        applyWrites = true
        writeAnswer = { json(ok()) }
        signIn()

        pass(radio)

        assertNull(row(RadioOutbox.KIND))
        assertEquals(List(2) { "createInternetRadioStation" }, writes.toList())
    }

    private companion object {
        const val OLD_KEY = "pending_radio_older"
        const val SERVER = "a"
    }
}
