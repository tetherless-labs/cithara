package com.gesaracino.cithara.library.queue

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class QueueSnapshotOutboxTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "queue-snapshot-test"
    @After fun cleanup() { context.deleteDatabase(name) }
    private fun server(id: String) = Server(id, id, "user", "secret", "https://example.test", 0, false, null)
    private fun snap(id: String, changed: String? = null) = QueueSnapshot(listOf(id, id), id, 100, changed)
    private val empty = QueueSnapshot(emptyList(), null, null)

    @Test fun latestSnapshotSurvivesRestartAndKeepsServerPartitions() = runBlocking {
        var db = TestDatabases.buildProduction(context, name)
        db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
        var changes = ServerChangeCounter(); var store = OutboxStore(db, changes)
        var remote = empty; var writes = 0
        fun handler() = QueueSnapshotOutbox(db, changes, { QueueRead.Fresh(remote) }, { _, revision, operation, params ->
            assertEquals(WriteOperation.SAVE_PLAY_QUEUE, operation)
            assertEquals(listOf("latest", "latest"), params.filter { it.first == "id" }.map { it.second })
            assertEquals("latest", params.first { it.first == "current" }.second)
            assertEquals("100", params.first { it.first == "position" }.second)
            writes++; remote = QueueSnapshot(params.filter { it.first == "id" }.map { it.second },
                params.firstOrNull { it.first == "current" }?.second,
                params.firstOrNull { it.first == "position" }?.second?.toLong(), "server-change")
            WriteResult.Confirmed(revision)
        }, {})
        var outbox = handler()
        assertTrue(outbox.enqueue("a", 0, snap("old")))
        val old = db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION)!!
        assertTrue(outbox.enqueue("a", 0, snap("latest")))
        assertTrue(outbox.enqueue("b", 0, snap("other")))
        assertEquals(0, db.outboxDao().acknowledge("a", old.operationId, old.revision))
        db.close()
        db = TestDatabases.buildProduction(context, name)
        changes = ServerChangeCounter(); store = OutboxStore(db, changes); outbox = handler()
        OutboxProcessor(db.outboxDao(), store, changes, listOf(outbox)).run("a")
        assertEquals(1, writes); assertEquals(snap("latest").ids, remote.ids)
        assertNull(db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION))
        assertNotNull(db.outboxDao().get("a", QueueSnapshotOutbox.BASELINE))
        assertNotNull(db.outboxDao().get("b", QueueSnapshotOutbox.OPERATION))
        db.close()
    }

    @Test fun conflictRequiresExactChoiceAndRechecksRemoteBeforeOverwrite() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        var remote = empty; var writes = 0
        val outbox = QueueSnapshotOutbox(db, changes, { QueueRead.Fresh(remote) }, { _, revision, _, _ ->
            writes++; remote = snap("local", "accepted"); WriteResult.Confirmed(revision)
        }, {})
        outbox.enqueue("a", 0, snap("local"))
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(outbox))
        processor.run("a"); assertEquals(1, writes)
        remote = snap("remote", "other-device")
        outbox.enqueue("a", 0, snap("new-local"))
        processor.run("a")
        val conflict = db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION)!!
        assertEquals(QueueSnapshotOutbox.CONFLICT, conflict.state); assertEquals(1, writes)
        outbox.enqueue("a", 0, snap("local"))
        assertFalse(outbox.resolve("a", 0, conflict.revision, true))
        val latest = db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION)!!
        assertEquals(QueueSnapshotOutbox.CONFLICT, latest.state)
        assertTrue(outbox.resolve("a", 0, latest.revision, true))
        remote = snap("remote-again", "newer")
        processor.run("a")
        val changedAgain = db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION)!!
        assertEquals(QueueSnapshotOutbox.CONFLICT, changedAgain.state); assertEquals(1, writes)
        assertTrue(outbox.resolve("a", 0, changedAgain.revision, true))
        processor.run("a"); assertEquals(2, writes)
        assertNull(db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION))
        db.close()
    }

    @Test fun unavailableReadNeverOverwritesAndKeepServerDiscardsOnlyTheChosenRevision() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        var read: QueueRead = QueueRead.Unavailable; var writes = 0; var now = 1000L
        val outbox = QueueSnapshotOutbox(db, changes, { read }, { _, revision, _, _ -> writes++; WriteResult.Confirmed(revision) }, {})
        // A baseline exists (an earlier sync): without one the first sync adopts the server's queue instead.
        db.outboxDao().put(OutboxEntry("a", QueueSnapshotOutbox.BASELINE, "b", QueueSnapshotOutbox.BASELINE,
            QueueSnapshotOutbox.BASELINE, com.google.gson.Gson().toJson(empty), 0, 0, 0, QueueSnapshotOutbox.BASELINE))
        outbox.enqueue("a", 0, snap("local"))
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(outbox), { now })
        assertTrue(processor.run("a")); assertEquals(0, writes)
        val delayed = db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION)!!
        assertEquals(OutboxProcessor.RETRY, delayed.state)
        now = delayed.nextAttemptAt; read = QueueRead.Fresh(snap("remote", "other"))
        processor.run("a")
        val conflict = db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION)!!
        assertEquals(QueueSnapshotOutbox.CONFLICT, conflict.state)
        changes.beginPurge("a"); changes.endPurge("a")
        assertFalse(outbox.resolve("a", 0, conflict.revision, false))
        assertNotNull(db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION))
        assertTrue(outbox.resolve("a", changes.current("a"), conflict.revision, false))
        assertNull(db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION)); assertEquals(0, writes)
        assertNotNull(db.outboxDao().get("a", QueueSnapshotOutbox.BASELINE))
        assertFalse(outbox.enqueue("a", 0, snap("stale")))
        db.close()
    }
    @Test fun theFirstSyncWithNoBaselineAdoptsTheServerQueueAndUploadsInsteadOfReportingAConflict() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        var remote = snap("server-queue", "other-device"); var writes = 0
        val outbox = QueueSnapshotOutbox(db, changes, { QueueRead.Fresh(remote) }, { _, revision, _, params ->
            writes++
            remote = QueueSnapshot(params.filter { it.first == "id" }.map { it.second }, params.firstOrNull { it.first == "current" }?.second,
                params.firstOrNull { it.first == "position" }?.second?.toLong(), "uploaded")
            WriteResult.Confirmed(revision)
        }, {})
        assertNull(db.outboxDao().get("a", QueueSnapshotOutbox.BASELINE))
        outbox.enqueue("a", 0, snap("local"))

        OutboxProcessor(db.outboxDao(), store, changes, listOf(outbox)).run("a")

        assertEquals("the phone's queue was uploaded", 1, writes)
        assertEquals(snap("local").ids, remote.ids)
        assertNull("no conflict is left", db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION))
        assertNotNull(db.outboxDao().get("a", QueueSnapshotOutbox.BASELINE))
        db.close()
    }

    @Test fun theServerQueueIsTheBaselineEvenWhenTheFirstUploadHasToWait() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val serverQueue = snap("server-queue", "other-device")
        val outbox = QueueSnapshotOutbox(db, changes, { QueueRead.Fresh(serverQueue) }, { _, revision, _, _ -> WriteResult.Retryable(revision, "HTTP_503") }, {})
        outbox.enqueue("a", 0, snap("local"))

        OutboxProcessor(db.outboxDao(), store, changes, listOf(outbox)).run("a")

        val row = db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION)!!
        assertEquals(OutboxProcessor.RETRY, row.state)
        val baseline = com.google.gson.Gson().fromJson(db.outboxDao().get("a", QueueSnapshotOutbox.BASELINE)!!.payload, QueueSnapshot::class.java)
        assertEquals(serverQueue, baseline)
        db.close()
    }

    @Test fun discardingAQueuedSnapshotLeavesTheBaselineAndDiscardingAConflictKeepsTheServerCopy() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        var remote = snap("server-queue", "other-device"); var writes = 0
        val outbox = QueueSnapshotOutbox(db, changes, { QueueRead.Fresh(remote) }, { _, revision, _, _ -> writes++; WriteResult.Confirmed(revision) }, {})
        // A waiting snapshot: dropped, nothing sent, the playback queue is not touched (it is not in this table).
        outbox.enqueue("a", 0, snap("local"))
        val waiting = db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION)!!
        assertFalse(outbox.discard(waiting.copy(revision = "stale"), 0))
        assertNotNull(db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION))
        assertTrue(outbox.discard(waiting, 0))
        assertNull(db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION))
        assertEquals(0, writes)

        // A snapshot in conflict: dropped as "Keep server copy", the server's queue is the baseline.
        db.outboxDao().put(OutboxEntry("a", QueueSnapshotOutbox.BASELINE, "b", QueueSnapshotOutbox.BASELINE,
            QueueSnapshotOutbox.BASELINE, com.google.gson.Gson().toJson(empty), 0, 0, 0, QueueSnapshotOutbox.BASELINE))
        outbox.enqueue("a", 0, snap("local-2"))
        OutboxProcessor(db.outboxDao(), store, changes, listOf(outbox)).run("a")
        val conflict = db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION)!!
        assertEquals(QueueSnapshotOutbox.CONFLICT, conflict.state)
        assertTrue(outbox.discard(conflict, 0))
        assertNull(db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION))
        assertEquals(remote, com.google.gson.Gson().fromJson(db.outboxDao().get("a", QueueSnapshotOutbox.BASELINE)!!.payload, QueueSnapshot::class.java))
        assertEquals(0, writes)
        db.close()
    }

    @Test fun queuedPlaybackStatusTracksOnlyRetryableActiveServerWork() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        var online = false; var now = 1000L
        val outbox = QueueSnapshotOutbox(db, changes, { if (online) QueueRead.Fresh(empty) else QueueRead.Unavailable },
            { _, revision, _, _ -> WriteResult.Confirmed(revision) }, {})
        outbox.enqueue("a", 0, snap("local"))
        assertTrue(db.outboxDao().observeQueuedPlayback("a").first())
        assertFalse(db.outboxDao().observeQueuedPlayback("b").first())
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(outbox), { now })
        processor.run("a")
        assertTrue(db.outboxDao().observeQueuedPlayback("a").first())
        now = db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION)!!.nextAttemptAt; online = true
        processor.run("a")
        assertFalse(db.outboxDao().observeQueuedPlayback("a").first())
        db.close()
    }

    @Test fun playbackNoticeIgnoresUncertainAndUnrelatedWork() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
        fun row(server: String, id: String, kind: String, state: String) =
            OutboxEntry(server, id, id, kind, id, "{}", 1, 0, 0, state)
        db.outboxDao().put(row("a", "uncertain", "play-report", "uncertain"))
        db.outboxDao().put(row("a", "refused", "bookmark-delete", "refused"))
        db.outboxDao().put(row("a", "podcast", "podcast-action", "pending"))
        db.outboxDao().put(row("b", "queue", "play-queue-snapshot", "pending"))
        assertFalse(db.outboxDao().observeQueuedPlayback("a").first())
        assertTrue(db.outboxDao().observeQueuedPlayback("b").first())
        db.close()
    }

    @Test fun turningPlayQueueSyncOffHoldsASavedSnapshotAndTurningItOnSendsIt() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        var syncOn = true; var writes = 0; var remote = empty
        val outbox = QueueSnapshotOutbox(db, changes, { QueueRead.Fresh(remote) },
            { _, revision, _, _ -> writes++; remote = snap("saved"); WriteResult.Confirmed(revision) }, {}, enabled = { syncOn })
        assertTrue(outbox.isReady())
        db.outboxDao().put(OutboxEntry("a", QueueSnapshotOutbox.BASELINE, "b", QueueSnapshotOutbox.BASELINE,
            QueueSnapshotOutbox.BASELINE, com.google.gson.Gson().toJson(empty), 0, 0, 0, QueueSnapshotOutbox.BASELINE))
        assertTrue(outbox.enqueue("a", 0, snap("saved")))
        syncOn = false
        assertFalse(outbox.isReady())
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(outbox))
        processor.run("a")
        assertEquals(0, writes)
        assertNotNull(db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION))
        syncOn = true
        assertTrue(outbox.isReady())
        processor.run("a")
        assertEquals(1, writes)
        assertNull(db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION))
        db.close()
    }

    // ---- a server that leaves a position of 0 out of its answers ("position" is optional)

    /** [distort] is what the server keeps of a save; [writes] counts the saves it got. */
    private inner class QueueServer(private val leavesZeroOut: Boolean = true) {
        var queue = empty
        var distort: (QueueSnapshot) -> QueueSnapshot = { it }
        var writes = 0

        fun read() = QueueRead.Fresh(if (leavesZeroOut && queue.position == 0L) queue.copy(position = null) else queue)

        fun save(params: List<Pair<String, String>>) {
            writes++
            queue = distort(QueueSnapshot(params.filter { it.first == "id" }.map { it.second },
                params.firstOrNull { it.first == "current" }?.second,
                params.firstOrNull { it.first == "position" }?.second?.toLong(), "change-$writes"))
        }
    }

    private class Phone(val db: AppDatabase, val outbox: QueueSnapshotOutbox, private val processor: OutboxProcessor) {
        suspend fun row() = db.outboxDao().get("a", QueueSnapshotOutbox.OPERATION)
        suspend fun deliver() = processor.run("a")
        suspend fun send(queue: QueueSnapshot): OutboxEntry? {
            outbox.enqueue("a", 0, queue)
            deliver()
            return row()
        }
    }

    private fun onServer(remote: QueueServer, case: suspend Phone.() -> Unit) = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val outbox = QueueSnapshotOutbox(db, changes, { remote.read() },
            { _, revision, _, params -> remote.save(params); WriteResult.Confirmed(revision) }, {})
        Phone(db, outbox, OutboxProcessor(db.outboxDao(), store, changes, listOf(outbox))).case()
        db.close()
    }

    private fun queue(ids: String, current: String, position: Long) = QueueSnapshot(ids.split(" "), current, position)

    /** Each save is confirmed by one write: nothing waits and nothing is asked. */
    private fun eachSaveIsConfirmed(remote: QueueServer, vararg saves: QueueSnapshot) = onServer(remote) {
        saves.forEachIndexed { i, saved ->
            assertNull("save ${i + 1} $saved", send(saved)?.state)
            assertEquals("writes after save ${i + 1}", i + 1, remote.writes)
        }
    }

    @Test fun pausedAtTheStartAndThenPlaying() =
        eachSaveIsConfirmed(QueueServer(), queue("a b c", "a", 0), queue("a b c", "a", 5_000))

    @Test fun nextWhilePaused() = eachSaveIsConfirmed(QueueServer(),
        queue("a b c", "a", 12_000), queue("a b c", "b", 0), queue("a b c", "c", 0), queue("a b c", "c", 3_000))

    @Test fun aNewQueueThatStartsSlowlyAndIsLeftAtItsStart() =
        eachSaveIsConfirmed(QueueServer(), queue("a b c", "a", 12_000), queue("x y z", "x", 0), queue("x y z", "y", 2_000))

    @Test fun theCurrentSongRemovedWhilePaused() =
        eachSaveIsConfirmed(QueueServer(), queue("a b c", "b", 12_000), queue("a c", "c", 0), queue("a c d", "c", 0))

    @Test fun aServerThatAnswersAPositionOfZeroIsConfirmedAsBefore() = eachSaveIsConfirmed(QueueServer(leavesZeroOut = false),
        queue("a b c", "a", 0), queue("a b c", "b", 0), queue("a b c", "b", 3_000))

    @Test fun aQueueTheServerAlreadyHoldsAtItsStartIsNotWrittenAgain() {
        val remote = QueueServer()
        remote.queue = queue("a b a", "b", 0)
        onServer(remote) {
            assertNull(send(queue("a b a", "b", 0))?.state)
            assertEquals(0, remote.writes)
        }
    }

    @Test fun aLeftOutPositionDoesNotHideAnotherDifference() {
        val differences = mapOf<String, (QueueSnapshot) -> QueueSnapshot>(
            "other songs" to { it.copy(ids = listOf("a", "c", "a")) },
            "another order" to { it.copy(ids = listOf("b", "a", "a")) },
            "another current song" to { it.copy(current = "a") },
            "a repeated song less" to { it.copy(ids = listOf("a", "b")) },
        )
        for ((name, difference) in differences) {
            val remote = QueueServer()
            remote.distort = difference
            onServer(remote) {
                assertEquals(name, QueueSnapshotOutbox.CONFLICT, send(queue("a b a", "b", 0))?.state)
                assertEquals(name, 1, remote.writes)
            }
        }
    }

    @Test fun aMissingPositionIsNotAPositionOtherThanZero() {
        val remote = QueueServer()
        remote.distort = { it.copy(position = null) }
        onServer(remote) {
            assertEquals(QueueSnapshotOutbox.CONFLICT, send(queue("a b", "a", 12_000))?.state)
        }
    }

    @Test fun anExpectedStartIsNotAnotherKnownPosition() {
        val remote = QueueServer()
        remote.distort = { it.copy(position = 5_000) }
        onServer(remote) {
            assertEquals(QueueSnapshotOutbox.CONFLICT, send(queue("a b", "a", 0))?.state)
        }
    }

    @Test fun anotherDevicesQueueAtItsStartIsNotOverwritten() {
        val remote = QueueServer()
        onServer(remote) {
            assertNull(send(queue("a b c", "a", 100))?.state)
            val others = queue("x y", "x", 0)
            remote.queue = others
            assertEquals(QueueSnapshotOutbox.CONFLICT, send(queue("a b c", "b", 0))?.state)
            assertEquals(1, remote.writes)
            assertEquals(others, remote.queue)

            // "Keep server copy": the answer without a position is the recorded state the next save is compared with.
            assertTrue(outbox.resolve("a", 0, row()!!.revision, keepDevice = false))
            assertNull(send(queue("a b c", "c", 7_000))?.state)
            assertEquals(2, remote.writes)
        }
    }

    @Test fun keepingTheDevicesQueueAtItsStartIsConfirmed() {
        val remote = QueueServer()
        onServer(remote) {
            assertNull(send(queue("a b c", "a", 100))?.state)
            remote.queue = queue("x y", "x", 0)
            assertEquals(QueueSnapshotOutbox.CONFLICT, send(queue("a b c", "b", 0))?.state)

            assertTrue(outbox.resolve("a", 0, row()!!.revision, keepDevice = true))
            deliver()
            assertNull(row()?.state)
            assertEquals(2, remote.writes)
            assertEquals(listOf("a", "b", "c"), remote.queue.ids)
        }
    }

}
