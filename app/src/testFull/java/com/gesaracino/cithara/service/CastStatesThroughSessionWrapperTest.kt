package com.gesaracino.cithara.service

import android.content.Context
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLooper

/**
 * The Cast player (Media3's `CastPlayer`, Full flavour) behind the session's [CarErrorTextPlayer]. The wrapper is
 * rebuilt into a [androidx.media3.common.SimpleBasePlayer.State] on every change of the wrapped player, and Media3
 * throws when that state breaks one of its own invariants. [CastLikePlayer] reports the states the Cast player reports
 * (an empty playlist is IDLE, never loading, an error only with no Cast context, so IDLE with an empty playlist), and
 * the test walks it through the sequence a cast session goes through. It asserts what is documented or
 * application-controlled: the wrapper raises nothing at any step, and once the main looper has run the wrapper's state
 * equals the wrapped player's (the wrapper changes only the error's message); when and in how many events it gets
 * there is not asserted. Swaps between the Cast and the ExoPlayer wrapper go through [handOverSession], as the
 * service's do, and the service's listener ends on the active wrapper only.
 */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class CastStatesThroughSessionWrapperTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val sessions = mutableListOf<MediaLibrarySession>()

    @After
    fun release() = sessions.forEach { it.release() }

    private fun session(player: Player): MediaLibrarySession =
        MediaLibrarySession.Builder(context, player, object : MediaLibrarySession.Callback {})
            .setId("cast-states-${sessions.size}")
            .build().also { sessions += it }

    /** The main looper runs until what was posted to it has been handled. */
    private fun settle() = repeat(3) { ShadowLooper.idleMainLooper() }

    /** What a listener on the wrapper has been told, as the last value of each. */
    private class Seen(wrapper: Player) : Player.Listener {
        var playbackState = wrapper.playbackState
        var isLoading = wrapper.isLoading
        var windowCount = wrapper.currentTimeline.windowCount
        var error: PlaybackException? = wrapper.playerError
        var timelineEvents = 0
        override fun onPlaybackStateChanged(state: Int) { playbackState = state }
        override fun onIsLoadingChanged(loading: Boolean) { isLoading = loading }
        override fun onPlayerErrorChanged(error: PlaybackException?) { this.error = error }
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            windowCount = timeline.windowCount
            timelineEvents++
        }
    }

    private val sentence = "The cast session is not available"

    private fun missingCastContext() =
        PlaybackException("CastContext is null", null, PlaybackException.ERROR_CODE_REMOTE_ERROR)

    @Test
    fun theCastSequenceRaisesNothingAndTheWrapperEndsOnTheCastPlayersState() {
        val cast = CastLikePlayer("cast")
        val wrapper = CarErrorTextPlayer(cast) { sentence }
        session(wrapper)
        val seen = Seen(wrapper).also { wrapper.addListener(it) }

        fun assertWrapperEquals(step: String) {
            assertEquals("$step: playback state", cast.playbackState, wrapper.playbackState)
            assertEquals("$step: playlist size", cast.mediaItemCount, wrapper.mediaItemCount)
            assertEquals("$step: current index", cast.currentMediaItemIndex, wrapper.currentMediaItemIndex)
            assertEquals("$step: isLoading", cast.isLoading, wrapper.isLoading)
            assertEquals("$step: playWhenReady", cast.playWhenReady, wrapper.playWhenReady)
            assertEquals("$step: error code", cast.playerError?.errorCode, wrapper.playerError?.errorCode)
            if (cast.playerError != null) assertEquals("$step: sentence", sentence, wrapper.playerError!!.message)
            else assertEquals("$step: no error", null, wrapper.playerError)
            // What a listener was told ends on the same state.
            assertEquals("$step: listener, playback state", wrapper.playbackState, seen.playbackState)
            assertEquals("$step: listener, window count", wrapper.mediaItemCount, seen.windowCount)
            assertEquals("$step: listener, isLoading", wrapper.isLoading, seen.isLoading)
            assertEquals("$step: listener, error", wrapper.playerError?.errorCode, seen.error?.errorCode)
        }

        // Any exception of the wrapper (a State invariant of Media3) propagates out of settle() and fails the test.
        fun step(name: String, change: CastLikePlayer.() -> Unit) {
            cast.commit(change)
            settle()
            assertWrapperEquals(name)
        }

        assertWrapperEquals("start")
        assertEquals(Player.STATE_IDLE, wrapper.playbackState)
        step("queue loaded, buffering") { items = 5; index = 0; buffering = true; playWhenReadyNow = true }
        assertEquals(Player.STATE_BUFFERING, wrapper.playbackState)
        step("ready and playing") { buffering = false }
        assertEquals(Player.STATE_READY, wrapper.playbackState)
        step("the queue grows") { items = 8; index = 3 }
        step("the queue shrinks, the index follows") { items = 2; index = 1 }
        assertEquals(2, wrapper.mediaItemCount)
        step("the queue shrinks to the first item") { items = 1; index = 0 }
        step("the queue is emptied") { items = 0; index = 0; playWhenReadyNow = false }
        assertEquals(Player.STATE_IDLE, wrapper.playbackState)
        step("the Cast context is missing") { failure = missingCastContext() }
        assertEquals(sentence, wrapper.playerError!!.message)
        step("the context is back") { failure = null }
        step("a queue again") { items = 3; index = 2; buffering = true }
        step("ready again") { buffering = false }
        step("the queue is replaced by a larger one") { items = 12; index = 0 }
    }

    /** Counts the listeners a wrapper adds to and removes from the player it wraps. */
    private class Counting(inner: Player) : ForwardingPlayer(inner) {
        var added = 0
        var removed = 0
        override fun addListener(listener: Player.Listener) { added++; super.addListener(listener) }
        override fun removeListener(listener: Player.Listener) { removed++; super.removeListener(listener) }
        val live get() = added - removed
    }

    @Test
    fun swappingBetweenTheCastAndTheExoPlayerWrapperKeepsTheServicesListenerOnTheActiveOne() {
        val cast = CastLikePlayer("cast").also { it.commit { items = 5; playWhenReadyNow = true } }
        val exo = CastLikePlayer("exo").also { it.commit { items = 1; playWhenReadyNow = true } }
        val castCounting = Counting(cast)
        val exoCounting = Counting(exo)
        val castWrapper = CarErrorTextPlayer(castCounting) { sentence }
        val exoWrapper = CarErrorTextPlayer(exoCounting) { sentence }
        val session = session(exoWrapper)
        // The service's listener (the session callback's, in the app) is moved by handOverSession's callback.
        val service = Seen(exoWrapper).also { exoWrapper.addListener(it) }
        settle()

        var active = exoWrapper to exo
        var inactive = castWrapper to cast
        repeat(6) { round ->
            handOverSession(session, active.first, inactive.first) { from, to ->
                from?.removeListener(service)
                to.addListener(service)
            }
            active = inactive.also { inactive = active }
            settle()
            assertSame("round $round: the session holds the active wrapper", active.first, session.player)
            assertEquals("round $round: the session shows the active player", active.second.mediaItemCount, session.player.mediaItemCount)

            // A change of the active player reaches the service's listener...
            val grown = 20 + round
            active.second.commit { items = grown }
            settle()
            assertEquals("round $round: the listener follows the active wrapper", grown, service.windowCount)
            // ...and one of the player that was left does not (the listener was not left behind on its wrapper).
            val ignored = 50 + round
            inactive.second.commit { items = ignored }
            settle()
            assertEquals("round $round: nothing reaches the listener from the old wrapper", grown, service.windowCount)
        }
        // Each wrapper has added its own one listener to its player, and no more is left on either.
        assertEquals(1, castCounting.live)
        assertEquals(1, exoCounting.live)
    }
}
