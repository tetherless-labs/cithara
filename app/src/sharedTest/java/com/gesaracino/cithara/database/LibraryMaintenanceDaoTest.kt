package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
import com.gesaracino.cithara.database.library.dao.LibraryMaintenanceDao
import com.gesaracino.cithara.model.Chronology
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [LibraryMaintenanceDao] on an in-memory [AppDatabase]. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class LibraryMaintenanceDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: LibraryMaintenanceDao

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
        dao = db.libraryMaintenanceDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private val libraryTables = listOf(
        "library_album",
        "library_album_list_entry",
        "library_song",
        "library_sync_state",
        "library_artist",
        "library_artist_list_entry",
    )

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
        db.librarySyncStateDao().upsert(syncState(serverId, "CATALOGUE", "all", lastSuccessAt = 1_000))
        db.librarySyncStateDao().upsert(syncState(serverId, "ALBUM_DETAIL", "a1", lastSuccessAt = 1_000))
        db.libraryArtistDao().upsertPage(
            artists = listOf(artist(serverId, "r1"), artist(serverId, "r2"), artist(serverId, "r3")),
            entries = listOf(
                artistEntry(serverId, LIST_ARTISTS, "r1", position = 0),
                artistEntry(serverId, LIST_ARTISTS, "r2", position = 1),
            ),
        )
    }

    @Test
    fun purgeServerDeletesAllTablesOfThatServerAndLeavesTheOtherServer() = runTest {
        seed(SERVER_A)
        seed(SERVER_B)
        assertEquals(listOf(2, 2, 3, 2, 3, 2), libraryTables.map { db.countRows(it, SERVER_A) })
        assertEquals(listOf(2, 2, 3, 2, 3, 2), libraryTables.map { db.countRows(it, SERVER_B) })

        dao.purgeServer(SERVER_A)

        assertEquals(listOf(0, 0, 0, 0, 0, 0), libraryTables.map { db.countRows(it, SERVER_A) })
        assertEquals(listOf(2, 2, 3, 2, 3, 2), libraryTables.map { db.countRows(it, SERVER_B) })
        // The surviving rows are still readable through the DAOs.
        assertEquals(listOf("a1", "a2"), db.libraryAlbumDao().observeList(SERVER_B, LIST_ALL).first().map { it.id })
        assertEquals(2, db.librarySongDao().observeAlbumTracks(SERVER_B, "a1").first().size)
        assertEquals(1_000L, db.librarySyncStateDao().get(SERVER_B, "CATALOGUE", "all")?.lastSuccessAt)
        assertEquals(listOf("r1", "r2"), db.libraryArtistDao().observeList(SERVER_B, LIST_ARTISTS).first().map { it.id })
        assertEquals("Artist r3", db.libraryArtistDao().getArtist(SERVER_B, "r3")?.name)
    }

    private fun historyRows(server: String): Int =
        db.query("SELECT COUNT(*) FROM chronology WHERE server = ?", arrayOf<Any?>(server)).use { it.moveToFirst(); it.getInt(0) }

    @Test
    fun purgeServerDeletesThePlayHistoryOfThatServerOnly() = runTest {
        // The same song played on both servers: the key is (server, id).
        db.chronologyDao().insert(Chronology("song-1", timestamp = 1_000L, server = SERVER_A))
        db.chronologyDao().insert(Chronology("song-2", timestamp = 2_000L, server = SERVER_A))
        db.chronologyDao().insert(Chronology("song-1", timestamp = 3_000L, server = SERVER_B))
        // Rows from before v29 that were not assigned to a server ('') belong to none.
        db.chronologyDao().insert(Chronology("song-legacy", timestamp = 4_000L, server = ""))

        dao.purgeServer(SERVER_A)

        assertEquals(0, historyRows(SERVER_A))
        assertEquals(1, historyRows(SERVER_B))
        assertEquals(1, historyRows(""))
    }

    private fun playRows(server: String): Int =
        db.query("SELECT COUNT(*) FROM chronology_play WHERE server = ?", arrayOf<Any?>(server)).use { it.moveToFirst(); it.getInt(0) }

    @Test
    fun purgeServerDeletesThePlaysOfThatServerOnly() = runTest {
        // The same song played twice on server A and once on B: every play is a row (TOP-2).
        db.chronologyDao().savePlay(Chronology("song-1", timestamp = 1_000L, server = SERVER_A))
        db.chronologyDao().savePlay(Chronology("song-1", timestamp = 2_000L, server = SERVER_A))
        db.chronologyDao().savePlay(Chronology("song-2", timestamp = 2_500L, server = SERVER_A))
        db.chronologyDao().savePlay(Chronology("song-1", timestamp = 3_000L, server = SERVER_B))
        db.chronologyDao().savePlay(Chronology("song-legacy", timestamp = 4_000L, server = ""))
        assertEquals(3, playRows(SERVER_A))

        dao.purgeServer(SERVER_A)

        assertEquals(0, playRows(SERVER_A))
        assertEquals(1, playRows(SERVER_B))
        assertEquals(1, playRows(""))
        assertEquals(0, historyRows(SERVER_A))
    }

    @Test
    fun purgeServerOnAnUnknownServerDeletesNothing() = runTest {
        seed(SERVER_A)

        dao.purgeServer("srv-unknown")

        assertEquals(listOf(2, 2, 3, 2, 3, 2), libraryTables.map { db.countRows(it, SERVER_A) })
    }

    @Test
    fun cachedServerIdsReturnsTheDistinctIdsPresent() = runTest {
        assertEquals(emptyList<String>(), dao.cachedServerIds())

        seed(SERVER_A)
        seed(SERVER_B)
        // A server that only has a song, and one that only has a sync state.
        db.librarySongDao().upsertSongs(listOf(song("srv-songs-only", "s1", albumId = "a1")))
        db.librarySyncStateDao().upsert(syncState("srv-state-only", "CATALOGUE", "all"))
        // An album only.
        db.libraryAlbumDao().upsertAlbums(listOf(album("srv-album-only", "a1")))
        // An artist only (no entry, no album, no song, no sync state).
        db.libraryArtistDao().upsertArtists(listOf(artist("srv-artist-only", "r1")))

        val ids = dao.cachedServerIds()

        assertEquals(6, ids.size)
        assertEquals(
            setOf(SERVER_A, SERVER_B, "srv-songs-only", "srv-state-only", "srv-album-only", "srv-artist-only"),
            ids.toSet(),
        )

        dao.purgeServer(SERVER_A)
        assertEquals(
            setOf(SERVER_B, "srv-songs-only", "srv-state-only", "srv-album-only", "srv-artist-only"),
            dao.cachedServerIds().toSet(),
        )

        dao.purgeServer("srv-artist-only")
        assertEquals(
            setOf(SERVER_B, "srv-songs-only", "srv-state-only", "srv-album-only"),
            dao.cachedServerIds().toSet(),
        )
    }
}
