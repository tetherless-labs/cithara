package com.gesaracino.cithara.library.outbox

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.library.bookmark.BookmarkDeletionOutbox
import com.gesaracino.cithara.library.bookmark.BookmarkPositionOutbox
import com.gesaracino.cithara.library.queue.QueueRead
import com.gesaracino.cithara.library.queue.QueueSnapshot
import com.gesaracino.cithara.library.queue.QueueSnapshotOutbox
import com.gesaracino.cithara.library.radio.RadioOutbox
import com.gesaracino.cithara.library.radio.RadioRead
import com.gesaracino.cithara.library.radio.RadioStationValue
import com.gesaracino.cithara.library.rating.RatingItemType
import com.gesaracino.cithara.library.rating.RatingOutbox
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.server.ServerIdentity
import com.gesaracino.cithara.library.shares.ShareMetadataOutbox
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.util.Preferences
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

/**
 * What a replacement during a send does, per kind: value kinds end with the latest value, a queue snapshot and a
 * radio edit end with no conflict, and a radio creation follows its dispatch marker. Barriers, never sleeps.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class OutboxReplacementTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = TestDatabases.inMemory(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val changes = ServerChangeCounter(scope)
    private val store = OutboxStore(db, changes, OutboxTestSupport.io)
    private val epoch get() = changes.current("a")
    @After fun close() { scope.cancelAndJoinBlocking(); db.close() }

    /** The first call waits for [release]; later ones pass. */
    private class Hold {
        val reached = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>(); private val first = AtomicBoolean(true)
        suspend fun gate() { if (first.compareAndSet(true, false)) { reached.complete(Unit); release.await() } }
    }

    private suspend fun setup() = db.serverDao().insertNew(OutboxTestSupport.server("a"))
    private suspend fun held(hold: Hold, processor: OutboxProcessor): Job {
        val run = scope.launch { processor.run("a") }
        withTimeout(20_000) { hold.reached.await() }
        return run
    }
    private suspend fun finish(hold: Hold, run: Job) { hold.release.complete(Unit); withTimeout(20_000) { run.join() } }

    // ---- queue snapshot (B2) ----

    private var remoteQueue = QueueSnapshot(emptyList(), null, null)
    private val queueWrites = CopyOnWriteArrayList<List<String>>()
    private fun snap(vararg ids: String) = QueueSnapshot(ids.toList(), ids.first(), 100)
    private fun queue(hold: Hold, result: (WriteResult) -> WriteResult = { it }) = QueueSnapshotOutbox(db, changes, { QueueRead.Fresh(remoteQueue) },
        { _, rev, _, params ->
            hold.gate()
            val ids = params.filter { it.first == "id" }.map { it.second }
            queueWrites += ids
            remoteQueue = QueueSnapshot(ids, params.first { it.first == "current" }.second, 100)
            result(WriteResult.Confirmed(rev))
        }, {})

    @Test fun aSnapshotReplacedWhileItsPredecessorIsConfirmedEndsWithNoConflictAndIsSentNext() = runBlocking {
        setup(); val hold = Hold(); val outbox = queue(hold)
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(outbox))
        assertTrue(outbox.enqueue("a", epoch, snap("one")))
        val run = held(hold, processor)
        assertTrue(outbox.enqueue("a", epoch, snap("two")))
        finish(hold, run)
        val row = db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION)!!
        assertEquals("no conflict, no prompt", OutboxProcessor.PENDING, row.state)
        assertFalse(row.payload.contains("\"conflict\":{"))
        processor.run("a")
        assertNull(db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION))
        assertEquals(listOf(listOf("one"), listOf("two")), queueWrites.toList())
        assertEquals(listOf("two"), remoteQueue.ids)
    }

    @Test fun anApprovedBaselineSurvivesAReplacementWhenThePredecessorIsNotConfirmed() = runBlocking {
        setup(); val hold = Hold(); val outbox = queue(hold) { WriteResult.Retryable((it as WriteResult.Confirmed).revision, "HTTP_429") }
        val accepted = snap("server")
        remoteQueue = accepted
        val gson = Gson()
        val now = 1L
        db.outboxDao().put(com.gesaracino.cithara.database.outbox.OutboxEntry("a", QueueSnapshotOutbox.OPERATION, "r1", QueueSnapshotOutbox.KIND,
            QueueSnapshotOutbox.OPERATION, gson.toJson(mapOf("desired" to snap("one"), "approved" to accepted)), now, now, 0, OutboxProcessor.PENDING))
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(outbox))
        val run = held(hold, processor)
        assertTrue(outbox.enqueue("a", epoch, snap("two")))
        finish(hold, run)
        val row = db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION)!!
        assertEquals(OutboxProcessor.PENDING, row.state)
        assertTrue("the person's accepted server state is kept", row.payload.contains("\"approved\":{\"ids\":[\"server\"]"))
    }

    // ---- radio (B3, S1, dispatch marker) ----

    private val stations = CopyOnWriteArrayList<RadioStationValue>()
    private class Call(val operation: WriteOperation, val params: Map<String, String>)
    private val radioCalls = CopyOnWriteArrayList<Call>()
    private var readHold: Hold? = null
    private var writeHold: Hold? = null
    private var createAdds = 1
    private var next = 0

    private fun radio() = RadioOutbox(db, changes, { readHold?.gate(); RadioRead.Fresh(stations.toList()) }, { _, rev, operation, params ->
        writeHold?.gate()
        val p = params.toMap(); radioCalls += Call(operation, p)
        when (operation) {
            WriteOperation.CREATE_INTERNET_RADIO_STATION -> repeat(createAdds) { stations += RadioStationValue("r${++next}", p.getValue("name"), p.getValue("streamUrl"), null) }
            WriteOperation.UPDATE_INTERNET_RADIO_STATION -> { val i = stations.indexOfFirst { it.id == p["id"] }; stations[i] = RadioStationValue(p.getValue("id"), p.getValue("name"), p.getValue("streamUrl"), null) }
            WriteOperation.DELETE_INTERNET_RADIO_STATION -> stations.removeIf { it.id == p["id"] }
            else -> error("unexpected")
        }
        WriteResult.Confirmed(rev)
    }, { false })

    private fun radioProcessor(outbox: RadioOutbox) = OutboxProcessor(db.outboxDao(), store, changes, listOf(outbox))
    private fun creates() = radioCalls.count { it.operation == WriteOperation.CREATE_INTERNET_RADIO_STATION }
    private suspend fun row(temp: String) = db.outboxDao().get("a", "radio:$temp")

    /** Rewrites the stored payload of a radio row the way an older or interrupted version left it. */
    private suspend fun rewrite(temp: String, state: String, edit: (JsonObject) -> Unit) {
        val r = row(temp)!!; val json = JsonParser.parseString(r.payload).asJsonObject; edit(json)
        db.outboxDao().updatePayload("a", r.operationId, r.revision, json.toString())
        db.outboxDao().updateDelivery("a", r.operationId, r.revision, state, r.attempts, r.nextAttemptAt)
    }
    private fun dispatchedPayload(json: JsonObject, marker: Boolean?) {
        json.remove("dispatched"); marker?.let { json.addProperty("dispatched", it) }
        json.add("beforeIds", JsonArray())
        json.add("sent", JsonObject().apply { addProperty("id", ""); addProperty("name", json["name"].asString); addProperty("stream", json["stream"].asString) })
    }

    @Test fun aCreateEditedBeforeDispatchSendsOneCreateWithTheMergedValuesAndNeedsNoAction() = runBlocking {
        setup(); readHold = Hold(); val outbox = radio(); val processor = radioProcessor(outbox)
        val temp = outbox.create("a", epoch, "first", "https://s.test/1", null)!!
        val run = held(readHold!!, processor)
        assertTrue(outbox.edit("a", epoch, temp, "merged", "https://s.test/2", null))
        assertEquals(OutboxProcessor.PENDING, row(temp)!!.state)
        finish(readHold!!, run)
        assertEquals("nothing was dispatched for the replaced revision", 0, radioCalls.size)
        processor.run("a")
        assertEquals(1, creates()); assertEquals("merged", radioCalls.single().params["name"]); assertEquals("https://s.test/2", radioCalls.single().params["streamUrl"])
        assertEquals(listOf("merged"), stations.map { it.name }); assertNull(row(temp))
    }

    @Test fun aCreateDeletedBeforeDispatchSendsNoRequestAtAll() = runBlocking {
        setup(); readHold = Hold(); val outbox = radio(); val processor = radioProcessor(outbox)
        val temp = outbox.create("a", epoch, "first", "https://s.test/1", null)!!
        val run = held(readHold!!, processor)
        assertTrue(outbox.delete("a", epoch, temp))
        assertNull(row(temp))
        finish(readHold!!, run); processor.run("a")
        assertEquals(0, radioCalls.size); assertTrue(stations.isEmpty()); assertTrue(db.outboxDao().forServer("a").isEmpty())
    }

    @Test fun aDispatchedCreateConfirmedWithAUniqueMatchThenEditedGetsAnAutomaticUpdateOfTheNewStation() = runBlocking {
        setup(); writeHold = Hold(); val outbox = radio(); val processor = radioProcessor(outbox)
        val temp = outbox.create("a", epoch, "first", "https://s.test/1", null)!!
        val run = held(writeHold!!, processor)
        assertTrue(outbox.edit("a", epoch, temp, "edited", "https://s.test/2", null))
        finish(writeHold!!, run)
        assertEquals("the confirmed creation is mapped and cached", "first", db.internetRadioStationDao().getById("a", "r1").name)
        assertNotNull(db.outboxDao().get("a", "radio-map:$temp"))
        assertEquals(OutboxProcessor.PENDING, row(temp)!!.state)
        processor.run("a")
        assertEquals(1, creates()); assertEquals(WriteOperation.UPDATE_INTERNET_RADIO_STATION, radioCalls.last().operation); assertEquals("r1", radioCalls.last().params["id"])
        assertEquals(listOf("edited"), stations.map { it.name }); assertNull(row(temp))
    }

    @Test fun aDispatchedCreateConfirmedWithAUniqueMatchThenDeletedGetsAnAutomaticDeleteOfTheNewStation() = runBlocking {
        setup(); writeHold = Hold(); val outbox = radio(); val processor = radioProcessor(outbox)
        val temp = outbox.create("a", epoch, "first", "https://s.test/1", null)!!
        val run = held(writeHold!!, processor)
        assertTrue(outbox.delete("a", epoch, temp))
        finish(writeHold!!, run); processor.run("a")
        assertEquals(1, creates()); assertEquals(WriteOperation.DELETE_INTERNET_RADIO_STATION, radioCalls.last().operation)
        assertTrue(stations.isEmpty()); assertNull(row(temp))
    }

    private suspend fun unresolvedCreateThenEdit(adds: Int) {
        setup(); createAdds = adds; writeHold = Hold(); val outbox = radio(); val processor = radioProcessor(outbox)
        val temp = outbox.create("a", epoch, "first", "https://s.test/1", null)!!
        val run = held(writeHold!!, processor)
        assertTrue(outbox.edit("a", epoch, temp, "edited", "https://s.test/2", null))
        finish(writeHold!!, run); processor.run("a")
        assertEquals("never a blind resend or an automatic follow-up", 1, radioCalls.size)
        assertEquals(OutboxProcessor.UNCERTAIN, row(temp)!!.state)
        assertNull("no mapping without a unique match", db.outboxDao().get("a", "radio-map:$temp"))
    }
    @Test fun aDispatchedCreateWithNoMatchEditedStaysOnTheReconcilePath() = runBlocking { unresolvedCreateThenEdit(0) }
    @Test fun aDispatchedCreateWithTwoMatchesEditedStaysOnTheReconcilePath() = runBlocking { unresolvedCreateThenEdit(2) }

    @Test fun anEditOverAnInFlightEditEndsWithNoConflictAndTheLatestValue() = runBlocking {
        setup(); stations += RadioStationValue("r0", "orig", "https://s.test/0", null)
        db.internetRadioStationDao().insertFor("a", com.gesaracino.cithara.model.InternetRadioStationCache(id = "r0", name = "orig", streamUrl = "https://s.test/0"))
        writeHold = Hold(); val outbox = radio(); val processor = radioProcessor(outbox)
        assertTrue(outbox.edit("a", epoch, "r0", "e1", "https://s.test/1", null))
        val run = held(writeHold!!, processor)
        assertTrue(outbox.edit("a", epoch, "r0", "e2", "https://s.test/2", null))
        finish(writeHold!!, run); processor.run("a")
        assertEquals(listOf("e2"), stations.map { it.name }); assertEquals(2, radioCalls.size)
        assertNull(row("r0")); assertEquals("e2", db.internetRadioStationDao().getById("a", "r0").name)
    }

    @Test fun aLegacyCreateFoundSendingAtPassStartBecomesUncertainAndIsReconciledNeverResent() = runBlocking {
        setup(); val outbox = radio(); val temp = outbox.create("a", epoch, "first", "https://s.test/1", null)!!
        rewrite(temp, OutboxProcessor.SENDING) { dispatchedPayload(it, null) }
        radioProcessor(outbox).run("a")
        assertEquals(0, radioCalls.size); assertEquals(OutboxProcessor.UNCERTAIN, row(temp)!!.state)
    }

    @Test fun aLegacyUncertainCreateEditedStaysOnTheReconcilePath() = runBlocking {
        setup(); val outbox = radio(); val temp = outbox.create("a", epoch, "first", "https://s.test/1", null)!!
        rewrite(temp, OutboxProcessor.UNCERTAIN) { dispatchedPayload(it, null) }
        assertTrue(outbox.edit("a", epoch, temp, "edited", "https://s.test/2", null))
        assertEquals(OutboxProcessor.UNCERTAIN, row(temp)!!.state)
        radioProcessor(outbox).run("a"); assertEquals(0, radioCalls.size)
    }

    @Test fun processDeathBetweenTheMarkerAndTheDispatchReconcilesWithNoMatchAndNeverResends() = runBlocking {
        setup(); val outbox = radio(); val temp = outbox.create("a", epoch, "first", "https://s.test/1", null)!!
        rewrite(temp, OutboxProcessor.SENDING) { dispatchedPayload(it, true) }
        radioProcessor(outbox).run("a")
        assertEquals(0, radioCalls.size); assertEquals(OutboxProcessor.UNCERTAIN, row(temp)!!.state)
    }

    @Test fun processDeathAfterTheDispatchReconcilesAndFindsTheUniqueCandidate() = runBlocking {
        setup(); val outbox = radio(); val temp = outbox.create("a", epoch, "first", "https://s.test/1", null)!!
        rewrite(temp, OutboxProcessor.SENDING) { dispatchedPayload(it, true) }
        stations += RadioStationValue("r9", "first", "https://s.test/1", null)
        radioProcessor(outbox).run("a")
        assertEquals(0, radioCalls.size); assertEquals(OutboxProcessor.UNCERTAIN, row(temp)!!.state)
        assertEquals("r9", outbox.overlay("a", emptyList()).single().pendingCandidate)
    }

    @Test fun processDeathAfterTheClaimButBeforeTheMarkerSendsTheCreateExactlyOnce() = runBlocking {
        setup(); val outbox = radio(); val temp = outbox.create("a", epoch, "first", "https://s.test/1", null)!!
        val r = row(temp)!!; db.outboxDao().updateDelivery("a", r.operationId, r.revision, OutboxProcessor.SENDING, 0, 0)
        val processor = radioProcessor(outbox); processor.run("a"); processor.run("a")
        assertEquals(1, creates()); assertEquals(1, stations.size); assertNull(row(temp))
    }

    // ---- value kinds ----

    @Test fun aRatingReplacedDuringTheSendEndsWithTheLatestValue() = runBlocking {
        setup(); val hold = Hold(); val sent = CopyOnWriteArrayList<String>()
        val rating = RatingOutbox(db, store, changes, { _, rev, _, params -> hold.gate(); sent += params.first { it.first == "rating" }.second; WriteResult.Confirmed(rev) }, { false })
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(rating))
        assertTrue(rating.enqueue("a", epoch, RatingItemType.SONG, "s", 3, 1))
        val run = held(hold, processor)
        assertTrue(rating.enqueue("a", epoch, RatingItemType.SONG, "s", 5, 2))
        finish(hold, run); processor.run("a")
        assertEquals(listOf("3", "5"), sent.toList()); assertTrue(db.outboxDao().forServer("a").isEmpty())
    }

    /** A share list as the server answers it: ok, from the network. */
    private fun listOfShares(share: String): retrofit2.Response<com.gesaracino.cithara.subsonic.base.ApiResponse> {
        val request = okhttp3.Request.Builder().url("https://example.test/rest/getShares").build()
        fun raw() = okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("OK")
        val body = """{"subsonic-response":{"status":"ok","shares":{"share":[$share]}}}"""
        return retrofit2.Response.success(Gson().fromJson(body, com.gesaracino.cithara.subsonic.base.ApiResponse::class.java),
            raw().networkResponse(raw().build()).build())
    }

    @Test fun aShareEditReplacedDuringTheSendEndsWithTheLatestValue() = runBlocking {
        setup(); val hold = Hold(); val sent = CopyOnWriteArrayList<String>()
        val factory = LibraryRemoteDataSourceFactory(db.serverDao())
        val edits = ShareMetadataOutbox(db.outboxDao(), store, factory, changes, com.gesaracino.cithara.library.outbox.OutboxWriteClient(factory),
            sendWrite = { _, rev, _, params -> hold.gate(); sent += params.first { it.first == "description" }.second; WriteResult.Confirmed(rev) },
            // The replaced edit may have reached the server: the newer one is sent behind this read, which shows it.
            readFresh = { listOfShares("""{"id":"s","description":"old"}""") })
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(edits))
        assertTrue(edits.enqueue("a", epoch, "s", "old", null))
        val run = held(hold, processor)
        assertTrue(edits.enqueue("a", epoch, "s", "new", null))
        finish(hold, run); processor.run("a")
        assertEquals(listOf("old", "new"), sent.toList())
        assertEquals("new", edits.payload(db.outboxDao().get("a", ShareMetadataOutbox.confirmedId("s"))!!)?.description)
    }

    @Test fun aBookmarkPositionReplacedDuringTheSendEndsWithTheLatestValue() = runBlocking {
        setup(); val hold = Hold(); val sent = CopyOnWriteArrayList<String>()
        val owner = db.serverDao().getById("a")
        fun point(token: String, position: Long) = Preferences.ResumePoint("local", position, null, null, null, null, null, "podcast", 1, 0, "a", true, token, "stream", ServerIdentity.fingerprint(owner))
        var saved = listOf(point("t1", 100))
        val writer: suspend (String, String, WriteOperation, List<Pair<String, String>>) -> WriteResult = { _, rev, _, params -> hold.gate(); sent += params.first { it.first == "position" }.second; WriteResult.Confirmed(rev) }
        val deletion = BookmarkDeletionOutbox(db, store, changes, writer, { _, _, _, _ -> true })
        val position = BookmarkPositionOutbox(db, changes, deletion, writer, {}, { _, _ -> saved }, { _, _ -> })
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(position, deletion))
        position.migrate("a", epoch)
        val run = held(hold, processor)
        saved = listOf(point("t2", 200)); position.migrate("a", epoch)
        finish(hold, run); processor.run("a")
        assertEquals(listOf("100", "200"), sent.toList()); assertTrue(db.outboxDao().forServer("a").isEmpty())
    }
}
