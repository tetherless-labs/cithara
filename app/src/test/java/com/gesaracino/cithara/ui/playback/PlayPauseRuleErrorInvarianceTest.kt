package com.gesaracino.cithara.ui.playback

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The phone's icon and loading ring do not depend on a controller observing the transient recoverable error of a
 * retry. The rules are run over the full sequence (READY, IDLE + recoverable error, BUFFERING, READY) and over the one a
 * controller that missed the error sees (READY, BUFFERING, READY); the icon is Pause at every step of both, never Play,
 * and the ring is drawn wherever the player is not READY.
 */
class PlayPauseRuleErrorInvarianceTest {
    private val none = Player.PLAYBACK_SUPPRESSION_REASON_NONE
    private val recoverable = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED

    private data class Step(val state: Int, val error: Int?)

    private fun icon(s: Step) = PlayPauseRule.showsPause(true, s.state, s.error, none)
    private fun ring(s: Step) = PlayPauseRule.isLoading(true, s.state, s.error, none)

    private val full = listOf(
        Step(Player.STATE_READY, null), Step(Player.STATE_IDLE, recoverable), Step(Player.STATE_BUFFERING, null), Step(Player.STATE_READY, null),
    )
    private val coalesced = listOf(Step(Player.STATE_READY, null), Step(Player.STATE_BUFFERING, null), Step(Player.STATE_READY, null))

    @Test
    fun theIconIsPauseAtEveryStepOfBothSequences() {
        assertEquals(listOf(true, true, true, true), full.map(::icon))
        assertEquals(listOf(true, true, true), coalesced.map(::icon))
    }

    @Test
    fun theRingFollowsTheLoadingStatesAndTheErrorStepLooksLikeBuffering() {
        assertEquals(listOf(false, true, true, false), full.map(::ring))
        assertEquals(listOf(false, true, false), coalesced.map(::ring))
        // what the full sequence adds over the coalesced one is a step that draws the same as the BUFFERING step
        assertEquals(ring(Step(Player.STATE_BUFFERING, null)), ring(full[1]))
        assertEquals(icon(Step(Player.STATE_BUFFERING, null)), icon(full[1]))
        // and every state of the coalesced sequence has the same output in the full one
        assertTrue(coalesced.all { c -> full.any { f -> f.state == c.state && icon(f) == icon(c) && ring(f) == ring(c) } })
    }

    /** A delayed retry: the error persists in IDLE until the retry runs. Pause, with the ring, the whole time. */
    @Test
    fun aPersistingRecoverableErrorWaitingForTheRetryShowsPauseAndTheRing() {
        val waiting = Step(Player.STATE_IDLE, recoverable)
        assertTrue(icon(waiting))
        assertTrue(ring(waiting))
        // the same output with the error invisible to the observer is a different, Play, state: so what the observer must see
        // is the player's own state (IDLE + error), which a controller always has, and not the error event.
        assertTrue(PlayPauseRule.retryExpected(true, recoverable, none))
    }
}
