package com.gesaracino.cithara.library.artist

import com.gesaracino.cithara.subsonic.models.Child
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [ArtistSongFilter.keep]: the id rule, then the case-insensitive name rule. Pure JVM. */
class ArtistSongFilterTest {
    private fun song(artistId: String? = null, artist: String? = null) = Child(id = "s", artistId = artistId, artist = artist)

    @Test
    fun theSameArtistIdIsKept() {
        assertTrue(ArtistSongFilter.keep(song(artistId = "a1"), "a1", null))
        assertTrue(ArtistSongFilter.keep(song(artistId = "a1", artist = "Other"), "a1", "Target"))
    }

    @Test
    fun theSameNameIsKeptIgnoringCase() {
        assertTrue(ArtistSongFilter.keep(song(artist = "the band"), null, "The Band"))
        assertTrue(ArtistSongFilter.keep(song(artist = "THE BAND"), "a1", "The Band"))
    }

    @Test
    fun anIdMismatchWithTheSameNameIsKept() {
        assertTrue(ArtistSongFilter.keep(song(artistId = "a2", artist = "The Band"), "a1", "the band"))
    }

    @Test
    fun neitherMatchingIsDropped() {
        assertFalse(ArtistSongFilter.keep(song(artistId = "a2", artist = "Other"), "a1", "The Band"))
    }

    @Test
    fun anIdMismatchWithoutANameIsDropped() {
        assertFalse(ArtistSongFilter.keep(song(artistId = "a2", artist = "The Band"), "a1", null))
    }

    @Test
    fun aSongWithoutIdAndNameIsDropped() {
        assertFalse(ArtistSongFilter.keep(song(), "a1", "The Band"))
    }

    @Test
    fun aMissingTargetIdFallsBackToTheName() {
        assertTrue(ArtistSongFilter.keep(song(artistId = "a1", artist = "The Band"), null, "The Band"))
        assertFalse(ArtistSongFilter.keep(song(artistId = "a1", artist = "Other"), null, "The Band"))
    }

    @Test
    fun aMissingTargetNameFallsBackToTheId() {
        assertTrue(ArtistSongFilter.keep(song(artistId = "a1", artist = "Whoever"), "a1", null))
        assertFalse(ArtistSongFilter.keep(song(artist = "The Band"), "a1", null))
    }

    @Test
    fun aNullTargetKeepsNothing() {
        assertFalse(ArtistSongFilter.keep(song(artistId = "a1", artist = "The Band"), null, null))
    }
}
