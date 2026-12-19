package com.gesaracino.cithara.library.outbox

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.favorites.FavoriteIntentWriter
import com.gesaracino.cithara.library.radio.RadioOutbox
import com.gesaracino.cithara.library.radio.RadioRead
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Consumer
import kotlin.concurrent.thread

/**
 * OFA-001: a delivery held by a server that does not answer never delays a local commit of the same server. The
 * real store, processor, fence, radio outbox and like writer run over an in-memory database; only the handler (the
 * network) is a stand-in that waits on a barrier. Every operation must complete BEFORE the barrier is released.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class HeldDeliveryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val limitMs = 250L

    private class Held : OutboxHandler {
        override val kind = "held"
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        override suspend fun send(entry: OutboxEntry): WriteResult {
            started.complete(Unit); release.await(); return WriteResult.Confirmed(entry.revision)
        }
    }

    private fun scenario(purge: Boolean) = runBlocking {
        val db = TestDatabases.inMemory(context)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            db.serverDao().insertNew(OutboxTestSupport.server("A")); db.serverDao().insertNew(OutboxTestSupport.server("B"))
            val changes = ServerChangeCounter(scope)
            val store = OutboxStore(db, changes, OutboxTestSupport.io)
            val handler = Held()
            val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(handler))
            assertTrue(store.enqueue("A", changes.current("A"), "held", "held", "held", "x", 1) {})
            val delivery = scope.launch { processor.run("A") }
            withTimeout(20_000) { handler.started.await() }
            val t0 = System.nanoTime()
            val done = ConcurrentHashMap<String, CompletableDeferred<Long>>()
            fun op(name: String) = CompletableDeferred<Long>().also { done[name] = it }
            fun mark(d: CompletableDeferred<Long>) = d.complete((System.nanoTime() - t0) / 1_000_000)
            val epoch = changes.current("A")
            val names = if (purge) listOf("beginPurge+endPurge on A") else
                listOf("OutboxStore.enqueue on A", "RadioOutbox.create on A", "like persist on A", "commitIfCurrent on A")
            val marks = names.associateWith { op(it) }
            val control = op("control: OutboxStore.enqueue on B")
            if (purge) {
                scope.launch { changes.beginPurge("A"); changes.endPurge("A"); mark(marks.getValue(names[0])) }
            } else {
                scope.launch { store.enqueue("A", epoch, "other", "other", "other", "x", 2) {}; mark(marks.getValue(names[0])) }
                scope.launch {
                    RadioOutbox(db, changes, { RadioRead.Fresh(emptyList()) }, { _, _, _, _ -> error("unused") }, { false })
                        .create("A", epoch, "Station", "https://example.test/s", null)
                    mark(marks.getValue(names[1]))
                }
                FavoriteIntentWriter(db, changes, {}, scope, OutboxTestSupport.io, now = { 10 }, activeServer = { "A" })
                    .enqueue("A", epoch, "song1", null, null, true, null, Consumer { mark(marks.getValue(names[2])) })
                thread { changes.commitIfCurrent("A", epoch, Runnable {}); mark(marks.getValue(names[3])) }
            }
            scope.launch { store.enqueue("B", changes.current("B"), "ctl", "other", "ctl", "x", 3) {}; mark(control) }
            // Barrier: every operation completes while the delivery is still held.
            val elapsed = withTimeout(10_000) { marks.mapValues { it.value.await() } }
            val controlMs = withTimeout(10_000) { control.await() }
            assertFalse("the delivery must still be held", handler.release.isCompleted)
            elapsed.forEach { (name, ms) -> OutboxTestSupport.measure("held delivery op='$name' elapsedMs=$ms"); assertTrue("$name took ${ms}ms", ms <= limitMs) }
            assertTrue("control on B took ${controlMs}ms", controlMs <= limitMs)
            handler.release.complete(Unit)
            withTimeout(30_000) { delivery.join() }
        } finally { scope.cancelAndJoinBlocking(); db.close() }
    }

    @Test fun saveRadioLikeAndCacheCommitCompleteWhileADeliveryIsHeld() = scenario(false)
    @Test fun purgeCompletesWhileADeliveryIsHeld() = scenario(true)
}
