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
import com.gesaracino.cithara.database.LibraryTestData.syncState
import com.gesaracino.cithara.database.library.dao.LibraryArtistDao
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [LibraryArtistDao] on an in-memory [AppDatabase]. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class LibraryArtistDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: LibraryArtistDao

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
        dao = db.libraryArtistDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun artistAlbumsKey(artistId: String) = "artist|$artistId"

    private suspend fun albumIdsOf(serverId: String, listKey: String): List<String> =
        db.libraryAlbumDao().observeList(serverId, listKey).first().map { it.id }

    @Test
    fun observeListIsIsolatedPerServerAndOrderedByPosition() = runTest {
        // Same artist ids on both servers, different names and different positions.
        dao.upsertPage(
            artists = listOf(
                artist(SERVER_A, "r1", name = "A One"),
                artist(SERVER_A, "r2", name = "A Two"),
                artist(SERVER_A, "r3", name = "A Three"),
                artist(SERVER_B, "r1", name = "B One"),
                artist(SERVER_B, "r2", name = "B Two"),
                artist(SERVER_B, "r3", name = "B Three"),
            ),
            // Inserted out of order on purpose: the query must sort by position.
            entries = listOf(
                artistEntry(SERVER_A, LIST_ARTISTS, "r1", position = 2),
                artistEntry(SERVER_A, LIST_ARTISTS, "r2", position = 0),
                artistEntry(SERVER_A, LIST_ARTISTS, "r3", position = 1),
                artistEntry(SERVER_B, LIST_ARTISTS, "r1", position = 0),
                artistEntry(SERVER_B, LIST_ARTISTS, "r2", position = 1),
                artistEntry(SERVER_B, LIST_ARTISTS, "r3", position = 2),
            ),
        )

        val listA = dao.observeList(SERVER_A, LIST_ARTISTS).first()
        assertEquals(listOf("r2", "r3", "r1"), listA.map { it.id })
        assertEquals(listOf("A Two", "A Three", "A One"), listA.map { it.name })
        assertEquals(setOf(SERVER_A), listA.map { it.serverId }.toSet())

        val listB = dao.observeList(SERVER_B, LIST_ARTISTS).first()
        assertEquals(listOf("r1", "r2", "r3"), listB.map { it.id })
        assertEquals(listOf("B One", "B Two", "B Three"), listB.map { it.name })

        assertEquals(emptyList<String>(), dao.observeList(SERVER_A, "artist_index|other").first().map { it.id })
        assertEquals(emptyList<String>(), dao.observeList("srv-unknown", LIST_ARTISTS).first().map { it.id })
    }

    @Test
    fun getArtistObserveArtistAndCountEntriesAreScopedToTheServer() = runTest {
        dao.upsertPage(
            artists = listOf(artist(SERVER_A, "r1", name = "A One"), artist(SERVER_B, "r1", name = "B One")),
            entries = listOf(
                artistEntry(SERVER_A, LIST_ARTISTS, "r1", position = 0),
                artistEntry(SERVER_A, "artist_index|folder", "r1", position = 0),
            ),
        )

        assertEquals("A One", dao.getArtist(SERVER_A, "r1")?.name)
        assertEquals("B One", dao.getArtist(SERVER_B, "r1")?.name)
        assertNull(dao.getArtist(SERVER_A, "missing"))
        assertEquals("A One", dao.observeArtist(SERVER_A, "r1").first()?.name)
        assertNull(dao.observeArtist(SERVER_A, "missing").first())

        assertEquals(1, dao.countEntries(SERVER_A, LIST_ARTISTS))
        assertEquals(0, dao.countEntries(SERVER_B, LIST_ARTISTS))
        assertEquals(0, dao.countEntries(SERVER_A, "artist_index|none"))
    }

    @Test
    fun upsertPageInsertsThenUpdatesInPlace() = runTest {
        dao.upsertPage(
            artists = listOf(artist(SERVER_A, "r1", name = "Old", albumCount = 1), artist(SERVER_A, "r2")),
            entries = listOf(
                artistEntry(SERVER_A, LIST_ARTISTS, "r1", position = 0, generation = 1),
                artistEntry(SERVER_A, LIST_ARTISTS, "r2", position = 1, generation = 1),
            ),
        )
        assertEquals(2, db.countRows("library_artist"))
        assertEquals(2, db.countRows("library_artist_list_entry"))

        dao.upsertPage(
            artists = listOf(artist(SERVER_A, "r1", name = "New", albumCount = 9, updatedAt = 2_000L)),
            entries = listOf(artistEntry(SERVER_A, LIST_ARTISTS, "r1", position = 5, generation = 2)),
        )

        // No duplicate rows: the same primary key was updated.
        assertEquals(2, db.countRows("library_artist"))
        assertEquals(2, db.countRows("library_artist_list_entry"))
        val updated = dao.getArtist(SERVER_A, "r1")
        assertNotNull(updated)
        assertEquals("New", updated?.name)
        assertEquals(9, updated?.albumCount)
        assertEquals(2_000L, updated?.updatedAt)
        // r2 keeps position 1, r1 moved to 5.
        assertEquals(listOf("r2", "r1"), dao.observeList(SERVER_A, LIST_ARTISTS).first().map { it.id })
    }

    @Test
    fun deleteEntriesOlderThanDeletesOnlyOlderGenerationsOfThatServerAndList() = runTest {
        val other = "artist_index|folder"
        dao.upsertPage(
            artists = listOf(artist(SERVER_A, "r1"), artist(SERVER_A, "r2"), artist(SERVER_A, "r3"), artist(SERVER_B, "r1")),
            entries = listOf(
                artistEntry(SERVER_A, LIST_ARTISTS, "r1", position = 0, generation = 1),
                artistEntry(SERVER_A, LIST_ARTISTS, "r2", position = 1, generation = 2),
                artistEntry(SERVER_A, LIST_ARTISTS, "r3", position = 2, generation = 3),
                artistEntry(SERVER_A, other, "r1", position = 0, generation = 1),
                artistEntry(SERVER_B, LIST_ARTISTS, "r1", position = 0, generation = 1),
            ),
        )

        val deleted = dao.deleteEntriesOlderThan(SERVER_A, LIST_ARTISTS, generation = 3)

        assertEquals(2, deleted)
        assertEquals(listOf("r3"), dao.observeList(SERVER_A, LIST_ARTISTS).first().map { it.id })
        // The same generation is not deleted (strictly older only).
        assertEquals(0, dao.deleteEntriesOlderThan(SERVER_A, LIST_ARTISTS, generation = 3))
        // Another list of the same server, and the other server, are untouched.
        assertEquals(1, dao.countEntries(SERVER_A, other))
        assertEquals(1, dao.countEntries(SERVER_B, LIST_ARTISTS))
        // The artist rows are not deleted by this query.
        assertEquals(4, db.countRows("library_artist"))
    }

    @Test
    fun deleteOrphanArtistsKeepsArtistsWithEntriesOrASuccessfulDetailAndOnlyTouchesThatServer() = runTest {
        dao.upsertArtists(
            listOf(
                artist(SERVER_A, "with-entry"),
                artist(SERVER_A, "with-detail"),
                artist(SERVER_A, "failed-detail"),
                artist(SERVER_A, "attempted-detail"),
                artist(SERVER_A, "other-resource"),
                artist(SERVER_A, "orphan"),
                artist(SERVER_B, "orphan"),
            )
        )
        dao.upsertEntries(listOf(artistEntry(SERVER_A, LIST_ARTISTS, "with-entry", position = 0)))
        val states = db.librarySyncStateDao()
        states.upsert(syncState(SERVER_A, "ARTIST_DETAIL", "with-detail", lastSuccessAt = 5_000))
        // last_success_at NULL: the detail never succeeded, so it does not protect the artist.
        states.upsert(syncState(SERVER_A, "ARTIST_DETAIL", "failed-detail", lastSuccessAt = null))
        states.upsert(syncState(SERVER_A, "ARTIST_DETAIL", "attempted-detail", lastAttemptAt = 4_000, lastError = "boom"))
        // A successful row of another resource or another server does not protect either.
        states.upsert(syncState(SERVER_A, "ALBUM_DETAIL", "other-resource", lastSuccessAt = 5_000))
        states.upsert(syncState(SERVER_B, "ARTIST_DETAIL", "orphan", lastSuccessAt = 5_000))

        val deleted = dao.deleteOrphanArtists(SERVER_A)

        assertEquals(4, deleted)
        assertNotNull(dao.getArtist(SERVER_A, "with-entry"))
        assertNotNull(dao.getArtist(SERVER_A, "with-detail"))
        assertNull(dao.getArtist(SERVER_A, "failed-detail"))
        assertNull(dao.getArtist(SERVER_A, "attempted-detail"))
        assertNull(dao.getArtist(SERVER_A, "other-resource"))
        assertNull(dao.getArtist(SERVER_A, "orphan"))
        // Server B is not touched.
        assertNotNull(dao.getArtist(SERVER_B, "orphan"))
        // Sync-state rows are never deleted by this query.
        assertEquals(4, db.countRows("library_sync_state", SERVER_A))
    }

    @Test
    fun deleteOrphanArtistsOfServerBDeletesItsOrphansButNotServerA() = runTest {
        dao.upsertArtists(listOf(artist(SERVER_A, "orphan"), artist(SERVER_B, "orphan")))

        assertEquals(1, dao.deleteOrphanArtists(SERVER_B))

        assertNotNull(dao.getArtist(SERVER_A, "orphan"))
        assertNull(dao.getArtist(SERVER_B, "orphan"))
    }

    @Test
    fun replaceArtistAlbumsReplacesOnlyThatArtistsList() = runTest {
        val albums = db.libraryAlbumDao()
        albums.upsertPage(
            albums = listOf("a1", "a2", "a3", "a4", "a5").map { album(SERVER_A, it) } + album(SERVER_B, "a1"),
            entries = listOf(
                entry(SERVER_A, LIST_ALL, "a1", position = 0),
                entry(SERVER_A, LIST_ALL, "a2", position = 1),
                entry(SERVER_A, artistAlbumsKey("r1"), "a1", position = 0),
                entry(SERVER_A, artistAlbumsKey("r1"), "a2", position = 1),
                entry(SERVER_A, artistAlbumsKey("r2"), "a3", position = 0),
                entry(SERVER_B, artistAlbumsKey("r1"), "a1", position = 0),
            ),
        )

        dao.replaceArtistAlbums(
            SERVER_A,
            artistAlbumsKey("r1"),
            listOf(entry(SERVER_A, artistAlbumsKey("r1"), "a5", position = 0), entry(SERVER_A, artistAlbumsKey("r1"), "a4", position = 1)),
        )

        assertEquals(listOf("a5", "a4"), albumIdsOf(SERVER_A, artistAlbumsKey("r1")))
        // The album catalogue list, another artist's list and the other server are untouched.
        assertEquals(listOf("a1", "a2"), albumIdsOf(SERVER_A, LIST_ALL))
        assertEquals(listOf("a3"), albumIdsOf(SERVER_A, artistAlbumsKey("r2")))
        assertEquals(listOf("a1"), albumIdsOf(SERVER_B, artistAlbumsKey("r1")))

        // An empty replacement clears the list (the artist now has no albums).
        dao.replaceArtistAlbums(SERVER_A, artistAlbumsKey("r1"), emptyList())
        assertEquals(emptyList<String>(), albumIdsOf(SERVER_A, artistAlbumsKey("r1")))
        assertEquals(listOf("a3"), albumIdsOf(SERVER_A, artistAlbumsKey("r2")))
        // The albums themselves stay.
        assertEquals(5, db.countRows("library_album", SERVER_A))
    }

    @Test
    fun deleteArtistCascadeRemovesOnlyThatArtistsRows() = runTest {
        dao.upsertPage(
            artists = listOf(artist(SERVER_A, "r1"), artist(SERVER_A, "r2"), artist(SERVER_B, "r1")),
            entries = listOf(
                artistEntry(SERVER_A, LIST_ARTISTS, "r1", position = 0),
                artistEntry(SERVER_A, "artist_index|folder", "r1", position = 0),
                artistEntry(SERVER_A, LIST_ARTISTS, "r2", position = 1),
                artistEntry(SERVER_B, LIST_ARTISTS, "r1", position = 0),
            ),
        )
        db.libraryAlbumDao().upsertPage(
            albums = listOf(album(SERVER_A, "a1"), album(SERVER_A, "a2"), album(SERVER_B, "a1")),
            entries = listOf(
                entry(SERVER_A, LIST_ALL, "a1", position = 0),
                entry(SERVER_A, artistAlbumsKey("r1"), "a1", position = 0),
                entry(SERVER_A, artistAlbumsKey("r2"), "a2", position = 0),
                entry(SERVER_B, artistAlbumsKey("r1"), "a1", position = 0),
            ),
        )
        val states = db.librarySyncStateDao()
        states.upsert(syncState(SERVER_A, "ARTIST_DETAIL", "r1", lastSuccessAt = 5_000))
        states.upsert(syncState(SERVER_A, "ARTIST_DETAIL", "r2", lastSuccessAt = 5_000))
        states.upsert(syncState(SERVER_A, "ARTIST_INDEX", "r1", lastSuccessAt = 5_000))
        states.upsert(syncState(SERVER_B, "ARTIST_DETAIL", "r1", lastSuccessAt = 5_000))

        dao.deleteArtistCascade(SERVER_A, "r1", artistAlbumsKey("r1"))

        // The artist, its index entries (in every list), its album list and its detail state are gone.
        assertNull(dao.getArtist(SERVER_A, "r1"))
        assertEquals(listOf("r2"), dao.observeList(SERVER_A, LIST_ARTISTS).first().map { it.id })
        assertEquals(0, dao.countEntries(SERVER_A, "artist_index|folder"))
        assertEquals(emptyList<String>(), albumIdsOf(SERVER_A, artistAlbumsKey("r1")))
        assertNull(states.get(SERVER_A, "ARTIST_DETAIL", "r1"))

        // Nothing else: albums, other album lists, other artist, other resources, other server.
        assertEquals(2, db.countRows("library_album", SERVER_A))
        assertEquals(listOf("a1"), albumIdsOf(SERVER_A, LIST_ALL))
        assertEquals(listOf("a2"), albumIdsOf(SERVER_A, artistAlbumsKey("r2")))
        assertNotNull(dao.getArtist(SERVER_A, "r2"))
        assertNotNull(states.get(SERVER_A, "ARTIST_DETAIL", "r2"))
        assertNotNull(states.get(SERVER_A, "ARTIST_INDEX", "r1"))
        assertNotNull(dao.getArtist(SERVER_B, "r1"))
        assertEquals(1, dao.countEntries(SERVER_B, LIST_ARTISTS))
        assertEquals(listOf("a1"), albumIdsOf(SERVER_B, artistAlbumsKey("r1")))
        assertNotNull(states.get(SERVER_B, "ARTIST_DETAIL", "r1"))
        assertEquals(1, db.countRows("library_album", SERVER_B))
    }

    @Test
    fun deleteOrphanArtistsKeepsStarredArtistsDv4() = runTest {
        dao.upsertArtists(
            listOf(
                artist(SERVER_A, "starredOrphan", starred = 5_000L),
                artist(SERVER_A, "plainOrphan"),
                artist(SERVER_B, "starredOrphan", starred = 5_000L),
                artist(SERVER_B, "plainOrphan"),
            )
        )

        assertEquals(1, dao.deleteOrphanArtists(SERVER_A))

        assertNotNull(dao.getArtist(SERVER_A, "starredOrphan"))
        assertNull(dao.getArtist(SERVER_A, "plainOrphan"))
        assertEquals(2, db.countRows("library_artist", SERVER_B))

        dao.clearStarred(SERVER_A)
        assertEquals(1, dao.deleteOrphanArtists(SERVER_A))
        assertNull(dao.getArtist(SERVER_A, "starredOrphan"))
    }

    @Test
    fun clearStarredSetStarredAndObserveStarredWorkPerServer() = runTest {
        dao.upsertArtists(
            listOf(
                artist(SERVER_A, "old", starred = 1_000L),
                artist(SERVER_A, "new", starred = 9_000L),
                artist(SERVER_A, "plain"),
                artist(SERVER_B, "other", starred = 7_000L),
            )
        )

        assertEquals(listOf("new", "old"), dao.observeStarred(SERVER_A).first().map { it.id })
        assertEquals(listOf("other"), dao.observeStarred(SERVER_B).first().map { it.id })

        dao.setStarred(SERVER_A, "plain", 12_000L)
        dao.setStarred(SERVER_A, "old", null)
        dao.setStarred(SERVER_A, "missing", 3_000L)
        assertNull(dao.getArtist(SERVER_A, "missing"))
        assertEquals(listOf("plain", "new"), dao.observeStarred(SERVER_A).first().map { it.id })

        dao.clearStarred(SERVER_A)
        assertEquals(emptyList<String>(), dao.observeStarred(SERVER_A).first().map { it.id })
        assertEquals(3, db.countRows("library_artist", SERVER_A))
        assertEquals(listOf("other"), dao.observeStarred(SERVER_B).first().map { it.id })
    }
}
