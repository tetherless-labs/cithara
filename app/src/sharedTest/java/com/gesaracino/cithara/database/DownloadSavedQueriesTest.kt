package com.gesaracino.cithara.database

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.subsonic.models.Child
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The queries behind the saved-songs fallbacks (OUX-2.04): the completed downloads of one album,
 * artist, genre and range of years. Each is scoped by server and by state. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class DownloadSavedQueriesTest {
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

    private fun row(
        server: String,
        id: String,
        albumId: String? = "alb",
        artistId: String? = "art",
        genre: String? = "Rock",
        year: Int? = 1999,
        disc: Int? = 1,
        track: Int? = 1,
        state: Int = 1,
        type: String? = null,
    ) = Download(
        Child(id).apply {
            title = "Song $id"
            album = "Album"
            this.albumId = albumId
            this.artistId = artistId
            this.genre = genre
            this.year = year
            discNumber = disc
            this.track = track
            this.type = type
        },
        server,
    ).apply { downloadState = state }

    @Test
    fun theAlbumsSongsAreInDiscAndTrackOrderForThatServerAndStateOnly() {
        val dao = db.downloadDao()
        dao.insert(row("A", "t2", disc = 1, track = 2))
        dao.insert(row("A", "t1", disc = 1, track = 1))
        dao.insert(row("A", "d2", disc = 2, track = 1))
        dao.insert(row("A", "failed", track = 3, state = 0))
        dao.insert(row("A", "other-album", albumId = "alb2"))
        dao.insert(row("B", "b1")) // the same album id on another server

        assertEquals(listOf("t1", "t2", "d2"), dao.getCompletedByAlbumSync("A", "alb").map { it.id })
        assertEquals(listOf("b1"), dao.getCompletedByAlbumSync("B", "alb").map { it.id })
        assertEquals(emptyList<String>(), dao.getCompletedByAlbumSync("C", "alb").map { it.id })
        assertEquals(emptyList<String>(), dao.getCompletedByAlbumSync("A", "missing").map { it.id })
    }

    @Test
    fun theGenreFilterIgnoresCaseAndStaysOnItsServer() {
        val dao = db.downloadDao()
        dao.insert(row("A", "g1", genre = "Rock"))
        dao.insert(row("A", "g2", genre = "rock", albumId = "alb2"))
        dao.insert(row("A", "g3", genre = "Jazz"))
        dao.insert(row("A", "g4", genre = "Rock", state = 0))
        dao.insert(row("A", "g5", genre = null))
        dao.insert(row("B", "b1", genre = "Rock"))

        assertEquals(setOf("g1", "g2"), dao.getCompletedByGenreSync("A", "Rock").map { it.id }.toSet())
        assertEquals(listOf("g3"), dao.getCompletedByGenreSync("A", "JAZZ").map { it.id })
        assertEquals(listOf("b1"), dao.getCompletedByGenreSync("B", "Rock").map { it.id })
        assertEquals(emptyList<String>(), dao.getCompletedByGenreSync("A", "Pop").map { it.id })
    }

    @Test
    fun theYearRangeIsInclusiveAtBothEndsAndStaysOnItsServer() {
        val dao = db.downloadDao()
        dao.insert(row("A", "y1989", year = 1989))
        dao.insert(row("A", "y1990", year = 1990))
        dao.insert(row("A", "y1995", year = 1995))
        dao.insert(row("A", "y2000", year = 2000))
        dao.insert(row("A", "y2001", year = 2001))
        dao.insert(row("A", "none", year = null))
        dao.insert(row("A", "failed", year = 1995, state = 0))
        dao.insert(row("B", "b1995", year = 1995))

        assertEquals(listOf("y1990", "y1995", "y2000"), dao.getCompletedByYearRangeSync("A", 1990, 2000).map { it.id })
        assertEquals(listOf("b1995"), dao.getCompletedByYearRangeSync("B", 1990, 2000).map { it.id })
        assertEquals(emptyList<String>(), dao.getCompletedByYearRangeSync("A", 2010, 2020).map { it.id })
    }

    @Test
    fun aDownloadedPodcastEpisodeIsNeverOfferedAsASongByTheFourSongQueries() {
        val dao = db.downloadDao()
        // Same album id, genre, year and title words as the songs: only the type tells them apart.
        dao.insert(row("A", "song-null", type = null))
        dao.insert(row("A", "song-music", type = "music"))
        dao.insert(row("A", "ep-podcast", type = "podcast"))
        dao.insert(row("A", "ep-episode", type = "podcastepisode"))

        val expected = setOf("song-null", "song-music")
        assertEquals(expected, dao.getCompletedByAlbumSync("A", "alb").map { it.id }.toSet())
        assertEquals(expected, dao.getCompletedByGenreSync("A", "Rock").map { it.id }.toSet())
        assertEquals(expected, dao.getCompletedByYearRangeSync("A", 1990, 2000).map { it.id }.toSet())
        assertEquals(expected, dao.searchCompletedSync("A", "%Song%", 50).map { it.id }.toSet())
        // The episodes are still completed rows of the server (the Downloads screen lists them).
        assertEquals(4, dao.getAllSync("A").size)
    }
}
