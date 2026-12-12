package com.gesaracino.cithara.service

import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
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
 * The service's recovery after a network error (#682, BAT-01): when the player is prepared again,
 * when it stops trying and pauses, and what cancels a retry that is waiting. The player is a mock
 * whose prepare() only counts, so a retry that was not cancelled shows as one more prepare.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackRecoveryTest {

    private val networkDown = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED

    private val player = mock<Player>()
    private var state = Player.STATE_IDLE
    private var playWhenReady = true
    private var error: PlaybackException? = null
    private var allowed = true
    private var now = 1_000_000L
    private var mediaId = "song-a"

    private val looper = shadowOf(Looper.getMainLooper())
    private var networkUp = true
    private val recovery = PlaybackRecovery(Handler(Looper.getMainLooper()), { allowed }, { now }, hasNetwork = { networkUp })

    init {
        whenever(player.playbackState).thenAnswer { state }
        whenever(player.playWhenReady).thenAnswer { playWhenReady }
        whenever(player.playerError).thenAnswer { error }
        whenever(player.currentMediaItem).thenAnswer { MediaItem.Builder().setMediaId(mediaId).build() }
    }

    /** Time passes: the clock and the looper move together, a second at a time. */
    private fun advance(ms: Long) {
        var left = ms
        while (left > 0) {
            val step = minOf(left, 1_000L)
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
        state = Player.STATE_BUFFERING
        recovery.onPlaybackStateChanged(player, state)
    }

    private fun prepares(count: Int) = verify(player, times(count)).prepare()

    /** The first error, its immediate retry, and the retry loading. */
    private fun failAndRetry() {
        fail()
        looper.idle()
        buffering()
    }

    /** A server that refuses: each attempt fails 3 s after it starts, then the next one waits. */
    private fun retryCycle(waitMs: Long) {
        advance(3_000)
        fail()
        advance(waitMs)
        buffering()
    }

    /** The four retries (at 0, 8, 26 and 59 s) and the error at 62 s that gives up. */
    private fun useUpTheRetries() {
        failAndRetry()
        retryCycle(5_000)
        retryCycle(15_000)
        retryCycle(30_000)
        advance(3_000)
        fail()
        advance(0)
    }

    @Test
    fun theFirstRetryIsPostedNotRunInsideTheErrorCallback() {
        fail()
        prepares(0)
        looper.idle()
        prepares(1)
    }

    @Test
    fun theSecondRetryWaitsFiveSeconds() {
        failAndRetry()
        advance(3_000)
        fail()
        advance(4_999)
        prepares(1)
        advance(1)
        prepares(2)
    }

    @Test
    fun givingUpPausesThePlayerAndPreparesNoMore() {
        failAndRetry()
        retryCycle(5_000)
        retryCycle(15_000)
        retryCycle(30_000)
        prepares(4)
        verify(player, never()).pause()

        advance(3_000)
        fail()
        prepares(4)
        advance(0)
        verify(player).pause()
        advance(600_000)
        prepares(4)
    }

    @Test
    fun afterGivingUpTheNextPlayStartsAFreshEpisode() {
        useUpTheRetries()
        prepares(4)

        // The user presses Play: the player leaves idle, not by our prepare.
        buffering()
        fail()
        looper.idle()
        prepares(5)
    }

    @Test
    fun aRetryThatComesDueAfterTheDeviceSleptGivesUpInsteadOfPreparing() {
        failAndRetry()
        advance(3_000)
        fail()
        // The phone sleeps through the wait: the clock moves, the timer fires late.
        now += 300_000
        looper.idleFor(Duration.ofMillis(5_000))
        prepares(1)
        verify(player).pause()
    }

    @Test
    fun aNetworkChangeDuringAWaitRetriesAtOnce() {
        failAndRetry()
        advance(3_000)
        fail()
        recovery.onNetworkChanged(player)
        prepares(2)
        // The wait that was pending is gone.
        advance(60_000)
        prepares(2)
    }

    @Test
    fun aNetworkChangeAfterGivingUpDoesNothing() {
        useUpTheRetries()
        verify(player).pause()

        recovery.onNetworkChanged(player)
        advance(0)
        prepares(4)
    }

    @Test
    fun aNetworkChangeShortlyAfterTheErrorRetriesAPausedPlayer() {
        playWhenReady = false
        fail()
        looper.idle()
        buffering()
        advance(3_000)
        fail()
        prepares(1)

        recovery.onNetworkChanged(player)
        prepares(2)
    }

    @Test
    fun aNetworkChangeLongAfterTheErrorDoesNothing() {
        playWhenReady = false
        fail()
        looper.idle()
        buffering()
        advance(3_000)
        fail()
        advance(PlaybackRecovery.RESTART_AFTER_ERROR_WINDOW_MS)

        recovery.onNetworkChanged(player)
        prepares(1)
    }

    @Test
    fun aNetworkChangeWithNothingFailedDoesNothing() {
        state = Player.STATE_READY
        recovery.onNetworkChanged(player)
        prepares(0)
    }

    @Test
    fun aUserRetryDuringAWaitCancelsOursAndStartsAFreshEpisode() {
        failAndRetry()
        advance(3_000)
        fail()
        // The user presses Play or Retry: the player leaves idle, not by our prepare.
        buffering()
        advance(60_000)
        prepares(1)

        // The next failure is the first of a fresh episode: retried at once, not after five seconds.
        fail()
        looper.idle()
        prepares(2)
    }

    @Test
    fun ourOwnPrepareDoesNotEndTheEpisode() {
        failAndRetry()
        advance(3_000)
        fail()
        advance(5_000)
        buffering()
        prepares(2)
        advance(3_000)
        // Still the same episode: the third retry waits fifteen seconds.
        fail()
        advance(14_999)
        prepares(2)
        advance(1)
        prepares(3)
    }

    @Test
    fun skippingDuringAWaitPreparesTheNextSongAtOnce() {
        failAndRetry()
        advance(3_000)
        fail()
        // The skip moves to the next song; the idle player is not prepared by it.
        error = null
        mediaId = "song-b"
        recovery.onMediaItemTransition(player, mediaId)
        prepares(1)
        looper.idle()
        prepares(2)
        advance(60_000)
        prepares(2)
    }

    @Test
    fun replacingTheCurrentSongInPlaceKeepsTheBudgetAndTheWait() {
        // A radio title or the Android Auto start index replaces the current item with the same id.
        failAndRetry()
        retryCycle(5_000)
        retryCycle(15_000)
        advance(3_000)
        fail()

        recovery.onMediaItemTransition(player, mediaId)
        looper.idle()
        prepares(3)
        // The wait that was pending still ends on time.
        advance(30_000)
        prepares(4)
        buffering()

        // And the budget was not renewed: the next error is the fifth, so it gives up.
        advance(3_000)
        fail()
        advance(0)
        verify(player).pause()
        prepares(4)
    }

    @Test
    fun aHeartDuringAWaitDoesNotRetryAtOnce() {
        failAndRetry()
        advance(3_000)
        fail()

        recovery.onMediaItemTransition(player, mediaId)
        advance(4_999)
        prepares(1)
        advance(1)
        prepares(2)
    }

    @Test
    fun aClearedQueueDuringAWaitDropsTheRetryAndPreparesNothing() {
        failAndRetry()
        advance(3_000)
        fail()
        recovery.onMediaItemTransition(player, null)
        advance(60_000)
        prepares(1)
    }

    @Test
    fun skippingAfterGivingUpChangesNothing() {
        useUpTheRetries()

        mediaId = "song-b"
        recovery.onMediaItemTransition(player, mediaId)
        advance(60_000)
        prepares(4)
    }

    @Test
    fun skippingWhileNothingWaitsPreparesNothing() {
        state = Player.STATE_IDLE
        mediaId = "song-b"
        recovery.onMediaItemTransition(player, mediaId)
        advance(1_000)
        prepares(0)
    }

    @Test
    fun pausingDuringAWaitDropsTheRetry() {
        failAndRetry()
        advance(3_000)
        fail()
        playWhenReady = false
        recovery.onPlayWhenReadyChanged(false)
        advance(60_000)
        prepares(1)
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
        failAndRetry()
        advance(3_000)
        fail()
        allowed = false
        advance(60_000)
        prepares(1)
    }

    @Test
    fun aNonRecoverableErrorIsNotRetried() {
        fail(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        advance(60_000)
        prepares(0)
    }

    @Test
    fun aReleasedRecoveryRunsNoRetry() {
        failAndRetry()
        advance(3_000)
        fail()
        recovery.release()
        advance(60_000)
        prepares(1)

        fail()
        advance(60_000)
        prepares(1)
    }

    @Test
    fun aResetDropsTheWaitingRetry() {
        failAndRetry()
        advance(3_000)
        fail()
        recovery.reset()
        advance(60_000)
        prepares(1)
    }

    // ─── No network, gateway errors (OUX-3.04) ──────────────────────────────────────────────────

    @Test
    fun withNoNetworkNoRetryIsScheduled() {
        networkUp = false
        fail()
        advance(160_000)
        prepares(0)
    }

    @Test
    fun theNetworkChangeHookRetriesAnErrorThatWaitedForTheNetwork() {
        networkUp = false
        fail()
        // The network is away for longer than the usual window of a young error, then comes back.
        advance(120_000)
        prepares(0)
        networkUp = true
        recovery.onNetworkChanged(player)
        prepares(1)
    }

    @Test
    fun theWaitForANetworkDoesNotSpendTheBudget() {
        networkUp = false
        repeat(6) {
            fail()
            advance(1_000)
        }
        networkUp = true
        fail()
        looper.idle()
        prepares(1) // the first retry of a fresh budget
    }

    @Test
    fun aRetryThatWaitedAndFoundTheNetworkGoneDoesNotPrepare() {
        failAndRetry()
        advance(3_000)
        fail() // the second retry waits 5 s
        networkUp = false
        advance(5_000)
        prepares(1)
        networkUp = true
        recovery.onNetworkChanged(player)
        prepares(2)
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
}
