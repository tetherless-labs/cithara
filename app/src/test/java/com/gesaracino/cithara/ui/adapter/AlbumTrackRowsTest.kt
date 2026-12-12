package com.gesaracino.cithara.ui.adapter

import com.gesaracino.cithara.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The album page's rows: disc headers only for several discs, the artist only when it is not the album's. */
class AlbumTrackRowsTest {
    private fun song(id: String, disc: Int?) = Child(id).apply { discNumber = disc }

    @Test
    fun aSingleDiscAlbumHasNoDiscHeader() {
        val songs = listOf(song("1", 1), song("2", 1), song("3", 1))

        assertEquals(1, AlbumTrackRows.discCount(songs))
        songs.indices.forEach { assertFalse(AlbumTrackRows.showDiscHeader(songs, it, AlbumTrackRows.discCount(songs))) }
    }

    @Test
    fun anAlbumWithoutDiscNumbersHasNoDiscHeader() {
        val songs = listOf(song("1", null), song("2", null))

        assertEquals(0, AlbumTrackRows.discCount(songs))
        songs.indices.forEach { assertFalse(AlbumTrackRows.showDiscHeader(songs, it, 0)) }
    }

    @Test
    fun aTwoDiscAlbumHasAHeaderBeforeEachDisc() {
        val songs = listOf(song("1", 1), song("2", 1), song("3", 2), song("4", 2))
        val discs = AlbumTrackRows.discCount(songs)

        assertEquals(2, discs)
        assertEquals(
            listOf(true, false, true, false),
            songs.indices.map { AlbumTrackRows.showDiscHeader(songs, it, discs) },
        )
    }

    @Test
    fun theHeaderCountsAllDiscsEvenWhenTheListIsFiltered() {
        val visible = listOf(song("3", 2), song("4", 2))

        assertTrue(AlbumTrackRows.showDiscHeader(visible, 0, 2))
        assertFalse(AlbumTrackRows.showDiscHeader(visible, 1, 2))
    }

    @Test
    fun aTrackWithoutADiscNumberNeverGetsAHeader() {
        val songs = listOf(song("1", 1), song("2", null), song("3", 2))

        assertFalse(AlbumTrackRows.showDiscHeader(songs, 1, 2))
        assertFalse(AlbumTrackRows.showDiscHeader(songs, 2, 2))
    }

    @Test
    fun theArtistIsLeftOutWhenItIsTheAlbumArtist() {
        assertFalse(AlbumTrackRows.showArtist("Daft Punk", "Daft Punk"))
        assertFalse(AlbumTrackRows.showArtist(" daft punk ", "Daft Punk"))
    }

    @Test
    fun aDifferentArtistStaysOnTheRow() {
        assertTrue(AlbumTrackRows.showArtist("Pharrell Williams", "Daft Punk"))
        assertTrue(AlbumTrackRows.showArtist("Someone", "Various Artists"))
    }

    @Test
    fun whenTheAlbumArtistIsUnknownTheTrackArtistStays() {
        assertTrue(AlbumTrackRows.showArtist("Someone", null))
        assertTrue(AlbumTrackRows.showArtist("Someone", ""))
    }

    @Test
    fun aTrackWithoutAnArtistHasNothingToShow() {
        assertFalse(AlbumTrackRows.showArtist(null, "Daft Punk"))
        assertFalse(AlbumTrackRows.showArtist("  ", null))
    }
}
