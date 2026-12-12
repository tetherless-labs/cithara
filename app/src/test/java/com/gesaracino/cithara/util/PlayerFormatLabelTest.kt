package com.gesaracino.cithara.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The text of the player's format chip. */
class PlayerFormatLabelTest {
    @Test
    fun extensionAndBitrateAreJoinedByADot() {
        assertEquals("MP3 · 32 kbps", PlayerFormatLabel.build("MP3", "32 kbps", showBitrate = true))
    }

    @Test
    fun aFormatNameIsShownInCapitals() {
        assertEquals("MP3", PlayerFormatLabel.extension("mp3"))
        assertEquals("FLAC", PlayerFormatLabel.extension(" flac "))
    }

    @Test
    fun aSentenceIsLeftAsItIs() {
        assertEquals("Unknown format", PlayerFormatLabel.extension("Unknown format"))
        assertEquals("MP3 (Transcoding)", PlayerFormatLabel.extension("MP3 (Transcoding)"))
    }

    @Test
    fun theBitrateReadsInKilobitsPerSecond() {
        assertEquals("32 kbps", PlayerFormatLabel.bitrate(32))
        assertEquals("320 kbps", PlayerFormatLabel.bitrate(320))
    }

    @Test
    fun anUnknownBitrateHasNoText() {
        assertNull(PlayerFormatLabel.bitrate(0))
        assertNull(PlayerFormatLabel.bitrate(-1))
    }

    @Test
    fun withoutABitrateTheChipIsTheFormatAlone() {
        assertEquals("FLAC", PlayerFormatLabel.build("FLAC", null, showBitrate = true))
        assertEquals("FLAC", PlayerFormatLabel.build("FLAC", "", showBitrate = true))
    }

    @Test
    fun theBitrateCanBeHidden() {
        assertEquals("MP3", PlayerFormatLabel.build("MP3", "32 kbps", showBitrate = false))
    }

    @Test
    fun noFormatAndNoBitrateIsEmpty() {
        assertEquals("", PlayerFormatLabel.build(null, null, showBitrate = true))
        assertEquals("128 kbps", PlayerFormatLabel.build("", "128 kbps", showBitrate = true))
    }
}
