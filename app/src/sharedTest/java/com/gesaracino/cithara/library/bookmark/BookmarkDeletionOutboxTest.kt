package com.gesaracino.cithara.library.bookmark

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.remote.BookmarkList
import com.gesaracino.cithara.library.remote.RemoteResult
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
class BookmarkDeletionOutboxTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "bookmark-deletion-test"
    @After fun cleanup() { context.deleteDatabase(name) }
    private fun server(id: String) = Server(id, id, "user", "secret", "https://example.test", 0, false, null)
    private fun point(token: String?) = Preferences.ResumePoint("local", 20, null, null, null, null, null,
        "podcast", 1, 0, "a", token != null, token, "stream")

    @Test fun tombstoneSurvivesRestartSuppressesOldPointAndDoesNotAffectOtherServer() = runBlocking {
        var db = TestDatabases.buildProduction(context, name)
        db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
        var changes = ServerChangeCounter(); var store = OutboxStore(db, changes)
        var writes = 0
        var deletion = BookmarkDeletionOutbox(db, store, changes, { _, revision, _, _ -> writes++; WriteResult.Confirmed(revision) }, { _, _, _, _ -> true })
        // Insert only the durable record to simulate death before legacy preferences are cleared.
        assertTrue(store.enqueue("a", 0, "bookmark-delete:\"stream\"", deletion.kind, "bookmark-delete:\"stream\"",
            """{"mediaId":"local","bookmarkId":"stream","completedToken":"old"}""", 1, projection = {}))
        db.close()
        db = TestDatabases.buildProduction(context, name)
        changes = ServerChangeCounter(); store = OutboxStore(db, changes)
        deletion = BookmarkDeletionOutbox(db, store, changes, { _, revision, _, _ -> writes++; WriteResult.Confirmed(revision) }, { _, _, _, _ -> true })
        assertTrue(deletion.visiblePoints("a", listOf(point("old"))).isEmpty())
        assertEquals(setOf("stream"), deletion.hiddenBookmarkIds("a"))
        assertEquals(listOf(point("old")), deletion.visiblePoints("b", listOf(point("old"))))
        assertEquals(listOf(point("new")), deletion.visiblePoints("a", listOf(point("new"))))
        OutboxProcessor(db.outboxDao(), store, changes, listOf(deletion)).run("a")
        assertEquals(1, writes)
        assertTrue(db.outboxDao().forServer("a").isEmpty())
        db.close()
    }

    @Test fun aFreshAbsenceConfirmsARefusedRepeatDelete() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val deletion = BookmarkDeletionOutbox(db, store, changes,
            { _, revision, _, _ -> WriteResult.Refused(revision, "SUBSONIC_70") },
            { _, _, _, _ -> true }, { RemoteResult.Success(BookmarkList(emptyList(), whole = true)) })
        assertTrue(deletion.complete("a", 0, "local", "stream", null))
        OutboxProcessor(db.outboxDao(), store, changes, listOf(deletion)).run("a")
        assertTrue(db.outboxDao().forServer("a").isEmpty())
        db.close()
    }

    @Test fun newerSessionCancelsOldDeleteAndStaleEpochCannotEnqueue() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        var writes = 0
        val deletion = BookmarkDeletionOutbox(db, store, changes, { _, revision, _, _ -> writes++; WriteResult.Confirmed(revision) }, { _, _, _, _ -> true })
        assertTrue(deletion.complete("a", 0, "local", "stream", "old"))
        val old = db.outboxDao().forServer("a").single()
        changes.commitIfCurrentSuspending("a", 0) { assertFalse(deletion.supersede("a", point("old"))) }
        assertNotNull(db.outboxDao().get("a", old.operationId))
        changes.commitIfCurrentSuspending("a", 0) { assertTrue(deletion.supersede("a", point("new"))) }
        assertEquals(0, db.outboxDao().acknowledge("a", old.operationId, old.revision))
        OutboxProcessor(db.outboxDao(), store, changes, listOf(deletion)).run("a")
        assertEquals(0, writes)
        changes.beginPurge("a"); changes.endPurge("a")
        assertFalse(deletion.complete("a", 0, "local", "stream", "old"))
        db.close()
    }
    @Test fun offlineCompletionHidesPointAndDeletesACompetingServerPosition() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        var online = false; var remotePosition: Long? = 20; var now = 1000L
        var saved = listOf(point(null))
        val deletion = BookmarkDeletionOutbox(db, store, changes, { _, revision, _, _ ->
            if (!online) WriteResult.Retryable(revision, "OFFLINE") else {
                remotePosition = null; WriteResult.Confirmed(revision)
            }
        }, { _, _, _, _ -> saved = emptyList(); true })
        assertTrue(deletion.complete("a", 0, "local", "stream", null))
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(deletion), { now })
        processor.run("a")
        assertEquals(20L, remotePosition); assertTrue(deletion.visiblePoints("a", saved).isEmpty())
        remotePosition = 40 // Another client resumed it before this phone reconnected.
        online = true; now = db.outboxDao().forServer("a").single().nextAttemptAt
        processor.run("a")
        assertNull(remotePosition); assertTrue(saved.isEmpty()); assertTrue(db.outboxDao().forServer("a").isEmpty())
        db.close()
    }

}
