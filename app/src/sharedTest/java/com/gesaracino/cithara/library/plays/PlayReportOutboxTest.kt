package com.gesaracino.cithara.library.plays

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.WriteOperation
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

/** For a fake writer that counts reports: the check before each report is answered `ok` and is not counted. */
internal fun answeringTheCheck(
    report: suspend (server: String, revision: String, parameters: List<Pair<String, String>>) -> WriteResult,
): suspend (String, String, WriteOperation, List<Pair<String, String>>) -> WriteResult =
    { server, revision, operation, parameters ->
        if (operation == WriteOperation.SCROBBLE) report(server, revision, parameters) else WriteResult.Confirmed(revision)
    }

@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class PlayReportOutboxTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "play-report-test"
    private val hour = 3_600_000L
    @After fun cleanup() { context.deleteDatabase(name) }
    private fun server(id: String) = Server(id, id, "user", "secret", "https://example.test", 0, false, null)

    @Test fun repeatedPlaysSurviveRestartAndAreSentSeparatelyWithOriginalTimes() = runBlocking {
        var db = TestDatabases.buildProduction(context, name)
        db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
        var changes = ServerChangeCounter(); var store = OutboxStore(db, changes)
        val sent = mutableListOf<List<Pair<String, String>>>()
        fun handler() = PlayReportOutbox(db, store, changes, answeringTheCheck { server, revision, params ->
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

    @Test fun anUncertainReportIsNeverSentAgainAndKeepsItsOriginalTime() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val sent = mutableListOf<List<Pair<String, String>>>()
        var answer: (String) -> WriteResult = { WriteResult.Uncertain(it, "HTTP_502") }
        val plays = PlayReportOutbox(db, store, changes, answeringTheCheck { _, rev, params -> sent += params; answer(rev) }, { true }, {})
        plays.enqueue("a", 0, "song", 1_000)
        var now = 1_000L
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(plays), clock = { now })
        assertFalse(processor.run("a"))
        assertEquals(OutboxProcessor.UNCERTAIN, db.outboxDao().forServer("a").single().state)
        answer = { WriteResult.Confirmed(it) }
        repeat(3) { now += hour; assertFalse(processor.run("a")) }
        store.makeRetryDue("a", now); processor.run("a")
        assertEquals(1, sent.size)
        assertTrue(sent.single().contains("time" to "1000"))
        assertEquals(OutboxProcessor.UNCERTAIN, db.outboxDao().forServer("a").single().state)
        db.close()
    }

    @Test fun aPassAnnouncesNoWakeUpForAnUncertainPlayAndTheBackoffOfAWaitingOne() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        var answer: (String) -> WriteResult = { WriteResult.Uncertain(it, "HTTP_502") }
        val plays = PlayReportOutbox(db, store, changes, answeringTheCheck { _, rev, _ -> answer(rev) }, { true }, {})
        plays.enqueue("a", 0, "one", 1_000)
        var now = 2_000L
        val announced = mutableListOf<Long?>()
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(plays), clock = { now }, onHeldRetry = { announced += it })

        processor.run("a")
        assertEquals(listOf<Long?>(null), announced)

        answer = { WriteResult.Retryable(it, "HTTP_429") }
        plays.enqueue("a", 0, "two", 2_000)
        processor.run("a")
        val waiting = db.outboxDao().forServer("a").single { it.state == OutboxProcessor.RETRY }
        assertEquals(maxOf(waiting.nextAttemptAt, now + OutboxProcessor.MIN_WAKE_UP_DELAY_MILLIS), announced.last())
        db.close()
    }

    @Test fun anUncertainAnswerIsNeverReplayedHoweverLateThePassComes() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        var calls = 0
        val plays = PlayReportOutbox(db, store, changes, answeringTheCheck { _, rev, _ -> calls++; WriteResult.Uncertain(rev, "TIMEOUT") }, { true }, {})
        plays.enqueue("a", 0, "song", 100)
        var now = 100L
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(plays), clock = { now })
        processor.run("a"); assertEquals(1, calls)
        now += hour
        processor.run("a"); assertEquals(1, calls)
        assertEquals(OutboxProcessor.UNCERTAIN, db.outboxDao().forServer("a").single().state)
        now += hour * 10
        processor.run("a"); processor.run("a"); assertEquals(1, calls)
        db.close()
    }

    // ---- rows as each version saved them --------------------------------------------------------------------------

    /** A saved play: [retried] and [sent] are absent from the payload when null. */
    private data class SavedPlay(
        val state: String,
        val imported: Boolean = false,
        val retried: Boolean? = null,
        val sent: Boolean? = null,
        val nextAttemptAt: Long = 100,
    )

    /** Saves [saved] and runs passes over it for some hours; returns the reports sent and the row left, if any. */
    private suspend fun passesOver(saved: SavedPlay): Pair<List<List<Pair<String, String>>>, OutboxEntry?> {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val sent = mutableListOf<List<Pair<String, String>>>()
        val plays = PlayReportOutbox(db, store, changes, answeringTheCheck { _, rev, params -> sent += params; WriteResult.Confirmed(rev) }, { true }, {})
        val operation = if (saved.imported) "legacy-play:1" else "play:00000000-0000-0000-0000-000000000000"
        val payload = "{\"songId\":\"song\",\"playedAt\":100" +
            (saved.retried?.let { ",\"retried\":$it" } ?: "") + (saved.sent?.let { ",\"sent\":$it" } ?: "") + "}"
        db.outboxDao().put(OutboxEntry("a", operation, "revision", PlayReportOutbox.KIND, operation, payload, 100,
            saved.nextAttemptAt, 1, saved.state))
        var now = 100L
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(plays), clock = { now })
        repeat(4) { processor.run("a"); now += hour }
        val left = db.outboxDao().forServer("a").singleOrNull()
        db.close()
        return sent to left
    }

    private suspend fun assertSentOnce(saved: SavedPlay) {
        val (sent, left) = passesOver(saved)
        assertEquals(1, sent.size)
        assertTrue(sent.single().contains("id" to "song")); assertTrue(sent.single().contains("time" to "100"))
        assertNull(left)
    }

    private suspend fun assertNotSent(saved: SavedPlay, state: String = OutboxProcessor.UNCERTAIN) {
        val (sent, left) = passesOver(saved)
        assertEquals(0, sent.size)
        assertEquals(state, left?.state)
    }

    @Test fun aPendingPlayWithoutTheNoteIsSentOnce() = runBlocking {
        assertSentOnce(SavedPlay(OutboxProcessor.PENDING, retried = false))
    }

    @Test fun aPendingImportedPlayIsSentOnce() = runBlocking {
        assertSentOnce(SavedPlay(OutboxProcessor.PENDING, imported = true, retried = true))
    }

    @Test fun anImportedPlayWaitingForARetryIsSentOnce() = runBlocking {
        assertSentOnce(SavedPlay(OutboxProcessor.RETRY, imported = true, retried = true))
    }

    @Test fun aPlayWaitingForARetryThatWasNotYetUncertainIsSentOnce() = runBlocking {
        assertSentOnce(SavedPlay(OutboxProcessor.RETRY, retried = false))
    }

    @Test fun aPlayBeingSentWithoutTheNoteIsNotSentAgain() = runBlocking {
        assertNotSent(SavedPlay(OutboxProcessor.SENDING, retried = false))
    }

    @Test fun anImportedPlayBeingSentWithoutTheNoteIsNotSentAgain() = runBlocking {
        assertNotSent(SavedPlay(OutboxProcessor.SENDING, imported = true, retried = true))
    }

    @Test fun aPlayBeingSentAndMarkedSentIsNotSentAgain() = runBlocking {
        assertNotSent(SavedPlay(OutboxProcessor.SENDING, sent = true))
    }

    @Test fun aPlayBeingSentAndMarkedNotSentIsSentOnce() = runBlocking {
        assertSentOnce(SavedPlay(OutboxProcessor.SENDING, sent = false))
    }

    @Test fun aWaitingPlayMarkedSentIsNotSent() = runBlocking {
        assertNotSent(SavedPlay(OutboxProcessor.RETRY, sent = true))
    }

    @Test fun aPlayThatWaitedForItsRepeatIsNotSent() = runBlocking {
        assertNotSent(SavedPlay(OutboxProcessor.RETRY, retried = true, nextAttemptAt = 100 + hour))
        assertNotSent(SavedPlay(OutboxProcessor.PENDING, retried = true))
    }

    @Test fun aPlayThatWaitedForItsRepeatIsNotSentAfterAReconnectMadeItDue() = runBlocking {
        assertNotSent(SavedPlay(OutboxProcessor.RETRY, retried = true, nextAttemptAt = 100))
    }

    @Test fun anUncertainOrRefusedPlayStaysAsItIs() = runBlocking {
        assertNotSent(SavedPlay(OutboxProcessor.UNCERTAIN, retried = true))
        assertNotSent(SavedPlay(OutboxProcessor.UNCERTAIN, retried = false))
        assertNotSent(SavedPlay(OutboxProcessor.REFUSED, retried = false), OutboxProcessor.REFUSED)
    }

    @Test fun aPlayWaitingForSignInIsSentOnceAfterIt() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        var calls = 0
        var answer: (String) -> WriteResult = { WriteResult.AuthenticationRequired(it, "HTTP_401") }
        val plays = PlayReportOutbox(db, store, changes, answeringTheCheck { _, rev, _ -> calls++; answer(rev) }, { true }, {})
        plays.enqueue("a", 0, "song", 100)
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(plays), clock = { 100L })
        processor.run("a"); processor.run("a"); assertEquals(1, calls)
        answer = { WriteResult.Confirmed(it) }
        store.resumeAuthentication("a", 100L)
        processor.run("a"); processor.run("a")
        assertEquals(2, calls)
        assertTrue(db.outboxDao().forServer("a").isEmpty())
        db.close()
    }

    @Test fun theNoteSaysNotSentBeforeTheCheckAndSentBeforeTheReport() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val notes = mutableListOf<String>()
        val plays = PlayReportOutbox(db, store, changes, { server, revision, operation, _ ->
            val payload = db.outboxDao().forServer(server).single().payload
            notes += operation.path + " " + Regex("\"sent\":(\\w+)").find(payload)?.groupValues?.get(1)
            WriteResult.Confirmed(revision)
        }, { true }, {})
        plays.enqueue("a", 0, "song", 100)
        OutboxProcessor(db.outboxDao(), store, changes, listOf(plays)).run("a")
        assertEquals(listOf("ping false", "scrobble true"), notes)
        db.close()
    }

    @Test fun aLegacyReportIsImportedAsPendingAndSentOnce() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val sent = mutableListOf<List<Pair<String, String>>>()
        var answer: (String) -> WriteResult = { WriteResult.Confirmed(it) }
        val plays = PlayReportOutbox(db, store, changes, answeringTheCheck { _, rev, params -> sent += params; answer(rev) }, { true }, {})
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
        val plays = PlayReportOutbox(db, store, changes, answeringTheCheck { _, rev, _ -> calls++; WriteResult.Confirmed(rev) }, { enabled }, {})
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
        val plays = PlayReportOutbox(db, store, changes, answeringTheCheck { _, rev, _ -> WriteResult.Confirmed(rev) }, { true }, {})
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
        val plays = PlayReportOutbox(db, store, changes, answeringTheCheck { _, rev, _ ->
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
