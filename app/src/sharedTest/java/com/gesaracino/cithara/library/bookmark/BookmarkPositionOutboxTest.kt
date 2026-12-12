package com.gesaracino.cithara.library.bookmark

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.server.ServerIdentity
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class BookmarkPositionOutboxTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "bookmark-position-test"
    @After fun cleanup() { context.deleteDatabase(name) }
    private fun server(id: String) = Server(id, id, "user", "secret", "https://example.test", 0, false, null)
    private fun point(token: String, fingerprint: String, position: Long = 100) = Preferences.ResumePoint(
        "local", position, null, null, null, null, null, "podcast", 1, 0, "a", true, token, "stream", fingerprint)

    @Test fun repeatMigrationAndDeleteThenNewSessionPreserveOneOrderedIntent() = runBlocking {
        var db = TestDatabases.buildProduction(context, name)
        val owner = server("a"); db.serverDao().insertNew(owner)
        var changes = ServerChangeCounter(); var store = OutboxStore(db, changes)
        var deletion = BookmarkDeletionOutbox(db, store, changes, { _, rev, _, _ -> WriteResult.Confirmed(rev) }, { _, _, _, _ -> true })
        var saved = listOf(point("old", ServerIdentity.fingerprint(owner)))
        var acknowledged: String? = null
        fun position() = BookmarkPositionOutbox(db, changes, deletion,
            { _, rev, _, _ -> WriteResult.Confirmed(rev) }, {}, { _, _ -> saved }, { _, p -> acknowledged = p.uploadToken })
        var handler = position()
        assertTrue(handler.migrate("a", 0))
        val first = db.outboxDao().forServer("a").single()
        db.close() // Migration committed but the old preference is deliberately still pending.
        db = TestDatabases.buildProduction(context, name)
        changes = ServerChangeCounter(); store = OutboxStore(db, changes)
        deletion = BookmarkDeletionOutbox(db, store, changes, { _, rev, _, _ -> WriteResult.Confirmed(rev) }, { _, _, _, _ -> true })
        handler = position()
        handler.migrate("a", 0)
        assertEquals(first.revision, db.outboxDao().forServer("a").single().revision)
        assertTrue(deletion.complete("a", 0, "local", "stream", "old"))
        val deleted = db.outboxDao().forServer("a").single()
        handler.migrate("a", 0)
        assertEquals(deleted.revision, db.outboxDao().forServer("a").single().revision)
        saved = listOf(point("new", ServerIdentity.fingerprint(owner), 200))
        handler.migrate("a", 0)
        val latest = db.outboxDao().forServer("a").single()
        assertEquals(BookmarkPositionOutbox.KIND, latest.kind)
        assertEquals(0, db.outboxDao().acknowledge("a", deleted.operationId, deleted.revision))
        OutboxProcessor(db.outboxDao(), store, changes, listOf(handler, deletion)).run("a")
        assertEquals("new", acknowledged)
        assertTrue(db.outboxDao().forServer("a").isEmpty())
        db.close()
    }

    @Test fun legacyPendingPointWithoutTokenDoesNotSupersedeItsCompletion() = runBlocking {
        val db = TestDatabases.inMemory(context); val owner = server("a"); db.serverDao().insertNew(owner)
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val deletion = BookmarkDeletionOutbox(db, store, changes, { _, rev, _, _ -> WriteResult.Confirmed(rev) }, { _, _, _, _ -> true })
        val legacy = point("assigned-during-migration", ServerIdentity.fingerprint(owner)).copy(recoveredLegacyToken = true)
        val handler = BookmarkPositionOutbox(db, changes, deletion, { _, rev, _, _ -> WriteResult.Confirmed(rev) }, {}, { _, _ -> listOf(legacy) }, { _, _ -> })
        deletion.complete("a", 0, "local", "stream", null)
        val tombstone = db.outboxDao().forServer("a").single()
        handler.migrate("a", 0)
        assertEquals(tombstone.revision, db.outboxDao().forServer("a").single().revision)
        assertTrue(deletion.visiblePoints("a", listOf(legacy)).isEmpty())
        db.close()
    }

    @Test fun replacementPurgesImportedWorkAndDoesNotReimportOldIdentity() = runBlocking {
        val db = TestDatabases.inMemory(context)
        val original = server("a"); db.serverDao().insertNew(original)
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val deletion = BookmarkDeletionOutbox(db, store, changes, { _, rev, _, _ -> WriteResult.Confirmed(rev) }, { _, _, _, _ -> true })
        var saved = listOf(point("old", ServerIdentity.fingerprint(original)))
        val handler = BookmarkPositionOutbox(db, changes, deletion, { _, rev, _, _ -> WriteResult.Confirmed(rev) }, {}, { _, _ -> saved }, { _, _ -> })
        handler.migrate("a", 0)
        assertEquals(1, db.outboxDao().forServer("a").size)
        changes.beginPurge("a")
        db.serverMutationDao().updateAndInvalidate(original.copy(username = "new-user"))
        changes.endPurge("a")
        handler.migrate("a", changes.current("a"))
        assertTrue(db.outboxDao().forServer("a").isEmpty())
        saved = listOf(point("new", ServerIdentity.fingerprint(original.copy(username = "new-user"))))
        handler.migrate("a", changes.current("a"))
        assertEquals(1, db.outboxDao().forServer("a").size)
        db.close()
    }
    @Test fun offlinePositionRemainsVisibleUntilItReplacesServerPosition() = runBlocking {
        val db = TestDatabases.inMemory(context); val owner = server("a"); db.serverDao().insertNew(owner)
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val deletion = BookmarkDeletionOutbox(db, store, changes, { _, rev, _, _ -> WriteResult.Confirmed(rev) }, { _, _, _, _ -> true })
        var saved = listOf(point("local-token", ServerIdentity.fingerprint(owner), 200))
        var remotePosition = 50L; var online = false; var now = 1000L
        val handler = BookmarkPositionOutbox(db, changes, deletion, { _, rev, _, params ->
            if (!online) WriteResult.Retryable(rev, "OFFLINE") else {
                remotePosition = params.first { it.first == "position" }.second.toLong()
                WriteResult.Confirmed(rev)
            }
        }, {}, { _, _ -> saved }, { _, acknowledged -> saved = saved.map { if (it.uploadToken == acknowledged.uploadToken) it.copy(pending = false) else it } })
        handler.migrate("a", 0)
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(handler), { now })
        processor.run("a")
        assertEquals(50L, remotePosition); assertEquals(200L, saved.single().position); assertTrue(saved.single().pending)
        remotePosition = 75L // Another client changed the server while this phone was offline.
        online = true; now = db.outboxDao().forServer("a").single().nextAttemptAt
        processor.run("a")
        assertEquals(200L, remotePosition); assertEquals(200L, saved.single().position); assertFalse(saved.single().pending)
        assertTrue(db.outboxDao().forServer("a").isEmpty()); db.close()
    }

}
