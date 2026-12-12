package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.media3.common.util.UnstableApi
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Migration 25 to 26 (P4-T1): the auto-migration only adds `library_artist` and
 * `library_artist_list_entry` (and the latter's two indices).
 *
 * Each test creates the starting version from the exported schema, fills it with raw SQL,
 * migrates it with [MigrationTestHelper.runMigrationsAndValidate], then reopens the same file
 * through [AppDatabase] and reads the rows back. It never uses `AppDatabase.getInstance()`: that
 * one opens the production file.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class AppDatabaseMigration25To26Test {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    // MigrationTestHelper creates the file with the target context, so open it with the same one.
    private val context: Context = instrumentation.targetContext

    @get:Rule
    val helper = TestDatabases.migrationHelper(instrumentation)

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
    fun migrationKeepsEveryRowOfTheFourLibraryTablesAndTheOldTablesAndAddsEmptyArtistTables() {
        val v25 = helper.createDatabase(TEST_DB, 25)
        SampleV24Data.insert(v25)
        insertLibraryRows(v25)
        v25.close()

        // Validates the migrated schema against 26.json (the `true` also validates dropped tables).
        helper.runMigrationsAndValidate(TEST_DB, 26, true).close()

        // The production configuration: a missing migration would fail here instead of wiping data.
        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db

        assertSampleRowsReadable(db)
        assertLibraryRowsPreserved(db)
        assertArtistTablesExistAndAreEmpty(db)
        runBlocking { assertTrue(db.libraryArtistDao().observeList(SERVER, "artist_index|all").first().isEmpty()) }

        db.close()
        roomDb = null
    }

    @Test
    fun chainFrom24To26KeepsTheSampleRowsAndAddsAllSixEmptyLibraryTables() {
        val v24 = helper.createDatabase(TEST_DB, 24)
        SampleV24Data.insert(v24)
        v24.close()

        helper.runMigrationsAndValidate(TEST_DB, 26, true).close()

        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db

        assertSampleRowsReadable(db)
        val sqlite = db.openHelper.readableDatabase
        for (table in LIBRARY_TABLES) {
            sqlite.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = '$table'").use {
                assertEquals("table $table must exist", 1, it.count)
            }
            assertEquals("table $table must be empty", 0, db.countRows(table))
        }

        db.close()
        roomDb = null
    }

    /** Rows in the four library tables of version 25, written with raw SQL. */
    private fun insertLibraryRows(db: SupportSQLiteDatabase) {
        db.execSQL(
            "INSERT INTO library_album (server_id, id, name, artist, artist_id, cover_art_id, song_count, year, starred, updated_at) " +
                "VALUES ('$SERVER', 'alb-1', 'Album One', 'Artist One', 'art-1', 'cover-1', 10, 1999, 1700000000000, 1000)"
        )
        db.execSQL(
            "INSERT INTO library_album (server_id, id, name, updated_at) VALUES ('$SERVER', 'alb-2', 'Album Two', 2000)"
        )
        db.execSQL(
            "INSERT INTO library_album (server_id, id, name, updated_at) VALUES ('$OTHER_SERVER', 'alb-1', 'Other One', 3000)"
        )
        db.execSQL(
            "INSERT INTO library_album_list_entry (server_id, list_key, album_id, position, sync_generation) " +
                "VALUES ('$SERVER', 'catalogue|all', 'alb-2', 0, 4)"
        )
        db.execSQL(
            "INSERT INTO library_album_list_entry (server_id, list_key, album_id, position, sync_generation) " +
                "VALUES ('$SERVER', 'catalogue|all', 'alb-1', 1, 4)"
        )
        db.execSQL(
            "INSERT INTO library_song (server_id, id, parent_id, is_dir, title, track, disc_number, album_id, is_video, " +
                "duration, rg_track_gain, updated_at) " +
                "VALUES ('$SERVER', 'song-1', 'alb-1', 0, 'Song One', 1, 1, 'alb-1', 0, 200, -6.5, 1500)"
        )
        db.execSQL(
            "INSERT INTO library_song (server_id, id, parent_id, is_dir, title, track, disc_number, album_id, is_video, updated_at) " +
                "VALUES ('$SERVER', 'song-2', 'alb-1', 0, 'Song Two', 2, 1, 'alb-1', 0, 1500)"
        )
        db.execSQL(
            "INSERT INTO library_sync_state (server_id, resource, scope, last_attempt_at, last_success_at, generation, change_token) " +
                "VALUES ('$SERVER', 'CATALOGUE', 'all', 9000, 8000, 4, 'token-1')"
        )
        db.execSQL(
            "INSERT INTO library_sync_state (server_id, resource, scope, last_attempt_at, last_error) " +
                "VALUES ('$SERVER', 'ALBUM_DETAIL', 'alb-2', 9500, 'boom')"
        )
    }

    private fun assertSampleRowsReadable(db: AppDatabase) {
        val servers = db.serverDao().getAll().getOrAwaitValue()
        assertEquals(1, servers.size)
        assertEquals(SampleV24Data.SERVER_ID, servers[0].serverId)
        assertEquals("Test Server", servers[0].serverName)
        assertEquals(listOf("dl-2", "dl-1"), db.downloadDao().getAllSync("").map { it.id })
        assertEquals(listOf("q-1", "q-2"), db.queueDao().getAllSimple("").map { it.id })
        assertEquals(listOf("pl-1", "pl-2"), db.playlistDao().getAllSync(PlaylistTestSupport.partitionAfterBuild()).sortedBy { it.id }.map { it.id })
        assertEquals(2, db.favoriteDao().all.size)
        assertTrue(db.pinnedPlaylistDao().isPinned(PlaylistTestSupport.partitionAfterBuild(), "pl-1"))
        val played = db.chronologyDao().getLastPlayed(SampleV24Data.SERVER_ID, 10).getOrAwaitValue()
        assertEquals(listOf("ch-2", "ch-1"), played.map { it.id })
    }

    private fun assertLibraryRowsPreserved(db: AppDatabase) = runBlocking {
        assertEquals(3, db.countRows("library_album"))
        assertEquals(2, db.countRows("library_album_list_entry"))
        assertEquals(2, db.countRows("library_song"))
        assertEquals(2, db.countRows("library_sync_state"))

        val albumDao = db.libraryAlbumDao()
        val albumOne = albumDao.getAlbum(SERVER, "alb-1")
        assertNotNull(albumOne)
        assertEquals("Album One", albumOne?.name)
        assertEquals("art-1", albumOne?.artistId)
        assertEquals(10, albumOne?.songCount)
        assertEquals(1999, albumOne?.year)
        assertEquals(1700000000000L, albumOne?.starred)
        assertEquals(1000L, albumOne?.updatedAt)
        // A row that relied on the column default.
        assertEquals(0, albumDao.getAlbum(SERVER, "alb-2")?.year)
        assertEquals("Other One", albumDao.getAlbum(OTHER_SERVER, "alb-1")?.name)
        assertEquals(listOf("alb-2", "alb-1"), albumDao.observeList(SERVER, "catalogue|all").first().map { it.id })
        assertEquals(2, albumDao.countEntries(SERVER, "catalogue|all"))

        val songs = db.librarySongDao().observeAlbumTracks(SERVER, "alb-1").first().map { it.song }
        assertEquals(listOf("song-1", "song-2"), songs.map { it.id })
        assertEquals("Song One", songs[0].title)
        assertEquals(200, songs[0].duration)
        assertEquals(-6.5f, songs[0].replayGain?.trackGain ?: Float.NaN, 0.0001f)

        val stateDao = db.librarySyncStateDao()
        val catalogue = stateDao.get(SERVER, "CATALOGUE", "all")
        assertNotNull(catalogue)
        assertEquals(8000L, catalogue?.lastSuccessAt)
        assertEquals(9000L, catalogue?.lastAttemptAt)
        assertEquals(4L, catalogue?.generation)
        assertEquals("token-1", catalogue?.changeToken)
        val failed = stateDao.get(SERVER, "ALBUM_DETAIL", "alb-2")
        assertEquals("boom", failed?.lastError)
        assertEquals(0L, failed?.generation)
    }

    private fun assertArtistTablesExistAndAreEmpty(db: AppDatabase) {
        val sqlite = db.openHelper.readableDatabase
        for (table in ARTIST_TABLES) {
            sqlite.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = '$table'").use {
                assertEquals("table $table must exist", 1, it.count)
            }
            assertEquals("table $table must be empty", 0, db.countRows(table))
        }
    }

    private companion object {
        const val TEST_DB = "room-migration-25-26-test.db"
        const val SERVER = "srv-lib-1"
        const val OTHER_SERVER = "srv-lib-2"
        val ARTIST_TABLES = listOf("library_artist", "library_artist_list_entry")
        val LIBRARY_TABLES = listOf(
            "library_album",
            "library_album_list_entry",
            "library_song",
            "library_sync_state",
        ) + ARTIST_TABLES
    }
}
