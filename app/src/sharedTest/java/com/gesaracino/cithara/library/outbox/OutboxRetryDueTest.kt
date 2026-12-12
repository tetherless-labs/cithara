package com.gesaracino.cithara.library.outbox

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.plays.PlayReportOutbox
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Rows backed off after a failure become due when the server is reachable again (OUX-3.06). */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class OutboxRetryDueTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = TestDatabases.inMemory(context)
    private val changes = ServerChangeCounter()
    private val store = OutboxStore(db, changes)
    private val sent = mutableListOf<String>()
    private val writer = object : OutboxHandler {
        override val kind = "test"
        override suspend fun send(entry: OutboxEntry): WriteResult { sent += entry.operationId; return WriteResult.Confirmed(entry.revision) }
    }
    private var now = 1_000L
    private fun processor() = OutboxProcessor(db.outboxDao(), store, changes, listOf(writer), { now })

    private suspend fun server(id: String) {
        db.serverDao().insertNew(Server(id, id, "user", "secret", "https://$id.example.test", 0, false, null))
    }

    private suspend fun add(serverId: String, id: String, key: String = id) {
        assertTrue(store.enqueue(serverId, changes.current(serverId), id, "test", key, "payload", now++) {})
    }

    private suspend fun setState(serverId: String, id: String, state: String, nextAttemptAt: Long) {
        val row = db.outboxDao().get(serverId, id)!!
        db.outboxDao().updateDelivery(serverId, id, row.revision, state, row.attempts + 1, nextAttemptAt)
    }

    @After fun close() { db.close() }

    @Test fun aRetryRowDueInFifteenMinutesBecomesDueAndIsSent() = runBlocking {
        server("a"); add("a", "rate")
        setState("a", "rate", OutboxProcessor.RETRY, now + 15 * 60_000L)
        processor().run("a")
        assertEquals("backed off: not sent yet", emptyList<String>(), sent)

        assertEquals(1, store.makeRetryDue("a", now))

        val row = db.outboxDao().get("a", "rate")!!
        assertEquals(OutboxProcessor.RETRY, row.state)
        assertEquals(now, row.nextAttemptAt)
        processor().run("a")
        assertEquals(listOf("rate"), sent)
    }

    @Test fun otherServersAndOtherStatesAreNotTouched() = runBlocking {
        val later = now + 15 * 60_000L
        server("a"); server("b")
        add("a", "pending"); add("a", "auth"); add("a", "review"); add("b", "theirs")
        setState("a", "auth", OutboxProcessor.AUTH, later)
        setState("a", "review", "review", later)
        setState("b", "theirs", OutboxProcessor.RETRY, later)
        val pendingBefore = db.outboxDao().get("a", "pending")!!

        assertEquals(0, store.makeRetryDue("a", now))

        assertEquals(later, db.outboxDao().get("b", "theirs")!!.nextAttemptAt)
        assertEquals(later, db.outboxDao().get("a", "auth")!!.nextAttemptAt)
        assertEquals(later, db.outboxDao().get("a", "review")!!.nextAttemptAt)
        assertEquals(pendingBefore, db.outboxDao().get("a", "pending"))
    }

    @Test fun rowsOfOneKeyStayInOrderAfterTheyAreMadeDue() = runBlocking {
        val later = now + 15 * 60_000L
        server("a"); add("a", "first", key = "k"); add("a", "second", key = "k")
        setState("a", "first", OutboxProcessor.RETRY, later)

        store.makeRetryDue("a", now)
        processor().run("a")

        assertEquals(listOf("first", "second"), sent)
    }

    @Test fun theHeldRetryOfAnUncertainPlayKeepsItsTimeWhileOtherRetriesBecomeDue() = runBlocking {
        server("a")
        val held = now
        assertTrue(store.enqueue("a", changes.current("a"), "held", PlayReportOutbox.KIND, "held", "payload", now++) {})
        assertTrue(store.enqueue("a", changes.current("a"), "gateway", PlayReportOutbox.KIND, "gateway", "payload", now++) {})
        add("a", "rate")
        val heldTime = held + PlayReportOutbox.RETRY_DELAY_MILLIS
        setState("a", "held", OutboxProcessor.RETRY, heldTime)
        setState("a", "gateway", OutboxProcessor.RETRY, now + 60_000L)
        setState("a", "rate", OutboxProcessor.RETRY, now + 60_000L)

        assertEquals(2, store.makeRetryDue("a", now))

        assertEquals(heldTime, db.outboxDao().get("a", "held")!!.nextAttemptAt)
        assertEquals(now, db.outboxDao().get("a", "gateway")!!.nextAttemptAt)
        assertEquals(now, db.outboxDao().get("a", "rate")!!.nextAttemptAt)
    }

    @Test fun anUncertainPlayIsNotSentBeforeItsHourEvenAfterAReconnectAndIsSentOnceAfterwards() = runBlocking {
        server("a")
        val written = mutableListOf<String>()
        var answer: (String) -> WriteResult = { WriteResult.Uncertain(it, "HTTP_500") }
        val plays = PlayReportOutbox(db, store, changes, { _, rev, _, _ -> written += rev; answer(rev) }, { true }, {})
        assertTrue(plays.enqueue("a", changes.current("a"), "song", 1_000))
        val created = db.outboxDao().forServer("a").single().createdAt
        now = created
        val playProcessor = OutboxProcessor(db.outboxDao(), store, changes, listOf(plays), { now })
        assertTrue(playProcessor.run("a"))
        assertEquals(1, written.size)
        assertEquals(created + PlayReportOutbox.RETRY_DELAY_MILLIS, db.outboxDao().forServer("a").single().nextAttemptAt)

        now = created + 150_000L
        assertEquals(0, store.makeRetryDue("a", now))
        playProcessor.run("a")
        assertEquals("held until the hour", 1, written.size)

        answer = { WriteResult.Confirmed(it) }
        now = created + PlayReportOutbox.RETRY_DELAY_MILLIS
        playProcessor.run("a"); playProcessor.run("a")
        assertEquals(2, written.size)
        assertTrue(db.outboxDao().forServer("a").isEmpty())
    }

    // COR-34 (P3-B-01): one wake-up at the earliest backed-off row of the active server, with a limit.
    private var failedSends = 0
    private val failing = object : OutboxHandler {
        override val kind = "test"
        override suspend fun send(entry: OutboxEntry): WriteResult { failedSends++; return WriteResult.Retryable(entry.revision, "HTTP_502") }
    }
    private val failingPlays = object : OutboxHandler {
        override val kind = PlayReportOutbox.KIND
        override suspend fun send(entry: OutboxEntry): WriteResult { failedSends++; return WriteResult.Retryable(entry.revision, "HTTP_502") }
    }

    private suspend fun announcedAfterAPass(serverId: String): List<Long?> {
        val announced = mutableListOf<Long?>()
        OutboxProcessor(db.outboxDao(), store, changes, listOf(failing), { now }, onHeldRetry = { announced += it }).run(serverId)
        return announced
    }

    @Test fun aPassThatLeavesARetryRowAnnouncesItsTimeAndAPassWithoutOneAnnouncesNothing() = runBlocking {
        server("a"); add("a", "rate")
        now = 5_000L
        val first = announcedAfterAPass("a")
        // The first failure backs the row off by 30 s.
        assertEquals(listOf<Long?>(5_000L + 30_000L), first)

        val row = db.outboxDao().get("a", "rate")!!
        db.outboxDao().acknowledge("a", "rate", row.revision)
        assertEquals(listOf<Long?>(null), announcedAfterAPass("a"))
    }

    @Test fun theWakeUpIsTheEarliestTimeOfTheActiveServerOnly() = runBlocking {
        server("a"); server("b")
        add("a", "late"); add("a", "soon"); add("b", "theirs")
        setState("a", "late", OutboxProcessor.RETRY, now + 600_000L)
        setState("a", "soon", OutboxProcessor.RETRY, now + 45_000L)
        setState("b", "theirs", OutboxProcessor.RETRY, now + 1_000L)

        val wake = db.outboxDao().earliestRetryWakeUp("a", PlayReportOutbox.KIND, PlayReportOutbox.RETRY_DELAY_MILLIS,
            OutboxProcessor.WAKE_UP_MAX_ATTEMPTS, now)

        assertEquals(now + 45_000L, wake)
        assertEquals(now + 1_000L, db.outboxDao().earliestRetryWakeUp("b", PlayReportOutbox.KIND, PlayReportOutbox.RETRY_DELAY_MILLIS,
            OutboxProcessor.WAKE_UP_MAX_ATTEMPTS, now))
    }

    @Test fun rowsThatUsedUpTheirAttemptsAreNotWokenButAHeldPlayStillIs() = runBlocking {
        server("a")
        val dao = db.outboxDao()
        add("a", "tired"); add("a", "fresh")
        val tired = dao.get("a", "tired")!!
        val fresh = dao.get("a", "fresh")!!
        dao.updateDelivery("a", "tired", tired.revision, OutboxProcessor.RETRY, OutboxProcessor.WAKE_UP_MAX_ATTEMPTS, now + 1_000L)
        dao.updateDelivery("a", "fresh", fresh.revision, OutboxProcessor.RETRY, OutboxProcessor.WAKE_UP_MAX_ATTEMPTS - 1, now + 90_000L)

        fun wake() = runBlocking {
            dao.earliestRetryWakeUp("a", PlayReportOutbox.KIND, PlayReportOutbox.RETRY_DELAY_MILLIS, OutboxProcessor.WAKE_UP_MAX_ATTEMPTS, now)
        }
        assertEquals("the tired row waits for a reconnect, an app start or Try again", now + 90_000L, wake())

        dao.updateDelivery("a", "fresh", fresh.revision, OutboxProcessor.RETRY, OutboxProcessor.WAKE_UP_MAX_ATTEMPTS, now + 90_000L)
        assertEquals(null, wake())

        // The one-hour hold of an uncertain play is woken whatever its attempts.
        val created = now
        assertTrue(store.enqueue("a", changes.current("a"), "held", PlayReportOutbox.KIND, "held", "payload", created) {})
        val held = dao.get("a", "held")!!
        dao.updateDelivery("a", "held", held.revision, OutboxProcessor.RETRY, 20, held.createdAt + PlayReportOutbox.RETRY_DELAY_MILLIS)
        assertEquals(held.createdAt + PlayReportOutbox.RETRY_DELAY_MILLIS, wake())

        // A row already due is not counted.
        now = held.createdAt + PlayReportOutbox.RETRY_DELAY_MILLIS
        assertEquals(null, wake())
    }

    // COR-42 (P3-I2-E-01): no wake-up is armed closer than the minimum, except the exact one-hour hold.
    @Test fun aWakeUpIsNeverCloserThanTheMinimumExceptTheExactHour() = runBlocking {
        server("a")
        add("a", "soon")
        now = 100_000L
        setState("a", "soon", OutboxProcessor.RETRY, now + 1_000L)
        val announced = mutableListOf<Long?>()
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(failing), { now }, onHeldRetry = { announced += it })

        processor.announceWakeUp("a")
        assertEquals("a row due in 1 s is woken no sooner than the minimum", listOf<Long?>(now + OutboxProcessor.MIN_WAKE_UP_DELAY_MILLIS), announced)

        // The one-hour hold of an uncertain play still fires at its time, even when that is a few seconds away.
        assertTrue(store.enqueue("a", changes.current("a"), "held", PlayReportOutbox.KIND, "held", "payload", 10L) {})
        val held = db.outboxDao().get("a", "held")!!
        now = held.createdAt + PlayReportOutbox.RETRY_DELAY_MILLIS - 5_000L
        db.outboxDao().updateDelivery("a", "held", held.revision, OutboxProcessor.RETRY, 1, held.createdAt + PlayReportOutbox.RETRY_DELAY_MILLIS)
        db.outboxDao().updateDelivery("a", "soon", db.outboxDao().get("a", "soon")!!.revision, OutboxProcessor.RETRY, OutboxProcessor.WAKE_UP_MAX_ATTEMPTS, now + 600_000L)
        announced.clear()
        processor.announceWakeUp("a")
        assertEquals(listOf<Long?>(held.createdAt + PlayReportOutbox.RETRY_DELAY_MILLIS), announced)
    }

    // COR-42 (P3-I2-E-02): a wake-up the server did not answer sends nothing, counts the attempt and follows the backoff.
    @Test fun aSilentWakeUpMovesDueRowsOnAndEndsAtTheAttemptCap() = runBlocking {
        server("a"); add("a", "rate")
        val dao = db.outboxDao()
        val announced = mutableListOf<Long?>()
        val processor = OutboxProcessor(dao, store, changes, listOf(failing), { now }, onHeldRetry = { announced += it })
        processor.run("a")
        announced.clear()

        var wakeUps = 0
        while (true) {
            val next = dao.get("a", "rate")!!.nextAttemptAt
            if (dao.get("a", "rate")!!.attempts >= OutboxProcessor.WAKE_UP_MAX_ATTEMPTS) break
            now = next
            processor.postponeUnanswered("a")
            wakeUps++
            assertTrue("bounded", wakeUps < 20)
            val after = dao.get("a", "rate")!!
            assertTrue("the next time is in the future", after.nextAttemptAt > now)
            if (after.attempts < OutboxProcessor.WAKE_UP_MAX_ATTEMPTS) {
                assertEquals(listOf<Long?>(after.nextAttemptAt.coerceAtLeast(now + OutboxProcessor.MIN_WAKE_UP_DELAY_MILLIS)), announced.takeLast(1))
            }
        }

        assertEquals(7, wakeUps)
        assertEquals("nothing was sent", 1, failedSends)
        assertEquals("at the cap nothing is announced", null, announced.last())
    }

    @Test fun aSilentWakeUpLeavesTheHeldPlayForTheNextWakeUp() = runBlocking {
        server("a")
        assertTrue(store.enqueue("a", changes.current("a"), "held", PlayReportOutbox.KIND, "held", "payload", 10L) {})
        val held = db.outboxDao().get("a", "held")!!
        val hour = held.createdAt + PlayReportOutbox.RETRY_DELAY_MILLIS
        db.outboxDao().updateDelivery("a", "held", held.revision, OutboxProcessor.RETRY, 1, hour)
        now = hour
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(failingPlays), { now })

        processor.postponeUnanswered("a")

        assertEquals(hour, db.outboxDao().get("a", "held")!!.nextAttemptAt)
        assertEquals(1, db.outboxDao().get("a", "held")!!.attempts)
    }

    // COR-34 (P3-B-02): an edit that only changes http to https keeps the queued changes (the repository decides before any purge).
    @Test fun anEditOfOnlyTheSchemeKeepsTheQueuedChangesAndAnotherUserOrHostIsDecidedAsBefore() = runBlocking {
        server("a"); add("a", "rate")
        val saved = db.serverDao().getById("a")
        val schemeOnly = saved.copy(address = saved.address.replace("https://", "http://"))

        com.gesaracino.cithara.repository.ServerRepository.UpdateThreadSafe(db.serverDao(), schemeOnly).run()

        assertEquals("http://a.example.test", db.serverDao().getById("a").address)
        assertEquals(1, db.outboxDao().forServer("a").size)
        // The purge path itself (another account) is covered by the DAO tests: it still deletes the rows.
        assertTrue(db.serverMutationDao().updateAndInvalidate(schemeOnly.copy(username = "other")))
        assertEquals(0, db.outboxDao().forServer("a").size)
    }

    @Test fun nothingIsChangedWhenTheServerEpochMoved() = runBlocking {
        val later = now + 15 * 60_000L
        server("a"); add("a", "rate")
        setState("a", "rate", OutboxProcessor.RETRY, later)
        // A purge holds the fence: the update must not run inside it.
        changes.beginPurge("a")
        try { assertEquals(0, store.makeRetryDue("a", now)) } finally { changes.endPurge("a") }

        assertEquals(later, db.outboxDao().get("a", "rate")!!.nextAttemptAt)
    }
}
