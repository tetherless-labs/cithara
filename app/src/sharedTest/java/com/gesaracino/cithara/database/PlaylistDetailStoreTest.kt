package com.gesaracino.cithara.database

import androidx.annotation.OptIn
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.library.playlist.PlaylistDetailStore
import com.gesaracino.cithara.model.PlaylistSong
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class PlaylistDetailStoreTest {
    @get:Rule val instant = InstantTaskExecutorRule()
    private lateinit var db: AppDatabase
    private lateinit var store: PlaylistDetailStore

    @Before fun setup() {
        db = TestDatabases.inMemory(InstrumentationRegistry.getInstrumentation().targetContext)
        store = PlaylistDetailStore(db)
        for (server in listOf("A", "B")) {
            db.playlistDao().insertFor(server, Playlist("p", "$server name").apply {
                songCount = 1; duration = 100; lastPlayed = 123; owner = "owner"; readonly = true
                allowedUsers = listOf("editor"); isUniversal = false
            })
            db.playlistSongDao().insertAllFor(server, listOf(PlaylistSong("p", "one", "one", null, null, 1, null, 100, null, null)))
            db.pinnedPlaylistDao().pin(server, "p")
            db.syncedPlaylistDao().add("p", server)
        }
    }
    @After fun close() = db.close()

    private fun detail(count: Int, duration: Long) = Playlist("p", "remote name").apply {
        songCount = count; this.duration = duration; isUniversal = true
    }

    @Test fun changedTracksAndSummaryAreScopedAndPreserveLocalMetadata() {
        store.save("A", detail(2, 350), listOf(Child("one"), Child("two")))
        val row = db.playlistDao().getAll("A").getOrAwaitValue().single()
        assertEquals(2, row.songCount); assertEquals(350L, row.duration)
        assertEquals("A name", row.name); assertEquals(123L, row.lastPlayed)
        assertEquals("owner", row.owner); assertEquals(true, row.readonly)
        assertEquals(listOf("editor"), row.allowedUsers); assertEquals(true, row.isUniversal)
        assertEquals(listOf("one", "two"), db.playlistSongDao().getSongsForPlaylistSync("A", "p").map { it.id })
        assertTrue(db.pinnedPlaylistDao().isPinned("A", "p"))
        assertEquals(listOf("p"), db.syncedPlaylistDao().getAllSynced("A").map { it.id })
        val other = db.playlistDao().getAllSync("B").single()
        assertEquals("B name", other.name); assertEquals(1, other.songCount); assertEquals(100L, other.duration)
        assertEquals(false, other.isUniversal)
        assertEquals(listOf("one"), db.playlistSongDao().getSongsForPlaylistSync("B", "p").map { it.id })
        assertTrue(db.pinnedPlaylistDao().isPinned("B", "p"))
        assertEquals(1, db.syncedPlaylistDao().getAllSynced("B").size)
    }

    @Test fun sameTrackIdsAndEmptyAnswersStillUpdateSummary() {
        store.save("A", detail(1, 180), listOf(Child("one")))
        assertEquals(180L, db.playlistDao().getAllSync("A").single().duration)
        store.save("A", detail(0, 0), emptyList())
        assertEquals(0, db.playlistDao().getAllSync("A").single().songCount)
        assertEquals(0L, db.playlistDao().getAllSync("A").single().duration)
        assertTrue(db.playlistSongDao().getSongsForPlaylistSync("A", "p").isEmpty())
        store.save("A", detail(0, 7), emptyList())
        assertEquals(7L, db.playlistDao().getAllSync("A").single().duration)
    }

    @Test fun authoritativeSnapshotRetainsDuplicateOccurrencesAndIsServerScoped() {
        val songs = listOf(Child("one"), Child("two"), Child("one"))
        store.save("A", detail(3, 300), songs)
        assertEquals(listOf("one", "two", "one"), PlaylistDetailStore.readSnapshot(db, "A", "p")!!.map { it.id })
        assertNull(PlaylistDetailStore.readSnapshot(db, "B", "p"))
    }

    @Test fun trackFailureRollsBackSummaryAndTracks() {
        db.openHelper.writableDatabase.execSQL("CREATE TRIGGER reject_song BEFORE INSERT ON playlist_song BEGIN SELECT RAISE(ABORT, 'test'); END")
        try {
            store.save("A", detail(2, 350), listOf(Child("two")))
            fail("insert should fail")
        } catch (_: android.database.sqlite.SQLiteException) { }
        val row = db.playlistDao().getAllSync("A").single()
        assertEquals(1, row.songCount); assertEquals(100L, row.duration); assertEquals(false, row.isUniversal)
        assertEquals(listOf("one"), db.playlistSongDao().getSongsForPlaylistSync("A", "p").map { it.id })
    }
}
