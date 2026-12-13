package com.gesaracino.cithara.service

import com.gesaracino.cithara.service.StoredCopyFallback.StartOutcome
import org.junit.Assert.assertEquals
import org.junit.Test

/** The current song's own copy on the phone (P3-A-01), and what a start that is known to be offline does. */
class StoredCopyFallbackTest {

    @Test
    fun theStoredCopyIsPlayedOncePerEpisode() {
        assertEquals(true, StoredCopyFallback.shouldPlayStoredCopy(hasProposal = true, alreadyTried = false))
        assertEquals(false, StoredCopyFallback.shouldPlayStoredCopy(hasProposal = true, alreadyTried = true))
        assertEquals(false, StoredCopyFallback.shouldPlayStoredCopy(hasProposal = false, alreadyTried = false))
    }

    private fun start(offline: Boolean = true, playable: Boolean = false, proposal: Boolean = false, tried: Boolean = false) =
        StoredCopyFallback.startOutcome(offline, playable, proposal, tried)

    @Test
    fun online_theStartIsNeverDecidedHere() {
        assertEquals(StartOutcome.LET_IT_LOAD, start(offline = false))
        assertEquals(StartOutcome.LET_IT_LOAD, start(offline = false, proposal = true))
    }

    @Test
    fun offline_aStoredCopyUnderAnotherAddressIsPlayed() {
        assertEquals(StartOutcome.PLAY_STORED_COPY, start(proposal = true))
        assertEquals(StartOutcome.PLAY_STORED_COPY, start(playable = true, proposal = true))
    }

    @Test
    fun offline_aSongThatPlaysWithNoServerLoads() {
        assertEquals(StartOutcome.LET_IT_LOAD, start(playable = true))
        // Its copy was already tried: let it load as queued.
        assertEquals(StartOutcome.LET_IT_LOAD, start(playable = true, proposal = true, tried = true))
    }

    @Test
    fun offline_aSongNothingOnThePhoneHoldsGivesUp() {
        assertEquals(StartOutcome.GIVE_UP, start())
        assertEquals(StartOutcome.GIVE_UP, start(proposal = true, tried = true))
    }
}
