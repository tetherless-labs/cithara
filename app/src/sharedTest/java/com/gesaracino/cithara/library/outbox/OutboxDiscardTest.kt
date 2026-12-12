package com.gesaracino.cithara.library.outbox

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.LibraryTestData
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.bookmark.BookmarkDeletionOutbox
import com.gesaracino.cithara.library.bookmark.BookmarkPositionOutbox
import com.gesaracino.cithara.library.favorites.FavoriteIntentWriter
import com.gesaracino.cithara.library.plays.PlayReportOutbox
import com.gesaracino.cithara.library.podcast.PodcastOutbox
import com.gesaracino.cithara.library.radio.RadioOutbox
import com.gesaracino.cithara.library.radio.RadioRead
import com.gesaracino.cithara.library.rating.RatingItemType
import com.gesaracino.cithara.library.rating.RatingOutbox
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.shares.ShareMetadataOutbox
import com.gesaracino.cithara.library.shares.ShareRevocation
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.model.PendingPlay
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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
 * Discarding a queued change from the list of waiting changes (OUX-3.09): each owning outbox drops the exact
 * revision inside the epoch fence and reverts what the change showed, as a refusal does. Never while the change is
 * being sent, never another revision, never another server's.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class OutboxDiscardTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: AppDatabase
    private val changes = ServerChangeCounter()
    private lateinit var store: OutboxStore
    private lateinit var factory: LibraryRemoteDataSourceFactory
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var clock = 1_000L

    @Before fun setUp() = runBlocking {
        db = TestDatabases.inMemory(context)
        store = OutboxStore(db, changes)
        factory = LibraryRemoteDataSourceFactory(db.serverDao())
        for (id in listOf("a", "b")) db.serverDao().insertNew(Server(id, id, "user", "secret", "https://$id.example.test", 0, false, null))
    }

    @After fun tearDown() { scope.cancel(); db.close() }

    private suspend fun row(server: String, op: String) = db.outboxDao().get(server, op)

    private suspend fun add(server: String, op: String, kind: String, payload: String = "{}", key: String = op) {
        assertTrue(store.enqueue(server, changes.current(server), op, kind, key, payload, clock++) {})
    }

    private suspend fun setState(server: String, op: String, state: String) {
        val current = row(server, op)!!
        db.outboxDao().updateDelivery(server, op, current.revision, state, current.attempts, current.nextAttemptAt)
    }

    // ---- the foundation: OutboxStore.discard -------------------------------------------------

    @Test fun onlyTheExactRevisionOfTheExactKindIsDroppedAndNeverWhileItIsBeingSent() = runBlocking {
        add("a", "op", "rating")
        val current = row("a", "op")!!

        assertFalse("another revision", store.discard("a", 0, "op", "old-revision", "rating"))
        assertFalse("another kind", store.discard("a", 0, "op", current.revision, "play-report"))
        assertFalse("another server's row", store.discard("b", 0, "op", current.revision, "rating"))
        setState("a", "op", OutboxProcessor.SENDING)
        assertFalse("being sent: its answer would undo the revert", store.discard("a", 0, "op", current.revision, "rating"))
        assertNotNull(row("a", "op"))

        setState("a", "op", OutboxProcessor.UNCERTAIN)
        assertTrue("not confirmed: a person may drop it", store.discard("a", 0, "op", current.revision, "rating"))
        assertNull(row("a", "op"))
    }

    @Test fun nothingIsDroppedWhenTheServerEpochMovedOrTheRevertFails() = runBlocking {
        add("a", "op", "rating")
        val current = row("a", "op")!!
        changes.beginPurge("a")
        try { assertFalse(store.discard("a", 0, "op", current.revision, "rating")) } finally { changes.endPurge("a") }
        assertNotNull(row("a", "op"))

        // A revert that throws rolls the row's removal back with it.
        try {
            store.discard("a", changes.current("a"), "op", current.revision, "rating") { error("revert failed") }
        } catch (_: IllegalStateException) { }
        assertNotNull(row("a", "op"))
    }

    @Test fun aRefusedOrWaitingForSignInRowIsRequeuedAsPendingAndDueNow() = runBlocking {
        val requested = mutableListOf<Unit>()
        val retrying = OutboxStore(db, changes, onEnqueued = { requested += Unit })
        add("a", "refused", "rating"); add("a", "auth", "rating"); add("a", "uncertain", "rating"); add("a", "waiting", "rating")
        setState("a", "refused", OutboxProcessor.REFUSED); setState("a", "auth", OutboxProcessor.AUTH); setState("a", "uncertain", OutboxProcessor.UNCERTAIN)
        val stale = row("a", "refused")!!.revision

        assertFalse("a revision that was replaced", retrying.retry("a", "refused", "old", 5_000L))
        assertFalse("a change that is not stuck", retrying.retry("a", "waiting", row("a", "waiting")!!.revision, 5_000L))
        assertEquals(0, requested.size)
        for (op in listOf("refused", "auth", "uncertain")) assertTrue(op, retrying.retry("a", op, row("a", op)!!.revision, 5_000L))

        for (op in listOf("refused", "auth", "uncertain")) with(row("a", op)!!) {
            assertEquals(OutboxProcessor.PENDING, state); assertEquals(5_000L, nextAttemptAt); assertEquals(0, attempts)
        }
        assertEquals("delivery is requested for each", 3, requested.size)
        // A new attempt is a new revision: a refusal of it is announced again (OUX-3.09).
        assertTrue(stale != row("a", "refused")!!.revision)
    }

    // ---- the owners ---------------------------------------------------------------------------

    @Test fun aDiscardedRatingShowsTheConfirmedStarsAgainAsAfterARefusal() = runBlocking {
        val rating = RatingOutbox(db, store, changes, { _, revision, _, _ -> WriteResult.Confirmed(revision) }, { false })
        db.userItemStateDao().confirm("a", "SONG", "s1", 2, 1)
        assertTrue(rating.enqueue("a", 0, RatingItemType.SONG, "s1", 4, 10))
        assertEquals(4, db.userItemStateDao().get("a", "SONG", "s1")!!.rating)
        val queued = row("a", "rating:SONG:s1")!!

        assertFalse(rating.discard(queued.copy(revision = "old"), 0))
        assertEquals(4, db.userItemStateDao().get("a", "SONG", "s1")!!.rating)
        assertTrue(rating.discard(queued, 0))

        assertNull(row("a", "rating:SONG:s1"))
        with(db.userItemStateDao().get("a", "SONG", "s1")!!) {
            assertEquals(2, this.rating); assertEquals(2, confirmedRating); assertNull(pendingRating); assertNull(outboxState)
        }
    }

    @Test fun aDiscardedRefusedRatingDoesNotComeBackWhenItsRowIsGone() = runBlocking {
        val rating = RatingOutbox(db, store, changes, { _, revision, _, _ -> WriteResult.Confirmed(revision) }, { false })
        db.userItemStateDao().confirm("a", "ALBUM", "al", 3, 1)
        assertTrue(rating.enqueue("a", 0, RatingItemType.ALBUM, "al", 0, 10))
        setState("a", "rating:ALBUM:al", OutboxProcessor.REFUSED)
        assertEquals("a refusal shows the confirmed stars", 3, db.userItemStateDao().get("a", "ALBUM", "al")!!.rating)

        assertTrue(rating.discard(row("a", "rating:ALBUM:al")!!, 0))

        // Without clearing the pending value the view would show 0 again once the refused row is gone.
        with(db.userItemStateDao().get("a", "ALBUM", "al")!!) { assertEquals(3, this.rating); assertNull(pendingRating) }
    }

    @Test fun aDiscardedBookmarkPositionStopsBeingPendingSoItIsNotQueuedAgain() = runBlocking {
        val acknowledged = mutableListOf<Pair<String, Preferences.ResumePoint>>()
        val deletion = BookmarkDeletionOutbox(db, store, changes, { _, revision, _, _ -> WriteResult.Confirmed(revision) }, { _, _, _, _ -> true })
        val position = BookmarkPositionOutbox(db, changes, deletion, { _, revision, _, _ -> WriteResult.Confirmed(revision) }, {},
            { _, _ -> emptyList() }, { server, point -> acknowledged += server to point })
        val point = Preferences.ResumePoint("local", 20, null, null, null, null, null, "podcast", 1, 0, "a", true, "token", "stream")
        add("a", "bookmark-delete:\"stream\"", BookmarkPositionOutbox.KIND, com.google.gson.Gson().toJson(point))
        val queued = row("a", "bookmark-delete:\"stream\"")!!

        assertFalse(position.discard(queued.copy(revision = "old"), 0))
        assertEquals(emptyList<Any>(), acknowledged)
        assertTrue(position.discard(queued, 0))

        assertNull(row("a", "bookmark-delete:\"stream\""))
        assertEquals(listOf("a" to point), acknowledged)
    }

    @Test fun aDiscardedBookmarkDeletionShowsTheBookmarkAgain() = runBlocking {
        val deletion = BookmarkDeletionOutbox(db, store, changes, { _, revision, _, _ -> WriteResult.Confirmed(revision) }, { _, _, _, _ -> true })
        assertTrue(deletion.complete("a", 0, "local", "stream", "t"))
        assertEquals(setOf("stream"), deletion.hiddenBookmarkIds("a"))

        assertTrue(deletion.discard(db.outboxDao().forServer("a").single(), 0))

        assertEquals(emptySet<String>(), deletion.hiddenBookmarkIds("a"))
    }

    @Test fun aDiscardedPlayIsNeverSentAndALegacyPlayGoesToo() = runBlocking {
        val plays = PlayReportOutbox(db, store, changes, { _, revision, _, _ -> WriteResult.Confirmed(revision) }, { true }, {})
        assertTrue(plays.enqueue("a", 0, "song", 123)); assertTrue(plays.enqueue("b", 0, "song", 123))
        val mine = db.outboxDao().forServer("a").single()
        val theirs = db.outboxDao().forServer("b").single()
        assertFalse("another server's row", plays.discard(theirs.copy(serverId = "a"), 0))

        assertTrue(plays.discard(mine, 0))
        assertTrue(db.outboxDao().forServer("a").isEmpty())
        assertEquals(1, db.outboxDao().forServer("b").size)

        val legacy = db.pendingPlayDao().enqueue(PendingPlay(serverId = "a", songId = "song", playedAt = 5L))
        assertFalse("another server's legacy play", plays.discardLegacy("b", 0, legacy))
        assertTrue(plays.discardLegacy("a", 0, legacy))
        assertEquals(0, db.pendingPlayDao().count("a"))
    }

    @Test fun aDiscardedRevokeOrEditLeavesTheShareAsItWas() = runBlocking {
        val writer = OutboxWriteClient(factory)
        val revocation = ShareRevocation(db.outboxDao(), store, changes, factory, writer)
        val edits = ShareMetadataOutbox(db.outboxDao(), store, factory, changes, writer)
        assertTrue(revocation.enqueue("a", 0, "gone")); assertTrue(edits.enqueue("a", 0, "kept", "text", null))
        val revoke = row("a", ShareRevocation.operationId("gone"))!!
        val edit = row("a", ShareMetadataOutbox.operationId("kept"))!!

        assertFalse("a revoke is not an edit", edits.discard(revoke, 0))
        assertTrue(revocation.discard(revoke, 0)); assertTrue(edits.discard(edit, 0))

        assertTrue(db.outboxDao().forServer("a").isEmpty())
    }

    @Test fun aDiscardedPodcastChangeLeavesTheChannelListAsTheServersAndKeepsOtherServersRows() = runBlocking {
        val podcasts = PodcastOutbox(db.outboxDao(), store, factory, OutboxWriteClient(factory), { _, _ -> true })
        assertTrue(podcasts.removeChannel("a", 0, "c")); assertTrue(podcasts.removeChannel("b", 0, "c"))
        val mine = db.outboxDao().forServer("a").single()

        assertFalse(podcasts.discard(mine.copy(revision = "old"), 0))
        assertTrue(podcasts.discard(mine, 0))

        assertTrue(db.outboxDao().forServer("a").isEmpty())
        assertEquals(1, db.outboxDao().forServer("b").size)
    }

    @Test fun aDiscardedStationChangeLeavesTheServersStationList() = runBlocking {
        val radio = RadioOutbox(db, changes, { RadioRead.Fresh(emptyList()) }, { _, revision, _, _ -> WriteResult.Confirmed(revision) },
            { _, _ -> true }, { _, _ -> }, { false })
        assertNotNull(radio.create("a", 0, "FM", "https://radio.example.test/live", null))
        val queued = db.outboxDao().forServer("a").single()
        assertEquals(1, RadioOutbox.overlay(db, "a", emptyList()).size)

        setState("a", queued.operationId, OutboxProcessor.SENDING)
        assertFalse("being sent", radio.discard(row("a", queued.operationId)!!, 0))
        setState("a", queued.operationId, OutboxProcessor.PENDING)
        assertTrue(radio.discard(row("a", queued.operationId)!!, 0))

        assertEquals(0, RadioOutbox.overlay(db, "a", emptyList()).size)
    }

    @Test fun discardedLikesRestoreTheStarredStateAndEveryRowOfTheItemGoes() = runBlocking {
        db.librarySongDao().upsertSongs(listOf(LibraryTestData.song("a", "s", albumId = null), LibraryTestData.song("a", "t", albumId = null)))
        val writer = FavoriteIntentWriter(db, changes, {}, scope)
        // "s": liked, unliked, liked again: before the first it was not starred. "t": unliked: before it was starred.
        db.librarySongDao().setStarred("a", "s", 3L)
        db.favoriteDao().insert(Favorite(1L, "s", null, null, true, "a"))
        db.favoriteDao().insert(Favorite(2L, "s", null, null, false, "a"))
        db.favoriteDao().insert(Favorite(3L, "s", null, null, true, "a"))
        db.favoriteDao().insert(Favorite(4L, "t", null, null, false, "a"))
        db.favoriteDao().insert(Favorite(5L, "s", null, null, true, "b"))

        assertFalse("an item with nothing queued", writer.discard("a", 0, "song:other"))
        assertTrue(writer.discard("a", 0, "song:s"))
        assertTrue(writer.discard("a", 0, "song:t"))

        assertNull(db.librarySongDao().getSong("a", "s")!!.starred)
        assertEquals("the unlike is undone: starred again", 4L, db.librarySongDao().getSong("a", "t")!!.starred)
        assertEquals(emptyList<Favorite>(), db.favoriteDao().getForServer("a"))
        assertEquals("another server's like is untouched", 1, db.favoriteDao().getForServer("b").size)
    }

    @Test fun aDiscardedLikeOfAnAlbumAndAnArtistRevertsThem() = runBlocking {
        db.libraryAlbumDao().upsertAlbums(listOf(LibraryTestData.album("a", "al", starred = 9L)))
        db.libraryArtistDao().upsertArtists(listOf(LibraryTestData.artist("a", "ar", starred = 9L)))
        val writer = FavoriteIntentWriter(db, changes, {}, scope)
        db.favoriteDao().insert(Favorite(1L, null, "al", null, true, "a"))
        db.favoriteDao().insert(Favorite(2L, null, null, "ar", true, "a"))

        assertTrue(writer.discard("a", 0, "album:al")); assertTrue(writer.discard("a", 0, "artist:ar"))

        assertNull(db.libraryAlbumDao().getAlbum("a", "al")!!.starred)
        assertNull(db.libraryArtistDao().getArtist("a", "ar")!!.starred)
    }
}
