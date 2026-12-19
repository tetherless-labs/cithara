package com.gesaracino.cithara.library.outbox

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

/** Claim, send and commit of the generic outbox: purge, replacement, discard, authentication change, timeout. */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class OutboxClaimCommitTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = TestDatabases.inMemory(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val changes = ServerChangeCounter(scope)
    private val store = OutboxStore(db, changes, OutboxTestSupport.io)
    private var now = 1_000L
    @After fun close() { scope.cancelAndJoinBlocking(); db.close() }

    /** A handler whose send (or reconcile) waits on a barrier, and records what the processor did with it. */
    private class Gate(override val kind: String = "gate") : OutboxHandler {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var answer: (OutboxEntry) -> WriteResult? = { WriteResult.Confirmed(it.revision) }
        val confirmed = mutableListOf<String>()
        val replaced = mutableListOf<String>()
        val sends = AtomicInteger()
        val reconciles = AtomicInteger()
        var recordedAfterRelease = 0
        var reconciling = false
        override suspend fun send(entry: OutboxEntry): WriteResult {
            sends.incrementAndGet(); started.complete(Unit); release.await()
            OutboxDelivery.recordIfCurrent(entry.serverId) { recordedAfterRelease++ }
            return answer(entry)!!
        }
        override suspend fun reconcile(entry: OutboxEntry): WriteResult? {
            reconciles.incrementAndGet(); started.complete(Unit); release.await(); return answer(entry)
        }
        override suspend fun confirmed(entry: OutboxEntry) { confirmed += entry.revision }
        override suspend fun confirmedAfterReplacement(entry: OutboxEntry) { replaced += entry.revision }
    }

    private suspend fun setup() = db.serverDao().insertNew(OutboxTestSupport.server("A"))
    private suspend fun add(id: String, payload: String = "p") =
        assertTrue(store.enqueue("A", changes.current("A"), id, "gate", id, payload, now++) {})
    private fun processor(h: OutboxHandler, auth: (String) -> Unit = {}, timeout: Long = 110_000L) =
        OutboxProcessor(db.outboxDao(), store, changes, listOf(h), { now }, timeout, auth)

    private suspend fun held(h: Gate, p: OutboxProcessor): Job {
        val run = scope.launch { p.run("A") }
        withTimeout(20_000) { h.started.await() }
        return run
    }

    @Test fun theRowIsSendingWhileHeldAndDiscardIsRefused() = runBlocking {
        setup(); add("one"); val h = Gate(); val run = held(h, processor(h))
        val row = db.outboxDao().get("A", "one")!!
        assertEquals(OutboxProcessor.SENDING, row.state)
        assertFalse(store.discard("A", changes.current("A"), "one", row.revision, "gate"))
        h.release.complete(Unit); run.join()
        assertNull(db.outboxDao().get("A", "one"))
    }

    @Test fun purgeCompletesWhileHeldAndALateAnswerWritesNothing() = runBlocking {
        setup(); add("one"); val h = Gate(); val run = held(h, processor(h))
        changes.beginPurge("A")
        db.serverMutationDao().deleteAndInvalidate(OutboxTestSupport.server("A"))
        changes.endPurge("A")
        assertFalse(h.release.isCompleted)
        h.release.complete(Unit); withTimeout(20_000) { run.join() }
        assertTrue(db.outboxDao().forServer("A").isEmpty())
        assertTrue("no projection", h.confirmed.isEmpty()); assertEquals("no capability record", 0, h.recordedAfterRelease)
    }

    @Test fun aReplacedRowKeepsItsNewerRevisionAndIsSentNext() = runBlocking {
        setup(); add("one", "old"); val h = Gate(); val run = held(h, processor(h))
        val old = db.outboxDao().get("A", "one")!!
        add("one", "new")
        val newer = db.outboxDao().get("A", "one")!!
        assertNotEquals(old.revision, newer.revision)
        h.release.complete(Unit); run.join()
        val after = db.outboxDao().get("A", "one")!!
        assertEquals(newer.revision, after.revision); assertEquals(OutboxProcessor.PENDING, after.state); assertEquals("new", after.payload)
        assertTrue("old revision's projection not applied", h.confirmed.isEmpty())
        assertEquals("the hook records the confirmed effect", listOf(old.revision), h.replaced)
        processor(h).run("A")
        assertNull(db.outboxDao().get("A", "one")); assertEquals(listOf(newer.revision), h.confirmed)
    }

    @Test fun discardOfARowBeingReconciledIsRefusedAndAnUnresolvedReconcileRestoresUncertain() = runBlocking {
        setup(); add("one")
        val r = db.outboxDao().get("A", "one")!!
        db.outboxDao().updateDelivery("A", "one", r.revision, OutboxProcessor.UNCERTAIN, 0, now)
        val h = Gate(); h.answer = { null }
        val run = held(h, processor(h))
        assertEquals(OutboxProcessor.SENDING, db.outboxDao().get("A", "one")!!.state)
        assertFalse(store.discard("A", changes.current("A"), "one", r.revision, "gate"))
        h.release.complete(Unit); run.join()
        assertEquals(OutboxProcessor.UNCERTAIN, db.outboxDao().get("A", "one")!!.state)
        assertEquals(0, h.sends.get()); assertEquals(1, h.reconciles.get())
        assertTrue(store.discard("A", changes.current("A"), "one", r.revision, "gate"))
    }

    @Test fun anAuthenticationAnswerFromReplacedCredentialsLeavesThePendingRowAndRaisesNoSignIn() = runBlocking {
        setup(); add("one"); val h = Gate(); h.answer = { WriteResult.AuthenticationRequired(it.revision, "SUBSONIC_40") }
        val signals = mutableListOf<String>()
        val run = held(h, processor(h, { signals += it }))
        db.serverDao().update(db.serverDao().getById("A").copy(password = "new-secret"))
        h.release.complete(Unit); run.join()
        val row = db.outboxDao().get("A", "one")!!
        assertEquals(OutboxProcessor.PENDING, row.state); assertTrue(row.nextAttemptAt <= now); assertTrue(signals.isEmpty())
    }

    @Test fun anAuthenticationAnswerWithUnchangedCredentialsPausesTheRowAndRaisesSignIn() = runBlocking {
        setup(); add("one"); val h = Gate(); h.answer = { WriteResult.AuthenticationRequired(it.revision, "SUBSONIC_40") }
        val signals = mutableListOf<String>()
        val run = held(h, processor(h, { signals += it })); h.release.complete(Unit); run.join()
        assertEquals(OutboxProcessor.AUTH, db.outboxDao().get("A", "one")!!.state); assertEquals(listOf("A"), signals)
    }

    @Test fun aTimeoutMakesTheRowUncertainAndALateAnswerChangesNothing() = runBlocking {
        setup(); add("one")
        var late = false
        val h = object : OutboxHandler {
            override val kind = "gate"
            val never = CompletableDeferred<Unit>()
            override suspend fun send(entry: OutboxEntry): WriteResult { never.await(); late = true; return WriteResult.Confirmed(entry.revision) }
            override suspend fun confirmed(entry: OutboxEntry) { fail("late answer applied") }
        }
        processor(h, timeout = 100).run("A")
        assertEquals(OutboxProcessor.UNCERTAIN, db.outboxDao().get("A", "one")!!.state)
        h.never.complete(Unit); yield()
        assertFalse(late); assertEquals(OutboxProcessor.UNCERTAIN, db.outboxDao().get("A", "one")!!.state)
    }

    @Test fun aRowFoundSendingAtPassStartBecomesUncertainAndIsNotResent() = runBlocking {
        setup(); add("one")
        val r = db.outboxDao().get("A", "one")!!
        db.outboxDao().updateDelivery("A", "one", r.revision, OutboxProcessor.SENDING, 0, now)
        val h = Gate(); h.answer = { null }; h.release.complete(Unit)
        processor(h).run("A")
        assertEquals(OutboxProcessor.UNCERTAIN, db.outboxDao().get("A", "one")!!.state); assertEquals(0, h.sends.get())
    }

    @Test fun aPausedHandlerIsNotClaimed() = runBlocking {
        setup(); add("one")
        val h = object : OutboxHandler {
            override val kind = "gate"
            override fun isReady() = false
            override suspend fun send(entry: OutboxEntry): WriteResult { fail("sent while paused"); throw AssertionError() }
        }
        processor(h).run("A")
        assertEquals(OutboxProcessor.PENDING, db.outboxDao().get("A", "one")!!.state)
    }

    @Test fun replacementDiscardAndCancellationOfThePassLoseAndDuplicateNothing() = runBlocking {
        setup(); add("one", "old"); val h = Gate(); val run = held(h, processor(h))
        val old = db.outboxDao().get("A", "one")!!
        add("one", "new")
        val newer = db.outboxDao().get("A", "one")!!
        assertFalse("the claimed revision is gone, its discard changes nothing", store.discard("A", changes.current("A"), "one", old.revision, "gate"))
        run.cancelAndJoin()                       // the pass dies mid-send: no answer is applied
        assertEquals(newer.revision, db.outboxDao().get("A", "one")!!.revision)
        assertEquals(OutboxProcessor.PENDING, db.outboxDao().get("A", "one")!!.state)
        assertTrue(h.confirmed.isEmpty() && h.replaced.isEmpty())
        h.release.complete(Unit)
        processor(h).run("A")
        assertEquals("the old revision once, the new one once", 2, h.sends.get()); assertEquals(listOf(newer.revision), h.confirmed)
        assertNull(db.outboxDao().get("A", "one"))
    }

    @Test fun aDiscardOfTheReplacementWhileTheOldRevisionIsInFlightLeavesNoRowAndNoDuplicate() = runBlocking {
        setup(); add("one", "old"); val h = Gate(); val run = held(h, processor(h))
        add("one", "new")
        val newer = db.outboxDao().get("A", "one")!!
        assertTrue(store.discard("A", changes.current("A"), "one", newer.revision, "gate"))
        h.release.complete(Unit); withTimeout(20_000) { run.join() }
        assertNull(db.outboxDao().get("A", "one")); assertEquals(1, h.sends.get())
        processor(h).run("A"); assertEquals(1, h.sends.get())
    }

    @Test fun aCancelledPassLeavesTheClaimedRowSendingAndTheNextPassReconcilesInsteadOfResending() = runBlocking {
        setup(); add("one"); val h = Gate(); h.answer = { null }; val run = held(h, processor(h))
        run.cancelAndJoin()
        assertEquals(OutboxProcessor.SENDING, db.outboxDao().get("A", "one")!!.state)
        h.release.complete(Unit); processor(h).run("A")
        assertEquals(1, h.sends.get()); assertEquals(1, h.reconciles.get())
        assertEquals(OutboxProcessor.UNCERTAIN, db.outboxDao().get("A", "one")!!.state)
    }
}
