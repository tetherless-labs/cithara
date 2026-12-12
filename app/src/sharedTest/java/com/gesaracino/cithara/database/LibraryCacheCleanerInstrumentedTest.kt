package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.LibraryTestData.LIST_ALL
import com.gesaracino.cithara.database.LibraryTestData.SERVER_A
import com.gesaracino.cithara.database.LibraryTestData.LIST_ARTISTS
import com.gesaracino.cithara.database.LibraryTestData.SERVER_B
import com.gesaracino.cithara.database.LibraryTestData.album
import com.gesaracino.cithara.database.LibraryTestData.artist
import com.gesaracino.cithara.database.LibraryTestData.artistEntry
import com.gesaracino.cithara.database.LibraryTestData.entry
import com.gesaracino.cithara.database.LibraryTestData.song
import com.gesaracino.cithara.database.LibraryTestData.syncState
import com.gesaracino.cithara.library.server.LibraryCacheCleaner
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.model.Server
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [LibraryCacheCleaner] purging a server from an in-memory [AppDatabase]. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class LibraryCacheCleanerInstrumentedTest {

    private lateinit var db: AppDatabase
    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val libraryTables = listOf(
        "library_album",
        "library_album_list_entry",
        "library_song",
        "library_sync_state",
    )

    private val artistTables = listOf("library_artist", "library_artist_list_entry")

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
    }

    @After
    fun tearDown() {
        testScope.cancelAndJoinBlocking()
        db.close()
    }

    private suspend fun seed(serverId: String) {
        db.libraryAlbumDao().upsertPage(
            albums = listOf(album(serverId, "a1"), album(serverId, "a2")),
            entries = listOf(
                entry(serverId, LIST_ALL, "a1", position = 0),
                entry(serverId, LIST_ALL, "a2", position = 1),
            ),
        )
        db.librarySongDao().upsertSongs(
            listOf(
                song(serverId, "s1", albumId = "a1"),
                song(serverId, "s2", albumId = "a1", track = 2),
                song(serverId, "s3", albumId = "a2"),
            )
        )
        db.librarySyncStateDao().upsert(syncState(serverId, "ALBUM_CATALOGUE", "all", lastSuccessAt = 1_000))
        db.librarySyncStateDao().upsert(syncState(serverId, "ALBUM_DETAIL", "a1", lastSuccessAt = 1_000))
    }

    @Test
    fun purgeRemovesTheServerFromAllFourTablesAndLeavesTheOtherServer() = runBlocking {
        seed(SERVER_A)
        seed(SERVER_B)
        assertEquals(listOf(2, 2, 3, 2), libraryTables.map { db.countRows(it, SERVER_A) })
        assertEquals(listOf(2, 2, 3, 2), libraryTables.map { db.countRows(it, SERVER_B) })

        val cleaner = LibraryCacheCleaner(SyncCoordinator(testScope), db.libraryMaintenanceDao(), db.serverDao(), testScope)
        cleaner.purge(SERVER_A)

        assertEquals(listOf(0, 0, 0, 0), libraryTables.map { db.countRows(it, SERVER_A) })
        assertEquals(listOf(2, 2, 3, 2), libraryTables.map { db.countRows(it, SERVER_B) })
    }

    @Test
    fun purgeAsyncRemovesTheServer() = runBlocking {
        seed(SERVER_A)
        seed(SERVER_B)

        val cleaner = LibraryCacheCleaner(SyncCoordinator(testScope), db.libraryMaintenanceDao(), db.serverDao(), testScope)
        cleaner.purgeAsync(SERVER_A).join()

        assertEquals(listOf(0, 0, 0, 0), libraryTables.map { db.countRows(it, SERVER_A) })
        assertEquals(listOf(2, 2, 3, 2), libraryTables.map { db.countRows(it, SERVER_B) })
    }

    private suspend fun seedArtists(serverId: String) {
        db.libraryArtistDao().upsertPage(
            artists = listOf(artist(serverId, "ar1"), artist(serverId, "ar2")),
            entries = listOf(
                artistEntry(serverId, LIST_ARTISTS, "ar1", position = 0),
                artistEntry(serverId, LIST_ARTISTS, "ar2", position = 1),
            ),
        )
    }

    private fun insertServerRow(serverId: String) {
        db.serverDao().insert(
            Server(
                serverId = serverId,
                serverName = "Server $serverId",
                username = "test-user",
                password = "test-pass",
                address = "https://music.test.invalid",                timestamp = 1L,
                isLowSecurity = false,
                clientCert = null,
            ),
        )
    }

    @Test
    fun sweepOrphansPurgesADeletedServerThatOnlyHasArtistRows() = runBlocking {
        // SERVER_A was deleted: no server row, and nothing cached but artists. SERVER_B is live.
        seedArtists(SERVER_A)
        seedArtists(SERVER_B)
        insertServerRow(SERVER_B)
        assertTrue(SERVER_A in db.libraryMaintenanceDao().cachedServerIds())
        assertEquals(listOf(2, 2), artistTables.map { db.countRows(it, SERVER_A) })

        val cleaner = LibraryCacheCleaner(SyncCoordinator(testScope), db.libraryMaintenanceDao(), db.serverDao(), testScope)
        val purged = cleaner.sweepOrphans()

        assertEquals(1, purged)
        assertEquals(listOf(0, 0), artistTables.map { db.countRows(it, SERVER_A) })
        assertEquals(listOf(2, 2), artistTables.map { db.countRows(it, SERVER_B) })
        assertEquals(listOf(SERVER_B), db.libraryMaintenanceDao().cachedServerIds())
    }
}
