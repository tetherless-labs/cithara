package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.media3.common.util.UnstableApi
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.migration.PlaylistServerScopeSpec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Migration 27 to 28 (P5-T3): Room rebuilds `playlist`, `pinned_playlist` and `playlist_song` with a
 * `server_id` key column, then [PlaylistServerScopeSpec] remaps the keep-synced flags from URLs to
 * server ids and assigns the active server to the `''` rows.
 *
 * Each test creates the starting version from the exported schema, fills it with raw SQL, migrates
 * it with [MigrationTestHelper.runMigrationsAndValidate] (with the same spec class the app passes to
 * its builder), then reopens the file through [AppDatabase]. It never uses
 * `AppDatabase.getInstance()`. The SQL is Android 7 safe.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class AppDatabaseMigration27To28Test {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    // MigrationTestHelper creates the file with the target context, so open it with the same one.
    private val context: Context = instrumentation.targetContext

    /** What the spec sees as the active server id; the tests set it before migrating. */
    private var activeServerId: String? = null

    @get:Rule
    val helper = MigrationTestHelper(
        instrumentation,
        AppDatabase::class.java,
        listOf(PlaylistServerScopeSpec { activeServerId }),
    )

    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private var roomDb: AppDatabase? = null

    @After
    fun tearDown() {
        roomDb?.close()
        roomDb = null
        context.deleteDatabase(TEST_DB)
    }

    @Test
    fun withAnActiveServerEveryRowIsKeptAndAssignedAndTheFlagsAreRemapped() {
        activeServerId = "s1"
        val v27 = helper.createDatabase(TEST_DB, 27)
        insertFixture(v27)
        val before = snapshotOfTheOtherTables(v27)
        v27.close()

        // Validates the migrated schema against 28.json (the `true` also validates dropped tables).
        helper.runMigrationsAndValidate(TEST_DB, 28, true).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        val sqlite = db.openHelper.readableDatabase

        assertEquals(
            listOf("p1|s1|999", "p2|s1|0", "p3|s1|0"),
            rows(sqlite, "SELECT id, server_id, lastPlayed FROM playlist ORDER BY id").map { it.joinToString("|") },
        )
        assertEquals(
            listOf("ps-a", "ps-b", "ps-c", "ps-d"),
            rows(sqlite, "SELECT id FROM playlist_song WHERE server_id = 's1' ORDER BY id").map { it[0] },
        )
        assertEquals(4, db.countRows("playlist_song"))
        assertEquals(
            listOf("p1|s1", "p3|s1"),
            rows(sqlite, "SELECT playlistId, server_id FROM pinned_playlist ORDER BY playlistId").map { it.joinToString("|") },
        )
        // The duplicate (the same playlist through the local address) and the unknown server are gone.
        assertEquals(
            listOf("p1|s1", "p2|s1"),
            rows(sqlite, "SELECT playlistId, serverId FROM synced_playlist ORDER BY playlistId").map { it.joinToString("|") },
        )
        assertNoForeignKeyProblems(sqlite)
        assertEquals(before, snapshotOfTheOtherTables(sqlite))

        // The DAOs read the migrated rows.
        assertEquals(listOf("p1", "p2", "p3"), db.playlistDao().getAllSync("s1").map { it.id }.sorted())
        assertEquals(999L, db.playlistDao().getAllSync("s1").first { it.id == "p1" }.lastPlayed)
        assertTrue(db.playlistDao().getAllSync("s2").isEmpty())
        assertTrue(db.pinnedPlaylistDao().isPinned("s1", "p1"))
        assertEquals(listOf("p1", "p2"), db.syncedPlaylistDao().getAllSynced("s1").map { it.id }.sorted())
        assertEquals(2, db.playlistSongDao().getSongsForPlaylistSync("s1", "p1").size)
    }

    @Test
    fun withoutAnActiveServerTheRowsKeepAnEmptyServerIdAndTheFlagsGoToTheNewestMatch() {
        activeServerId = null
        val v27 = helper.createDatabase(TEST_DB, 27)
        insertFixture(v27)
        val before = snapshotOfTheOtherTables(v27)
        v27.close()

        helper.runMigrationsAndValidate(TEST_DB, 28, true).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        val sqlite = db.openHelper.readableDatabase

        assertEquals(
            listOf("p1||999", "p2||0", "p3||0"),
            rows(sqlite, "SELECT id, server_id, lastPlayed FROM playlist ORDER BY id").map { it.joinToString("|") },
        )
        assertEquals(4, rows(sqlite, "SELECT id FROM playlist_song WHERE server_id = ''").size)
        assertEquals(2, rows(sqlite, "SELECT playlistId FROM pinned_playlist WHERE server_id = ''").size)
        // s2 shares the address and is newer, so it gets the flag that matched both; the local
        // address belongs to s1 only. The unknown server's flag is gone.
        assertEquals(
            listOf("p1|s1", "p1|s2", "p2|s1"),
            rows(sqlite, "SELECT playlistId, serverId FROM synced_playlist ORDER BY playlistId, serverId")
                .map { it.joinToString("|") },
        )
        assertNoForeignKeyProblems(sqlite)
        assertEquals(before, snapshotOfTheOtherTables(sqlite))
        assertEquals(3, db.playlistDao().getAllSync("").size)
        assertTrue(db.playlistDao().getAllSync("s1").isEmpty())
    }

    @Test
    fun chainFrom24To28KeepsTheSampleRows() {
        activeServerId = SampleV24Data.SERVER_ID
        val v24 = helper.createDatabase(TEST_DB, 24)
        SampleV24Data.insert(v24)
        v24.close()

        helper.runMigrationsAndValidate(TEST_DB, 28, true).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        assertSampleRowsAssignedToTheActiveServer(db)
        for (table in LIBRARY_TABLES) {
            assertEquals("table $table must be empty", 0, db.countRows(table))
        }
        assertNoForeignKeyProblems(db.openHelper.readableDatabase)
    }

    @Test
    fun chainFrom25To28KeepsTheSampleRowsAndTheAlbumLibrary() {
        activeServerId = SampleV24Data.SERVER_ID
        val v25 = helper.createDatabase(TEST_DB, 25)
        SampleV24Data.insert(v25)
        insertAlbumLibraryRows(v25)
        v25.close()

        helper.runMigrationsAndValidate(TEST_DB, 28, true).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        assertSampleRowsAssignedToTheActiveServer(db)
        assertAlbumLibraryRows(db)
        assertEquals(0, db.countRows("library_artist"))
        assertNoForeignKeyProblems(db.openHelper.readableDatabase)
    }

    @Test
    fun chainFrom26To28KeepsTheSampleRowsAndBothLibraries() {
        activeServerId = SampleV24Data.SERVER_ID
        val v26 = helper.createDatabase(TEST_DB, 26)
        SampleV24Data.insert(v26)
        insertAlbumLibraryRows(v26)
        insertArtistLibraryRows(v26)
        v26.close()

        helper.runMigrationsAndValidate(TEST_DB, 28, true).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db
        assertSampleRowsAssignedToTheActiveServer(db)
        assertAlbumLibraryRows(db)
        assertEquals(2, db.countRows("library_artist"))
        assertEquals(2, db.countRows("library_artist_list_entry"))
        assertEquals(0, db.countRows("library_artist", serverId = "other"))
        assertNoForeignKeyProblems(db.openHelper.readableDatabase)
    }

    // ---- fixtures

    /** The S-4 fixture of the plan, at version 27. Servers `s1` and `s2` share the address. */
    private fun insertFixture(db: SupportSQLiteDatabase) {
        db.execSQL(
            "INSERT INTO server (id, server_name, username, password, address, local_address, timestamp, low_security) " +
                "VALUES ('s1', 'Server One', 'test-user', 'test-pass', 'https://music.test.invalid/', 'http://192.0.2.10:4533', 1700000000000, 0)"
        )
        // The same address as s1, newer, no local address.
        db.execSQL(
            "INSERT INTO server (id, server_name, username, password, address, timestamp, low_security) " +
                "VALUES ('s2', 'Server Two', 'test-user', 'test-pass', 'https://music.test.invalid', 1700000500000, 0)"
        )
        db.execSQL("INSERT INTO playlist (id, name, duration, songCount, lastPlayed) VALUES ('p1', 'One', 100, 2, 999)")
        db.execSQL("INSERT INTO playlist (id, name, duration, songCount, lastPlayed) VALUES ('p2', 'Two', 50, 1, 0)")
        db.execSQL("INSERT INTO playlist (id, name, duration, songCount, lastPlayed) VALUES ('p3', 'Three', 60, 1, 0)")
        for ((playlist, song) in listOf("p1" to "ps-a", "p1" to "ps-b", "p2" to "ps-c", "p3" to "ps-d")) {
            db.execSQL("INSERT INTO playlist_song (playlist_id, id, title) VALUES ('$playlist', '$song', 'Title $song')")
        }
        db.execSQL("INSERT INTO pinned_playlist (playlistId) VALUES ('p1')")
        db.execSQL("INSERT INTO pinned_playlist (playlistId) VALUES ('p3')")
        // The flags hold the server URL: the address without the trailing slash s1 has, the same
        // playlist through the local address (with a slash s1's does not have), another playlist
        // through the local address, and a server nobody knows.
        db.execSQL("INSERT INTO synced_playlist (playlistId, serverId) VALUES ('p1', 'https://music.test.invalid')")
        db.execSQL("INSERT INTO synced_playlist (playlistId, serverId) VALUES ('p1', 'http://192.0.2.10:4533/')")
        db.execSQL("INSERT INTO synced_playlist (playlistId, serverId) VALUES ('p2', 'http://192.0.2.10:4533')")
        db.execSQL("INSERT INTO synced_playlist (playlistId, serverId) VALUES ('p3', 'https://unknown.invalid')")
        db.execSQL("INSERT INTO favorite (timestamp, songId, albumId, artistId, toStar) VALUES (1700000010000, 'song-9', NULL, NULL, 1)")
    }

    private fun insertAlbumLibraryRows(db: SupportSQLiteDatabase) {
        db.execSQL(
            "INSERT INTO library_album (server_id, id, name, artist, artist_id, cover_art_id, song_count, year, starred, updated_at) " +
                "VALUES ('$SERVER', 'alb-1', 'Album One', 'Artist One', 'art-1', 'cover-1', 10, 1999, 1700000000000, 1000)"
        )
        db.execSQL("INSERT INTO library_album (server_id, id, name, updated_at) VALUES ('$SERVER', 'alb-2', 'Album Two', 2000)")
        db.execSQL(
            "INSERT INTO library_album_list_entry (server_id, list_key, album_id, position, sync_generation) " +
                "VALUES ('$SERVER', 'catalogue|all', 'alb-2', 0, 4)"
        )
        db.execSQL(
            "INSERT INTO library_song (server_id, id, parent_id, is_dir, title, track, disc_number, album_id, is_video, duration, updated_at) " +
                "VALUES ('$SERVER', 'song-1', 'alb-1', 0, 'Song One', 1, 1, 'alb-1', 0, 200, 1500)"
        )
        db.execSQL(
            "INSERT INTO library_sync_state (server_id, resource, scope, last_attempt_at, last_success_at, generation, change_token) " +
                "VALUES ('$SERVER', 'CATALOGUE', 'all', 9000, 8000, 4, 'token-1')"
        )
    }

    private fun insertArtistLibraryRows(db: SupportSQLiteDatabase) {
        db.execSQL(
            "INSERT INTO library_artist (server_id, id, name, album_count, updated_at) VALUES ('$SERVER', 'art-1', 'Artist One', 3, 1000)"
        )
        db.execSQL(
            "INSERT INTO library_artist (server_id, id, name, album_count, updated_at) VALUES ('$SERVER', 'art-2', 'Artist Two', 1, 2000)"
        )
        db.execSQL(
            "INSERT INTO library_artist_list_entry (server_id, list_key, artist_id, position, sync_generation) " +
                "VALUES ('$SERVER', 'artist_index|all', 'art-1', 0, 2)"
        )
        db.execSQL(
            "INSERT INTO library_artist_list_entry (server_id, list_key, artist_id, position, sync_generation) " +
                "VALUES ('$SERVER', 'artist_index|all', 'art-2', 1, 2)"
        )
    }

    // ---- assertions

    private fun assertSampleRowsAssignedToTheActiveServer(db: AppDatabase) {
        val active = SampleV24Data.SERVER_ID
        assertEquals(listOf("pl-1", "pl-2"), db.playlistDao().getAllSync(active).sortedBy { it.id }.map { it.id })
        assertEquals(1700000300000L, db.playlistDao().getAllSync(active).first { it.id == "pl-1" }.lastPlayed)
        assertEquals(listOf("ps-1", "ps-2"), db.playlistSongDao().getSongsForPlaylistSync(active, "pl-1").sortedBy { it.id }.map { it.id })
        assertTrue(db.pinnedPlaylistDao().isPinned(active, "pl-1"))
        assertEquals(false, db.pinnedPlaylistDao().isPinned(active, "pl-2"))
        assertTrue(db.playlistDao().getAllSync("").isEmpty())

        assertEquals(listOf(SampleV24Data.SERVER_ID), db.serverDao().getAll().getOrAwaitValue().map { it.serverId })
        assertEquals(listOf("dl-2", "dl-1"), db.downloadDao().getAllSync("").map { it.id })
        assertEquals(listOf("q-1", "q-2"), db.queueDao().getAllSimple("").map { it.id })
        val favorites = db.favoriteDao().all.sortedBy { it.timestamp }
        assertEquals(listOf("song-9", null), favorites.map { it.songId })
        favorites.forEach { assertNull(it.serverId) }
        val played = db.chronologyDao().getLastPlayed(SampleV24Data.SERVER_ID, 10).getOrAwaitValue()
        assertEquals(listOf("ch-2", "ch-1"), played.map { it.id })
    }

    private fun assertAlbumLibraryRows(db: AppDatabase) {
        assertEquals(2, db.countRows("library_album"))
        assertEquals(1, db.countRows("library_album_list_entry"))
        assertEquals(1, db.countRows("library_song"))
        assertEquals(1, db.countRows("library_sync_state"))
        val sqlite = db.openHelper.readableDatabase
        assertEquals(
            listOf("Album One|1999|1700000000000|1000"),
            rows(sqlite, "SELECT name, year, starred, updated_at FROM library_album WHERE id = 'alb-1'").map { it.joinToString("|") },
        )
        assertEquals(
            listOf("token-1"),
            rows(sqlite, "SELECT change_token FROM library_sync_state WHERE resource = 'CATALOGUE'").map { it[0] },
        )
    }

    private fun assertNoForeignKeyProblems(db: androidx.sqlite.db.SupportSQLiteDatabase) {
        db.query("PRAGMA foreign_key_check").use { assertEquals("foreign_key_check must be empty", 0, it.count) }
    }

    // ---- raw reads

    private fun rows(db: SupportSQLiteDatabase, sql: String): List<List<String?>> =
        db.query(sql).use { cursor ->
            val result = mutableListOf<List<String?>>()
            while (cursor.moveToNext()) {
                result += (0 until cursor.columnCount).map { if (cursor.isNull(it)) null else cursor.getString(it) }
            }
            result
        }

    /**
     * Every row of every table except the four the migration touches, as sorted strings per table, so
     * "other tables unchanged" is one comparison. `favorite` and the rest have the same columns in 27
     * and 28.
     */
    private fun snapshotOfTheOtherTables(db: SupportSQLiteDatabase): Map<String, List<String>> {
        val tables = rows(db, "SELECT name FROM sqlite_master WHERE type = 'table' ORDER BY name").map { it[0]!! }
            .filter { !it.startsWith("sqlite_") && !it.startsWith("android_") && it != "room_master_table" }
            .filter { it !in TOUCHED_TABLES }
            // Tables that a later version created are not in the version 28 snapshot taken before the migration.
            .filter { it !in TABLES_CREATED_AFTER_V28 }
        return tables.associateWith { table ->
            // Version 36 dropped server.local_address, so only the columns both versions have are compared.
            // Version 37 added favorite.refusal_code (null for every migrated row): the same rule for the favorite table.
            val columns = when (table) {
                "server" -> "id, server_name, username, password, address, timestamp, low_security, client_cert, custom_headers"
                "favorite" -> "timestamp, songId, albumId, artistId, toStar, server_id"
                else -> "*"
            }
            rows(db, "SELECT $columns FROM `$table`").map { row -> row.joinToString("|") { it ?: "<null>" } }.sorted()
        }
    }

    private companion object {
        const val TEST_DB = "room-migration-27-28-test.db"
        const val SERVER = "srv-lib-1"
        val TOUCHED_TABLES = setOf("playlist", "playlist_song", "pinned_playlist", "synced_playlist")

        /**
         * `pending_play` (v31, SYNC-003), `library_artist_extras` (v32, AOS-2), `library_album_extras`
         * (v32, AOS-3), `library_genre` (v32, AOS-6), `library_saved_song_list` (v32, AOS-11) and `chronology_play` (v33, TOP-2): the
         * migrated file is opened at the latest version, so the tables exist, empty.
         */
        val TABLES_CREATED_AFTER_V28 = setOf("pending_play", "library_artist_extras", "library_album_extras", "library_genre", "library_saved_song_list", "chronology_play", "outbox_entry", "user_item_state")
        val LIBRARY_TABLES = listOf(
            "library_album",
            "library_album_list_entry",
            "library_song",
            "library_sync_state",
            "library_artist",
            "library_artist_list_entry",
        )
    }
}
