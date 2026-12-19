package com.gesaracino.cithara.library.outbox

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.favorites.FavoriteIntentWriter
import com.gesaracino.cithara.library.favorites.FavoriteSaveResult
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.util.FavoriteRegistry
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.function.Consumer

/** A save is durable as soon as its call returns, with or without a delivery in flight, and a failed save leaves nothing. */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class LossWindowTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = TestDatabases.inMemory(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val changes = ServerChangeCounter(scope)
    private val store = OutboxStore(db, changes, OutboxTestSupport.io)
    @After fun clear() { FavoriteRegistry.clear(); scope.cancelAndJoinBlocking(); db.close() }

    private class Held : OutboxHandler {
        override val kind = "held"
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        override suspend fun send(entry: OutboxEntry): WriteResult { started.complete(Unit); release.await(); return WriteResult.Confirmed(entry.revision) }
    }

    private suspend fun hold(): Pair<Held, Job> {
        db.serverDao().insertNew(OutboxTestSupport.server("A"))
        val handler = Held()
        assertTrue(store.enqueue("A", changes.current("A"), "held", "held", "held", "x", 1) {})
        val delivery = scope.launch { OutboxProcessor(db.outboxDao(), store, changes, listOf(handler)).run("A") }
        withTimeout(20_000) { handler.started.await() }
        return handler to delivery
    }

    @Test fun anOutboxSaveIsInRoomWhenItsCallReturnsWhileADeliveryIsHeld() = runBlocking {
        val (handler, delivery) = hold()
        assertTrue(store.enqueue("A", changes.current("A"), "rate:1", "other", "rate:1", "5", 2) {})
        assertNotNull("durable before the held delivery is released", db.outboxDao().get("A", "rate:1"))
        assertFalse(handler.release.isCompleted)
        handler.release.complete(Unit); withTimeout(20_000) { delivery.join() }
    }

    @Test fun aLikeIsInRoomWhenItsCallbackReportsSavedWhileADeliveryIsHeld() = runBlocking {
        val (handler, delivery) = hold()
        val writer = FavoriteIntentWriter(db, changes, {}, scope, OutboxTestSupport.io, now = { 10 }, activeServer = { "A" })
        val record = FavoriteRegistry.set(FavoriteRegistry.Kind.SONG, "song1", true)
        val result = CompletableDeferred<FavoriteSaveResult>()
        writer.enqueue("A", changes.current("A"), "song1", null, null, true, record, Consumer { result.complete(it) })
        assertTrue(withTimeout(10_000) { result.await() }.saved)
        assertEquals(1, db.favoriteDao().getForServer("A").size)
        assertTrue(FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, "song1", false))
        handler.release.complete(Unit); withTimeout(20_000) { delivery.join() }
    }

    @Test fun aSaveCancelledBeforeItRunsLeavesNothing() = runBlocking {
        db.serverDao().insertNew(OutboxTestSupport.server("A"))
        val job = scope.launch(start = CoroutineStart.LAZY) { store.enqueue("A", changes.current("A"), "never", "other", "never", "x", 1) {} }
        job.cancel(); job.join()
        assertTrue(job.isCancelled)
        assertNull(db.outboxDao().get("A", "never"))
    }

    @Test fun aSaveCancelledWhileWaitingForTheFenceLeavesNothingAndReportsNoSuccess() = runBlocking {
        db.serverDao().insertNew(OutboxTestSupport.server("A"))
        val inside = CompletableDeferred<Unit>(); val leave = CompletableDeferred<Unit>()
        val epoch = changes.current("A")
        val holder = scope.launch { changes.commitIfCurrentSuspending("A", epoch) { inside.complete(Unit); leave.await() } }
        inside.await()
        var saved: Boolean? = null
        val waiting = scope.launch { saved = store.enqueue("A", epoch, "late", "other", "late", "x", 2) {} }
        waiting.cancel(); waiting.join()
        leave.complete(Unit); holder.join()
        assertTrue(waiting.isCancelled); assertNull("no success was reported", saved)
        assertNull(db.outboxDao().get("A", "late"))
    }

    @Test fun anEnqueueWhoseServerRowIsGoneReturnsFalseAndWritesNothing() = runBlocking {
        assertFalse(store.enqueue("gone", changes.current("gone"), "op", "other", "op", "x", 1) {})
        assertNull(db.outboxDao().get("gone", "op"))
    }

    @Test fun anEnqueueWhoseProjectionThrowsWritesNothingNotEvenTheProjection() = runBlocking {
        db.serverDao().insertNew(OutboxTestSupport.server("A"))
        val failure = runCatching {
            store.enqueue("A", changes.current("A"), "op", "other", "op", "x", 1) {
                db.outboxDao().put(OutboxEntry("A", "projection", "r", "other", "projection", "x", 1, 1, 0, "pending"))
                error("boom")
            }
        }
        assertTrue("the failure reaches the caller", failure.isFailure || failure.getOrNull() == false)
        assertNull(db.outboxDao().get("A", "op")); assertNull("rolled back", db.outboxDao().get("A", "projection"))
    }

    @Test fun aLikeWhoseServerRowIsGoneWithdrawsItsOptimisticRecordAndReportsFalse() = runBlocking {
        val writer = FavoriteIntentWriter(db, changes, {}, scope, OutboxTestSupport.io, now = { 10 }, activeServer = { "A" })
        val record = FavoriteRegistry.set(FavoriteRegistry.Kind.SONG, "song1", true)
        val result = CompletableDeferred<FavoriteSaveResult>()
        writer.enqueue("A", changes.current("A"), "song1", null, null, true, record, Consumer { result.complete(it) })
        assertFalse(withTimeout(10_000) { result.await() }.saved)
        assertFalse("withdrawn", FavoriteRegistry.resolve(FavoriteRegistry.Kind.SONG, "song1", false))
        assertTrue(db.favoriteDao().getForServer("A").isEmpty())
    }
}
