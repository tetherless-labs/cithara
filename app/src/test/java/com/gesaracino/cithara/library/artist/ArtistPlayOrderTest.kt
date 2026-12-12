package com.gesaracino.cithara.library.artist

import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Test

/** The order of the artist page's Play button, see [ArtistPlayOrder]. */
class ArtistPlayOrderTest {
    private fun album(id: String, year: Int) = AlbumID3(id = id, year = year)

    private fun song(id: String, albumId: String?, disc: Int? = null, track: Int? = null) =
        Child(id = id).apply {
            this.albumId = albumId
            discNumber = disc
            this.track = track
        }

    private fun ids(songs: List<Child>) = songs.map { it.id }

    @Test
    fun theOldestAlbumComesFirst() {
        val albums = listOf(album("new", 2020), album("old", 1990), album("mid", 2005))
        val songs = listOf(
            song("new1", "new", track = 1),
            song("old1", "old", track = 1),
            song("mid1", "mid", track = 1),
        )

        assertEquals(listOf("old1", "mid1", "new1"), ids(ArtistPlayOrder.order(albums, songs)))
    }

    @Test
    fun theTracksOfAnAlbumFollowDiscThenTrack() {
        val albums = listOf(album("a", 2000))
        val songs = listOf(
            song("d2t1", "a", disc = 2, track = 1),
            song("d1t2", "a", disc = 1, track = 2),
            song("d2t2", "a", disc = 2, track = 2),
            song("d1t1", "a", disc = 1, track = 1),
        )

        assertEquals(listOf("d1t1", "d1t2", "d2t1", "d2t2"), ids(ArtistPlayOrder.order(albums, songs)))
    }

    @Test
    fun aSingleDiscAlbumWithoutDiscNumbersFollowsTheTrackNumber() {
        val albums = listOf(album("a", 2000))
        val songs = listOf(song("t3", "a", track = 3), song("t1", "a", track = 1), song("t2", "a", track = 2))

        assertEquals(listOf("t1", "t2", "t3"), ids(ArtistPlayOrder.order(albums, songs)))
    }

    @Test
    fun anAlbumWithoutAYearComesAfterTheDatedOnes() {
        val albums = listOf(album("none", 0), album("dated", 2015), album("older", 1999))
        val songs = listOf(song("none1", "none", track = 1), song("dated1", "dated", track = 1), song("older1", "older", track = 1))

        assertEquals(listOf("older1", "dated1", "none1"), ids(ArtistPlayOrder.order(albums, songs)))
    }

    @Test
    fun albumsOfTheSameYearKeepTheirOrderAndStayApart() {
        val albums = listOf(album("b", 2000), album("a", 2000))
        val songs = listOf(song("a1", "a", track = 1), song("b2", "b", track = 2), song("b1", "b", track = 1), song("a2", "a", track = 2))

        assertEquals(listOf("b1", "b2", "a1", "a2"), ids(ArtistPlayOrder.order(albums, songs)))
    }

    @Test
    fun songsOfAnUnknownAlbumGoLastAndStayTogether() {
        val albums = listOf(album("known", 2000))
        val songs = listOf(
            song("x2", "x", track = 2),
            song("k1", "known", track = 1),
            song("y1", "y", track = 1),
            song("x1", "x", track = 1),
            song("n1", null, track = 1),
        )

        val ordered = ids(ArtistPlayOrder.order(albums, songs))

        assertEquals("k1", ordered.first())
        assertEquals(setOf("x1", "x2", "y1", "n1"), ordered.drop(1).toSet())
        assertEquals(1, ordered.indexOf("x2") - ordered.indexOf("x1"))
    }

    @Test
    fun theInputListsAreNotModifiedAndNothingIsLost() {
        val albums = listOf(album("b", 2010), album("a", 2000))
        val songs = listOf(song("b1", "b", track = 1), song("a1", "a", track = 1))

        val ordered = ArtistPlayOrder.order(albums, songs)

        assertEquals(listOf("b", "a"), albums.map { it.id })
        assertEquals(listOf("b1", "a1"), ids(songs))
        assertEquals(songs.size, ordered.size)
        assertEquals(emptyList<Child>(), ArtistPlayOrder.order(albums, emptyList()))
    }
}
