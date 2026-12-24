package com.gesaracino.cithara.library.plays

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.PendingPlay
import com.gesaracino.cithara.model.Server
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Upgrade coverage for the previously released pending_play on-disk format. */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class PlayOutboxRestartTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "legacy-play-upgrade-test"
    @After fun cleanup() { context.deleteDatabase(name) }
    private fun server(id: String) = Server(id, id, "user", "secret", "https://example.test", 0, false, null)

    @Test fun legacyRowsMigrateAtomicallyOnceAsPendingAndAreSentOnceAfterRestart() = runBlocking {
        var db = TestDatabases.buildProduction(context, name)
        db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
        db.pendingPlayDao().insert(PendingPlay(serverId = "a", songId = "song", playedAt = 123, attempts = 2, nextAttemptAt = 500))
        db.pendingPlayDao().insert(PendingPlay(serverId = "a", songId = "song", playedAt = 123))
        db.pendingPlayDao().insert(PendingPlay(serverId = "b", songId = "other", playedAt = 300))
        var changes = ServerChangeCounter(); var store = OutboxStore(db, changes)
        var writes = 0
        fun handler() = PlayReportOutbox(db, store, changes, answeringTheCheck { _, revision, _ -> writes++; WriteResult.Confirmed(revision) }, { true }, {})
        var plays = handler()
        assertTrue(plays.migrateLegacy("a", 0))
        assertTrue(db.pendingPlayDao().getForServer("a").isEmpty())
        assertEquals(1, db.pendingPlayDao().getForServer("b").size)
        val first = db.outboxDao().forServer("a")
        assertEquals(2, first.size)
        assertEquals(2, first.map { it.operationId }.toSet().size)
        assertTrue(first.all { it.createdAt == 123L && it.state == OutboxProcessor.PENDING })
        assertTrue(first.any { it.attempts == 2 && it.nextAttemptAt == 500L })
        db.close()
        db = TestDatabases.buildProduction(context, name)
        changes = ServerChangeCounter(); store = OutboxStore(db, changes); plays = handler()
        plays.migrateLegacy("a", 0)
        assertEquals(first.map { it.revision }.toSet(), db.outboxDao().forServer("a").map { it.revision }.toSet())
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(plays))
        assertFalse(processor.run("a"))
        // Each imported play is sent once, and acknowledged.
        assertEquals(2, writes)
        assertTrue(db.outboxDao().forServer("a").isEmpty())
        assertFalse(processor.run("a"))
        assertEquals(2, writes)
        assertEquals(1, db.pendingPlayDao().getForServer("b").size)
        db.close()
    }
}
