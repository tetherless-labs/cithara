package com.gesaracino.cithara.ui.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsScreenPolicyTest {

    @Test
    fun theScreenStaysOnOnlyWhilePlayingLyrics() {
        assertTrue(LyricsScreenPolicy.keepScreenOn(resumed = true, playing = true, displayAlwaysOn = false))
        assertFalse(LyricsScreenPolicy.keepScreenOn(resumed = true, playing = false, displayAlwaysOn = false))
        assertFalse(LyricsScreenPolicy.keepScreenOn(resumed = false, playing = true, displayAlwaysOn = false))
        assertFalse(LyricsScreenPolicy.keepScreenOn(resumed = false, playing = false, displayAlwaysOn = false))
    }

    @Test
    fun displayAlwaysOnKeepsTheScreenOnAnyway() {
        assertTrue(LyricsScreenPolicy.keepScreenOn(resumed = true, playing = false, displayAlwaysOn = true))
        assertTrue(LyricsScreenPolicy.keepScreenOn(resumed = false, playing = false, displayAlwaysOn = true))
    }

    @Test
    fun theLyricsTickOnlyWhileResumedPlayingAndSynced() {
        assertTrue(LyricsScreenPolicy.shouldTick(resumed = true, playing = true, synced = true))
        assertFalse(LyricsScreenPolicy.shouldTick(resumed = false, playing = true, synced = true))
        assertFalse(LyricsScreenPolicy.shouldTick(resumed = true, playing = false, synced = true))
        assertFalse(LyricsScreenPolicy.shouldTick(resumed = true, playing = true, synced = false))
    }
}
