package com.gesaracino.cithara.ui.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MetadataReloadTest {

    private val base = MetadataReload.signature("music", "s1", "al1", "ar1", 0L, 0)

    @Test
    fun theFirstLoadAlwaysRuns() {
        assertTrue(MetadataReload.shouldLoad(false, null, base, false))
    }

    @Test
    fun theSameSongWithinTheCooldownIsSkipped() {
        assertFalse(MetadataReload.shouldLoad(false, base, base, false))
    }

    @Test
    fun theSameSongAfterTheCooldownLoadsAgain() {
        assertTrue(MetadataReload.shouldLoad(false, base, base, true))
    }

    @Test
    fun aDifferentSongLoadsEvenWithinTheCooldown() {
        val other = MetadataReload.signature("music", "s2", "al1", "ar1", 0L, 0)
        assertTrue(MetadataReload.shouldLoad(false, base, other, false))
    }

    @Test
    fun aForcedLoadRunsForTheSameSongWithinTheCooldown() {
        assertTrue(MetadataReload.shouldLoad(true, base, base, false))
    }

    @Test
    fun aHeartChangedElsewhereChangesTheSignature() {
        assertNotEquals(base, MetadataReload.signature("music", "s1", "al1", "ar1", 1_700_000_000_000L, 0))
    }

    @Test
    fun aRatingChangedElsewhereChangesTheSignature() {
        assertNotEquals(base, MetadataReload.signature("music", "s1", "al1", "ar1", 0L, 4))
    }

    @Test
    fun theAlbumAndTheArtistAreInTheSignature() {
        assertNotEquals(base, MetadataReload.signature("music", "s1", "al2", "ar1", 0L, 0))
        assertNotEquals(base, MetadataReload.signature("music", "s1", "al1", "ar2", 0L, 0))
    }

    @Test
    fun aRadioStationWithoutAlbumOrArtistHasASignature() {
        assertFalse(MetadataReload.signature("radio", "r1", null, null, 0L, 0).isEmpty())
    }
}
