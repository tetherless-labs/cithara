package com.gesaracino.cithara.service

import org.junit.Assert.assertEquals
import org.junit.Test

class SkipSilenceGateTest {
    @Test
    fun skipsOnlyWhenSettingOnAndPodcast() {
        assertEquals(true, SkipSilenceGate.shouldSkip(settingOn = true, currentItemIsPodcast = true))
        assertEquals(false, SkipSilenceGate.shouldSkip(settingOn = true, currentItemIsPodcast = false))
        assertEquals(false, SkipSilenceGate.shouldSkip(settingOn = false, currentItemIsPodcast = true))
        assertEquals(false, SkipSilenceGate.shouldSkip(settingOn = false, currentItemIsPodcast = false))
    }

    @Test
    fun pitchStaysOriginalWhenSwitchOff() {
        assertEquals(1.0f, PlaybackPitch.forSpeed(1.5f, false, false, 0.8f), 0f)
        assertEquals(1.0f, PlaybackPitch.forSpeed(1.5f, false, true, 0.8f), 0f)
    }

    @Test
    fun pitchFollowsSpeedOrManualWhenSwitchOn() {
        assertEquals(1.5f, PlaybackPitch.forSpeed(1.5f, true, false, 0.8f), 0f)
        assertEquals(0.8f, PlaybackPitch.forSpeed(1.5f, true, true, 0.8f), 0f)
    }
}
