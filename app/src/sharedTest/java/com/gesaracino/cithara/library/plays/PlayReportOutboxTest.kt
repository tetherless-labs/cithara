package com.gesaracino.cithara.library.plays

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.PendingPlay
import com.gesaracino.cithara.model.Server
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class PlayReportOutboxTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "play-report-test"
    @After fun cleanup() { context.deleteDatabase(name) }
    private fun server(id: String) = Server(id, id, "user", "secret", "https://example.test", 0, false, null)

    @Test fun repeatedPlaysSurviveRestartAndAreSentSeparatelyWithOriginalTimes() = runBlocking {
        var db = TestDatabases.buildProduction(context, name)
        db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
        var changes = ServerChangeCounter(); var store = OutboxStore(db, changes)
        val sent = mutableListOf<List<Pair<String, String>>>()
        fun handler() = PlayReportOutbox(db, store, changes, { server, revision, _, params ->
            assertNotNull(db.outboxDao().forServer(server).firstOrNull { it.revision == revision })
            sent += params; WriteResult.Confirmed(revision)
        }, { true }, {})
        var plays = handler()
        assertTrue(plays.enqueue("a", 0, "song", 123))
        assertTrue(plays.enqueue("a", 0, "song", 123))
        assertTrue(plays.enqueue("b", 0, "song", 124))
        assertEquals(2, db.outboxDao().forServer("a").map { it.operationId }.toSet().size)
        db.close()
        db = TestDatabases.buildProduction(context, name)
        changes = ServerChangeCounter(); store = OutboxStore(db, changes); plays = handler()
        OutboxProcessor(db.outboxDao(), store, changes, listOf(plays)).run("a")
        assertEquals(2, sent.size)
        assertTrue(sent.all { it.contains("id" to "song") && it.contains("submission" to "true") && it.contains("time" to "123") })
        assertTrue(db.outboxDao().forServer("a").isEmpty())
        assertEquals(1, db.outboxDao().forServer("b").size)
        db.close()
    }

    @Test fun anUncertainReportIsRetriedOnceWithItsOriginalTimeAndThenAcknowledged() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val sent = mutableListOf<List<Pair<String, String>>>()
        var answer: (String) -> WriteResult = { WriteResult.Uncertain(it, "HTTP_502") }
        val plays = PlayReportOutbox(db, store, changes, { _, rev, _, params -> sent += params; answer(rev) }, { true }, {})
        plays.enqueue("a", 0, "song", 1_000)
        var now = 1_000L
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(plays), clock = { now })
        assertTrue(processor.run("a"))
        val waiting = db.outboxDao().forServer("a").single()
        assertEquals(OutboxProcessor.RETRY, waiting.state)
        assertEquals(1_000L + PlayReportOutbox.RETRY_DELAY_MILLIS, waiting.nextAttemptAt)
        // Not before the bounded delay.
        now = waiting.nextAttemptAt - 1
        assertTrue(processor.run("a")); assertEquals(1, sent.size)
        answer = { WriteResult.Confirmed(it) }
        now = waiting.nextAttemptAt
        assertFalse(processor.run("a"))
        assertEquals(2, sent.size)
        assertEquals(sent[0], sent[1]); assertTrue(sent[1].contains("time" to "1000"))
        assertTrue(db.outboxDao().forServer("a").isEmpty())
        db.close()
    }

    @Test fun aPassAnnouncesTheEarliestHeldRetryAndNothingWhenNoneIsLeft() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        var answer: (String) -> WriteResult = { WriteResult.Uncertain(it, "HTTP_502") }
        val plays = PlayReportOutbox(db, store, changes, { _, rev, _, _ -> answer(rev) }, { true }, {})
        plays.enqueue("a", 0, "one", 1_000)
        plays.enqueue("a", 0, "two", 2_000)
        plays.enqueue("b", 0, "other", 500)
        var now = 2_000L
        val announced = mutableListOf<Long?>()
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(plays), clock = { now }, onHeldRetry = { announced += it })

        processor.run("a")
        // Two holds: the earliest time; the other server's row is not counted.
        assertEquals(listOf<Long?>(1_000L + PlayReportOutbox.RETRY_DELAY_MILLIS), announced)

        // A hold already due is not announced: the pass sends it.
        answer = { WriteResult.Confirmed(it) }
        now = 1_000L + PlayReportOutbox.RETRY_DELAY_MILLIS
        processor.run("a")
        assertEquals(2_000L + PlayReportOutbox.RETRY_DELAY_MILLIS, announced.last())
        now = 2_000L + PlayReportOutbox.RETRY_DELAY_MILLIS
        processor.run("a")
        assertNull("no hold left: nothing to wake", announced.last())
        db.close()
    }

    @Test fun aSecondUncertainAnswerIsNeverReplayed() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        var calls = 0
        val plays = PlayReportOutbox(db, store, changes, { _, rev, _, _ -> calls++; WriteResult.Uncertain(rev, "TIMEOUT") }, { true }, {})
        plays.enqueue("a", 0, "song", 100)
        var now = 100L
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(plays), clock = { now })
        processor.run("a"); assertEquals(1, calls)
        now += PlayReportOutbox.RETRY_DELAY_MILLIS
        processor.run("a"); assertEquals(2, calls)
        assertEquals(OutboxProcessor.UNCERTAIN, db.outboxDao().forServer("a").single().state)
        now += PlayReportOutbox.RETRY_DELAY_MILLIS * 10
        processor.run("a"); processor.run("a"); assertEquals(2, calls)
        db.close()
    }

    @Test fun anUncertainRowLeftWithoutAnAnswerGetsTheSameOneRetry() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        var calls = 0
        val plays = PlayReportOutbox(db, store, changes, { _, rev, _, _ -> calls++; WriteResult.Confirmed(rev) }, { true }, {})
        plays.enqueue("a", 0, "song", 100)
        val row = db.outboxDao().forServer("a").single()
        // A process that died after dispatch leaves the row sending, which becomes uncertain.
        db.outboxDao().updateDelivery("a", row.operationId, row.revision, OutboxProcessor.SENDING, 0, 100)
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(plays), clock = { 100L })
        assertTrue(processor.run("a")); assertEquals(0, calls)
        assertEquals(OutboxProcessor.RETRY, db.outboxDao().forServer("a").single().state)
        val processorLater = OutboxProcessor(db.outboxDao(), store, changes, listOf(plays), clock = { 100L + PlayReportOutbox.RETRY_DELAY_MILLIS })
        processorLater.run("a"); assertEquals(1, calls)
        assertTrue(db.outboxDao().forServer("a").isEmpty())
        db.close()
    }

    @Test fun aLegacyReportIsImportedAsPendingAndSentOnce() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val sent = mutableListOf<List<Pair<String, String>>>()
        var answer: (String) -> WriteResult = { WriteResult.Confirmed(it) }
        val plays = PlayReportOutbox(db, store, changes, { _, rev, _, params -> sent += params; answer(rev) }, { true }, {})
        db.pendingPlayDao().insert(PendingPlay(serverId = "a", songId = "old", playedAt = 42, attempts = 2, nextAttemptAt = 99))
        assertTrue(plays.migrateLegacy("a", 0))
        assertTrue(db.pendingPlayDao().getForServer("a").isEmpty())
        val migrated = db.outboxDao().forServer("a").single()
        assertEquals(OutboxProcessor.PENDING, migrated.state)
        assertEquals(42L, migrated.createdAt); assertEquals(2, migrated.attempts); assertEquals(99L, migrated.nextAttemptAt)
        plays.migrateLegacy("a", 0)
        assertEquals(1, db.outboxDao().forServer("a").size)
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(plays))
        processor.run("a")
        assertEquals(1, sent.size)
        assertTrue(sent.single().contains("id" to "old")); assertTrue(sent.single().contains("time" to "42"))
        assertTrue(db.outboxDao().forServer("a").isEmpty())
        processor.run("a"); assertEquals(1, sent.size)

        // A legacy play whose resend is uncertain is not retried again.
        answer = { WriteResult.Uncertain(it, "TIMEOUT") }
        db.pendingPlayDao().insert(PendingPlay(serverId = "a", songId = "older", playedAt = 7))
        plays.migrateLegacy("a", 0)
        processor.run("a"); processor.run("a")
        assertEquals(2, sent.size)
        assertEquals(OutboxProcessor.UNCERTAIN, db.outboxDao().forServer("a").single().state)
        db.close()
    }

    @Test fun disablingScrobblingPausesWithoutRetryAndReplacementInvalidatesBothFormats() = runBlocking {
        val db = TestDatabases.inMemory(context); val a = server("a")
        db.serverDao().insertNew(a); db.serverDao().insertNew(server("b"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        var enabled = false; var calls = 0
        val plays = PlayReportOutbox(db, store, changes, { _, rev, _, _ -> calls++; WriteResult.Confirmed(rev) }, { enabled }, {})
        plays.enqueue("a", 0, "song", 1); plays.enqueue("b", 0, "song", 1)
        db.pendingPlayDao().insert(PendingPlay(serverId = "a", songId = "legacy", playedAt = 2))
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(plays))
        assertFalse(processor.run("a")); assertEquals(0, calls)
        assertEquals(OutboxProcessor.PENDING, db.outboxDao().forServer("a").single().state)
        assertFalse(db.serverMutationDao().updateAndInvalidate(a.copy(serverName = "renamed")))
        assertEquals(1, db.pendingPlayDao().getForServer("a").size)
        assertTrue(db.serverMutationDao().updateAndInvalidate(a.copy(username = "other")))
        assertTrue(db.outboxDao().forServer("a").isEmpty()); assertTrue(db.pendingPlayDao().getForServer("a").isEmpty())
        assertEquals(1, db.outboxDao().forServer("b").size)
        enabled = true; processor.run("b"); assertEquals(1, calls)
        db.close()
    }

    @Test fun submitCapturesOriginTimeAndRejectsAnObsoleteEpoch() = runTest {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
        val changes = ServerChangeCounter(backgroundScope); val store = OutboxStore(db, changes)
        val plays = PlayReportOutbox(db, store, changes, { _, rev, _, _ -> WriteResult.Confirmed(rev) }, { true }, {})
        var active = "a"; var now = 123L
        val submitter = DurablePlaySubmitter(plays, changes, { true }, { active }, { now }, this)
        val first = submitter.submit("song")!!
        active = "b"; now = 999
        first.join()
        assertEquals(123L, db.outboxDao().forServer("a").single().createdAt)
        assertTrue(db.outboxDao().forServer("b").isEmpty())
        active = "a"
        val stale = submitter.submit("stale")!!
        changes.beginPurge("a"); changes.endPurge("a")
        stale.join()
        assertEquals(1, db.outboxDao().forServer("a").size)
        db.close()
    }

    @Test fun aPlayAddedDuringAFlushIsDeliveredByTheFollowUpPass() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); var schedules = 0
        val store = OutboxStore(db, changes, onEnqueued = { schedules++ })
        val started = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>(); var calls = 0
        val plays = PlayReportOutbox(db, store, changes, { _, rev, _, _ ->
            calls++; if (calls == 1) { started.complete(Unit); release.await() }; WriteResult.Confirmed(rev)
        }, { true }, {})
        plays.enqueue("a", 0, "one", 1)
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(plays))
        val flush = async { processor.run("a") }; started.await()
        val enqueue = async { plays.enqueue("a", 0, "two", 2) }
        release.complete(Unit); flush.await(); assertTrue(enqueue.await())
        assertEquals(2, schedules)
        processor.run("a"); assertEquals(2, calls)
        assertTrue(db.outboxDao().forServer("a").isEmpty()); db.close()
    }
}
