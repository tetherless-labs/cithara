package com.gesaracino.cithara.library.queue

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.model.Server
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The write of an edited queue: the saved rows and the outbox entry, in one transaction. */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class QueueSnapshotEditTest {
    private val db = TestDatabases.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val changes = ServerChangeCounter(scope)
    private val id = "queue-edit-s"
    private val io = object : DispatcherProvider {
        override val main = Dispatchers.IO; override val default = Dispatchers.IO; override val io = Dispatchers.IO
    }
    private var server = QueueSnapshot(listOf("a"), "a", 0)
    private val written = mutableListOf<List<String>>()
    private var sent = 0
    private var sentAfterEdits = 0
    private var syncOn = true

    private fun outbox() = QueueSnapshotOutbox(
        db, changes, read = { QueueRead.Fresh(server) },
        write = { _, revision, _, params ->
            server = QueueSnapshot(params.filter { it.first == "id" }.map { it.second },
                params.first { it.first == "current" }.second, params.first { it.first == "position" }.second.toLong())
            written += server.ids
            WriteResult.Confirmed(revision)
        },
        schedule = { sent++ }, scope = scope, enabled = { syncOn }, scheduleAfterEdit = { sentAfterEdits++ },
    )

    @Before
    fun setUp() {
        db.serverDao().insertNew(Server(id, id, "user", "secret", "https://example.invalid", 0, false, null))
        rows("a")
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    private fun rows(vararg ids: String) =
        db.queueDao().replaceQueue(id, ids.mapIndexed { i, song -> Queue(song, i, 0, 0, null, id) })

    private fun saved() = db.queueDao().getAllSimple(id).map { it.id }

    private fun entry() = runBlocking { db.outboxDao().forServer(id) }.singleOrNull { it.kind == QueueSnapshotOutbox.KIND }

    private fun edit(vararg ids: String) = runBlocking {
        outbox().save(id, changes.current(id), edit = true) {
            rows(*ids)
            QueueSnapshot(ids.toList(), ids[0], 0)
        }
    }

    private fun exchangedWithTheServer() {
        runBlocking { outbox().enqueue(id, changes.current(id), QueueSnapshot(listOf("a"), "a", 0)) }
        send()
        assertNull(entry())
    }

    private fun send() = runBlocking {
        val outbox = outbox()
        OutboxProcessor(db.outboxDao(), OutboxStore(db, changes, io), changes, listOf(outbox)).run(id)
    }

    @Test
    fun theRowsAndTheEntryAreWrittenTogetherOrNotAtAll() {
        exchangedWithTheServer()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse BEFORE INSERT ON outbox_entry WHEN NEW.kind = 'play-queue-snapshot' " +
                "BEGIN SELECT RAISE(ABORT, 'refused'); END")

        assertThrows(Exception::class.java) { edit("a", "b") }

        assertEquals(listOf("a"), saved())
        assertNull(entry())
    }

    @Test
    fun anEditKeptWhenTheProcessEndsBeforeItsSendGoesOutWithTheNextRun() {
        exchangedWithTheServer()
        edit("a", "b")
        assertEquals("the send waits for the end of the series", 1 to 1, sent to sentAfterEdits)

        // A new instance holds nothing in memory, as after a new start.
        send()

        assertEquals(listOf(listOf("a", "b")), written.takeLast(1))
        assertNull(entry())
    }

    @Test
    fun anEditWritesAnEntryOnlyWhereThereIsSomethingToKeepUpToDate() {
        edit("a", "b")
        assertEquals("nothing exchanged yet: the rows alone", listOf("a", "b"), saved())
        assertNull(entry())

        runBlocking { outbox().enqueue(id, changes.current(id), QueueSnapshot(listOf("a"), "a", 0)) }
        edit("a", "c")
        assertEquals("a change that waits is brought up to date", true, entry()!!.payload.contains("\"c\""))

        syncOn = false
        val waiting = entry()
        edit("a", "d")
        assertEquals("sync off: the rows alone", listOf("a", "d"), saved())
        assertEquals(waiting, entry())
    }

    @Test
    fun clearingByThePersonDropsAWaitingChange_butNotAQuestionOrAChangeBeingSent() {
        for (state in listOf(OutboxProcessor.PENDING, QueueSnapshotOutbox.CONFLICT, OutboxProcessor.SENDING)) {
            runBlocking { db.outboxDao().forServer(id).forEach { db.outboxDao().acknowledge(id, it.operationId, it.revision) } }
            runBlocking { outbox().enqueue(id, changes.current(id), QueueSnapshot(listOf("a"), "a", 0)) }
            val row = entry()!!
            runBlocking { db.outboxDao().put(row.copy(state = state)) }
            rows("a")

            outbox().clearBlocking(id, changes.current(id)) { db.queueDao().deleteAll(id) }

            assertEquals(emptyList<String>(), saved())
            assertEquals(state, if (state == OutboxProcessor.PENDING) null else state, entry()?.state)
        }
    }

    @Test
    fun nothingIsWrittenForALibraryThatWasReplaced() {
        exchangedWithTheServer()
        val epoch = changes.current(id)
        runBlocking { changes.beginPurge(id); changes.endPurge(id) }

        runBlocking { outbox().save(id, epoch, edit = true) { rows("b"); QueueSnapshot(listOf("b"), "b", 0) } }

        assertEquals(listOf("a"), saved())
        assertNull(entry())
    }
}
