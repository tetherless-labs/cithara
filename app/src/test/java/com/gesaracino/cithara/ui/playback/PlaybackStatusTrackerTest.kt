package com.gesaracino.cithara.ui.playback

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.util.PlaybackFailure
import com.gesaracino.cithara.util.PlaybackFailureReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * What the player screens are told about a song that loads or fails: the ring after half a second
 * of buffering, and the error only when the service's recovery (#682) has not mended it.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackStatusTrackerTest {

    private val player = mock<Player>()
    private var state = Player.STATE_READY
    private var playWhenReady = true
    private var error: PlaybackException? = null
    private var online = true
    private val seen = mutableListOf<PlaybackStatus>()
    private var appOffline = false
    private var restoredAndNotPlayed = false
    private val tracker = PlaybackStatusTracker(
        { online },
        { seen += it },
        appOffline = { appOffline },
        errorsIgnored = { restoredAndNotPlayed },
    )
    private lateinit var listener: Player.Listener

    private fun attach() {
        whenever(player.playbackState).thenAnswer { state }
        whenever(player.playWhenReady).thenAnswer { playWhenReady }
        whenever(player.playerError).thenAnswer { error }
        tracker.attach(player)
        val captor = argumentCaptor<Player.Listener>()
        verify(player).addListener(captor.capture())
        listener = captor.firstValue
    }

    private fun current() = seen.last()

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun buffering() {
        state = Player.STATE_BUFFERING
        listener.onPlaybackStateChanged(state)
    }

    private fun fail(code: Int, message: String? = null) {
        error = PlaybackException(message, null, code)
        state = Player.STATE_IDLE
        listener.onPlayerErrorChanged(error)
    }

    /**
     * The service prepares the player again: the error goes and the player buffers, in one update of
     * the controller (the state callback comes first, then the error's), never one without the other.
     */
    private fun retry() {
        error = null
        state = Player.STATE_BUFFERING
        listener.onPlaybackStateChanged(state)
        listener.onPlayerErrorChanged(null)
    }

    private val networkDown = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED

    private fun clearError() {
        error = null
        listener.onPlayerErrorChanged(null)
    }

    // ─── The ring ───────────────────────────────────────────────────────────────────────────────

    @Test
    fun attach_reportsNothingShownForAPlayerThatIsFine() {
        attach()
        assertEquals(PlaybackStatus.IDLE, current())
    }

    @Test
    fun theRingShowsAfterHalfASecondOfBuffering() {
        attach()
        buffering()
        idle(PlaybackFailure.BUFFERING_DELAY_MS - 1)
        assertFalse(current().buffering)
        idle(1)
        assertTrue(current().buffering)
    }

    @Test
    fun aQuickSeekNeverShowsTheRing() {
        attach()
        buffering()
        idle(200)
        state = Player.STATE_READY
        listener.onPlaybackStateChanged(state)
        idle(1_000)
        assertTrue(seen.none { it.buffering })
    }

    @Test
    fun theRingGoesWhenPlaybackIsReady() {
        attach()
        buffering()
        idle(600)
        assertTrue(current().buffering)
        state = Player.STATE_READY
        listener.onPlaybackStateChanged(state)
        assertFalse(current().buffering)
    }

    @Test
    fun aPausedPlayerThatLoadsShowsNoRing() {
        playWhenReady = false
        attach()
        buffering()
        idle(2_000)
        assertTrue(seen.none { it.buffering })
    }

    @Test
    fun pausingWhileTheRingShowsHidesIt() {
        attach()
        buffering()
        idle(600)
        playWhenReady = false
        listener.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        assertFalse(current().buffering)
    }

    // ─── The error ──────────────────────────────────────────────────────────────────────────────

    @Test
    fun anErrorTheServiceCannotMendShowsAtOnceWithItsReason() {
        attach()
        fail(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, "Response code: 404")
        assertEquals(PlaybackFailureReason.NOT_ON_SERVER, current().failure)
    }

    @Test
    fun theReasonIsReadFromTheErrorCode() {
        attach()
        fail(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)
        assertEquals(PlaybackFailureReason.UNSUPPORTED_FORMAT, current().failure)
    }

    @Test
    fun theCardGoesWhenTheErrorClears() {
        attach()
        fail(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        assertEquals(PlaybackFailureReason.NOT_ON_SERVER, current().failure)
        clearError()
        assertNull(current().failure)
    }

    @Test
    fun theCardGoesWhenPlaybackResumes() {
        attach()
        fail(PlaybackException.ERROR_CODE_DECODING_FAILED)
        state = Player.STATE_READY
        listener.onPlaybackStateChanged(state)
        assertNull(current().failure)
    }

    @Test
    fun theCardGoesWhenTheSongChanges() {
        attach()
        fail(PlaybackException.ERROR_CODE_DECODING_FAILED)
        listener.onMediaItemTransition(MediaItem.EMPTY, Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        assertNull(current().failure)
    }

    @Test
    fun aNetworkErrorTheRecoveryMendsNeverFlashesTheCard() {
        attach()
        fail(networkDown)
        idle(100)
        // The service prepared the player again: the error is gone, then it plays.
        retry()
        idle(1_000)
        state = Player.STATE_READY
        listener.onPlaybackStateChanged(state)
        idle(PlaybackFailure.RECOVERY_WINDOW_MS * 2)
        assertTrue(seen.none { it.failure != null })
    }

    @Test
    fun aNetworkErrorStillThereAfterTheRecoveryWindowShowsTheCard() {
        attach()
        fail(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)
        idle(PlaybackFailure.RECOVERY_WINDOW_MS - 1)
        assertNull(current().failure)
        idle(1)
        assertEquals(PlaybackFailureReason.SERVER_STOPPED, current().failure)
    }

    @Test
    fun theWindowIsThreeSecondsFromTheFirstError() {
        attach()
        fail(networkDown)
        idle(2_999)
        assertTrue(seen.none { it.failure != null })
        idle(1)
        assertNotNull(current().failure)
    }

    @Test
    fun aNetworkErrorOfAnOfflinePhoneIsNoConnectionAtOnce() {
        online = false
        attach()
        fail(networkDown)
        assertEquals(PlaybackFailureReason.NO_CONNECTION, current().failure)
    }

    @Test
    fun theCardOfAnOfflinePhoneStaysUpWhileTheServiceRetries() {
        online = false
        attach()
        fail(networkDown)
        retry()
        idle(1_000)
        assertEquals(PlaybackFailureReason.NO_CONNECTION, current().failure)
        // The card stays, and the ring says the service is still trying (see the ring tests below).
        assertTrue(current().buffering)
        fail(networkDown)
        idle(10_000)
        assertEquals(PlaybackFailureReason.NO_CONNECTION, current().failure)
        assertTrue(seen.none { it.failure == null && it !== seen.first() })
    }

    @Test
    fun aNetworkErrorThatFailsAgainAfterTheRetryShowsAtOnce() {
        attach()
        fail(networkDown)
        retry()
        idle(100)
        fail(networkDown)
        assertEquals(PlaybackFailureReason.SERVER_STOPPED, current().failure)
    }

    @Test
    fun theEmulatorSequence_errorRetryBufferingErrorAgain_showsTheCardOnTheSecondFailure() {
        // Airplane mode, a song that is not cached (the 13:03:40 / 13:03:43 log): the same error
        // twice, three seconds apart, with the service's re-prepare between them.
        online = true // the phone still believed it had a network
        attach()
        fail(networkDown)
        idle(100)
        retry()
        idle(2_900)
        // The window of the first error ended while the retry was still loading: nothing yet.
        assertTrue(seen.none { it.failure != null })
        fail(networkDown)
        assertEquals(PlaybackFailureReason.SERVER_STOPPED, current().failure)
    }

    @Test
    fun theSecondFailureShowsEvenWhenTheControllerReportsNoClearedError() {
        // The session may coalesce the retry's states: the controller sees buffering, then idle
        // with an error equal to the first, and no onPlayerErrorChanged in between.
        attach()
        fail(networkDown)
        buffering()
        idle(500)
        error = PlaybackException(null, null, networkDown)
        state = Player.STATE_IDLE
        listener.onPlaybackStateChanged(state)
        assertEquals(PlaybackFailureReason.SERVER_STOPPED, current().failure)
    }

    @Test
    fun theWindowIsNotRestartedBySecondErrorsThatAreNotShown() {
        // A first error that the service never retries (throttled): still shown 3 s after it.
        attach()
        fail(networkDown)
        idle(1_000)
        listener.onPlaybackStateChanged(Player.STATE_IDLE)
        idle(2_000)
        assertNotNull(current().failure)
    }

    @Test
    fun aRetryStillLoadingWhenTheWindowEndsShowsNothingYet() {
        attach()
        fail(networkDown)
        retry()
        idle(PlaybackFailure.RECOVERY_WINDOW_MS * 3)
        assertTrue(seen.none { it.failure != null })
    }

    @Test
    fun aRetryThatMendsTheStreamAfterTheWindowNeverShowsTheCard() {
        attach()
        fail(networkDown)
        retry()
        idle(PlaybackFailure.RECOVERY_WINDOW_MS + 500)
        state = Player.STATE_READY
        listener.onPlaybackStateChanged(state)
        idle(10_000)
        assertTrue(seen.none { it.failure != null })
    }

    @Test
    fun aClearedErrorLeavesNoCardWhenThePlayerIsNotInErrorAtTheEndOfTheWindow() {
        attach()
        fail(networkDown)
        clearError()
        state = Player.STATE_IDLE // stopped by the user: no error, no card
        listener.onPlaybackStateChanged(state)
        idle(PlaybackFailure.RECOVERY_WINDOW_MS * 2)
        assertTrue(seen.none { it.failure != null })
    }

    @Test
    fun theCardOfANetworkErrorGoesWhenPlaybackIsBack() {
        online = false
        attach()
        fail(networkDown)
        retry()
        state = Player.STATE_READY
        listener.onPlaybackStateChanged(state)
        assertNull(current().failure)
    }

    // ─── The service's bounded recovery (BAT-01): waits between retries, then a pause ───────────

    @Test
    fun theCardStaysUpThroughRetriesThatComeAfterAWait() {
        attach()
        fail(networkDown)
        retry()
        idle(500)
        fail(networkDown)
        assertEquals(PlaybackFailureReason.SERVER_STOPPED, current().failure)

        // The retries after the first come after a wait of 5, 15 and 30 seconds, each failing again.
        for (wait in listOf(5_000L, 15_000L, 30_000L)) {
            idle(wait)
            retry()
            idle(3_000)
            fail(networkDown)
        }
        assertEquals(PlaybackFailureReason.SERVER_STOPPED, current().failure)
        // The card was never cleared on the way.
        assertTrue(seen.dropWhile { it.failure == null }.none { it.failure == null })
        assertTrue(current().buffering)
    }

    @Test
    fun theCardStaysUpWhenTheServiceGivesUpAndPauses() {
        attach()
        fail(networkDown)
        retry()
        idle(500)
        fail(networkDown)

        playWhenReady = false
        listener.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        idle(600_000)

        // The ring went with the pause; the card was never cleared or shown again.
        assertFalse(current().buffering)
        assertEquals(PlaybackFailureReason.SERVER_STOPPED, current().failure)
        assertTrue(seen.dropWhile { it.failure == null }.none { it.failure == null })
    }

    @Test
    fun aUserRetryAfterGivingUpKeepsTheCardUntilPlaybackIsBack() {
        attach()
        fail(networkDown)
        retry()
        idle(500)
        fail(networkDown)
        playWhenReady = false
        listener.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        idle(120_000)

        // Play: the player is prepared again and loads; the card stays, and the ring shows after its delay.
        playWhenReady = true
        listener.onPlayWhenReadyChanged(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        retry()
        idle(PlaybackFailure.BUFFERING_DELAY_MS)
        assertEquals(PlaybackFailureReason.SERVER_STOPPED, current().failure)
        assertTrue(current().buffering)

        state = Player.STATE_READY
        listener.onPlaybackStateChanged(state)
        assertNull(current().failure)
        assertFalse(current().buffering)
    }

    // ─── The ring through the retries: the button reads as "trying", not as flipping ────────────

    /** The service gives up: it pauses the player. */
    private fun pausedByTheRecovery() {
        playWhenReady = false
        listener.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
    }

    @Test
    fun theRingStaysThroughTheFailureBetweenTwoAttempts() {
        attach()
        buffering()
        idle(600)
        assertTrue(current().buffering)
        val shown = seen.size
        fail(networkDown)
        idle(100)
        assertTrue(current().buffering)
        retry()
        idle(100)
        assertTrue(current().buffering)
        assertEquals(shown, seen.size)
    }

    @Test
    fun theRingShowsDuringTheWaitBeforeARetryAfterItsDelay() {
        attach()
        fail(networkDown)
        idle(PlaybackFailure.BUFFERING_DELAY_MS - 1)
        assertFalse(current().buffering)
        idle(1)
        assertTrue(current().buffering)
    }

    @Test
    fun theRingStaysUpThroughTheWaitsOfTheRetriesWhileTheCardIsUp() {
        attach()
        fail(networkDown)
        retry()
        idle(500)
        fail(networkDown)
        for (wait in listOf(5_000L, 15_000L, 30_000L)) {
            idle(wait)
            assertTrue("waiting $wait ms", current().buffering)
            retry()
            idle(3_000)
            assertTrue(current().buffering)
            fail(networkDown)
        }
        assertEquals(PlaybackFailureReason.SERVER_STOPPED, current().failure)
        assertTrue(current().buffering)
    }

    @Test
    fun theRingGoesAndTheCardStaysWhenTheRecoveryGivesUp() {
        attach()
        fail(networkDown)
        retry()
        idle(500)
        fail(networkDown)
        idle(5_000)
        assertTrue(current().buffering)

        pausedByTheRecovery()
        assertFalse(current().buffering)
        assertEquals(PlaybackFailureReason.SERVER_STOPPED, current().failure)
        idle(600_000)
        assertFalse(current().buffering)
        assertEquals(PlaybackFailureReason.SERVER_STOPPED, current().failure)
    }

    @Test
    fun anErrorNoRetryFollowsDropsTheRingAtOnce() {
        attach()
        buffering()
        idle(600)
        assertTrue(current().buffering)
        fail(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, "Response code: 404")
        assertFalse(current().buffering)
        assertEquals(PlaybackFailureReason.NOT_ON_SERVER, current().failure)
        idle(10_000)
        assertFalse(current().buffering)
    }

    @Test
    fun aNonRecoverableErrorOnAFreshPlayerNeverShowsTheRing() {
        attach()
        fail(PlaybackException.ERROR_CODE_DECODING_FAILED)
        idle(10_000)
        assertTrue(seen.none { it.buffering })
    }

    @Test
    fun aLoadThatFailsAndRetriesWithinHalfASecondNeverShowsTheRing() {
        attach()
        buffering()
        idle(100)
        fail(networkDown)
        idle(100)
        retry()
        idle(100)
        state = Player.STATE_READY
        listener.onPlaybackStateChanged(state)
        idle(5_000)
        assertTrue(seen.none { it.buffering })
    }

    @Test
    fun suppressedPlaybackShowsNoRing() {
        attach()
        whenever(player.playbackSuppressionReason).thenReturn(Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS)
        buffering()
        idle(2_000)
        assertTrue(seen.none { it.buffering })
    }

    // ─── OUX-3.04 ───────────────────────────────────────────────────────────────────────────────

    @Test
    fun aRecoverableErrorWithTheServerKnownUnreachableShowsTheCardAtOnce() {
        appOffline = true
        attach()
        fail(networkDown)
        assertEquals(PlaybackFailureReason.SERVER_STOPPED, current().failure)
    }

    @Test
    fun aRecoverableErrorWithTheServerNotKnownUnreachableWaitsForTheRetry() {
        attach()
        fail(networkDown)
        assertNull(current().failure)
        idle(PlaybackFailure.RECOVERY_WINDOW_MS + 100)
        assertEquals(PlaybackFailureReason.SERVER_STOPPED, current().failure)
    }

    @Test
    fun a503ReadsTheServerStoppedAfterTheRetryWindow() {
        attach()
        fail(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, "Response code: 503")
        assertNull(current().failure)
        idle(PlaybackFailure.RECOVERY_WINDOW_MS + 100)
        assertEquals(PlaybackFailureReason.SERVER_STOPPED, current().failure)
    }

    @Test
    fun anErrorBeforeTheFirstPlayAfterARestoreShowsNoCard() {
        restoredAndNotPlayed = true
        attach()
        fail(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED)
        fail(networkDown)
        idle(10_000)
        assertTrue(seen.none { it.failure != null })

        // The first play request ends the silence: the next error shows.
        restoredAndNotPlayed = false
        fail(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED)
        assertEquals(PlaybackFailureReason.UNSUPPORTED_FORMAT, current().failure)
    }

    @Test
    fun anErrorTheControllerAlreadyHasAtAttachAfterARestoreShowsNoCard() {
        restoredAndNotPlayed = true
        error = PlaybackException("x", null, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED)
        attach()
        assertNull(current().failure)
    }

    @Test
    fun stillTryingShowsAfterAboutTenSecondsOfBuffering() {
        attach()
        buffering()
        idle(PlaybackFailure.STILL_TRYING_MS - 500)
        assertTrue(current().buffering)
        assertFalse(current().stillTrying)
        idle(1_000)
        assertTrue(current().stillTrying)

        state = Player.STATE_READY
        listener.onPlaybackStateChanged(state)
        assertFalse(current().stillTrying)
        assertFalse(current().buffering)
    }

    @Test
    fun stillTryingDoesNotShowForALoadThatEndsSooner() {
        attach()
        buffering()
        idle(5_000)
        state = Player.STATE_READY
        listener.onPlaybackStateChanged(state)
        idle(20_000)
        assertTrue(seen.none { it.stillTrying })
    }

    @Test
    fun aFailedPlayerWithNoNetworkShowsNoRing() {
        online = false
        attach()
        fail(networkDown)
        idle(5_000)
        assertTrue(seen.none { it.buffering })
        assertEquals(PlaybackFailureReason.NO_CONNECTION, current().failure)
    }

    @Test
    fun attach_showsAnErrorTheControllerAlreadyHas() {
        error = PlaybackException("x", null, PlaybackException.ERROR_CODE_DECODER_INIT_FAILED)
        attach()
        assertEquals(PlaybackFailureReason.UNSUPPORTED_FORMAT, current().failure)
    }

    @Test
    fun detach_stopsReporting() {
        attach()
        tracker.detach()
        val count = seen.size
        buffering()
        idle(2_000)
        assertEquals(count, seen.size)
    }
}
