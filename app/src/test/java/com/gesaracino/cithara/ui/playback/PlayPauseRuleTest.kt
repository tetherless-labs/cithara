package com.gesaracino.cithara.ui.playback

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * The one rule for the play/pause icon of the full player and the mini player: Pause while the user
 * wants the song to play (playing, loading, between a failed attempt and the service's next retry),
 * Play otherwise. The tap does what the icon shows. Robolectric, because Media3's event flags are a
 * SparseBooleanArray.
 */
@RunWith(AndroidJUnit4::class)
class PlayPauseRuleTest {

    private val networkDown = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
    private val notFound = PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
    private val none = Player.PLAYBACK_SUPPRESSION_REASON_NONE

    private fun pause(
        playWhenReady: Boolean = true,
        state: Int = Player.STATE_READY,
        error: Int? = null,
        suppression: Int = none,
    ) = PlayPauseRule.showsPause(playWhenReady, state, error, suppression)

    @Test fun playingShowsPause() = assertTrue(pause())

    @Test fun loadingShowsPause() = assertTrue(pause(state = Player.STATE_BUFFERING))

    @Test fun pausedByTheUserShowsPlay() {
        assertFalse(pause(playWhenReady = false))
        assertFalse(pause(playWhenReady = false, state = Player.STATE_BUFFERING))
        assertFalse(pause(playWhenReady = false, state = Player.STATE_IDLE))
    }

    @Test fun aQueueThatEndedShowsPlay() = assertFalse(pause(state = Player.STATE_ENDED))

    @Test fun aStoppedPlayerWithoutAnErrorShowsPlay() = assertFalse(pause(state = Player.STATE_IDLE))

    @Test
    fun betweenAFailedAttemptAndTheNextRetryItShowsPause() {
        for (code in listOf(
            networkDown,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )) {
            assertTrue("code $code", pause(state = Player.STATE_IDLE, error = code))
        }
    }

    @Test
    fun anErrorNoRetryFollowsShowsPlayEvenThoughPlayWhenReadyIsStillTrue() {
        for (code in listOf(
            notFound,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        )) {
            assertFalse("code $code", pause(state = Player.STATE_IDLE, error = code))
        }
    }

    @Test
    fun whenTheRecoveryGivesUpItPausesThePlayerAndTheIconIsPlay() {
        // The service gives up by pausing: the player is idle with the last error and playWhenReady false.
        assertFalse(pause(playWhenReady = false, state = Player.STATE_IDLE, error = networkDown))
    }

    @Test
    fun playbackSuppressedShowsPlay() {
        val focusLoss = Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
        assertFalse(pause(suppression = focusLoss))
        assertFalse(pause(state = Player.STATE_BUFFERING, suppression = focusLoss))
    }

    @Test
    fun theIconDoesNotFlipWhileASongIsRetried() {
        // BUFFERING (attempt) -> IDLE with an error (wait) -> BUFFERING (retry) -> IDLE ... -> paused.
        val icons = listOf(
            pause(state = Player.STATE_BUFFERING),
            pause(state = Player.STATE_IDLE, error = networkDown),
            pause(state = Player.STATE_BUFFERING),
            pause(state = Player.STATE_IDLE, error = networkDown),
            pause(state = Player.STATE_BUFFERING),
            pause(state = Player.STATE_IDLE, error = networkDown),
        )
        assertEquals(setOf(true), icons.toSet())
    }

    // ─── The retry that is still expected ──────────────────────────────────────────────────────

    @Test
    fun aRetryIsExpectedForARecoverableErrorWhileTheUserWantsPlayback() {
        assertTrue(PlayPauseRule.retryExpected(true, networkDown, none))
        assertFalse(PlayPauseRule.retryExpected(false, networkDown, none))
        assertFalse(PlayPauseRule.retryExpected(true, notFound, none))
        assertFalse(PlayPauseRule.retryExpected(true, null, none))
        assertFalse(PlayPauseRule.retryExpected(true, networkDown, Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS))
    }

    // ─── Loading: Pause shown while the player is not ready yet ────────────────────────────────

    @Test
    fun loadingIsBufferingOrWaitingForARetry() {
        assertTrue(PlayPauseRule.isLoading(true, Player.STATE_BUFFERING, null, none))
        assertTrue(PlayPauseRule.isLoading(true, Player.STATE_IDLE, networkDown, none))
    }

    @Test
    fun nothingLoadsWhilePlayingPausedEndedOrFailedForGood() {
        assertFalse(PlayPauseRule.isLoading(true, Player.STATE_READY, null, none))
        assertFalse(PlayPauseRule.isLoading(false, Player.STATE_BUFFERING, null, none))
        assertFalse(PlayPauseRule.isLoading(false, Player.STATE_IDLE, networkDown, none))
        assertFalse(PlayPauseRule.isLoading(true, Player.STATE_ENDED, null, none))
        assertFalse(PlayPauseRule.isLoading(true, Player.STATE_IDLE, notFound, none))
        assertFalse(PlayPauseRule.isLoading(true, Player.STATE_IDLE, null, none))
        assertFalse(PlayPauseRule.isLoading(true, Player.STATE_BUFFERING, null, Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS))
    }

    // ─── The tap does what the icon shows ──────────────────────────────────────────────────────

    private fun player(
        playWhenReady: Boolean = true,
        state: Int = Player.STATE_READY,
        error: Int? = null,
        suppression: Int = none,
    ): Player {
        val player = mock<Player>()
        whenever(player.playWhenReady).thenReturn(playWhenReady)
        whenever(player.playbackState).thenReturn(state)
        whenever(player.playerError).thenReturn(error?.let { PlaybackException(null, null, it) })
        whenever(player.playbackSuppressionReason).thenReturn(suppression)
        whenever(player.isCommandAvailable(any())).thenReturn(true)
        return player
    }

    @Test
    fun theIconReadsThePlayerThroughTheSameRule() {
        assertTrue(PlayPauseRule.showsPause(player(state = Player.STATE_IDLE, error = networkDown)))
        assertFalse(PlayPauseRule.showsPause(player(state = Player.STATE_IDLE, error = notFound)))
        assertTrue(PlayPauseRule.isLoading(player(state = Player.STATE_BUFFERING)))
    }

    @Test
    fun tappingPauseWhilePlayingPauses() {
        val p = player()
        PlayPauseRule.onTap(p)
        verify(p).pause()
        verify(p, never()).play()
    }

    @Test
    fun tappingPauseWhileLoadingPauses() {
        val p = player(state = Player.STATE_BUFFERING)
        PlayPauseRule.onTap(p)
        verify(p).pause()
        verify(p, never()).play()
    }

    @Test
    fun tappingPauseBetweenARetriesPauses() {
        val p = player(state = Player.STATE_IDLE, error = networkDown)
        PlayPauseRule.onTap(p)
        verify(p).pause()
        verify(p, never()).play()
        verify(p, never()).prepare()
    }

    @Test
    fun tappingPlayWhenPausedPlays() {
        val p = player(playWhenReady = false)
        PlayPauseRule.onTap(p)
        verify(p).play()
        verify(p, never()).pause()
    }

    @Test
    fun tappingPlayAfterTheRecoveryGaveUpPreparesAndPlays() {
        val p = player(playWhenReady = false, state = Player.STATE_IDLE, error = networkDown)
        PlayPauseRule.onTap(p)
        verify(p).prepare()
        verify(p).play()
        verify(p, never()).pause()
    }

    @Test
    fun tappingPlayAfterAnErrorNoRetryFollowsPreparesAndPlays() {
        val p = player(state = Player.STATE_IDLE, error = notFound)
        PlayPauseRule.onTap(p)
        verify(p).prepare()
        verify(p).play()
        verify(p, never()).pause()
    }

    @Test
    fun tappingPlayWhenTheQueueEndedStartsItAgain() {
        val p = player(state = Player.STATE_ENDED)
        PlayPauseRule.onTap(p)
        verify(p).seekToDefaultPosition()
        verify(p).play()
        verify(p, never()).pause()
    }

    // ─── Which events make the icon be read again ──────────────────────────────────────────────

    private fun events(vararg flags: Int) = Player.Events(androidx.media3.common.FlagSet.Builder().addAll(*flags).build())

    @Test
    fun theIconIsReadAgainForTheEventsItDependsOn() {
        for (flag in listOf(
            Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAYER_ERROR,
            Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED, Player.EVENT_IS_PLAYING_CHANGED,
            Player.EVENT_AVAILABLE_COMMANDS_CHANGED, Player.EVENT_TIMELINE_CHANGED,
        )) {
            assertTrue("event $flag", PlayPauseRule.changedBy(events(flag)))
        }
        assertFalse(PlayPauseRule.changedBy(events(Player.EVENT_MEDIA_METADATA_CHANGED, Player.EVENT_POSITION_DISCONTINUITY)))
    }

    @Test
    fun noPlayerNoTap() = PlayPauseRule.onTap(null)
}
