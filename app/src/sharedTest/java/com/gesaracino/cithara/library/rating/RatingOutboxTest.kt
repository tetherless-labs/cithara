package com.gesaracino.cithara.library.rating

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class RatingOutboxTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "rating-outbox-test"
    @After fun cleanup() { context.deleteDatabase(name) }
    private fun server(id: String) = Server(id, id, "user", "secret", "https://example.test", 0, false, null)

    @Test fun latestOfEachTypeSurvivesRestartAndZeroIsSent() = runBlocking {
        var db = TestDatabases.buildProduction(context, name)
        db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
        var changes = ServerChangeCounter()
        var store = OutboxStore(db, changes)
        var sent = mutableListOf<Pair<String, String>>()
        fun gateway() = RatingOutbox(db, store, changes, { _, revision, _, params ->
            sent += params.single { it.first == "id" }.second to params.single { it.first == "rating" }.second
            WriteResult.Confirmed(revision)
        }, { false })
        var rating = gateway()
        assertTrue(rating.enqueue("a", changes.current("a"), RatingItemType.SONG, "same", 3, 1))
        val first = db.outboxDao().forServer("a").single()
        assertEquals(3, db.userItemStateDao().get("a", "SONG", "same")!!.pendingRating)
        assertTrue(rating.enqueue("a", changes.current("a"), RatingItemType.SONG, "same", 0, 2))
        // The acknowledgement of the replaced revision changes nothing.
        assertEquals(0, db.outboxDao().acknowledge("a", first.operationId, first.revision))
        val replacement = db.outboxDao().forServer("a").single()
        assertNotEquals(first.revision, replacement.revision)
        assertEquals(RatingIntent(RatingItemType.SONG, "same", 0), Gson().fromJson(replacement.payload, RatingIntent::class.java))
        assertEquals(0, db.userItemStateDao().get("a", "SONG", "same")!!.pendingRating)
        assertTrue(rating.enqueue("a", changes.current("a"), RatingItemType.ALBUM, "same", 4, 3))
        assertTrue(rating.enqueue("a", changes.current("a"), RatingItemType.ARTIST, "same", 1, 4))
        assertTrue(rating.enqueue("a", changes.current("a"), RatingItemType.ARTIST, "same", 5, 4))
        assertTrue(rating.enqueue("b", changes.current("b"), RatingItemType.SONG, "same", 2, 5))
        db.close()
        db = TestDatabases.buildProduction(context, name)
        changes = ServerChangeCounter(); store = OutboxStore(db, changes); rating = gateway()
        assertFalse(OutboxProcessor(db.outboxDao(), store, changes, listOf(rating), { 100 }).run("a"))
        assertEquals(listOf("same" to "0", "same" to "4", "same" to "5"), sent)
        assertFalse(db.outboxDao().forServer("a").any { it.kind == RatingOutbox.KIND || it.kind == "rating-confirmed" })
        for ((type, value) in listOf("SONG" to 0, "ALBUM" to 4, "ARTIST" to 5)) {
            val row = db.userItemStateDao().get("a", type, "same")!!
            assertEquals(value, row.rating); assertNull(row.pendingRating); assertNull(row.outboxState)
        }
        // Server b was not delivered: it keeps its queued value and its outbox row.
        assertEquals(1, db.outboxDao().forServer("b").size)
        assertEquals(2, db.userItemStateDao().get("b", "SONG", "same")!!.pendingRating)
        db.close()
    }

    @Test fun unsupportedClearIsRefusedAndShowsTheConfirmedValue() = runBlocking {
        val db = TestDatabases.inMemory(context)
        db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        var writes = 0
        val rating = RatingOutbox(db, store, changes, { _, revision, _, _ -> writes++; WriteResult.Confirmed(revision) }, { true })
        db.userItemStateDao().confirm("a", "SONG", "s", 4, 1)
        rating.enqueue("a", 0, RatingItemType.SONG, "s", 0, 2)
        OutboxProcessor(db.outboxDao(), store, changes, listOf(rating)).run("a")
        val row = db.outboxDao().forServer("a").single()
        assertEquals(OutboxProcessor.REFUSED, row.state)
        val shown = db.userItemStateDao().get("a", "SONG", "s")!!
        assertEquals(4, shown.rating); assertEquals(4, shown.confirmedRating); assertNull(shown.pendingRating)
        assertEquals(0, writes)
        db.close()
    }

    @Test fun aRedirectKeepsThePendingRatingAndItIsSentOnceTheAddressWorks() = runBlocking {
        val db = TestDatabases.inMemory(context)
        db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        var answer: (String) -> WriteResult = { WriteResult.Retryable(it, "REDIRECT") }
        val rating = RatingOutbox(db, store, changes, { _, revision, _, _ -> answer(revision) }, { true })
        db.userItemStateDao().confirm("a", "SONG", "s", 2, 1)
        rating.enqueue("a", 0, RatingItemType.SONG, "s", 5, 2)
        var now = 1_000L
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(rating), clock = { now })
        assertTrue(processor.run("a"))
        val row = db.outboxDao().forServer("a").single()
        assertEquals(OutboxProcessor.RETRY, row.state)
        val shown = db.userItemStateDao().get("a", "SONG", "s")!!
        assertEquals(5, shown.pendingRating); assertEquals(2, shown.confirmedRating)
        answer = { WriteResult.Confirmed(it) }
        now = row.nextAttemptAt
        assertFalse(processor.run("a"))
        assertTrue(db.outboxDao().forServer("a").isEmpty())
        assertEquals(5, db.userItemStateDao().get("a", "SONG", "s")!!.confirmedRating)
        db.close()
    }

    @Test fun artistAcknowledgementSurvivesRestartAndIsShownAfterARefusal() = runBlocking {
        var db = TestDatabases.buildProduction(context, name)
        db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
        var changes = ServerChangeCounter()
        var store = OutboxStore(db, changes)
        var rating = RatingOutbox(db, store, changes, { _, revision, _, _ -> WriteResult.Confirmed(revision) }, { false })
        assertTrue(rating.enqueue("a", 0, RatingItemType.ARTIST, "id", 0, 1))
        OutboxProcessor(db.outboxDao(), store, changes, listOf(rating)).run("a")
        db.close()
        db = TestDatabases.buildProduction(context, name)
        changes = ServerChangeCounter(); store = OutboxStore(db, changes)
        rating = RatingOutbox(db, store, changes, { _, revision, _, _ -> WriteResult.Refused(revision, "REFUSED") }, { false })
        assertEquals(0, db.userItemStateDao().get("a", "ARTIST", "id")!!.rating)
        assertNull(db.userItemStateDao().get("b", "ARTIST", "id"))
        assertTrue(rating.enqueue("a", 0, RatingItemType.ARTIST, "id", 5, 2))
        OutboxProcessor(db.outboxDao(), store, changes, listOf(rating)).run("a")
        assertEquals(OutboxProcessor.REFUSED, db.outboxDao().get("a", "rating:ARTIST:id")!!.state)
        val shown = db.userItemStateDao().get("a", "ARTIST", "id")!!
        assertEquals(0, shown.rating); assertNull(shown.pendingRating)
        db.close()
    }

    @Test fun acknowledgementOfAnOlderRevisionChangesNothingAndTheCurrentOneConfirms() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(server("a"))
            val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
            val rating = RatingOutbox(db, store, changes, { _, revision, _, _ -> WriteResult.Confirmed(revision) }, { false })
            assertTrue(rating.enqueue("a", 0, RatingItemType.SONG, "s", 2, 1))
            val old = db.outboxDao().get("a", "rating:SONG:s")!!
            assertTrue(rating.enqueue("a", 0, RatingItemType.SONG, "s", 5, 2))
            // The processor holds the old entry: the revision check keeps its confirmation out.
            store.confirm(old) { rating.confirmed(old) }
            val pending = db.userItemStateDao().get("a", "SONG", "s")!!
            assertEquals(5, pending.rating); assertEquals(5, pending.pendingRating); assertNull(pending.confirmedRating)
            val current = db.outboxDao().get("a", "rating:SONG:s")!!
            store.confirm(current) { rating.confirmed(current) }
            val confirmed = db.userItemStateDao().get("a", "SONG", "s")!!
            assertEquals(5, confirmed.rating); assertEquals(5, confirmed.confirmedRating)
            assertNull(confirmed.pendingRating); assertNull(confirmed.outboxState)
            assertTrue(db.outboxDao().forServer("a").isEmpty())
        } finally { db.close() }
    }

    @Test fun queuedAssignmentsWinAgainstCompetingServerChangesAndRemainObservable() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(server("a"))
            val changes = ServerChangeCounter()
            val store = OutboxStore(db, changes)
            val serverRatings = mutableMapOf("song" to 4, "album" to 4, "artist" to 4)
            val sent = mutableListOf<Pair<String, Int>>()
            val rating = RatingOutbox(db, store, changes, { _, revision, operation, params ->
                assertEquals(com.gesaracino.cithara.library.outbox.WriteOperation.SET_RATING, operation)
                val id = params.single { it.first == "id" }.second
                val value = params.single { it.first == "rating" }.second.toInt()
                sent += id to value
                serverRatings[id] = value
                WriteResult.Confirmed(revision)
            }, { false })
            val desired = listOf(Triple(RatingItemType.SONG, "song", 3),
                Triple(RatingItemType.ALBUM, "album", 0), Triple(RatingItemType.ARTIST, "artist", 3))
            for ((index, item) in desired.withIndex()) {
                val (type, id, value) = item
                assertTrue(rating.enqueue("a", 0, type, id, value, index.toLong() + 1))
                val row = db.userItemStateDao().get("a", type.name, id)!!
                val state = RatingState(row.pendingRating ?: row.rating ?: 0, row.confirmedRating, row.outboxState ?: RatingState.CONFIRMED, row.outboxRevision ?: "")
                assertTrue(state.pending); assertEquals(value, state.visible)
            }
            // Another client has already changed each rating to four before reconnection.
            assertEquals(listOf(4, 4, 4), desired.map { serverRatings[it.second] })
            assertFalse(OutboxProcessor(db.outboxDao(), store, changes, listOf(rating)).run("a"))
            assertEquals(desired.map { it.second to it.third }, sent)
            for ((type, id, value) in desired) {
                assertEquals(value, serverRatings[id])
                val row = db.userItemStateDao().get("a", type.name, id)!!
                assertEquals(value, row.rating); assertEquals(value, row.confirmedRating)
                assertNull(row.pendingRating); assertNull(row.outboxState)
            }
        } finally { db.close() }
    }
}
