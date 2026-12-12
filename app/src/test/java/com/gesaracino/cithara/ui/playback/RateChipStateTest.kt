package com.gesaracino.cithara.ui.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The Rate chip says "Rate" until the song has stars, then "★ 4". */
class RateChipStateTest {
    private val rate = "Rate"
    private val rated = "★ %1\$d"

    @Test
    fun aSongWithoutARatingShowsRate() {
        assertEquals("Rate", RateChipState.label(null, rate, rated))
        assertNull(RateChipState.stars(null))
    }

    @Test
    fun zeroStarsIsNotRated() {
        assertEquals("Rate", RateChipState.label(0, rate, rated))
        assertNull(RateChipState.stars(0))
    }

    @Test
    fun aRatedSongShowsItsStars() {
        for (stars in 1..5) {
            assertEquals("★ $stars", RateChipState.label(stars, rate, rated))
            assertEquals(stars, RateChipState.stars(stars))
        }
    }

    @Test
    fun anOutOfRangeValueFromTheServerIsIgnored() {
        assertEquals("Rate", RateChipState.label(-1, rate, rated))
        assertEquals("Rate", RateChipState.label(6, rate, rated))
    }

    @Test
    fun theItalianFormatWorksToo() {
        assertEquals("★ 3", RateChipState.label(3, "Valuta", "★ %1\$d"))
        assertEquals("Valuta", RateChipState.label(null, "Valuta", "★ %1\$d"))
    }
}
