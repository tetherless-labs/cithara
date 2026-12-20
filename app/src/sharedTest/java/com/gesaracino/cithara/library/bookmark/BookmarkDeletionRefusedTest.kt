package com.gesaracino.cithara.library.bookmark

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** A bookmark is hidden while its deletion is not refused; a refused deletion shows it again. */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class BookmarkDeletionRefusedTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private fun server(id: String) = Server(id, id, "user", "secret", "https://example.test", 0, false, null)
    private fun point() = Preferences.ResumePoint("local", 20, null, null, null, null, null, "podcast", 1, 0, "a", false, null, "stream")

    private suspend fun withDeletion(state: String, block: suspend (BookmarkDeletionOutbox) -> Unit) {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val deletion = BookmarkDeletionOutbox(db, store, changes, { _, revision, _, _ -> WriteResult.Confirmed(revision) }, { _, _, _, _ -> true })
        assertTrue(deletion.complete("a", 0, "local", "stream", null))
        val row = db.outboxDao().forServer("a").single()
        if (state != row.state) db.outboxDao().put(row.copy(state = state))
        try { block(deletion) } finally { db.close() }
    }

    @Test fun aWaitingDeletionHidesTheBookmark() = runBlocking {
        for (state in listOf("pending", "auth", "retry")) withDeletion(state) { deletion ->
            assertEquals(setOf("stream"), deletion.hiddenBookmarkIds("a"))
            assertTrue(deletion.visiblePoints("a", listOf(point())).isEmpty())
        }
    }

    @Test fun aRefusedDeletionShowsTheBookmarkAgain() = runBlocking {
        withDeletion(OutboxProcessor.REFUSED) { deletion ->
            assertTrue(deletion.hiddenBookmarkIds("a").isEmpty())
            assertEquals(listOf(point()), deletion.visiblePoints("a", listOf(point())))
        }
    }
}
