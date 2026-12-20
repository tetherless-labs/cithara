package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Behaviour of the narrowed destructive fallback (P2-T3, OD-1), through [AppDatabase.build].
 *
 * Only versions before 10 (no migration path) and downgrades may wipe the database. Every other
 * version must go through the migration chain (auto-migrations plus the manual v29 step) and keep its rows.
 *
 * Each test uses its own database file and deletes it in [tearDown]. It never uses
 * `AppDatabase.getInstance()`: that one opens the production file.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class AppDatabaseFallbackTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    // MigrationTestHelper creates the file with the target context, so open it with the same one.
    private val context: Context = instrumentation.targetContext

    @get:Rule
    val helper = TestDatabases.migrationHelper(instrumentation)

    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val openedDatabases = mutableListOf<AppDatabase>()
    private val usedNames = mutableListOf<String>()

    @After
    fun tearDown() {
        openedDatabases.forEach { it.close() }
        openedDatabases.clear()
        usedNames.forEach { context.deleteDatabase(it) }
        usedNames.clear()
    }

    @Test
    fun version9DatabaseIsWipedAndRecreatedAtTheCurrentVersion() {
        val name = newName("v9")
        val v9 = helper.createDatabase(name, 9)
        v9.execSQL(
            "INSERT INTO server (id, server_name, username, password, address, timestamp, low_security) " +
                "VALUES ('srv-9', 'Old Server', 'test-user', 'test-pass', 'https://music.test.invalid', 1700000000000, 0)"
        )
        v9.close()

        val db = open(name)

        assertEquals(CURRENT_VERSION, userVersion(db))
        // Destructive path: the row is gone.
        assertEquals(0, db.countRows("server"))
        assertNull(db.serverDao().getById("srv-9"))
        assertLibraryTablesExistAndAreEmpty(db)
    }

    @Test
    fun version10DatabaseKeepsItsRowsThroughTheAutoMigrationChain() {
        val name = newName("v10")
        val v10 = helper.createDatabase(name, 10)
        v10.execSQL(
            "INSERT INTO server (id, server_name, username, password, address, timestamp, low_security) " +
                "VALUES ('srv-10', 'Server Ten', 'test-user', 'test-pass', 'https://music.test.invalid', 1700000000000, 1)"
        )
        v10.execSQL(
            "INSERT INTO download (id, download_state, is_dir, is_video, title, album, artist) " +
                "VALUES ('dl-10', 1, 0, 0, 'Song Ten', 'Album Ten', 'Artist Ten')"
        )
        v10.close()

        val db = open(name)

        assertEquals(CURRENT_VERSION, userVersion(db))
        val server = db.serverDao().getById("srv-10")
        assertNotNull(server)
        assertEquals("Server Ten", server.serverName)
        assertEquals("test-user", server.username)
        assertEquals("https://music.test.invalid", server.address)
        assertTrue(server.isLowSecurity)
        val download = db.downloadDao().getOne("", "dl-10")
        assertNotNull(download)
        assertEquals("Song Ten", download.title)
        assertEquals("Album Ten", download.album)
        assertEquals(1, download.downloadState)
        assertLibraryTablesExistAndAreEmpty(db)
    }

    @Test
    fun version20DatabaseKeepsItsRowsThroughTheAutoMigrationChain() {
        val name = newName("v20")
        val v20 = helper.createDatabase(name, 20)
        v20.execSQL(
            "INSERT INTO server (id, server_name, username, password, address, timestamp, low_security) " +
                "VALUES ('srv-20', 'Server Twenty', 'test-user', 'test-pass', 'https://music.test.invalid', 1700000000000, 0)"
        )
        v20.execSQL(
            "INSERT INTO download (id, download_state, is_dir, is_video, title, album, artist) " +
                "VALUES ('dl-20', 1, 0, 0, 'Song Twenty', 'Album Twenty', 'Artist Twenty')"
        )
        // Tables introduced after version 10.
        v20.execSQL(
            "INSERT INTO playlist (id, name, duration, songCount) VALUES ('pl-20', 'Twenty Mix', 200, 1)"
        )
        v20.execSQL(
            "INSERT INTO playlist_song (playlist_id, id, title, artist, album, track, duration) " +
                "VALUES ('pl-20', 'ps-20', 'Song Twenty', 'Artist Twenty', 'Album Twenty', 1, 200)"
        )
        v20.close()

        val partition = PlaylistTestSupport.partitionAfterBuild()
        val db = open(name)

        assertEquals(CURRENT_VERSION, userVersion(db))
        val server = db.serverDao().getById("srv-20")
        assertNotNull(server)
        assertEquals("Server Twenty", server.serverName)
        val download = db.downloadDao().getOne("", "dl-20")
        assertNotNull(download)
        assertEquals("Song Twenty", download.title)
        val playlists = db.playlistDao().getAllSync(partition)
        assertEquals(listOf("pl-20"), playlists.map { it.id })
        assertEquals("Twenty Mix", playlists[0].name)
        assertEquals(1, playlists[0].songCount)
        val songs = db.playlistSongDao().getSongsForPlaylistSync(partition, "pl-20")
        assertEquals(listOf("ps-20"), songs.map { it.id })
        assertEquals("Song Twenty", songs[0].title)
        assertLibraryTablesExistAndAreEmpty(db)
    }

    @Test
    fun version24DatabaseKeepsItsRowsAndGetsEmptyLibraryTables() {
        val name = newName("v24")
        val v24 = helper.createDatabase(name, 24)
        SampleV24Data.insert(v24)
        v24.close()

        val partition = PlaylistTestSupport.partitionAfterBuild()
        val db = open(name)

        assertEquals(CURRENT_VERSION, userVersion(db))
        val server = db.serverDao().getById(SampleV24Data.SERVER_ID)
        assertNotNull(server)
        assertEquals("Test Server", server.serverName)
        assertEquals(listOf("dl-2", "dl-1"), db.downloadDao().getAllSync("").map { it.id })
        assertEquals("Song One", db.downloadDao().getOne("", "dl-1").title)
        assertEquals(listOf("q-1", "q-2"), db.queueDao().getAllSimple("").map { it.id })
        assertEquals(listOf("pl-1", "pl-2"), db.playlistDao().getAllSync(partition).map { it.id }.sorted())
        assertEquals(2, db.favoriteDao().all.size)
        assertTrue(db.pinnedPlaylistDao().isPinned(partition, "pl-1"))
        val played = db.chronologyDao().getLastPlayed(SampleV24Data.SERVER_ID, 10).getOrAwaitValue()
        assertEquals(listOf("ch-2", "ch-1"), played.map { it.id })
        assertLibraryTablesExistAndAreEmpty(db)
    }

    @Test
    fun downgradeWipesTheDatabaseAndRecreatesItAtTheCurrentVersion() {
        val name = newName("downgrade")
        val v24 = helper.createDatabase(name, 24)
        SampleV24Data.insert(v24)
        // A file written by a newer app version.
        v24.execSQL("PRAGMA user_version = 99")
        v24.close()

        val db = open(name)

        assertEquals(CURRENT_VERSION, userVersion(db))
        // Destructive on downgrade: nothing survives.
        for (table in listOf("server", "queue", "download", "chronology", "playlist", "playlist_song", "favorite")) {
            assertEquals("table $table must be empty", 0, db.countRows(table))
        }
        assertNull(db.serverDao().getById(SampleV24Data.SERVER_ID))
        assertLibraryTablesExistAndAreEmpty(db)
    }

    /** A unique database file per test, deleted in [tearDown]. */
    private fun newName(case: String): String {
        val name = "room-fallback-$case-test.db"
        // A leftover from a crashed run would make createDatabase fail.
        context.deleteDatabase(name)
        usedNames += name
        return name
    }

    /** Opens the file with the production configuration and forces Room to run its open logic. */
    private fun open(name: String): AppDatabase {
        val db = TestDatabases.buildProduction(context, name)
        openedDatabases += db
        db.openHelper.writableDatabase
        return db
    }

    private fun userVersion(db: AppDatabase): Int =
        db.openHelper.readableDatabase.query("PRAGMA user_version").use {
            assertTrue(it.moveToFirst())
            it.getInt(0)
        }

    private fun assertLibraryTablesExistAndAreEmpty(db: AppDatabase) {
        val sqlite = db.openHelper.readableDatabase
        for (table in LIBRARY_TABLES) {
            sqlite.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = '$table'").use {
                assertEquals("table $table must exist", 1, it.count)
            }
            assertEquals("table $table must be empty", 0, db.countRows(table))
        }
    }

    private companion object {
        const val CURRENT_VERSION = 37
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
