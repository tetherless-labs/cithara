package com.gesaracino.cithara.ui.playback

import android.os.Looper
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.util.PlaybackFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * What the player screens are told about a song that loads: the ring after half a second of loading.
 * A failure is not told here (the popup does it).
 */
@RunWith(AndroidJUnit4::class)
class PlaybackStatusTrackerTest {

    private val player = mock<Player>()
    private var state = Player.STATE_READY
    private var playWhenReady = true
    private var error: PlaybackException? = null
    private val seen = mutableListOf<PlaybackStatus>()
    private val tracker = PlaybackStatusTracker(OnStatusChange { seen += it })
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

    private val networkDown = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED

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
    fun theRingGoesWhenThePlayerIsPaused() {
        attach()
        buffering()
        idle(600)
        assertTrue(current().buffering)
        playWhenReady = false
        listener.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        assertFalse(current().buffering)
    }

    @Test
    fun theRingStaysWhileTheServiceWaitsToRetryAFailedAttempt() {
        attach()
        buffering()
        idle(600)
        error = PlaybackException(null, null, networkDown)
        state = Player.STATE_IDLE
        listener.onPlaybackStateChanged(state)
        listener.onPlayerErrorChanged(error)
        assertTrue(current().buffering)
        idle(5_000)
        assertTrue(current().buffering)
    }

    @Test
    fun theRingGoesWhenTheServiceGivesUpAndPausesThePlayer() {
        attach()
        buffering()
        idle(600)
        error = PlaybackException(null, null, networkDown)
        state = Player.STATE_IDLE
        listener.onPlaybackStateChanged(state)
        listener.onPlayerErrorChanged(error)
        assertTrue(current().buffering)
        playWhenReady = false
        listener.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        assertFalse(current().buffering)
    }

    @Test
    fun anErrorTheServiceDoesNotRetryShowsNoRing() {
        attach()
        error = PlaybackException(null, null, PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        state = Player.STATE_IDLE
        listener.onPlayerErrorChanged(error)
        idle(2_000)
        assertTrue(seen.none { it.buffering })
    }

    @Test
    fun theRingGoesWhenAnotherSongStarts() {
        attach()
        buffering()
        idle(600)
        state = Player.STATE_READY
        listener.onMediaItemTransition(null, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        assertFalse(current().buffering)
    }

    @Test
    fun detachStopsTheRingAndForgetsIt() {
        attach()
        buffering()
        idle(100)
        tracker.detach()
        idle(2_000)
        assertTrue(seen.none { it.buffering })
    }

    @Test
    fun attachClearsARingFromBeforeTheScreenWasDetached() {
        attach()
        buffering()
        idle(600)
        assertTrue(current().buffering)
        tracker.detach()
        state = Player.STATE_READY
        tracker.attach(player)
        assertFalse(current().buffering)
    }
}
