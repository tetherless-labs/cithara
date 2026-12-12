package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.model.PlaylistSong
import com.gesaracino.cithara.subsonic.models.Playlist
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * `LibraryMaintenanceDao.purgeServer` and `cachedServerIds` over the playlist tables and the favorite
 * outbox (OD-2, P5-T3), on an in-memory [AppDatabase]. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class PlaylistPurgeTest {

    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun seed(serverId: String) {
        db.playlistDao().insertAllFor(serverId, listOf(Playlist("p1").apply { name = "One" }, Playlist("p2").apply { name = "Two" }))
        db.playlistSongDao().insertAllFor(
            serverId,
            listOf(
                PlaylistSong("p1", "s1", "T1", "Artist", "Album", 1, null, 100, null, null),
                PlaylistSong("p1", "s2", "T2", "Artist", "Album", 2, null, 100, null, null),
            ),
        )
        db.pinnedPlaylistDao().pin(serverId, "p1")
        db.syncedPlaylistDao().add("p1", serverId)
    }

    private fun serverRows(table: String, column: String, serverId: String): Int =
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table WHERE $column = ?", arrayOf(serverId)).use {
            it.moveToFirst()
            it.getInt(0)
        }

    @Test
    fun purgingOneServerRemovesOnlyItsPlaylistRowsAndQueuedFavorites() = runBlocking {
        seed("A")
        seed("B")
        db.favoriteDao().insert(Favorite(1L, "song-a", null, null, true, "A"))
        db.favoriteDao().insert(Favorite(2L, "song-b", null, null, true, "B"))
        db.favoriteDao().insert(Favorite(3L, "song-b2", null, null, false, "B"))
        // A queued change from before v27 belongs to no server: nothing may purge it.
        db.favoriteDao().insert(Favorite(4L, "song-legacy", null, null, true, null))

        db.libraryMaintenanceDao().purgeServer("B")

        for (table in listOf("playlist", "playlist_song", "pinned_playlist")) {
            assertEquals("B's rows of $table", 0, serverRows(table, "server_id", "B"))
        }
        assertEquals(0, serverRows("synced_playlist", "serverId", "B"))
        assertEquals(0, serverRows("favorite", "server_id", "B"))

        assertEquals(2, serverRows("playlist", "server_id", "A"))
        assertEquals(2, serverRows("playlist_song", "server_id", "A"))
        assertEquals(1, serverRows("pinned_playlist", "server_id", "A"))
        assertEquals(1, serverRows("synced_playlist", "serverId", "A"))
        assertEquals(1, serverRows("favorite", "server_id", "A"))
        assertEquals(listOf("song-legacy", "song-a").sorted(), db.favoriteDao().all.mapNotNull { it.songId }.sorted())
        db.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }
    }

    @Test
    fun purgingAServerWithoutPlaylistRowsIsHarmless() = runBlocking {
        seed("A")
        db.libraryMaintenanceDao().purgeServer("B")
        assertEquals(2, serverRows("playlist", "server_id", "A"))
    }

    @Test
    fun cachedServerIdsCoverThePlaylistAndFavoriteTablesButNeverTheEmptyOrNullOwner() = runBlocking {
        val dao = db.libraryMaintenanceDao()
        assertEquals(emptyList<String>(), dao.cachedServerIds())

        // Rows without an owner: playlist rows not assigned yet, and a favorite from before v27.
        val sqlite = db.openHelper.writableDatabase
        sqlite.execSQL("INSERT INTO playlist (server_id, id, name, duration) VALUES ('', 'legacy', 'Legacy', 1)")
        sqlite.execSQL("INSERT INTO pinned_playlist (server_id, playlistId) VALUES ('', 'legacy')")
        db.favoriteDao().insert(Favorite(10L, "legacy-song", null, null, true, null))
        assertEquals(emptyList<String>(), dao.cachedServerIds())

        db.playlistDao().insertFor("P", Playlist("p1"))
        db.pinnedPlaylistDao().pin("Q", "p1")
        db.syncedPlaylistDao().add("p1", "S")
        db.favoriteDao().insert(Favorite(11L, "song", null, null, true, "F"))
        assertEquals(listOf("F", "P", "Q", "S"), dao.cachedServerIds().sorted())
    }
}
