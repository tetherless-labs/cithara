package com.gesaracino.cithara.library.server

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.LibraryTestData.LIST_ALL
import com.gesaracino.cithara.database.LibraryTestData.LIST_ARTISTS
import com.gesaracino.cithara.database.LibraryTestData.SERVER_A
import com.gesaracino.cithara.database.LibraryTestData.SERVER_B
import com.gesaracino.cithara.database.LibraryTestData.album
import com.gesaracino.cithara.database.LibraryTestData.artist
import com.gesaracino.cithara.database.LibraryTestData.artistEntry
import com.gesaracino.cithara.database.LibraryTestData.entry
import com.gesaracino.cithara.database.LibraryTestData.song
import com.gesaracino.cithara.database.LibraryTestData.syncState
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.library.entity.LibraryAlbumExtrasEntity
import com.gesaracino.cithara.database.library.entity.LibraryGenreEntity
import com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity
import com.gesaracino.cithara.library.album.insertTestServer
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.model.Chronology
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.model.LyricsCache
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.model.PendingPlay
import com.gesaracino.cithara.model.PlaylistSong
import com.gesaracino.cithara.subsonic.models.Playlist
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * X-1, cross-feature isolation (S16, AC-12 and the artist analogue). Two servers fill every
 * server-scoped table of one database: albums, artists, songs (some starred), list entries, sync
 * state, playlists with songs, pins, synced flags, queued favorites, and the play history
 * (`chronology`, `chronology_play`); plus the `download` rows, which a purge never touches (they go with the server itself). Server B is purged through the production path,
 * [LibraryCacheCleaner.purge], built like `LibraryGraph.cacheCleaner`. Server A, the favorite row
 * without a server, the `server` rows and the downloads must come out identical, and B must have
 * no row left in any table.
 *
 * The play history of a deleted server is purged with its other data (decision of 2026-11-21,
 * closes OI-P5-4), and so are its queued plays (`pending_play`, SYNC-003), the saved extras of its artist pages
 * (`library_artist_extras`, AOS-2) the saved notes of its album pages (`library_album_extras`, AOS-3) its saved genres (`library_genre`, AOS-6) and its saved song lists (`library_saved_song_list`, AOS-11). Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class ServerPurgeIsolationTest {

    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope

    /** Every server-scoped table with the column that holds the server id. */
    private val scopedTables = linkedMapOf(
        "library_album" to "server_id",
        "library_album_list_entry" to "server_id",
        "library_song" to "server_id",
        "library_sync_state" to "server_id",
        "library_artist" to "server_id",
        "library_artist_list_entry" to "server_id",
        "playlist" to "server_id",
        "playlist_song" to "server_id",
        "pinned_playlist" to "server_id",
        "synced_playlist" to "serverId",
        "favorite" to "server_id",
        "chronology" to "server",
        "chronology_play" to "server",
        "internet_radio_station_cache" to "server_id",
        "pending_play" to "server_id",
        "outbox_entry" to "server_id",
        "library_artist_extras" to "server_id",
        "library_album_extras" to "server_id",
        "library_genre" to "server_id",
        "library_saved_song_list" to "server_id",
        "user_item_state" to "server_id",
        "lyrics_cache" to "server_id",
        "queue" to "server_id",
    )

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After
    fun tearDown() {
        scope.cancelAndJoinBlocking()
        db.close()
    }

    private suspend fun seed(serverId: String) {
        db.outboxDao().put(OutboxEntry(serverId, "op", "revision", "test", "item", "{}", 1, 1, 0, "pending"))
        // Ratings (v35): the same song and album ids on both servers, one with a queued value.
        db.userItemStateDao().confirm(serverId, "SONG", "s1", 4, 1_700_000_010_000L)
        db.userItemStateDao().setPending(serverId, "SONG", "s1", 2)
        db.userItemStateDao().confirm(serverId, "ALBUM", "a1", 5, 1_700_000_011_000L)
        // Library: albums (one starred), their list entries, songs (one starred), artists (one starred).
        db.libraryAlbumDao().upsertPage(
            albums = listOf(album(serverId, "a1"), album(serverId, "a2", starred = 1_700_000_000_000L), album(serverId, "a3")),
            entries = listOf(
                entry(serverId, LIST_ALL, "a1", position = 0),
                entry(serverId, LIST_ALL, "a2", position = 1),
                entry(serverId, LIST_ALL, "a3", position = 2),
            ),
        )
        db.librarySongDao().upsertSongs(
            listOf(
                song(serverId, "s1", albumId = "a1"),
                song(serverId, "s2", albumId = "a1", track = 2, starred = 1_700_000_000_000L),
                song(serverId, "s3", albumId = "a2"),
            ),
        )
        db.libraryArtistDao().upsertPage(
            artists = listOf(artist(serverId, "ar1"), artist(serverId, "ar2", starred = 1_700_000_000_000L)),
            entries = listOf(
                artistEntry(serverId, LIST_ARTISTS, "ar1", position = 0),
                artistEntry(serverId, LIST_ARTISTS, "ar2", position = 1),
            ),
        )
        db.librarySyncStateDao().upsert(syncState(serverId, "ALBUM_CATALOGUE", "all", lastSuccessAt = 1_000L, generation = 3L))
        db.librarySyncStateDao().upsert(syncState(serverId, "ALBUM_DETAIL", "a1", lastSuccessAt = 1_000L))
        db.librarySyncStateDao().upsert(syncState(serverId, "ARTIST_INDEX", "all", lastSuccessAt = 1_000L))
        db.librarySyncStateDao().upsert(syncState(serverId, "PLAYLIST_CATALOGUE", "all", lastSuccessAt = 1_000L))
        db.librarySyncStateDao().upsert(syncState(serverId, "GENRE_INDEX", "all", lastSuccessAt = 1_000L))
        db.librarySyncStateDao().upsert(syncState(serverId, "STARRED", "all", lastAttemptAt = 2_000L, lastError = "NETWORK"))
        db.librarySyncStateDao().upsert(syncState(serverId, "SERVER_FINGERPRINT", "all").copy(changeToken = "2:a1", lastFullPassAt = 500L))

        // Playlists with songs, a pin, a synced flag.
        db.playlistDao().insertAllFor(
            serverId,
            listOf(Playlist("p1").apply { name = "One $serverId" }, Playlist("p2").apply { name = "Two $serverId" }),
        )
        db.playlistSongDao().insertAllFor(
            serverId,
            listOf(
                PlaylistSong("p1", "ps1", "T1", "Artist", "Album", 1, null, 100, null, null),
                PlaylistSong("p1", "ps2", "T2", "Artist", "Album", 2, null, 100, null, null),
                PlaylistSong("p2", "ps3", "T3", "Artist", "Album", 1, null, 100, null, null),
            ),
        )
        db.pinnedPlaylistDao().pin(serverId, "p1")
        db.syncedPlaylistDao().add("p1", serverId)

        // Play history: the same song played on both servers (the key is (server, id)), plus a second one.
        // Each play is saved as the app saves it (the song's row and one play row); song-1 is played twice.
        db.chronologyDao().savePlay(Chronology("song-1", timestamp = 1_700_000_001_000L, server = serverId))
        db.chronologyDao().savePlay(Chronology("song-2", timestamp = 1_700_000_002_000L, server = serverId))
        db.chronologyDao().savePlay(Chronology("song-1", timestamp = 1_700_000_003_000L, server = serverId))

        // Radio stations cached from the server: the same station id on both servers (the key is (server_id, id)).
        db.internetRadioStationDao().insertAllFor(
            serverId,
            listOf(
                InternetRadioStationCache(id = "radio-1", name = "One $serverId", streamUrl = "https://radio.example/1"),
                InternetRadioStationCache(id = "radio-2", name = "Two $serverId", streamUrl = "https://radio.example/2"),
            ),
        )

        // Plays waiting to be sent (SYNC-003): the same song queued on both servers, one with a counted failure.
        db.pendingPlayDao().enqueue(PendingPlay(serverId = serverId, songId = "song-1", playedAt = 1_700_000_001_000L))
        db.pendingPlayDao().enqueue(PendingPlay(serverId = serverId, songId = "song-1", playedAt = 1_700_000_002_000L, attempts = 2))

        // The saved top songs and info of the artist page (AOS-2): the same artist id on both servers, one with only the info.
        db.libraryArtistExtrasDao().saveInfo(serverId, "ar1", "{\"biography\":\"Bio of $serverId\"}", 1_700_000_003_000L)
        db.libraryArtistExtrasDao().saveTopSongs(serverId, "ar1", "[]", 1_700_000_004_000L)
        db.libraryArtistExtrasDao().saveInfo(serverId, "ar2", "{}", 1_700_000_005_000L)

        // The saved notes of the album page (AOS-3): the same album id on both servers, one answered with nothing.
        db.libraryAlbumExtrasDao().save(LibraryAlbumExtrasEntity(serverId, "al1", "{\"notes\":\"Notes of $serverId\"}", 1_700_000_006_000L))
        db.libraryAlbumExtrasDao().save(LibraryAlbumExtrasEntity(serverId, "al2", "{}", 1_700_000_007_000L))

        // The saved genres (AOS-6): the same genre name on both servers.
        db.libraryGenreDao().replaceAll(
            serverId,
            listOf(LibraryGenreEntity(serverId, "Rock", 120, 12, 0), LibraryGenreEntity(serverId, "Blues", 30, 3, 1)),
        )

        // The saved last pick of Home's Discovery (AOS-11): the same key on both servers, and a second folder.
        db.librarySavedSongListDao().save(LibrarySavedSongListEntity(serverId, "discovery|all", "[{\"id\":\"s1\"}]", 1_700_000_008_000L))
        db.librarySavedSongListDao().save(LibrarySavedSongListEntity(serverId, "discovery|F1", "[]", 1_700_000_009_000L))

        // Cached lyrics (v35): the same song id on both servers (the key is (server_id, song_id)).
        db.lyricsDao().insert(LyricsCache(serverId, "song-1", "Artist", "Title", "Lyrics of $serverId"))
        db.lyricsDao().insert(LyricsCache(serverId, "song-2", "Artist", "Title 2", "More lyrics of $serverId"))

        // The saved queue (v35): the same songs in the same positions on both servers (the key is (server_id, track_order)).
        db.queueDao().insertAll(
            listOf(
                Queue(Child("song-1")).apply { this.serverId = serverId; trackOrder = 0 },
                Queue(Child("song-2")).apply { this.serverId = serverId; trackOrder = 1 },
            ),
        )
    }

    @Test
    fun purgingServerBRemovesEveryRowOfBAndChangesNothingElse() = runBlocking {
        db.insertTestServer(SERVER_A)
        db.insertTestServer(SERVER_B)
        seed(SERVER_A)
        seed(SERVER_B)
        // The outbox: queued stars of each server, and one from before v27 that belongs to none.
        db.favoriteDao().insert(Favorite(1L, "song-a1", null, null, true, SERVER_A))
        // Rows the server definitively refused (v37) are purged with their server like any other queued change.
        db.favoriteDao().insert(Favorite(2L, "song-a2", null, null, false, SERVER_A, "SUBSONIC_50"))
        db.favoriteDao().insert(Favorite(3L, "song-b1", null, null, true, SERVER_B))
        db.favoriteDao().insert(Favorite(4L, null, "album-b", null, true, SERVER_B, "SUBSONIC_50"))
        db.favoriteDao().insert(Favorite(5L, "song-legacy", null, null, true, null, "SUBSONIC_10"))
        // Downloads are per server but are deleted with the server (a later task), never by a library purge: a purge must not touch them.
        db.downloadDao().insert(Download("dl-1", downloadState = 1, serverId = SERVER_A).apply { title = "Downloaded One"; album = "Album"; duration = 200 })
        db.downloadDao().insert(Download("dl-2", downloadState = 1, serverId = SERVER_B).apply { title = "Downloaded Two"; album = "Album"; duration = 210 })
        db.downloadDao().insert(Download("dl-3", downloadState = 1, serverId = SERVER_B).apply { title = "Downloaded Three"; album = "Album"; duration = 220 })
        // An episode download is a download row of type podcast: a library purge leaves it like a song.
        db.downloadDao().insert(Download("stream-b1", downloadState = 1, serverId = SERVER_B).apply { title = "Episode"; type = "podcast"; duration = 1800 })
        // A station the user created on the device lives in the radio table under no server (''): a purge never touches it.
        db.internetRadioStationDao().insert(
            InternetRadioStationCache(id = "local_1", name = "My station", streamUrl = "https://radio.example/mine", source = InternetRadioStationCache.SOURCE_LOCAL),
        )

        // Every table is filled for both servers (the test would prove nothing against an empty one).
        for ((table, column) in scopedTables) {
            assertTrue("$table must hold rows of A", count(table, column, SERVER_A) > 0)
            assertTrue("$table must hold rows of B", count(table, column, SERVER_B) > 0)
        }
        assertEquals(4, db.downloadDao().allServersSync.size)

        // A new server-scoped table must be added to this test (and to the purge) before it ships.
        assertEquals(
            "a server-scoped table is not covered by this test",
            scopedTables.keys,
            // `download` has a server_id too but is not purged with the library: it goes with the server itself.
            serverScopedTablesInTheSchema().toSet() - "download",
        )

        val beforeA = scopedTables.mapValues { (table, column) -> snapshot(table, "WHERE $column = ?", SERVER_A) }
        val beforeLegacyFavorite = snapshot("favorite", "WHERE server_id IS NULL")
        val beforeServers = snapshot("server", "")
        val beforeDownloads = snapshot("download", "")
        val beforeLocalStation = snapshot("internet_radio_station_cache", "WHERE server_id = ''")
        val purged = mutableListOf<String>()

        // The production path, built like LibraryGraph.cacheCleaner.
        val cleaner = LibraryCacheCleaner(
            coordinator = SyncCoordinator(scope),
            maintenanceDao = db.libraryMaintenanceDao(),
            serverDao = db.serverDao(),
            scope = scope,
            onPurged = { purged += it },
        )
        cleaner.purge(SERVER_B)
        assertEquals("2:a1", db.librarySyncStateDao().get(SERVER_A, "SERVER_FINGERPRINT", "all")?.changeToken)
        assertEquals(null, db.librarySyncStateDao().get(SERVER_B, "SERVER_FINGERPRINT", "all"))
        for (resource in listOf("PLAYLIST_CATALOGUE", "GENRE_INDEX")) {
            assertEquals(1_000L, db.librarySyncStateDao().get(SERVER_A, resource, "all")?.lastSuccessAt)
            assertEquals(null, db.librarySyncStateDao().get(SERVER_B, resource, "all"))
        }

        assertEquals("the background controller is told", listOf(SERVER_B), purged)
        for ((table, column) in scopedTables) {
            assertEquals("B must have no row left in $table", 0, count(table, column, SERVER_B))
            assertEquals("A must be unchanged in $table", beforeA.getValue(table), snapshot(table, "WHERE $column = ?", SERVER_A))
        }
        assertEquals("the refused like of A is kept untouched", listOf(2L to "SUBSONIC_50"),
            db.favoriteDao().getForServer(SERVER_A).filter { it.refusalCode != null }.map { it.timestamp to it.refusalCode })
        assertTrue("no refused like of B is left", db.favoriteDao().getForServer(SERVER_B).none { it.refusalCode != null })
        assertEquals("the queued change without a server is kept", beforeLegacyFavorite, snapshot("favorite", "WHERE server_id IS NULL"))
        assertFalse(beforeLegacyFavorite.isEmpty())
        assertEquals("the server rows are not the purge's business", beforeServers, snapshot("server", ""))
        assertEquals("the downloads are untouched", beforeDownloads, snapshot("download", ""))
        assertFalse(beforeLocalStation.isEmpty())
        assertEquals("the stations that belong to no server are kept", beforeLocalStation, snapshot("internet_radio_station_cache", "WHERE server_id = ''"))
        assertEquals(4, db.downloadDao().allServersSync.size)
        db.openHelper.readableDatabase.query("PRAGMA foreign_key_check").use { assertEquals(0, it.count) }
        assertEquals("nothing is left that names B as a cached server", listOf(SERVER_A), db.libraryMaintenanceDao().cachedServerIds())
    }

    private fun count(table: String, column: String, serverId: String): Int =
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM `$table` WHERE `$column` = ?", arrayOf(serverId)).use {
            it.moveToFirst()
            it.getInt(0)
        }

    /** Every row of [table] matching [where] as text, sorted. */
    private fun snapshot(table: String, where: String, vararg args: String): List<String> =
        db.openHelper.readableDatabase.query("SELECT * FROM `$table` $where", args).use { cursor ->
            val rows = mutableListOf<String>()
            while (cursor.moveToNext()) {
                rows += (0 until cursor.columnCount).joinToString("|") { i ->
                    "${cursor.getColumnName(i)}=" + if (cursor.isNull(i)) "NULL" else cursor.getString(i)
                }
            }
            rows.sorted()
        }

    /** Tables that have a column holding a server id, found in the live schema. */
    private fun serverScopedTablesInTheSchema(): List<String> {
        val sqlite = db.openHelper.readableDatabase
        val tables = sqlite.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { c ->
            val names = mutableListOf<String>()
            while (c.moveToNext()) names += c.getString(0)
            names
        }
        return tables.filter { table ->
            sqlite.query("PRAGMA table_info(`$table`)").use { c ->
                var scoped = false
                while (c.moveToNext()) {
                    if (c.getString(c.getColumnIndexOrThrow("name")) in setOf("server_id", "serverId", "server")) scoped = true
                }
                scoped
            }
        }
    }
}
