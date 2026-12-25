package com.gesaracino.cithara.library.outbox

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.LibraryTestData
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.playlist.PlaylistCreateIntent
import com.gesaracino.cithara.library.playlist.PlaylistMetadataIntent
import com.gesaracino.cithara.library.playlist.PlaylistMetadataOutbox
import com.gesaracino.cithara.library.podcast.PodcastIntent
import com.gesaracino.cithara.library.podcast.PodcastOutbox
import com.gesaracino.cithara.library.queue.QueueSnapshotOutbox
import com.gesaracino.cithara.library.radio.RadioOutbox
import com.gesaracino.cithara.library.rating.RatingIntent
import com.gesaracino.cithara.library.rating.RatingItemType
import com.gesaracino.cithara.library.rating.RatingOutbox
import com.gesaracino.cithara.library.shares.ShareMetadataIntent
import com.gesaracino.cithara.library.shares.ShareRevocation
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.ui.offline.stateLabel
import com.gesaracino.cithara.model.PendingPlay
import com.google.gson.Gson
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The list of changes that wait to sync (OUX-3.09): what is listed for one server, with the item's name where Room
 * knows it and the state a person sees; likes and plays are in it, confirmed rows and other servers are not, and
 * the count is the length of the list.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class UnsentChangesListTest {
    private lateinit var db: AppDatabase
    private lateinit var list: UnsentChangesList
    private val gson = Gson()
    private var clock = 1_000L

    @Before fun setUp() {
        db = TestDatabases.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        list = UnsentChangesList({ db })
    }

    @After fun tearDown() { db.close() }

    private fun row(server: String, op: String, kind: String, payload: Any, state: String = "pending", key: String = op) = OutboxEntry(
        serverId = server, operationId = op, revision = "rev-$op", kind = kind, orderingKey = key,
        payload = if (payload is String) payload else gson.toJson(payload), createdAt = clock++, nextAttemptAt = 0L, attempts = 0, state = state,
    )

    private suspend fun seedLibrary(server: String) {
        db.libraryAlbumDao().upsertPage(listOf(LibraryTestData.album(server, "a1", name = "Kind of Blue")), emptyList())
        db.librarySongDao().upsertSongs(listOf(LibraryTestData.song(server, "s1", albumId = "a1", title = "So What")))
        db.libraryArtistDao().upsertArtists(listOf(LibraryTestData.artist(server, "r1", name = "Miles Davis")))
    }

    @Test fun theListNamesTheKindTheItemAndTheStateOfEachChange() = runBlocking {
        seedLibrary("A")
        db.outboxDao().put(row("A", "rate-song", RatingOutbox.KIND, RatingIntent(RatingItemType.SONG, "s1", 4)))
        db.outboxDao().put(row("A", "rate-album", RatingOutbox.KIND, RatingIntent(RatingItemType.ALBUM, "a1", 0), state = "refused"))
        db.outboxDao().put(row("A", "rate-artist", RatingOutbox.KIND, RatingIntent(RatingItemType.ARTIST, "r1", 5), state = "auth"))
        db.favoriteDao().insert(Favorite(10L, "s1", null, null, true, "A"))
        db.pendingPlayDao().enqueue(PendingPlay(serverId = "A", songId = "s1", playedAt = 20L))
        db.outboxDao().put(row("A", "queue", QueueSnapshotOutbox.KIND, "{}", state = "conflict"))

        val rows = list.list("A")

        assertEquals(6, rows.size)
        val byKey = rows.associateBy { it.key }
        with(byKey.getValue("outbox:rate-song")) {
            assertEquals(PendingChangeKind.RATING, kind); assertEquals("So What", name); assertEquals(PendingChangeState.WAITING, state)
        }
        with(byKey.getValue("outbox:rate-album")) {
            assertEquals(PendingChangeKind.RATING, kind); assertEquals("Kind of Blue", name); assertEquals(PendingChangeState.REFUSED, state)
        }
        with(byKey.getValue("outbox:rate-artist")) {
            assertEquals("Miles Davis", name); assertEquals(PendingChangeState.SIGN_IN, state)
        }
        with(byKey.getValue("like:song:s1")) {
            assertEquals(PendingChangeKind.LIKE, kind); assertEquals("So What", name); assertEquals(PendingChangeState.WAITING, state)
        }
        with(byKey.values.single { it.kind == PendingChangeKind.PLAY }) { assertEquals("So What", name) }
        with(byKey.getValue("outbox:queue")) {
            assertEquals(PendingChangeKind.QUEUE, kind); assertNull(name); assertEquals(PendingChangeState.CONFLICT, state)
        }
        assertEquals(rows.size, db.serverMutationDao().countUnsent("A"))
        assertEquals(rows.size, list.observeCount("A").first())
    }

    @Test fun anItemRoomDoesNotKnowShowsTheKindAloneAndNeverAnIdOrAnAddress() = runBlocking {
        db.outboxDao().put(row("A", "rate", RatingOutbox.KIND, RatingIntent(RatingItemType.SONG, "unknown-song-id", 3)))
        db.outboxDao().put(row("A", "podcast", PodcastOutbox.KIND, PodcastIntent(PodcastOutbox.ADD, null, null, "https://feed.example.test/rss?token=secret")))
        db.outboxDao().put(row("A", "revoke", ShareRevocation.KIND, """{"id":"share-id-123"}"""))
        db.favoriteDao().insert(Favorite(1L, null, null, "artist-id-9", true, "A"))

        val rows = list.list("A")

        assertEquals(4, rows.size)
        assertTrue(rows.all { it.name == null })
    }

    @Test fun otherServersAndTheBookkeepingRowsOfTheOutboxAreNotListed() = runBlocking {
        db.outboxDao().put(row("A", "rate", RatingOutbox.KIND, RatingIntent(RatingItemType.SONG, "s1", 3)))
        db.outboxDao().put(row("B", "theirs", RatingOutbox.KIND, RatingIntent(RatingItemType.SONG, "s1", 3)))
        db.favoriteDao().insert(Favorite(1L, "s1", null, null, true, "B"))
        db.pendingPlayDao().enqueue(PendingPlay(serverId = "B", songId = "s1", playedAt = 1L))
        for (kind in listOf(QueueSnapshotOutbox.BASELINE, ShareRevocation.CONFIRMED_KIND, "share-edit-confirmed", PodcastOutbox.CONFIRMED_KIND, PodcastOutbox.REMOVED_KIND, "radio-mapping")) {
            db.outboxDao().put(row("A", "bk-$kind", kind, "{}", state = "confirmed"))
        }

        assertEquals(listOf("outbox:rate"), list.list("A").map { it.key })
        assertEquals(1, list.observeCount("A").first())
        assertEquals(3, list.list("B").size)
        assertEquals(emptyList<PendingChange>(), list.list("C"))
        assertEquals(0, list.observeCount("C").first())
    }

    @Test fun anItemLikedSeveralTimesIsOneChangeAndTheNewestWins() = runBlocking {
        db.favoriteDao().insert(Favorite(1L, "s1", null, null, true, "A"))
        db.favoriteDao().insert(Favorite(2L, "s1", null, null, false, "A"))
        db.favoriteDao().insert(Favorite(3L, null, "a1", null, true, "A"))

        val rows = list.list("A")

        assertEquals(listOf("like:song:s1", "like:album:a1"), rows.map { it.key })
        assertEquals(2, list.observeCount("A").first())
    }

    @Test fun everyOutboxStateIsOneOfTheFiveStatesAPersonSees() {
        val expected = mapOf(
            "pending" to PendingChangeState.WAITING, "retry" to PendingChangeState.WAITING, "sending" to PendingChangeState.WAITING,
            "auth" to PendingChangeState.SIGN_IN, "refused" to PendingChangeState.REFUSED, "uncertain" to PendingChangeState.UNCERTAIN,
            "conflict" to PendingChangeState.CONFLICT, "conflict_visibility" to PendingChangeState.CONFLICT,
            "conflict_empty" to PendingChangeState.CONFLICT, "review" to PendingChangeState.CONFLICT,
        )
        for ((state, shown) in expected) assertEquals(state, shown, PendingChangeRules.stateOf(state))
    }

    @Test fun retryIsOfferedOnlyForAStuckChangeWhoseNewAttemptIsSafe() = runBlocking {
        fun add(op: String, kind: String, payload: Any, state: String) = runBlocking { db.outboxDao().put(row("A", op, kind, payload, state)) }
        add("rating-refused", RatingOutbox.KIND, RatingIntent(RatingItemType.SONG, "s1", 1), "refused")
        add("rating-auth", RatingOutbox.KIND, RatingIntent(RatingItemType.SONG, "s1", 1), "auth")
        add("rating-waiting", RatingOutbox.KIND, RatingIntent(RatingItemType.SONG, "s1", 1), "pending")
        add("play-refused", "play-report", """{"songId":"s1","playedAt":1}""", "refused")
        add("play-uncertain", "play-report", """{"songId":"s1","playedAt":1}""", "uncertain")
        add("podcast-add", PodcastOutbox.KIND, PodcastIntent(PodcastOutbox.ADD, null, null, "https://x.example.test"), "refused")
        add("podcast-remove", PodcastOutbox.KIND, PodcastIntent(PodcastOutbox.CHANNEL, "c1", "c1", null), "refused")
        add("playlist-create", PlaylistMetadataOutbox.CREATE, PlaylistCreateIntent("local-playlist:1", "Mix", listOf("s1")), "uncertain")
        add("playlist-tracks", PlaylistMetadataOutbox.TRACKS, """{"playlistId":"p1","action":"append"}""", "refused")
        add("playlist-rename", PlaylistMetadataOutbox.KIND, PlaylistMetadataIntent("p1", "New", null, null), "refused")
        add("playlist-delete", PlaylistMetadataOutbox.DELETE, """{"playlistId":"p1"}""", "uncertain")
        add("radio-create", RadioOutbox.KIND, """{"key":"k","action":"create","name":"FM","stream":"x"}""", "uncertain")
        add("radio-update", RadioOutbox.KIND, """{"key":"k","action":"update","name":"FM","stream":"x"}""", "refused")
        add("share-edit", ShareRevocation.EDIT_KIND, ShareMetadataIntent("sh", "text", null), "refused")
        add("queue-conflict", QueueSnapshotOutbox.KIND, "{}", "conflict")

        val canRetry = list.list("A").associate { it.key.removePrefix("outbox:") to it.canRetry }

        assertEquals(
            mapOf(
                "rating-refused" to true, "rating-auth" to true, "rating-waiting" to false,
                "play-refused" to false, "play-uncertain" to false,
                "podcast-add" to false, "podcast-remove" to true,
                "playlist-create" to false, "playlist-tracks" to false, "playlist-rename" to true, "playlist-delete" to true,
                "radio-create" to false, "radio-update" to true,
                "share-edit" to true, "queue-conflict" to false,
            ),
            canRetry,
        )
    }

    /** Rows an earlier version refused because a server's answer read as "not supported". */
    @Test fun changesStoredAsRefusedForNotBeingSupportedAreStillShownAndCanBeTriedAgain() = runBlocking {
        fun add(op: String, kind: String, payload: String) = runBlocking { db.outboxDao().put(row("A", op, kind, payload, "refused")) }
        add("podcast", PodcastOutbox.KIND, """{"action":"channel","id":"c1","channelId":"c1","reason":"NOT_SUPPORTED"}""")
        add("share", ShareRevocation.KIND, """{"id":"sh"}""")
        add("station", RadioOutbox.KIND, """{"key":"k","action":"update","name":"FM","stream":"x","reason":"not-supported"}""")
        db.favoriteDao().insert(Favorite(10L, "s1", null, null, true, "A", "NOT_SUPPORTED"))

        val changes = list.list("A")

        assertEquals(4, changes.size)
        for (change in changes) {
            assertEquals(change.key, PendingChangeState.REFUSED, change.state)
            assertTrue("${change.key}: Retry", change.canRetry)
            assertTrue("${change.key}: a text", change.stateLabel() != 0)
        }
    }

    @Test fun playlistRowsNameThePlaylistFromRoomOrFromTheCreation() = runBlocking {
        db.playlistDao().insertFor("A", com.gesaracino.cithara.subsonic.models.Playlist("p1", "Evening"))
        db.outboxDao().put(row("A", "rename", PlaylistMetadataOutbox.KIND, PlaylistMetadataIntent("p1", "Dinner", null, null), key = "playlist:p1"))
        db.outboxDao().put(row("A", "create", PlaylistMetadataOutbox.CREATE, PlaylistCreateIntent("local-playlist:9", "Road trip", listOf("s1")), key = "playlist:local-playlist:9"))

        val names = list.list("A").associate { it.key to it.name }

        assertEquals("Evening", names["outbox:rename"])
        assertEquals("Road trip", names["outbox:create"])
        assertFalse(names.values.any { it?.startsWith("p1") == true || it?.contains("local-playlist") == true })
    }

    @Test fun theReasonOfAStationRowReachesTheListAndItsLabel() = runBlocking {
        db.serverDao().insertNew(com.gesaracino.cithara.model.Server("A", "A", "user", "secret", "https://example.test", 0, false, null))
        val store = com.gesaracino.cithara.subsonic.profile.ServerProfileStore(
            InstrumentationRegistry.getInstrumentation().targetContext.getSharedPreferences("unsent-radio-profiles", android.content.Context.MODE_PRIVATE).also { it.edit().clear().commit() })
        val cases = listOf(
            Triple(com.gesaracino.cithara.library.radio.RadioRead.Unsupported, "refused", com.gesaracino.cithara.R.string.pending_change_state_not_supported),
            Triple(com.gesaracino.cithara.library.radio.RadioRead.NotAuthorized, "refused", com.gesaracino.cithara.R.string.pending_change_state_not_allowed),
            Triple(com.gesaracino.cithara.library.radio.RadioRead.ServerProblem, "retry", com.gesaracino.cithara.R.string.pending_change_state_server_problem),
        )
        for ((read, state, label) in cases) {
            val changes = com.gesaracino.cithara.library.sync.ServerChangeCounter()
            val outbox = RadioOutbox(db, changes, { read }, { _, revision, _, _ -> WriteResult.Confirmed(revision) }, { false },
                { com.gesaracino.cithara.library.radio.RadioCapabilities.forServer(it, store) })
            val key = outbox.create("A", 0, "FM $state $label", "https://s.test", null)!!
            OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox)).run("A")
            assertEquals(state, db.outboxDao().get("A", "radio:$key")!!.state)
            val change = list.list("A").single { it.name == "FM $state $label" }
            assertEquals(label.toString(), label, change.stateLabel())
            db.outboxDao().deleteKindForKey("A", "radio:$key", RadioOutbox.KIND)
        }
        // A refusal after sending, and a row with no reason at all.
        val changes = com.gesaracino.cithara.library.sync.ServerChangeCounter()
        val refusing = RadioOutbox(db, changes, { com.gesaracino.cithara.library.radio.RadioRead.Fresh(emptyList()) }, { _, revision, _, _ -> WriteResult.Confirmed(revision) }, { false },
            { com.gesaracino.cithara.library.radio.RadioCapabilities.forServer(it, store) },
            { _, revision, _, _ -> PreparedWriteAnswer(WriteResult.Refused(revision, "SUBSONIC_70"), evidence = com.gesaracino.cithara.subsonic.capability.AnswerEvidence.NotFound(true)) })
        refusing.create("A", 0, "refused after sending", "https://s.test", null)
        OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(refusing)).run("A")
        assertEquals(com.gesaracino.cithara.R.string.pending_change_state_refused, list.list("A").single { it.name == "refused after sending" }.stateLabel())
        db.outboxDao().put(row("A", "no-reason", RadioOutbox.KIND, """{"key":"k","action":"update","name":"no reason","stream":"x"}""", state = "refused"))
        assertEquals(com.gesaracino.cithara.R.string.pending_change_state_not_saved, list.list("A").single { it.name == "no reason" }.stateLabel())
    }
}
