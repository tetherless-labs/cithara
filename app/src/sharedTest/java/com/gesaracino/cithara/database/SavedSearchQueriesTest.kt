package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.search.SavedSearch
import com.gesaracino.cithara.database.LibraryTestData.SERVER_A
import com.gesaracino.cithara.database.LibraryTestData.SERVER_B
import com.gesaracino.cithara.database.LibraryTestData.album
import com.gesaracino.cithara.database.LibraryTestData.artist
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.subsonic.models.Child
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The queries behind the offline Search (OUX-3.01): saved albums and artists by name, completed
 * downloads by title, album or artist. Each is scoped by server, limited, case-insensitive, and
 * the user's `%`, `_` and `\` match themselves. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class SavedSearchQueriesTest {
    private lateinit var db: AppDatabase

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun pattern(query: String) = SavedSearch.likePattern(query)

    private fun song(
        server: String,
        id: String,
        title: String = "Song $id",
        album: String? = "Album",
        artist: String? = "Artist",
        state: Int = 1,
    ) = Download(
        Child(id).apply {
            this.title = title
            this.album = album
            this.artist = artist
        },
        server,
    ).apply { downloadState = state }

    @Test
    fun albumsMatchByNameIgnoringCaseForTheServerOnly() = runTest {
        val dao = db.libraryAlbumDao()
        dao.upsertAlbums(
            listOf(
                album(SERVER_A, "1", name = "Afterglow"),
                album(SERVER_A, "2", name = "The AFTERGLOW Sessions"),
                album(SERVER_A, "3", name = "Other"),
                album(SERVER_B, "4", name = "Afterglow"),
            ),
        )

        assertEquals(listOf("1", "2"), dao.searchByName(SERVER_A, pattern("afterglow"), 10).map { it.id })
        assertEquals(listOf("4"), dao.searchByName(SERVER_B, pattern("afterglow"), 10).map { it.id })
    }

    @Test
    fun albumPercentAndUnderscoreAndBackslashMatchLiterally() = runTest {
        val dao = db.libraryAlbumDao()
        dao.upsertAlbums(
            listOf(
                album(SERVER_A, "pct", name = "100% Pure"),
                album(SERVER_A, "und", name = "a_b"),
                album(SERVER_A, "bs", name = "a\\b"),
                album(SERVER_A, "plain", name = "1000 Pure"),
                album(SERVER_A, "axb", name = "axb"),
            ),
        )

        assertEquals(listOf("pct"), dao.searchByName(SERVER_A, pattern("100%"), 10).map { it.id })
        assertEquals(listOf("und"), dao.searchByName(SERVER_A, pattern("a_b"), 10).map { it.id })
        assertEquals(listOf("bs"), dao.searchByName(SERVER_A, pattern("a\\b"), 10).map { it.id })
        assertEquals(listOf("pct"), dao.searchByName(SERVER_A, pattern("%"), 10).map { it.id })
    }

    @Test
    fun albumsAreLimited() = runTest {
        val dao = db.libraryAlbumDao()
        dao.upsertAlbums((1..5).map { album(SERVER_A, "$it", name = "Mix $it") })

        assertEquals(3, dao.searchByName(SERVER_A, pattern("mix"), 3).size)
    }

    @Test
    fun artistsMatchByNameIgnoringCaseForTheServerOnly() = runTest {
        val dao = db.libraryArtistDao()
        dao.upsertArtists(
            listOf(
                artist(SERVER_A, "1", name = "Queen"),
                artist(SERVER_A, "2", name = "Queens of the Stone Age"),
                artist(SERVER_A, "3", name = "Jazz"),
                artist(SERVER_B, "4", name = "Queen"),
            ),
        )

        assertEquals(listOf("1", "2"), dao.searchByName(SERVER_A, pattern("QUEEN"), 10).map { it.id })
        assertEquals(listOf("4"), dao.searchByName(SERVER_B, pattern("queen"), 10).map { it.id })
        assertEquals(1, dao.searchByName(SERVER_A, pattern("queen"), 1).size)
    }

    @Test
    fun artistPercentAndUnderscoreMatchLiterally() = runTest {
        val dao = db.libraryArtistDao()
        dao.upsertArtists(
            listOf(
                artist(SERVER_A, "pct", name = "50% Cent"),
                artist(SERVER_A, "und", name = "A_B"),
                artist(SERVER_A, "plain", name = "500 Cent"),
                artist(SERVER_A, "axb", name = "AxB"),
            ),
        )

        assertEquals(listOf("pct"), dao.searchByName(SERVER_A, pattern("50%"), 10).map { it.id })
        assertEquals(listOf("und"), dao.searchByName(SERVER_A, pattern("a_b"), 10).map { it.id })
    }

    @Test
    fun downloadsMatchByTitleAlbumOrArtistForCompletedRowsOfTheServerOnly() {
        val dao = db.downloadDao()
        dao.insert(song(SERVER_A, "t", title = "Afterglow", album = "X", artist = "Y"))
        dao.insert(song(SERVER_A, "al", title = "Two", album = "Afterglow", artist = "Y"))
        dao.insert(song(SERVER_A, "ar", title = "Three", album = "X", artist = "The Afterglows"))
        dao.insert(song(SERVER_A, "none", title = "Four", album = "X", artist = "Y"))
        dao.insert(song(SERVER_A, "waiting", title = "Afterglow 2", state = 0))
        dao.insert(song(SERVER_B, "other", title = "Afterglow"))

        assertEquals(
            setOf("t", "al", "ar"),
            dao.searchCompletedSync(SERVER_A, pattern("afterglow"), 10).map { it.id }.toSet(),
        )
        assertEquals(listOf("other"), dao.searchCompletedSync(SERVER_B, pattern("afterglow"), 10).map { it.id })
    }

    @Test
    fun downloadPercentAndUnderscoreMatchLiterally() {
        val dao = db.downloadDao()
        dao.insert(song(SERVER_A, "pct", title = "100% Wolf"))
        dao.insert(song(SERVER_A, "und", title = "a_b"))
        dao.insert(song(SERVER_A, "plain", title = "1000 Wolf"))
        dao.insert(song(SERVER_A, "axb", title = "axb"))

        assertEquals(listOf("pct"), dao.searchCompletedSync(SERVER_A, pattern("100%"), 10).map { it.id })
        assertEquals(listOf("und"), dao.searchCompletedSync(SERVER_A, pattern("a_b"), 10).map { it.id })
    }

    @Test
    fun downloadsAreLimited() {
        val dao = db.downloadDao()
        (1..5).forEach { dao.insert(song(SERVER_A, "$it", title = "Mix $it")) }

        assertEquals(2, dao.searchCompletedSync(SERVER_A, pattern("mix"), 2).size)
    }
}
