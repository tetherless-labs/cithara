package com.gesaracino.cithara.library.outbox

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class OutboxProcessorTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = TestDatabases.inMemory(context)
    private val changes = ServerChangeCounter()
    private var wakes = 0
    private val store = OutboxStore(db, changes, onEnqueued = { wakes++ })
    private val calls = mutableListOf<String>()
    private var answer: (OutboxEntry) -> WriteResult = { WriteResult.Confirmed(it.revision) }
    private val handler = object : OutboxHandler {
        override val kind = "test"
        override suspend fun send(entry: OutboxEntry): WriteResult { calls += entry.operationId; return answer(entry) }
    }
    private var now = 1_000L
    private fun processor() = OutboxProcessor(db.outboxDao(), store, changes, listOf(handler), { now })
    private suspend fun add(id: String, key: String = id, kind: String = "test") {
        assertTrue(store.enqueue("a", changes.current("a"), id, kind, key, "payload", now++) {})
    }
    private suspend fun setup() { db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null)) }
    @After fun close() { db.close() }

    @Test fun startupRecoveryDrainsOrderedRowsAndIndependentKeys() = runBlocking {
        setup(); add("one", "same"); add("two", "same"); add("three")
        wakes = 0 // Simulate process death before scheduling; the startup pass reads Room.
        assertFalse(processor().run("a"))
        assertEquals(listOf("one", "two", "three"), calls)
        assertTrue(db.outboxDao().forServer("a").isEmpty())
    }

    @Test fun retryTimeSurvivesProcessorRestartAndOtherKeysProgress() = runBlocking {
        setup(); add("one", "same"); add("two", "same"); add("other")
        answer = { if (it.operationId == "one") WriteResult.Retryable(it.revision, "HTTP_429") else WriteResult.Confirmed(it.revision) }
        assertTrue(processor().run("a"))
        assertEquals(listOf("one", "other"), calls)
        val due = db.outboxDao().get("a", "one")!!.nextAttemptAt
        calls.clear(); assertTrue(processor().run("a")); assertTrue(calls.isEmpty())
        now = due; answer = { WriteResult.Confirmed(it.revision) }
        assertFalse(processor().run("a")); assertEquals(listOf("one", "two"), calls)
    }

    // OUX-1.06: rows in auth wait until the server's sign-in flag clears (or the process starts again),
    // not for a manual sign-in; the processor tells the flag when a write needs authentication.
    @Test fun authPausesUntilTheSignInFlagClearsAndSendingIsUncertain() = runBlocking {
        setup(); add("auth"); add("lost")
        val lost = db.outboxDao().get("a", "lost")!!
        db.outboxDao().updateDelivery("a", "lost", lost.revision, OutboxProcessor.SENDING, 0, now)
        answer = { WriteResult.AuthenticationRequired(it.revision, "SUBSONIC_40") }
        val refused = mutableListOf<String>()
        OutboxProcessor(db.outboxDao(), store, changes, listOf(handler), { now }, onAuthenticationRequired = { refused += it }).run("a")
        assertEquals(listOf("a"), refused)
        assertEquals(OutboxProcessor.AUTH, db.outboxDao().get("a", "auth")!!.state)
        assertEquals(OutboxProcessor.UNCERTAIN, db.outboxDao().get("a", "lost")!!.state)
        calls.clear(); processor().run("a"); assertTrue(calls.isEmpty())
        // The flag clears for the active server: its paused rows resume with no manual sign-in.
        OutboxAuthResume(kotlinx.coroutines.flow.flowOf("a"), { "a" }, { store.resumeAuthentication(it, now) }, {}).run()
        answer = { WriteResult.Confirmed(it.revision) }
        processor().run("a")
        assertEquals(listOf("auth"), calls)
        assertEquals(OutboxProcessor.UNCERTAIN, db.outboxDao().get("a", "lost")!!.state)
    }

    @Test fun localWifiUsesInProcessDeliveryEvenWithoutWorkerEligibility() = runBlocking {
        setup(); add("lan")
        runOutboxInProcess({ "a" }, { false }, processor())
        assertEquals(listOf("lan"), calls)
        assertNull(db.outboxDao().get("a", "lan"))
    }

    @Test fun insertionDuringActivePassRequestsAnotherWake() = runBlocking {
        setup(); add("first")
        val sent = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val slow = object : OutboxHandler {
            override val kind = "test"
            override suspend fun send(entry: OutboxEntry): WriteResult {
                sent.complete(Unit); release.await(); return WriteResult.Confirmed(entry.revision)
            }
        }
        val p = OutboxProcessor(db.outboxDao(), store, changes, listOf(slow), { now })
        val run = async(Dispatchers.IO) { p.run("a") }
        sent.await()
        val insert = async(Dispatchers.IO) { add("late") }
        release.complete(Unit)
        run.await(); insert.await()
        assertEquals(2, wakes)
        assertNotNull(db.outboxDao().get("a", "late"))
        processor().run("a")
        assertNull(db.outboxDao().get("a", "late"))
    }

    @Test fun unknownKindDoesNotSpinOrDisappear() = runBlocking {
        setup(); add("future", kind = "future")
        assertFalse(processor().run("a")); assertNotNull(db.outboxDao().get("a", "future"))
    }
}
