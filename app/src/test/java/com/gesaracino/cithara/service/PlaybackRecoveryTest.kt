package com.gesaracino.cithara.service

import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * The service's recovery while the user waits for sound (#682, BAT-01): when the player is prepared
 * again, when it gives up (paused and stopped), and what closes a wait or cancels a retry. The player
 * is a mock whose prepare() only counts, so a retry that was not cancelled shows as one more prepare;
 * the state it reports is driven by the test, together with the clock and the looper.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackRecoveryTest {

    private val networkDown = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED

    private val player = mock<Player>()
    private var state = Player.STATE_IDLE
    private var playWhenReady = true
    private var suppression = Player.PLAYBACK_SUPPRESSION_REASON_NONE
    private var error: PlaybackException? = null
    private var allowed = true
    private var now = 1_000_000L
    private var mediaId = "song-a"
    private var lastAnswer: Long? = null

    private val looper = shadowOf(Looper.getMainLooper())
    private var networkUp = true
    private val recovery = PlaybackRecovery(
        Handler(Looper.getMainLooper()), { allowed }, { now },
        hasNetwork = { networkUp }, lastAnswerAt = { lastAnswer },
    )

    init {
        whenever(player.playbackState).thenAnswer { state }
        whenever(player.playWhenReady).thenAnswer { playWhenReady }
        whenever(player.playbackSuppressionReason).thenAnswer { suppression }
        whenever(player.playerError).thenAnswer { error }
        whenever(player.currentMediaItem).thenAnswer { MediaItem.Builder().setMediaId(mediaId).build() }
    }

    /** Time passes: the clock and the looper move together, a second at a time. */
    private fun advance(ms: Long) {
        var left = ms
        while (left > 0) {
            val step = minOf(left, 500L)
            now += step
            looper.idleFor(Duration.ofMillis(step))
            left -= step
        }
        looper.idle()
    }

    private fun fail(code: Int = networkDown) {
        error = PlaybackException(null, null, code)
        state = Player.STATE_IDLE
        recovery.onPlayerError(player, code)
        recovery.onPlaybackStateChanged(player, Player.STATE_IDLE)
    }

    private fun buffering() {
        error = null
        state = Player.STATE_BUFFERING
        recovery.onPlaybackStateChanged(player, state)
    }

    private fun ready() {
        state = Player.STATE_READY
        recovery.onPlaybackStateChanged(player, state)
    }

    /** The user presses Play on an idle player: it prepares, which is not our own prepare. */
    private fun userPlay() {
        playWhenReady = true
        recovery.onPlayWhenReadyChanged(player)
        buffering()
    }

    private fun pause() {
        playWhenReady = false
        recovery.onPlayWhenReadyChanged(player)
    }

    private fun prepares(count: Int) = verify(player, times(count)).prepare()

    private fun gaveUp() {
        verify(player).pause()
        verify(player).stop()
    }

    private fun hasNotGivenUp() {
        verify(player, never()).pause()
        verify(player, never()).stop()
    }

    // ─── The deadline ───────────────────────────────────────────────────────────────────────────

    @Test
    fun aConnectionThatNeverAnswersFailsAfterEightSeconds() {
        buffering()
        advance(7_999)
        hasNotGivenUp()
        advance(1)
        gaveUp()
        assertTrue(recovery.givenUpForConnectivity)
        prepares(0)
    }

    @Test
    fun anItemThatPlayedGetsTwelveSecondsToReconnect() {
        buffering()
        ready()
        advance(5_000)
        buffering()
        advance(11_999)
        hasNotGivenUp()
        advance(1)
        gaveUp()
    }

    @Test
    fun anAnswerInsideTheWindowMovesTheDeadline() {
        buffering()
        advance(5_000)
        lastAnswer = now
        advance(7_999) // 12.999 s after the start, 7.999 s after the answer
        hasNotGivenUp()
        advance(1)
        gaveUp()
    }

    @Test
    fun aSlowStreamThatKeepsDeliveringIsNeverFailed() {
        buffering()
        repeat(40) {
            advance(5_000)
            lastAnswer = now
        }
        hasNotGivenUp()
        advance(8_000)
        gaveUp()
    }

    @Test
    fun readyEndsTheWait() {
        buffering()
        advance(3_000)
        ready()
        advance(120_000)
        hasNotGivenUp()
    }

    @Test
    fun aPausedPlayerNeverGivesUp() {
        playWhenReady = false
        buffering()
        advance(60_000)
        hasNotGivenUp()
    }

    @Test
    fun pausingClosesTheWaitWithoutGivingUp() {
        buffering()
        advance(5_000)
        pause()
        advance(60_000)
        hasNotGivenUp()
        prepares(0)
    }

    @Test
    fun aSuppressedPlaybackIsNotAWait() {
        suppression = Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
        buffering()
        advance(60_000)
        hasNotGivenUp()

        // The focus comes back while it is still buffering: the wait opens then.
        suppression = Player.PLAYBACK_SUPPRESSION_REASON_NONE
        recovery.onPlaybackSuppressionReasonChanged(player)
        advance(7_999)
        hasNotGivenUp()
        advance(1)
        gaveUp()
    }

    @Test
    fun aSuppressionDuringAWaitClosesIt() {
        buffering()
        advance(3_000)
        suppression = Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
        recovery.onPlaybackSuppressionReasonChanged(player)
        advance(60_000)
        hasNotGivenUp()
    }

    @Test
    fun aStoppedPlayerWithNoErrorIsNotAWait() {
        state = Player.STATE_IDLE
        recovery.onPlaybackStateChanged(player, Player.STATE_IDLE)
        advance(60_000)
        hasNotGivenUp()
        prepares(0)
    }

    // ─── Retries ────────────────────────────────────────────────────────────────────────────────

    @Test
    fun theFirstRetryIsPostedNotRunInsideTheErrorCallback() {
        fail()
        prepares(0)
        looper.idle()
        prepares(1)
    }

    @Test
    fun theSecondRetryWaitsOneSecond() {
        fail()
        looper.idle()
        buffering()
        advance(500)
        fail()
        advance(999)
        prepares(1)
        advance(1)
        prepares(2)
    }

    @Test
    fun aRefusingServerIsRetriedWithinTheDeadlineThenFailed() {
        // Each attempt fails after one second: retries at 0, 2 (after 1 s) and 5 s (after 2 s).
        fail()
        looper.idle()
        buffering()
        advance(1_000)
        fail()
        advance(1_000)
        buffering()
        advance(1_000)
        fail()
        advance(2_000)
        buffering()
        prepares(3)
        advance(1_000)
        hasNotGivenUp()
        fail() // at 6 s: the next retry would start at 10 s, after the deadline
        advance(1_999)
        hasNotGivenUp()
        advance(1)
        gaveUp()
        prepares(3)
    }

    @Test
    fun givingUpCancelsTheRetryThatWasWaiting() {
        fail()
        looper.idle()
        buffering()
        advance(7_500)
        fail() // the retry waits one second, until 8.5 s
        advance(500)
        gaveUp()
        advance(60_000)
        prepares(1)
    }

    @Test
    fun onceTheRetriesAreSpentThePlayerWaitsForTheDeadline() {
        // A song that played: twelve seconds of silence allowed; the server answers each attempt.
        buffering()
        ready()
        advance(1_000)
        buffering()
        repeat(5) {
            lastAnswer = now
            fail()
            advance(4_000)
            buffering()
        }
        prepares(5)
        // The sixth failure schedules nothing; the wait ends twelve seconds after the last answer.
        lastAnswer = now
        fail()
        advance(11_999)
        prepares(5)
        hasNotGivenUp()
        advance(1)
        gaveUp()
        prepares(5)
    }

    @Test
    fun aStreamThatPlaysAFewSecondsAndDropsKeepsItsRetryCount() {
        fail()
        looper.idle()
        buffering()
        ready()
        advance(5_000)
        // It drops again within HELD_MS: the same episode, the second retry waits one second.
        fail()
        advance(999)
        prepares(1)
        advance(1)
        prepares(2)
        buffering()
        ready()
        advance(5_000)
        fail()
        advance(1_999)
        prepares(2)
        advance(1)
        prepares(3)
    }

    @Test
    fun aStreamThatPlayedForAMinuteStartsAFreshEpisode() {
        fail()
        looper.idle()
        buffering()
        advance(500)
        fail()
        advance(1_000)
        buffering()
        prepares(2)
        ready()
        advance(60_000)
        fail()
        looper.idle() // the first retry of a fresh episode is not delayed
        prepares(3)
    }

    @Test
    fun aPausedPlayerThatFailsIsNotRetriedAtAll() {
        playWhenReady = false
        fail()
        advance(60_000)
        prepares(0)
        hasNotGivenUp()
    }

    @Test
    fun aNonRecoverableErrorIsNotRetriedNorGivenUp() {
        buffering()
        fail(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        advance(60_000)
        prepares(0)
        hasNotGivenUp()
    }

    @Test
    fun aStoppedPlayerIsNotPrepared() {
        allowed = false
        fail()
        advance(1_000)
        prepares(0)
    }

    @Test
    fun aPlayerStoppedDuringAWaitIsNotPreparedWhenItComesDue() {
        fail()
        looper.idle()
        buffering()
        advance(500)
        fail()
        allowed = false
        advance(1_000)
        prepares(1)
    }

    @Test
    fun aGatewayErrorGetsTheBoundedRetry() {
        error = PlaybackException("Response code: 503", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        state = Player.STATE_IDLE
        recovery.onPlayerError(player, error!!)
        recovery.onPlaybackStateChanged(player, Player.STATE_IDLE)
        prepares(0)
        looper.idle()
        prepares(1)
    }

    @Test
    fun aNotFoundIsNotRetried() {
        error = PlaybackException("Response code: 404", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        recovery.onPlayerError(player, error!!)
        advance(60_000)
        prepares(0)
    }

    // ─── After giving up ────────────────────────────────────────────────────────────────────────

    @Test
    fun afterGivingUpNothingPreparesThePlayer() {
        fail()
        looper.idle()
        buffering()
        advance(7_500)
        fail()
        advance(500)
        gaveUp()
        recovery.onNetworkChanged(player)
        advance(600_000)
        prepares(1)
    }

    @Test
    fun theNetworkComingBackAfterGivingUpDoesNotResumePlayback() {
        networkUp = false
        buffering()
        advance(8_000)
        gaveUp()
        networkUp = true
        recovery.onNetworkChanged(player)
        advance(60_000)
        prepares(0)
    }

    @Test
    fun skippingAfterGivingUpChangesNothing() {
        buffering()
        advance(8_000)
        gaveUp()
        state = Player.STATE_IDLE
        recovery.onPlaybackStateChanged(player, Player.STATE_IDLE)
        pause()
        mediaId = "song-b"
        recovery.onMediaItemTransition(player, mediaId)
        advance(60_000)
        prepares(0)
    }

    @Test
    fun theUsersPlayAfterGivingUpIsAFreshStartWithTheConnectBudget() {
        buffering()
        advance(8_000)
        verify(player).stop()
        state = Player.STATE_IDLE
        recovery.onPlaybackStateChanged(player, Player.STATE_IDLE)
        pause()

        userPlay()
        advance(7_999)
        verify(player, times(1)).pause()
        advance(1)
        verify(player, times(2)).pause()
    }

    @Test
    fun theUsersPlayAfterGivingUpStartsAFreshEpisode() {
        fail()
        looper.idle()
        buffering()
        advance(500)
        fail()
        advance(1_000)
        buffering()
        prepares(2)
        advance(7_000)
        gaveUp()
        pause()
        error = PlaybackException(null, null, networkDown)
        state = Player.STATE_IDLE
        recovery.onPlaybackStateChanged(player, state)

        userPlay()
        fail()
        looper.idle() // the first retry of a fresh episode, not the third
        prepares(3)
    }

    // ─── The network and the user ───────────────────────────────────────────────────────────────

    @Test
    fun aNetworkChangeDuringAWaitRetriesAtOnce() {
        fail()
        looper.idle()
        buffering()
        advance(500)
        fail()
        recovery.onNetworkChanged(player)
        prepares(2)
        // The retry that was pending is gone.
        advance(1_000)
        prepares(2)
    }

    @Test
    fun aNetworkChangeOutsideAWaitDoesNothing() {
        playWhenReady = false
        fail()
        recovery.onNetworkChanged(player)
        prepares(0)
    }

    @Test
    fun aNetworkChangeWithNothingFailedDoesNothing() {
        state = Player.STATE_READY
        recovery.onNetworkChanged(player)
        prepares(0)
    }

    @Test
    fun withNoNetworkNoRetryIsScheduledAndTheWaitEndsAtItsDeadline() {
        networkUp = false
        fail()
        advance(7_999)
        prepares(0)
        hasNotGivenUp()
        advance(1)
        gaveUp()
        prepares(0)
    }

    @Test
    fun theNetworkChangeHookRetriesAnErrorThatWaitedForTheNetwork() {
        networkUp = false
        fail()
        advance(5_000)
        prepares(0)
        networkUp = true
        recovery.onNetworkChanged(player)
        prepares(1)
    }

    @Test
    fun aRetryThatWaitedAndFoundTheNetworkGoneDoesNotPrepare() {
        fail()
        looper.idle()
        buffering()
        advance(500)
        fail() // the second retry waits 1 s
        networkUp = false
        advance(1_000)
        prepares(1)
        networkUp = true
        recovery.onNetworkChanged(player)
        prepares(2)
    }

    @Test
    fun aUserRetryDuringAWaitCancelsOursAndStartsAFreshEpisode() {
        fail()
        looper.idle()
        buffering()
        advance(500)
        fail()
        // The user presses Play or Retry: the player leaves idle, not by our prepare.
        buffering()
        advance(900)
        prepares(1)

        // The next failure is the first of a fresh episode: retried at once, not after a second.
        fail()
        looper.idle()
        prepares(2)
    }

    @Test
    fun ourOwnPrepareDoesNotEndTheEpisode() {
        fail()
        looper.idle()
        buffering()
        advance(500)
        fail()
        advance(1_000)
        buffering()
        prepares(2)
        advance(500)
        // Still the same episode: the third retry waits two seconds.
        fail()
        advance(1_999)
        prepares(2)
        advance(1)
        prepares(3)
    }

    // ─── Another song ───────────────────────────────────────────────────────────────────────────

    @Test
    fun skippingDuringAWaitPreparesTheNextSongAtOnceWithAFreshBudget() {
        fail()
        looper.idle()
        buffering()
        advance(500)
        fail()
        // The skip moves to the next song; the idle player is not prepared by it.
        error = null
        mediaId = "song-b"
        recovery.onMediaItemTransition(player, mediaId)
        prepares(1)
        looper.idle()
        prepares(2)
        buffering()
        // The connect budget starts again at the skip: the old deadline passes quietly.
        advance(7_999)
        hasNotGivenUp()
        advance(1)
        gaveUp()
    }

    @Test
    fun replacingTheCurrentSongInPlaceKeepsTheBudgetAndTheWait() {
        // A radio title or the Android Auto start index replaces the current item with the same id.
        buffering()
        advance(6_000)
        recovery.onMediaItemTransition(player, mediaId)
        advance(2_000)
        gaveUp()
        prepares(0)
    }

    @Test
    fun aHeartDuringAWaitDoesNotRetryAtOnce() {
        fail()
        looper.idle()
        buffering()
        advance(500)
        fail()
        recovery.onMediaItemTransition(player, mediaId)
        advance(999)
        prepares(1)
        advance(1)
        prepares(2)
    }

    @Test
    fun aClearedQueueDuringAWaitDropsTheRetryAndPreparesNothing() {
        fail()
        looper.idle()
        buffering()
        advance(500)
        fail()
        error = null
        recovery.onMediaItemTransition(player, null)
        advance(60_000)
        prepares(1)
    }

    @Test
    fun skippingWhileNothingWaitsPreparesNothing() {
        state = Player.STATE_IDLE
        mediaId = "song-b"
        recovery.onMediaItemTransition(player, mediaId)
        advance(10_000)
        prepares(0)
        hasNotGivenUp()
    }

    // ─── Release and reset ──────────────────────────────────────────────────────────────────────

    @Test
    fun aReleasedRecoveryRunsNothing() {
        fail()
        looper.idle()
        buffering()
        advance(500)
        fail()
        recovery.release()
        advance(60_000)
        prepares(1)
        hasNotGivenUp()

        fail()
        advance(60_000)
        prepares(1)
    }

    @Test
    fun aResetDropsTheRetryAndTheWatchdog() {
        fail()
        looper.idle()
        buffering()
        advance(500)
        fail()
        recovery.reset()
        advance(60_000)
        prepares(1)
        hasNotGivenUp()
    }

    // ─── The service's hooks: wait opened, give up now, the watchdog after READY ────────────────

    private val opened = mutableListOf<Boolean>()
    private var givenUpCalls = 0

    private fun hooked() = PlaybackRecovery(
        Handler(Looper.getMainLooper()), { allowed }, { now },
        hasNetwork = { networkUp }, lastAnswerAt = { lastAnswer },
        onGiveUp = { givenUpCalls++ },
        onWaitOpened = { _, connecting -> opened.add(connecting) },
    )

    @Test
    fun aWaitOpenedForAFirstConnectionSaysConnecting_oneAfterReadySaysReconnecting() {
        val r = hooked()
        state = Player.STATE_BUFFERING
        r.onPlaybackStateChanged(player, state)
        assertEquals(listOf(true), opened)
        // Another event inside the same wait does not open it again.
        r.onPlayWhenReadyChanged(player)
        assertEquals(listOf(true), opened)

        state = Player.STATE_READY
        r.onPlaybackStateChanged(player, state)
        state = Player.STATE_BUFFERING
        r.onPlaybackStateChanged(player, state)
        assertEquals(listOf(true, false), opened)
    }

    @Test
    fun noWaitOpens_noCallback() {
        val r = hooked()
        playWhenReady = false
        state = Player.STATE_BUFFERING
        r.onPlaybackStateChanged(player, state)
        assertTrue(opened.isEmpty())
    }

    @Test
    fun giveUpNow_givesUpLikeTheWatchdog() {
        val r = hooked()
        state = Player.STATE_BUFFERING
        r.onPlaybackStateChanged(player, state)
        r.giveUpNow(player)
        assertEquals(1, givenUpCalls)
        assertTrue(r.givenUpForConnectivity)
        // The watchdog was cancelled: it does not give up a second time at the deadline.
        advance(60_000)
        assertEquals(1, givenUpCalls)
        // A second call is ignored.
        r.giveUpNow(player)
        assertEquals(1, givenUpCalls)
        prepares(0)
    }

    @Test
    fun giveUpNow_isIgnoredAfterRelease() {
        val r = hooked()
        r.release()
        r.giveUpNow(player)
        assertEquals(0, givenUpCalls)
        assertFalse(r.givenUpForConnectivity)
    }

    @Test
    fun readyCancelsTheWatchdog() {
        val r = hooked()
        state = Player.STATE_BUFFERING
        r.onPlaybackStateChanged(player, state)
        state = Player.STATE_READY
        r.onPlaybackStateChanged(player, state)
        // No watchdog is left posted.
        assertEquals(Duration.ZERO, looper.nextScheduledTaskTime)
        advance(60_000)
        assertEquals(0, givenUpCalls)
    }
}
