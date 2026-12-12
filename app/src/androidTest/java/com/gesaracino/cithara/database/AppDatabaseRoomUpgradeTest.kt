package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.media3.common.util.UnstableApi
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.migration.PlaylistServerScopeSpec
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
 * Runtime regression test for the Room upgrade (P1-T4).
 *
 * It creates a version 24 database from the exported schema with [MigrationTestHelper], fills the
 * main tables with raw SQL, then opens the same file through the real [AppDatabase] and reads the
 * rows back with the existing DAOs. It proves that the Java and Kotlin DAOs, the generated Room
 * code and the schema assets work together on real SQLite.
 *
 * It never uses `AppDatabase.getInstance()`: that one opens the production file with `App.getContext()`.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class AppDatabaseRoomUpgradeTest {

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
    fun version24DatabaseIsReadableByTheExistingDaos() {
        createVersion24Database()

        val db = Room.databaseBuilder(context, AppDatabase::class.java, TEST_DB)
            // v28 needs the provided spec; a fixed id keeps the playlist rows' partition known.
            .addAutoMigrationSpec(PlaylistServerScopeSpec { SampleV24Data.SERVER_ID })
            // v29 is a manual migration (S-5).
            .addMigrations(*TestDatabases.manualMigrations)
            .build()
        roomDb = db

        assertServer(db)
        assertDownloads(db)
        assertQueue(db)
        assertPlaylists(db)
        assertFavorites(db)
        assertPinnedPlaylists(db)
        assertChronology(db)

        db.close()
        roomDb = null
    }

    // Step 1: version 24 file written with raw SQL, bypassing the entities on purpose.
    private fun createVersion24Database() {
        val sqlite = helper.createDatabase(TEST_DB, 24)

        SampleV24Data.insert(sqlite)

        sqlite.close()
    }

    // Step 2: read back through the existing DAOs.
    private fun assertServer(db: AppDatabase) {
        // ServerDao only has a LiveData read.
        val servers = db.serverDao().getAll().getOrAwaitValue()
        assertEquals(1, servers.size)
        val server = servers[0]
        assertEquals("srv-1", server.serverId)
        assertEquals("Test Server", server.serverName)
        assertEquals("test-user", server.username)
        assertEquals("test-pass", server.password)
        assertEquals("https://music.test.invalid", server.address)
        assertEquals(1700000000000L, server.timestamp)
        assertTrue(server.isLowSecurity)
        assertNull(server.clientCert)
        assertNull(server.customHeaders)
    }

    private fun assertDownloads(db: AppDatabase) {
        val downloadDao = db.downloadDao()

        // Only rows with download_state = 1. Sorted by IFNULL(NULLIF(album_artist, ''), album): dl-2 has
        // no album artist so it sorts by its album ("Album A"), before dl-1's album artist ("Artist A").
        // Rows of the old schemas land under the server ''.
        val all = downloadDao.getAllSync("")
        assertEquals(listOf("dl-2", "dl-1"), all.map { it.id })

        val one = downloadDao.getOne("", "dl-1")
        assertNotNull(one)
        assertEquals("dl-1", one.id)
        assertEquals("pl-1", one.playlistId)
        assertEquals("Road Trip", one.playlistName)
        assertEquals(1, one.downloadState)
        assertEquals("content://test/dl-1", one.downloadUri)
        assertFalse(one.isDir)
        assertFalse(one.isVideo)
        assertEquals("Song One", one.title)
        assertEquals("Album A", one.album)
        assertEquals("Artist A", one.artist)
        assertEquals(1, one.track)
        assertEquals("alb-1", one.albumId)
        assertEquals("art-1", one.artistId)
        assertEquals("Artist A", one.albumArtist)
        assertEquals(1, one.discNumber)

        val failed = downloadDao.getOne("", "dl-failed")
        assertNotNull(failed)
        assertEquals(0, failed.downloadState)
        assertEquals(1, downloadDao.failedSync.size)
        assertEquals(2, downloadDao.countDownloaded(""))
        assertNull(downloadDao.getOne("", "missing"))
    }

    private fun assertQueue(db: AppDatabase) {
        // Ordered by track_order, not by insertion order.
        val queue = db.queueDao().getAllSimple("")
        assertEquals(listOf("q-1", "q-2"), queue.map { it.id })
        assertEquals(listOf(0, 1), queue.map { it.trackOrder })

        val second = queue[1]
        assertEquals(1700000002000L, second.lastPlay)
        assertEquals(1500L, second.playingChanged)
        assertEquals("stream-2", second.streamId)
        assertFalse(second.isDir)
        assertFalse(second.isVideo)
        assertEquals("Queued Two", second.title)
        assertEquals("Album Q", second.album)
        assertEquals("Artist Q", second.artist)
        assertEquals(200, second.duration)
        assertEquals("alb-q", second.albumId)
        assertEquals("art-q", second.artistId)
    }

    private fun assertPlaylists(db: AppDatabase) {
        val playlists = db.playlistDao().getAllSync(SampleV24Data.SERVER_ID).sortedBy { it.id }
        assertEquals(listOf("pl-1", "pl-2"), playlists.map { it.id })

        val first = playlists[0]
        assertEquals("Road Trip", first.name)
        assertEquals(380L, first.duration)
        assertEquals("cover-1", first.coverArtId)
        assertEquals("a comment", first.comment)
        assertEquals("test-user", first.owner)
        assertEquals(true, first.isUniversal)
        assertEquals(2, first.songCount)
        assertEquals(1700000100000L, first.created?.time)
        assertEquals(1700000200000L, first.changed?.time)
        assertEquals(1700000300000L, first.lastPlayed)

        val second = playlists[1]
        assertEquals("Empty", second.name)
        assertEquals(0, second.songCount)
        assertNull(second.isUniversal)

        val songs = db.playlistSongDao().getSongsForPlaylistSync(SampleV24Data.SERVER_ID, "pl-1").sortedBy { it.id }
        assertEquals(listOf("ps-1", "ps-2"), songs.map { it.id })
        val song = songs[0]
        assertEquals("pl-1", song.playlistId)
        assertEquals("Song One", song.title)
        assertEquals("Artist A", song.artist)
        assertEquals("Album A", song.album)
        assertEquals(1, song.track)
        assertEquals("cover-ps-1", song.coverArtId)
        assertEquals(200, song.duration)
        assertEquals("alb-1", song.albumId)
        assertEquals("art-1", song.artistId)
        assertTrue(db.playlistSongDao().getSongsForPlaylistSync(SampleV24Data.SERVER_ID, "pl-2").isEmpty())
    }

    private fun assertFavorites(db: AppDatabase) {
        val favorites = db.favoriteDao().all.sortedBy { it.timestamp }
        assertEquals(2, favorites.size)

        assertEquals(1700000010000L, favorites[0].timestamp)
        assertEquals("song-9", favorites[0].songId)
        assertNull(favorites[0].albumId)
        assertNull(favorites[0].artistId)
        assertTrue(favorites[0].toStar)

        assertEquals(1700000020000L, favorites[1].timestamp)
        assertNull(favorites[1].songId)
        assertEquals("alb-9", favorites[1].albumId)
        assertFalse(favorites[1].toStar)
    }

    private fun assertPinnedPlaylists(db: AppDatabase) {
        assertTrue(db.pinnedPlaylistDao().isPinned(SampleV24Data.SERVER_ID, "pl-1"))
        assertFalse(db.pinnedPlaylistDao().isPinned(SampleV24Data.SERVER_ID, "pl-2"))
        assertFalse(db.pinnedPlaylistDao().isPinned(SampleV24Data.SERVER_ID, "missing"))
    }

    private fun assertChronology(db: AppDatabase) {
        // Newest first, only the requested server.
        val played = db.chronologyDao().getLastPlayed("srv-1", 10).getOrAwaitValue()
        assertEquals(listOf("ch-2", "ch-1"), played.map { it.id })

        val newest = played[0]
        assertEquals(1700000040000L, newest.timestamp)
        assertEquals("srv-1", newest.server)
        assertFalse(newest.isDir)
        assertFalse(newest.isVideo)
        assertEquals("Played New", newest.title)
        assertEquals("Album C", newest.album)
        assertEquals("Artist C", newest.artist)
        assertEquals(160, newest.duration)

        assertEquals(1, db.chronologyDao().getLastPlayed("srv-1", 1).getOrAwaitValue().size)
    }

    private companion object {
        const val TEST_DB = "room-upgrade-test.db"
    }
}
