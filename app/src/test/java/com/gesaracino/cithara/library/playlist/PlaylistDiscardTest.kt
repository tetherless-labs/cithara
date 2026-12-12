package com.gesaracino.cithara.library.playlist

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.models.Playlist
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Discard and Retry of a queued playlist change from the list of waiting changes (OUX-3.09): what the change showed
 * (the name, the visibility, the tracks, the new playlist, the hidden one) goes back, the exact revision only,
 * never while it is being sent.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class PlaylistDiscardTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val io = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.IO
        override val io: CoroutineDispatcher = Dispatchers.IO
    }
    private lateinit var db: AppDatabase
    private val changes = ServerChangeCounter()
    private lateinit var outbox: PlaylistMetadataOutbox
    private var enqueued = 0
    private var confirmed = 0
    private var now = 100L

    @Before fun setUp() = runBlocking {
        db = TestDatabases.inMemory(context)
        db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
        db.playlistDao().insertFor("a", Playlist("p", "Original").apply { isUniversal = false })
        outbox = PlaylistMetadataOutbox(db, changes, PlaylistRevision(),
            OutboxWriteClient({ null }, { false }, { error("unused") }, io), { enqueued++ }, { _, _ -> confirmed++ }, io) { now++ }
    }

    @After fun tearDown() { db.close() }

    private suspend fun rows() = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p"))
    private fun name() = db.playlistDao().getAllSync("a").single { it.id == "p" }.name
    private suspend fun setState(row: OutboxEntry, state: String) {
        db.outboxDao().updateDelivery("a", row.operationId, row.revision, state, row.attempts, row.nextAttemptAt)
    }

    @Test fun aDiscardedRenameAndVisibilityChangeBringBackTheValuesTheyHadWhenQueued() = runBlocking {
        assertTrue(outbox.enqueue("a", 0, "p", "Renamed", true, null))
        assertEquals("Renamed", name())
        val row = rows().single()

        assertFalse(outbox.discard(row.copy(revision = "old"), 0))
        assertEquals("Renamed", name())
        assertTrue(outbox.discard(row, 0))

        assertEquals("Original", name())
        assertEquals(false, db.playlistDao().isPlaylistPublic("a", "p"))
        assertTrue(rows().isEmpty())
        assertEquals("the page and the lists are told", 1, confirmed)
    }

    @Test fun aDiscardedRenameKeepsTheNameAnotherQueuedChangeSets() = runBlocking {
        assertTrue(outbox.enqueue("a", 0, "p", "First", null, null))
        assertTrue(outbox.enqueue("a", 0, "p", "Second", null, null))
        val (first, second) = rows()

        assertTrue(outbox.discard(second, 0))

        assertEquals("First", name())
        assertEquals(listOf(first.operationId), rows().map { it.operationId })
    }

    @Test fun aDiscardedTrackChangeDropsItAndTheOnesBuiltOnItAndShowsTheServersTracks() = runBlocking {
        assertTrue(outbox.enqueue("a", 0, "p", null, null, listOf("x", "y")))
        assertNotNull(PlaylistDetailStore.readProjection(db, "a", "p"))
        val tracks = rows().single()

        assertTrue(outbox.discard(tracks, 0))

        assertTrue(rows().isEmpty())
        assertNull("the playlist shows the server's tracks again", PlaylistDetailStore.readProjection(db, "a", "p"))
    }

    @Test fun aDiscardedCreationRemovesThePlaylistAndEverythingQueuedForIt() = runBlocking {
        val id = outbox.enqueueCreate("a", 0, "Road trip", listOf("s1"))!!
        assertTrue(db.playlistDao().getAllSync("a").any { it.id == id })
        val create = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(id)).single()

        assertTrue(outbox.discard(create, 0))

        assertTrue(db.playlistDao().getAllSync("a").none { it.id == id })
        assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(id)).isEmpty())
        assertNull(PlaylistDetailStore.readProjection(db, "a", id))
    }

    @Test fun aDiscardedDeletionShowsThePlaylistAgain() = runBlocking {
        assertTrue(outbox.enqueueDelete("a", 0, "p"))
        assertEquals(listOf(PlaylistMetadataOutbox.key("p")), db.outboxDao().pendingPlaylistDeleteKeys("a"))
        val deletion = rows().single()

        assertTrue(outbox.discard(deletion, 0))

        assertEquals(emptyList<String>(), db.outboxDao().pendingPlaylistDeleteKeys("a"))
        assertEquals("Original", name())
    }

    @Test fun nothingIsDroppedWhileTheChangeIsBeingSent() = runBlocking {
        assertTrue(outbox.enqueue("a", 0, "p", "Renamed", null, null))
        val row = rows().single()
        setState(row, OutboxProcessor.SENDING)

        assertFalse(outbox.discard(rows().single(), 0))

        assertEquals("Renamed", name())
        assertEquals(1, rows().size)
    }

    @Test fun retryRequeuesARefusedChangeOnceAndRequestsDelivery() = runBlocking {
        assertTrue(outbox.enqueue("a", 0, "p", "Renamed", null, null))
        enqueued = 0
        val row = rows().single()
        setState(row, OutboxProcessor.REFUSED)

        assertFalse("a revision that was replaced", outbox.retry(rows().single().copy(revision = "old"), 0))
        assertTrue(outbox.retry(rows().single(), 0))
        // It is pending now: a second Retry has nothing stuck to send again.
        assertFalse(outbox.retry(rows().single(), 0))

        assertEquals(OutboxProcessor.PENDING, rows().single().state)
        assertEquals(1, enqueued)
        // A new attempt is a new revision: a refusal of it is announced again (the prompt keys use the revision).
        assertTrue(rows().single().revision != row.revision)
    }

    @Test fun theSearchDoesNotListAPlaylistWhoseDeletionIsWaiting() = runBlocking {
        db.playlistDao().insertFor("a", Playlist("q", "Other"))
        assertTrue(outbox.enqueueDelete("a", 0, "p"))

        val visible = PlaylistSummaryProjection.withoutPendingDeletes(
            db.playlistDao().getAllSync("a"), db.outboxDao().pendingPlaylistDeleteKeysSync("a"))

        assertEquals(listOf("q"), visible.map { it.id })
    }
}
