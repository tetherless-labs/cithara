package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.LibraryTestData.LIST_ALL
import com.gesaracino.cithara.database.LibraryTestData.LIST_FOLDER
import com.gesaracino.cithara.database.LibraryTestData.SERVER_A
import com.gesaracino.cithara.database.LibraryTestData.SERVER_B
import com.gesaracino.cithara.database.LibraryTestData.album
import com.gesaracino.cithara.database.LibraryTestData.entry
import com.gesaracino.cithara.database.LibraryTestData.song
import com.gesaracino.cithara.database.LibraryTestData.syncState
import com.gesaracino.cithara.database.library.dao.LibraryAlbumDao
import com.gesaracino.cithara.database.library.dao.YearRange
import com.gesaracino.cithara.database.library.entity.LibraryAlbumExtrasEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [LibraryAlbumDao] on an in-memory [AppDatabase]. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class LibraryAlbumDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: LibraryAlbumDao

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
        dao = db.libraryAlbumDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun observeListIsIsolatedPerServerAndOrderedByPosition() = runTest {
        // Same album ids on both servers, different names and different positions.
        dao.upsertPage(
            albums = listOf(
                album(SERVER_A, "a1", name = "A One"),
                album(SERVER_A, "a2", name = "A Two"),
                album(SERVER_A, "a3", name = "A Three"),
                album(SERVER_B, "a1", name = "B One"),
                album(SERVER_B, "a2", name = "B Two"),
                album(SERVER_B, "a3", name = "B Three"),
            ),
            // Inserted out of order on purpose: the query must sort by position.
            entries = listOf(
                entry(SERVER_A, LIST_ALL, "a1", position = 2),
                entry(SERVER_A, LIST_ALL, "a2", position = 0),
                entry(SERVER_A, LIST_ALL, "a3", position = 1),
                entry(SERVER_B, LIST_ALL, "a1", position = 0),
                entry(SERVER_B, LIST_ALL, "a2", position = 1),
                entry(SERVER_B, LIST_ALL, "a3", position = 2),
            ),
        )

        val listA = dao.observeList(SERVER_A, LIST_ALL).first()
        assertEquals(listOf("a2", "a3", "a1"), listA.map { it.id })
        assertEquals(listOf("A Two", "A Three", "A One"), listA.map { it.name })
        assertEquals(setOf(SERVER_A), listA.map { it.serverId }.toSet())

        val listB = dao.observeList(SERVER_B, LIST_ALL).first()
        assertEquals(listOf("a1", "a2", "a3"), listB.map { it.id })
        assertEquals(listOf("B One", "B Two", "B Three"), listB.map { it.name })

        // Another list key of the same server is empty.
        assertEquals(emptyList<Any>(), dao.observeList(SERVER_A, LIST_FOLDER).first())
        // A server without rows is empty.
        assertEquals(emptyList<Any>(), dao.observeList("srv-unknown", LIST_ALL).first())
    }

    @Test
    fun getAlbumAndObserveAlbumReadTheRowOfThatServer() = runTest {
        val albumA = album(SERVER_A, "a1", name = "A One", year = 1999)
        dao.upsertAlbums(listOf(albumA, album(SERVER_B, "a1", name = "B One")))

        assertEquals(albumA, dao.getAlbum(SERVER_A, "a1"))
        assertEquals(albumA, dao.observeAlbum(SERVER_A, "a1").first())
        assertEquals("B One", dao.getAlbum(SERVER_B, "a1")?.name)

        assertNull(dao.getAlbum(SERVER_A, "missing"))
        assertNull(dao.observeAlbum(SERVER_A, "missing").first())
        assertNull(dao.getAlbum("srv-unknown", "a1"))
        assertNull(dao.observeAlbum("srv-unknown", "a1").first())
    }

    @Test
    fun getAlbumKeepsNullableFieldsAndTheYearDefaultColumnRoundTrips() = runTest {
        val full = album(SERVER_A, "full").copy(
            sortName = "sort",
            displayArtist = "Display",
            starred = 1_700_000_001_000L,
            played = 1_700_000_002_000L,
            musicBrainzId = "mbid-test",
            isCompilation = true,
            extrasJson = "{\"k\":1}",
        )
        val sparse = album(SERVER_A, "sparse").copy(
            name = null,
            artist = null,
            artistId = null,
            coverArtId = null,
            songCount = null,
            duration = null,
            playCount = null,
            genre = null,
            created = null,
            isCompilation = null,
        )
        dao.upsertAlbums(listOf(full, sparse))

        assertEquals(full, dao.getAlbum(SERVER_A, "full"))
        assertEquals(sparse, dao.getAlbum(SERVER_A, "sparse"))
    }

    @Test
    fun upsertAlbumsIsIdempotentAndUpdatesTheFieldsOfTheSamePrimaryKey() = runTest {
        val first = album(SERVER_A, "a1", name = "Old Name", year = 1990, updatedAt = 1_000L)
        dao.upsertAlbums(listOf(first))
        dao.upsertAlbums(listOf(first))
        assertEquals(1, db.countRows("library_album"))
        assertEquals(first, dao.getAlbum(SERVER_A, "a1"))

        val changed = album(SERVER_A, "a1", name = "New Name", year = 1991, updatedAt = 2_000L)
        dao.upsertAlbums(listOf(changed))

        assertEquals(1, db.countRows("library_album"))
        assertEquals(changed, dao.getAlbum(SERVER_A, "a1"))
        assertEquals("New Name", dao.getAlbum(SERVER_A, "a1")?.name)
        assertEquals(1991, dao.getAlbum(SERVER_A, "a1")?.year)
        assertEquals(2_000L, dao.getAlbum(SERVER_A, "a1")?.updatedAt)

        // The same album id on another server is a different row.
        dao.upsertAlbums(listOf(album(SERVER_B, "a1", name = "Other Server")))
        assertEquals(2, db.countRows("library_album"))
        assertEquals("New Name", dao.getAlbum(SERVER_A, "a1")?.name)
    }

    @Test
    fun upsertEntriesIsIdempotentAndUpdatesPositionAndGeneration() = runTest {
        dao.upsertAlbums(listOf(album(SERVER_A, "a1")))
        dao.upsertEntries(listOf(entry(SERVER_A, LIST_ALL, "a1", position = 0, generation = 1)))
        dao.upsertEntries(listOf(entry(SERVER_A, LIST_ALL, "a1", position = 5, generation = 2)))

        assertEquals(1, dao.countEntries(SERVER_A, LIST_ALL))
        // A generation-2 entry survives a cleanup of generations below 2.
        assertEquals(0, dao.deleteEntriesOlderThan(SERVER_A, LIST_ALL, 2))
        assertEquals(1, dao.countEntries(SERVER_A, LIST_ALL))
    }

    @Test
    fun upsertPageWritesBothTables() = runTest {
        dao.upsertPage(
            albums = listOf(album(SERVER_A, "a1"), album(SERVER_A, "a2")),
            entries = listOf(
                entry(SERVER_A, LIST_ALL, "a1", position = 0),
                entry(SERVER_A, LIST_ALL, "a2", position = 1),
            ),
        )

        assertEquals(2, db.countRows("library_album", SERVER_A))
        assertEquals(2, db.countRows("library_album_list_entry", SERVER_A))
        assertNotNull(dao.getAlbum(SERVER_A, "a1"))
        assertNotNull(dao.getAlbum(SERVER_A, "a2"))
        assertEquals(2, dao.countEntries(SERVER_A, LIST_ALL))
    }

    @Test
    fun deleteEntriesOlderThanRemovesOnlyLowerGenerationsOfThatServerAndListKey() = runTest {
        dao.upsertAlbums(
            listOf(album(SERVER_A, "a1"), album(SERVER_A, "a2"), album(SERVER_A, "a3"), album(SERVER_B, "a1"))
        )
        dao.upsertEntries(
            listOf(
                entry(SERVER_A, LIST_ALL, "a1", position = 0, generation = 1),
                entry(SERVER_A, LIST_ALL, "a2", position = 1, generation = 2),
                entry(SERVER_A, LIST_ALL, "a3", position = 2, generation = 3),
                // Another list key of the same server, old generation.
                entry(SERVER_A, LIST_FOLDER, "a1", position = 0, generation = 1),
                // Another server, same list key, old generation.
                entry(SERVER_B, LIST_ALL, "a1", position = 0, generation = 1),
            )
        )

        val deleted = dao.deleteEntriesOlderThan(SERVER_A, LIST_ALL, 3)

        assertEquals(2, deleted)
        assertEquals(listOf("a3"), dao.observeList(SERVER_A, LIST_ALL).first().map { it.id })
        assertEquals(1, dao.countEntries(SERVER_A, LIST_FOLDER))
        assertEquals(1, dao.countEntries(SERVER_B, LIST_ALL))
        // Entries are removed, albums are not.
        assertEquals(4, db.countRows("library_album"))
        // Nothing left below the generation: a second call deletes nothing.
        assertEquals(0, dao.deleteEntriesOlderThan(SERVER_A, LIST_ALL, 3))
    }

    @Test
    fun deleteOrphanAlbumsKeepsAlbumsWithEntriesOrASuccessfulDetailState() = runTest {
        val syncStateDao = db.librarySyncStateDao()
        dao.upsertAlbums(
            listOf(
                album(SERVER_A, "withEntry"),
                album(SERVER_A, "orphan"),
                album(SERVER_A, "detailOk"),
                album(SERVER_A, "detailNeverSucceeded"),
                album(SERVER_A, "otherResource"),
                album(SERVER_A, "detailOnlyOnB"),
                album(SERVER_B, "orphan"),
                album(SERVER_B, "withEntry"),
            )
        )
        dao.upsertEntries(
            listOf(
                entry(SERVER_A, LIST_ALL, "withEntry", position = 0),
                entry(SERVER_B, LIST_ALL, "withEntry", position = 0),
            )
        )
        syncStateDao.upsert(syncState(SERVER_A, "ALBUM_DETAIL", "detailOk", lastAttemptAt = 900, lastSuccessAt = 1_000))
        // A failed detail sync: attempted, never succeeded.
        syncStateDao.upsert(
            syncState(SERVER_A, "ALBUM_DETAIL", "detailNeverSucceeded", lastAttemptAt = 900, lastError = "TIMEOUT")
        )
        // A successful state of another resource does not protect the album.
        syncStateDao.upsert(syncState(SERVER_A, "CATALOGUE", "otherResource", lastAttemptAt = 900, lastSuccessAt = 1_000))
        // A successful detail state of the same album id on another server does not protect it either.
        syncStateDao.upsert(syncState(SERVER_B, "ALBUM_DETAIL", "detailOnlyOnB", lastSuccessAt = 1_000))
        syncStateDao.upsert(syncState(SERVER_B, "ALBUM_DETAIL", "orphan", lastSuccessAt = 1_000))

        val deleted = dao.deleteOrphanAlbums(SERVER_A)

        assertEquals(4, deleted)
        assertNotNull(dao.getAlbum(SERVER_A, "withEntry"))
        assertNotNull(dao.getAlbum(SERVER_A, "detailOk"))
        assertNull(dao.getAlbum(SERVER_A, "orphan"))
        assertNull(dao.getAlbum(SERVER_A, "detailNeverSucceeded"))
        assertNull(dao.getAlbum(SERVER_A, "otherResource"))
        assertNull(dao.getAlbum(SERVER_A, "detailOnlyOnB"))
        // Sync state is never touched by the orphan cleanup.
        assertEquals(3, db.countRows("library_sync_state", SERVER_A))
        // Server B is untouched, including its own orphan.
        assertNotNull(dao.getAlbum(SERVER_B, "withEntry"))
        assertNotNull(dao.getAlbum(SERVER_B, "orphan"))
        assertEquals(2, db.countRows("library_album", SERVER_B))
    }

    @Test
    fun deleteAlbumCascadeRemovesEntriesSongsDetailStateAndAlbumOfThatServerOnly() = runTest {
        val songDao = db.librarySongDao()
        val syncStateDao = db.librarySyncStateDao()
        for (server in listOf(SERVER_A, SERVER_B)) {
            dao.upsertPage(
                albums = listOf(album(server, "a1"), album(server, "a2")),
                entries = listOf(
                    entry(server, LIST_ALL, "a1", position = 0),
                    entry(server, LIST_ALL, "a2", position = 1),
                ),
            )
            songDao.upsertSongs(
                listOf(
                    song(server, "s1", albumId = "a1"),
                    song(server, "s2", albumId = "a1", track = 2),
                    song(server, "s3", albumId = "a2"),
                )
            )
            syncStateDao.upsert(syncState(server, "ALBUM_DETAIL", "a1", lastSuccessAt = 1_000))
            syncStateDao.upsert(syncState(server, "ALBUM_DETAIL", "a2", lastSuccessAt = 1_000))
            // The catalogue state shares the scope string with the album id on purpose.
            syncStateDao.upsert(syncState(server, "CATALOGUE", "a1", lastSuccessAt = 1_000))
            // The saved notes of the album page (AOS-3) go with the album.
            db.libraryAlbumExtrasDao().save(LibraryAlbumExtrasEntity(server, "a1", "{}", 1_000L))
            db.libraryAlbumExtrasDao().save(LibraryAlbumExtrasEntity(server, "a2", "{}", 1_000L))
        }

        dao.deleteAlbumCascade(SERVER_A, "a1")

        // Its saved notes are gone; the other album's, and the other server's, are kept.
        assertNull(db.libraryAlbumExtrasDao().get(SERVER_A, "a1"))
        assertNotNull(db.libraryAlbumExtrasDao().get(SERVER_A, "a2"))
        assertNotNull(db.libraryAlbumExtrasDao().get(SERVER_B, "a1"))

        // Server A, album a1: everything gone.
        assertNull(dao.getAlbum(SERVER_A, "a1"))
        assertEquals(listOf("a2"), dao.observeList(SERVER_A, LIST_ALL).first().map { it.id })
        assertEquals(emptyList<Any>(), songDao.observeAlbumTracks(SERVER_A, "a1").first())
        assertNull(syncStateDao.get(SERVER_A, "ALBUM_DETAIL", "a1"))
        // Server A, other album and other resource: kept.
        assertNotNull(dao.getAlbum(SERVER_A, "a2"))
        assertEquals(listOf("s3"), songDao.observeAlbumTracks(SERVER_A, "a2").first().map { it.song.id })
        assertNotNull(syncStateDao.get(SERVER_A, "ALBUM_DETAIL", "a2"))
        assertNotNull(syncStateDao.get(SERVER_A, "CATALOGUE", "a1"))
        // Server B: nothing removed.
        assertNotNull(dao.getAlbum(SERVER_B, "a1"))
        assertEquals(listOf("a1", "a2"), dao.observeList(SERVER_B, LIST_ALL).first().map { it.id })
        assertEquals(listOf("s1", "s2"), songDao.observeAlbumTracks(SERVER_B, "a1").first().map { it.song.id })
        assertNotNull(syncStateDao.get(SERVER_B, "ALBUM_DETAIL", "a1"))
        assertEquals(3, db.countRows("library_sync_state", SERVER_B))
    }

    @Test
    fun countEntriesCountsPerServerAndListKey() = runTest {
        assertEquals(0, dao.countEntries(SERVER_A, LIST_ALL))

        dao.upsertPage(
            albums = listOf(album(SERVER_A, "a1"), album(SERVER_A, "a2"), album(SERVER_B, "a1")),
            entries = listOf(
                entry(SERVER_A, LIST_ALL, "a1", position = 0),
                entry(SERVER_A, LIST_ALL, "a2", position = 1),
                entry(SERVER_A, LIST_FOLDER, "a1", position = 0),
                entry(SERVER_B, LIST_ALL, "a1", position = 0),
            ),
        )

        assertEquals(2, dao.countEntries(SERVER_A, LIST_ALL))
        assertEquals(1, dao.countEntries(SERVER_A, LIST_FOLDER))
        assertEquals(1, dao.countEntries(SERVER_B, LIST_ALL))
        assertEquals(0, dao.countEntries(SERVER_B, LIST_FOLDER))
    }

    @Test
    fun deleteOrphanAlbumsKeepsStarredAlbumsDv4() = runTest {
        dao.upsertAlbums(
            listOf(
                album(SERVER_A, "starredOrphan", starred = 5_000L),
                album(SERVER_A, "plainOrphan"),
                album(SERVER_B, "starredOrphan", starred = 5_000L),
                album(SERVER_B, "plainOrphan"),
            )
        )

        assertEquals(1, dao.deleteOrphanAlbums(SERVER_A))

        assertNotNull(dao.getAlbum(SERVER_A, "starredOrphan"))
        assertNull(dao.getAlbum(SERVER_A, "plainOrphan"))
        assertEquals(2, db.countRows("library_album", SERVER_B))

        // Once the star is cleared the row is an orphan like any other.
        dao.clearStarred(SERVER_A)
        assertEquals(1, dao.deleteOrphanAlbums(SERVER_A))
        assertNull(dao.getAlbum(SERVER_A, "starredOrphan"))
    }

    @Test
    fun clearStarredSetStarredAndObserveStarredWorkPerServer() = runTest {
        dao.upsertAlbums(
            listOf(
                album(SERVER_A, "old", starred = 1_000L),
                album(SERVER_A, "new", starred = 9_000L),
                album(SERVER_A, "mid", starred = 5_000L),
                album(SERVER_A, "plain"),
                album(SERVER_B, "other", starred = 7_000L),
            )
        )

        // Newest star first; unstarred rows and the other server's rows are not listed.
        assertEquals(listOf("new", "mid", "old"), dao.observeStarred(SERVER_A).first().map { it.id })
        assertEquals(listOf("other"), dao.observeStarred(SERVER_B).first().map { it.id })

        // setStarred updates an existing row only; null clears.
        dao.setStarred(SERVER_A, "plain", 12_000L)
        dao.setStarred(SERVER_A, "mid", null)
        dao.setStarred(SERVER_A, "missing", 3_000L)
        assertNull(dao.getAlbum(SERVER_A, "missing"))
        assertEquals(listOf("plain", "new", "old"), dao.observeStarred(SERVER_A).first().map { it.id })

        // clearStarred clears every star of that server, keeps the rows, and leaves the other server alone.
        dao.clearStarred(SERVER_A)
        assertEquals(emptyList<String>(), dao.observeStarred(SERVER_A).first().map { it.id })
        assertEquals(4, db.countRows("library_album", SERVER_A))
        assertEquals(listOf("other"), dao.observeStarred(SERVER_B).first().map { it.id })
    }

    // LIB-005: Flashback's first and last year.
    @Test
    fun observeYearRangeIsPerServerAndCatalogueListAndIgnoresYearsOutsideTheBounds() = runTest {
        dao.upsertPage(
            albums = listOf(
                album(SERVER_A, "a1", year = 1965),
                album(SERVER_A, "a2", year = 2021),
                album(SERVER_A, "a3", year = 2005),
                album(SERVER_A, "none", year = 0),       // no year
                album(SERVER_A, "typo-low", year = 1),   // mistagged
                album(SERVER_A, "typo-high", year = 9999),
                album(SERVER_A, "f1", year = 1930),      // only in the folder's catalogue
                album(SERVER_A, "loose", year = 1850),   // in no list: known from starred, say
                album(SERVER_B, "b1", year = 1980),
                album(SERVER_B, "b2", year = 1999),
                album(SERVER_B, "b-zero", year = 0),
            ),
            entries = listOf(
                entry(SERVER_A, LIST_ALL, "a1", position = 0),
                entry(SERVER_A, LIST_ALL, "a2", position = 1),
                entry(SERVER_A, LIST_ALL, "a3", position = 2),
                entry(SERVER_A, LIST_ALL, "none", position = 3),
                entry(SERVER_A, LIST_ALL, "typo-low", position = 4),
                entry(SERVER_A, LIST_ALL, "typo-high", position = 5),
                entry(SERVER_A, LIST_FOLDER, "f1", position = 0),
                entry(SERVER_B, LIST_ALL, "b1", position = 0),
                entry(SERVER_B, LIST_ALL, "b2", position = 1),
                entry(SERVER_B, LIST_ALL, "b-zero", position = 2),
            ),
        )

        // Years 0, 1 and 9999 do not count (1900 to 2026 here); the loose album is not in the catalogue.
        assertEquals(YearRange(1965, 2021), dao.observeYearRange(SERVER_A, LIST_ALL, 1900, 2026).first())
        assertEquals(YearRange(1930, 1930), dao.observeYearRange(SERVER_A, LIST_FOLDER, 1900, 2026).first())
        assertEquals(YearRange(1980, 1999), dao.observeYearRange(SERVER_B, LIST_ALL, 1900, 2026).first())
        // The bounds are the caller's: with 1 to 2026 the mistagged 1 counts, 9999 still does not, and year 0 never does.
        assertEquals(YearRange(1, 2021), dao.observeYearRange(SERVER_A, LIST_ALL, 1, 2026).first())
    }

    @Test
    fun observeYearRangeHasNoYearsForAServerOrListWithoutAlbumsOrWithOnlyYearZero() = runTest {
        dao.upsertPage(
            albums = listOf(album(SERVER_A, "z1", year = 0), album(SERVER_A, "z2", year = 0)),
            entries = listOf(entry(SERVER_A, LIST_ALL, "z1", position = 0), entry(SERVER_A, LIST_ALL, "z2", position = 1)),
        )

        val onlyZero = dao.observeYearRange(SERVER_A, LIST_ALL, 1900, 2026).first()
        assertEquals(YearRange(null, null), onlyZero)
        assertFalse(onlyZero.hasYears)
        assertEquals(YearRange(null, null), dao.observeYearRange(SERVER_A, LIST_FOLDER, 1900, 2026).first())
        assertEquals(YearRange(null, null), dao.observeYearRange(SERVER_B, LIST_ALL, 1900, 2026).first())
        assertEquals(YearRange(null, null), dao.observeYearRange("no-such-server", LIST_ALL, 1900, 2026).first())
    }

    @Test
    fun observeYearRangeFollowsTheCatalogueAsItFills() = runTest {
        assertFalse(dao.observeYearRange(SERVER_A, LIST_ALL, 1900, 2026).first().hasYears)

        dao.upsertPage(listOf(album(SERVER_A, "a1", year = 1988)), listOf(entry(SERVER_A, LIST_ALL, "a1", position = 0)))
        assertEquals(YearRange(1988, 1988), dao.observeYearRange(SERVER_A, LIST_ALL, 1900, 2026).first())

        dao.upsertPage(listOf(album(SERVER_A, "a2", year = 1972)), listOf(entry(SERVER_A, LIST_ALL, "a2", position = 1)))
        assertEquals(YearRange(1972, 1988), dao.observeYearRange(SERVER_A, LIST_ALL, 1900, 2026).first())
    }
}
