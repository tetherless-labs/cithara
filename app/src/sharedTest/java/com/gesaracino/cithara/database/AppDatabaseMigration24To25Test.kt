package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.media3.common.util.UnstableApi
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Migration 24 to 25 (P2-T2): the auto-migration only adds the four `library_*` tables.
 *
 * It creates a version 24 database from the exported schema and fills it with [SampleV24Data],
 * migrates it with [MigrationTestHelper.runMigrationsAndValidate], then reopens the same file
 * through [AppDatabase] and reads every sample table back through the existing DAOs.
 *
 * It never uses `AppDatabase.getInstance()`: that one opens the production file.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class AppDatabaseMigration24To25Test {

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
    fun migrationKeepsEverySampleRowReadableAndAddsEmptyLibraryTables() {
        val v24 = helper.createDatabase(TEST_DB, 24)
        SampleV24Data.insert(v24)
        v24.close()

        // Validates the migrated schema against 25.json (the `true` also validates dropped tables).
        helper.runMigrationsAndValidate(TEST_DB, 25, true).close()

        // The production configuration. Its fallback only covers versions before 10, so a missing
        // migration would fail here instead of silently wiping the data.
        val db = TestDatabases.buildProduction(context, TEST_DB)
        roomDb = db

        assertServer(db)
        assertDownloads(db)
        assertQueue(db)
        assertPlaylists(db)
        assertFavorites(db)
        assertPinnedPlaylists(db)
        assertChronology(db)
        assertLibraryTablesExistAndAreEmpty(db)

        db.close()
        roomDb = null
    }

    private fun assertServer(db: AppDatabase) {
        val servers = db.serverDao().getAll().getOrAwaitValue()
        assertEquals(1, servers.size)
        val server = servers[0]
        assertEquals(SampleV24Data.SERVER_ID, server.serverId)
        assertEquals("Test Server", server.serverName)
        assertEquals("test-user", server.username)
        assertEquals("test-pass", server.password)
        assertEquals("https://music.test.invalid", server.address)
        assertEquals(1700000000000L, server.timestamp)
        assertTrue(server.isLowSecurity)
        assertNull(server.clientCert)
        assertNull(server.customHeaders)
        // The same row through the P2-T1 sync reads.
        assertEquals(server, db.serverDao().getById(SampleV24Data.SERVER_ID))
        assertEquals(1, db.serverDao().getAllSync().size)
    }

    private fun assertDownloads(db: AppDatabase) {
        val downloadDao = db.downloadDao()

        // Only rows with download_state = 1, sorted as in AppDatabaseRoomUpgradeTest.
        // Rows of the old schemas land under the server ''.
        assertEquals(listOf("dl-2", "dl-1"), downloadDao.getAllSync("").map { it.id })

        val one = downloadDao.getOne("", "dl-1")
        assertNotNull(one)
        assertEquals("pl-1", one.playlistId)
        assertEquals("Road Trip", one.playlistName)
        assertEquals(1, one.downloadState)
        assertEquals("content://test/dl-1", one.downloadUri)
        assertEquals("Song One", one.title)
        assertEquals("Album A", one.album)
        assertEquals("Artist A", one.artist)
        assertEquals("alb-1", one.albumId)
        assertEquals("art-1", one.artistId)
        assertEquals("Artist A", one.albumArtist)

        assertEquals(0, downloadDao.getOne("", "dl-failed").downloadState)
        assertEquals(1, downloadDao.failedSync.size)
        assertEquals(2, downloadDao.countDownloaded(""))
    }

    private fun assertQueue(db: AppDatabase) {
        val queue = db.queueDao().getAllSimple("")
        assertEquals(listOf("q-1", "q-2"), queue.map { it.id })
        assertEquals(listOf(0, 1), queue.map { it.trackOrder })
        assertEquals("stream-2", queue[1].streamId)
        assertEquals("Queued Two", queue[1].title)
        assertEquals(1500L, queue[1].playingChanged)
    }

    private fun assertPlaylists(db: AppDatabase) {
        val partition = PlaylistTestSupport.partitionAfterBuild()
        val playlists = db.playlistDao().getAllSync(partition).sortedBy { it.id }
        assertEquals(listOf("pl-1", "pl-2"), playlists.map { it.id })
        assertEquals("Road Trip", playlists[0].name)
        assertEquals(2, playlists[0].songCount)
        assertEquals(1700000100000L, playlists[0].created?.time)
        assertEquals("Empty", playlists[1].name)

        val songs = db.playlistSongDao().getSongsForPlaylistSync(partition, "pl-1").sortedBy { it.id }
        assertEquals(listOf("ps-1", "ps-2"), songs.map { it.id })
        assertEquals("Song One", songs[0].title)
        assertEquals("cover-ps-1", songs[0].coverArtId)
        assertTrue(db.playlistSongDao().getSongsForPlaylistSync(partition, "pl-2").isEmpty())
    }

    private fun assertFavorites(db: AppDatabase) {
        val favorites = db.favoriteDao().all.sortedBy { it.timestamp }
        assertEquals(2, favorites.size)
        assertEquals("song-9", favorites[0].songId)
        assertTrue(favorites[0].toStar)
        assertEquals("alb-9", favorites[1].albumId)
        assertFalse(favorites[1].toStar)
    }

    private fun assertPinnedPlaylists(db: AppDatabase) {
        val partition = PlaylistTestSupport.partitionAfterBuild()
        assertTrue(db.pinnedPlaylistDao().isPinned(partition, "pl-1"))
        assertFalse(db.pinnedPlaylistDao().isPinned(partition, "pl-2"))
    }

    private fun assertChronology(db: AppDatabase) {
        // Newest first, only the requested server.
        val played = db.chronologyDao().getLastPlayed(SampleV24Data.SERVER_ID, 10).getOrAwaitValue()
        assertEquals(listOf("ch-2", "ch-1"), played.map { it.id })
        assertEquals("Played New", played[0].title)
        assertEquals(160, played[0].duration)

        val other = db.chronologyDao().getLastPlayed(SampleV24Data.OTHER_SERVER_ID, 10).getOrAwaitValue()
        assertEquals(listOf("ch-other"), other.map { it.id })
    }

    private fun assertLibraryTablesExistAndAreEmpty(db: AppDatabase) {
        val sqlite = db.openHelper.readableDatabase
        for (table in listOf("library_album", "library_album_list_entry", "library_song", "library_sync_state")) {
            sqlite.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name = '$table'").use {
                assertEquals("table $table must exist", 1, it.count)
            }
            sqlite.query("SELECT COUNT(*) FROM $table").use {
                assertTrue(it.moveToFirst())
                assertEquals("table $table must be empty", 0, it.getInt(0))
            }
        }
    }

    private companion object {
        const val TEST_DB = "room-migration-24-25-test.db"
    }
}
