package com.gesaracino.cithara.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerChoiceGateTest {

    @Test
    fun continuousPlayFollowsAMusicItem() {
        assertTrue(PlayerChoiceGate.shouldContinuePlay(true, false, "music", "song-1"))
        assertTrue(PlayerChoiceGate.shouldContinuePlay(true, false, null, "song-1"))
    }

    @Test
    fun continuousPlayNeverFollowsARadioStationOrAPodcastEpisode() {
        assertFalse(PlayerChoiceGate.shouldContinuePlay(true, false, "radio", "x"))
        assertFalse(PlayerChoiceGate.shouldContinuePlay(true, false, null, "ir-42"))
        assertFalse(PlayerChoiceGate.shouldContinuePlay(true, false, "podcast", "ep-1"))
    }

    @Test
    fun continuousPlayStaysOffWhenTheSwitchIsOffOrAnotherHandlerTookTheItem() {
        assertFalse(PlayerChoiceGate.shouldContinuePlay(false, false, "music", "song-1"))
        assertFalse(PlayerChoiceGate.shouldContinuePlay(true, true, "music", "song-1"))
    }

    @Test
    fun radioRunsAtNormalSpeedAndPitchWhateverIsSaved() {
        val params = PlayerChoiceGate.playbackParameters(true, 1.5f, 1.2f)
        assertEquals(1f, params.speed, 0f)
        assertEquals(1f, params.pitch, 0f)
    }

    @Test
    fun otherItemsRunAtTheSavedSpeed() {
        val params = PlayerChoiceGate.playbackParameters(false, 1.5f, 1.2f)
        assertEquals(1.5f, params.speed, 0f)
        assertEquals(1.2f, params.pitch, 0f)
    }

    @Test
    fun radioIsRecognisedByTypeOrIdPrefix() {
        assertTrue(PlayerChoiceGate.isRadio("radio", "abc"))
        assertTrue(PlayerChoiceGate.isRadio(null, "ir-1"))
        assertFalse(PlayerChoiceGate.isRadio("music", "song"))
        assertFalse(PlayerChoiceGate.isRadio(null, null))
    }

    @Test
    fun theSpeedIsReappliedOnlyAroundRadio() {
        // Song to song: a speed a LAN remote set (not saved) stays.
        assertFalse(PlayerChoiceGate.shouldReapplySpeed(false, false))
        // Into radio: 1.0x. Out of radio: the saved speed comes back. Radio to radio: still 1.0x.
        assertTrue(PlayerChoiceGate.shouldReapplySpeed(false, true))
        assertTrue(PlayerChoiceGate.shouldReapplySpeed(true, false))
        assertTrue(PlayerChoiceGate.shouldReapplySpeed(true, true))
    }
}
