package com.gesaracino.cithara.service

import android.content.Context
import android.os.Looper
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.media.MediaAnswerException
import com.gesaracino.cithara.ui.feedback.PlaybackFailureText
import com.gesaracino.cithara.util.PlaybackDiagnostics
import com.gesaracino.cithara.util.PlaybackFailure
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLooper

/**
 * The session's player is [CarErrorTextPlayer]: the session's error, which Android Auto draws as a full
 * error screen, carries the phone's sentence in place of ExoPlayer's "Source error", while the error's
 * code and cause stay as they were, so the phone's own reading of it does not change.
 */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class CarErrorTextPlayerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    /** A player that holds [error], as ExoPlayer does after a failed load, and changes it on request. */
    private class ErrorPlayer(var error: PlaybackException?, val name: String = "song") :
        SimpleBasePlayer(Looper.getMainLooper()) {
        var items = 1
        var playing = false
        var positionMs = 0L

        override fun getState(): State = State.Builder()
            .setAvailableCommands(
                Player.Commands.Builder().addAll(
                    Player.COMMAND_PLAY_PAUSE, Player.COMMAND_STOP, Player.COMMAND_GET_TIMELINE,
                    Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_METADATA,
                ).build(),
            )
            .setPlaylist((0 until items).map {
                MediaItemData.Builder("$name-$it").setMediaItem(MediaItem.Builder().setMediaId("$name-$it").setUri("https://example.org/$name/$it").build()).build()
            })
            .setPlaybackState(if (error != null) Player.STATE_IDLE else Player.STATE_READY)
            .setPlayWhenReady(playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setContentPositionMs(positionMs)
            .setPlayerError(error)
            .build()

        override fun handleStop(): ListenableFuture<*> = Futures.immediateVoidFuture()

        fun fail(e: PlaybackException?) {
            error = e
            invalidateState()
        }

        /** A change that is not about the error: the same error object stands. */
        fun change(block: ErrorPlayer.() -> Unit) {
            block()
            invalidateState()
        }
    }

    /** What a listener was told about errors. */
    private class Recorder : Player.Listener {
        val errors = mutableListOf<PlaybackException>()
        val changes = mutableListOf<PlaybackException?>()
        override fun onPlayerError(error: PlaybackException) { errors += error }
        override fun onPlayerErrorChanged(error: PlaybackException?) { changes += error }
    }

    /** A player that counts the listeners added to and removed from it, as a service's players are. */
    private class Counting(val inner: ErrorPlayer) : ForwardingPlayer(inner) {
        var added = 0
        var removed = 0
        override fun addListener(listener: Player.Listener) { added++; super.addListener(listener) }
        override fun removeListener(listener: Player.Listener) { removed++; super.removeListener(listener) }
        val live get() = added - removed
    }

    /** The wrapped player changed: lets the main looper run until the wrapper and the session's controllers have caught up. */
    private fun settle() = repeat(5) {
        ShadowLooper.idleMainLooper()
        Thread.sleep(5)
    }

    private val sessions = mutableListOf<MediaLibrarySession>()

    @After
    fun release() = sessions.forEach { it.release() }

    private fun session(player: Player): MediaLibrarySession =
        MediaLibrarySession.Builder(context, player, object : MediaLibrarySession.Callback {})
            .setId("car-error-text-${sessions.size}")
            .build().also { sessions += it }

    /** A public Media3 controller connected to [session], as the phone's or any other client's would be. */
    private fun controller(session: MediaLibrarySession): MediaController {
        val future = MediaController.Builder(context, session.token).buildAsync()
        controllers += future
        val deadline = System.currentTimeMillis() + 10_000
        while (!future.isDone && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        ShadowLooper.idleMainLooper()
        return future.get()
    }

    private val controllers = mutableListOf<ListenableFuture<MediaController>>()

    @After
    fun releaseControllers() = controllers.forEach { runCatching { it.get().release() } }

    private fun sourceError(cause: Throwable?, code: Int) = PlaybackException("Source error", cause, code)

    private fun http(status: Int, code: Int = PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS) = sourceError(
        HttpDataSource.InvalidResponseCodeException(
            status, null, null, emptyMap(), androidx.media3.datasource.DataSpec(android.net.Uri.parse("https://example.org/a")), ByteArray(0)
        ),
        code,
    )

    /**
     * An error that occurred at [timestampMs], as real errors that occur at different times have: Media3 reports a fatal
     * error to a controller unless the new one equals the previous in code, message, cause and timestamp.
     */
    private fun httpAt(status: Int, timestampMs: Long): PlaybackException {
        val base = http(status)
        return object : PlaybackException(base.message, base.cause, base.errorCode, android.os.Bundle(), timestampMs) {}
    }

    private fun subsonic(code: Int?, outcome: ApiOutcome) =
        sourceError(MediaAnswerException.of(outcome, code, empty = false), PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE)

    private fun cases(): Map<String, Pair<PlaybackException, Boolean>> = mapOf(
        "network offline" to (sourceError(java.io.IOException("Unable to connect"), PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) to false),
        "network online" to (sourceError(java.io.IOException("Unable to connect"), PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED) to true),
        "http 404" to (http(404) to true),
        "http 403" to (http(403) to true),
        "unsupported format" to (sourceError(null, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED) to true),
        "subsonic 70" to (subsonic(70, ApiOutcome.NotFound) to true),
        "subsonic 40" to (subsonic(40, ApiOutcome.WrongCredentials) to true),
        "subsonic 0" to (subsonic(0, ApiOutcome.ServerError(0, null)) to true),
    )

    private fun textFor(error: PlaybackException, online: Boolean) =
        PlaybackFailureText.text(context, PlaybackFailure.reasonOf(error, online), PlaybackFailure.subsonicCodeOf(error))

    /**
     * A public MediaController of the session receives the original code, the sentence as message, and the
     * structured classification fields in the extras (no original message, no cause); the rules read the same from it
     * as from the original.
     */
    @Test
    fun aPublicMediaControllerReceivesCodeSentenceAndTheOriginalDiagnostics() {
        for ((name, entry) in cases()) {
            val (error, online) = entry
            val wrapper = CarErrorTextPlayer(ErrorPlayer(error)) { textFor(it, online) }
            val received = controller(session(wrapper)).playerError
            assertNotNull(name, received)
            received!!
            assertEquals(name, error.errorCode, received.errorCode)
            assertEquals(name, textFor(error, online), received.message)
            assertTrue(name, received.extras.getBoolean(PlaybackDiagnostics.CLASSIFIED))
            assertNull(name, received.cause)
            assertEquals(name, PlaybackFailure.codeForRetryRules(error), PlaybackFailure.codeForRetryRules(received))
            assertEquals(name, PlaybackFailure.isRecoverable(error), PlaybackFailure.isRecoverable(received))
            assertEquals(name, PlaybackFailure.httpStatusOf(error), PlaybackFailure.httpStatusOf(received))
            assertEquals(name, PlaybackFailure.subsonicCodeOf(error), PlaybackFailure.subsonicCodeOf(received))
            for (device in listOf(true, false)) {
                assertEquals(name, PlaybackFailure.reasonOf(error, device), PlaybackFailure.reasonOf(received, device))
            }
        }
    }

    @Test
    fun theBundleARemoteControllerGetsRoundTripsTheDiagnostics() {
        for ((name, entry) in cases()) {
            val (error, online) = entry
            val wrapped = CarErrorTextPlayer(ErrorPlayer(error)) { textFor(it, online) }.playerError!!
            val received = PlaybackException.fromBundle(wrapped.toBundle())
            assertEquals(name, wrapped.message, received.message)
            assertTrue(name, received.extras.getBoolean(PlaybackDiagnostics.CLASSIFIED))
            assertEquals(name, PlaybackFailure.httpStatusOf(error), PlaybackFailure.httpStatusOf(received))
            assertEquals(name, PlaybackFailure.subsonicCodeOf(error), PlaybackFailure.subsonicCodeOf(received))
            assertEquals(name, PlaybackFailure.reasonOf(error, online), PlaybackFailure.reasonOf(received, online))
            assertEquals(name, PlaybackFailure.codeForRetryRules(error), PlaybackFailure.codeForRetryRules(received))
        }
    }

    @Test
    fun classificationDoesNotReadTheSentence() {
        val error = http(503)
        val sentence = CarErrorTextPlayer(ErrorPlayer(error)) { "Response code: 404 Subsonic error 70" }.playerError!!
        assertEquals(503, PlaybackFailure.httpStatusOf(sentence))
        assertNull(PlaybackFailure.subsonicCodeOf(sentence))
        assertTrue(PlaybackFailure.isRecoverable(sentence))
    }

    /** The phone's play/pause rule reads the error through codeForRetryRules: wrapped or not, the same input. */
    @Test
    fun thePlayPauseRuleInputIsTheSameForWrappedAndOriginalErrors() {
        for ((name, entry) in cases()) {
            val (error, online) = entry
            val raw = ErrorPlayer(error)
            val wrapper = CarErrorTextPlayer(raw) { textFor(it, online) }
            assertEquals(name, PlaybackFailure.codeForRetryRules(raw.playerError), PlaybackFailure.codeForRetryRules(wrapper.playerError))
        }
    }

    @Test
    fun theTranslatedMessageIsWhatThePlatformSourceReads() {
        for ((name, entry) in cases()) {
            val (error, online) = entry
            val wrapper = CarErrorTextPlayer(ErrorPlayer(error)) { textFor(it, online) }
            // Media3 publishes getPlayerError().message to the platform session (verified on the head unit).
            assertEquals(name, textFor(error, online), wrapper.playerError!!.message)
            assertNotEquals(name, "Source error", wrapper.playerError!!.message)
            assertEquals(name, "Source error", error.message)
        }
    }

    @Test
    fun theWrappedErrorKeepsCodeAndTimestampDropsTheCauseAndReadsTheSame() {
        for ((name, entry) in cases()) {
            val (error, online) = entry
            val wrapper = CarErrorTextPlayer(ErrorPlayer(error)) { textFor(it, online) }
            val wrapped = wrapper.playerError!!
            assertEquals(name, textFor(error, online), wrapped.message)
            assertEquals(name, error.errorCode, wrapped.errorCode)
            assertNull(name, wrapped.cause)
            assertEquals(name, error.timestampMs, wrapped.timestampMs)
            // What the phone reads from an error it receives over the session.
            assertEquals(name, PlaybackFailure.codeForRetryRules(error), PlaybackFailure.codeForRetryRules(wrapped))
            assertEquals(name, PlaybackFailure.isRecoverable(error), PlaybackFailure.isRecoverable(wrapped))
            assertEquals(name, PlaybackFailure.httpStatusOf(error), PlaybackFailure.httpStatusOf(wrapped))
            assertEquals(name, PlaybackFailure.subsonicCodeOf(error), PlaybackFailure.subsonicCodeOf(wrapped))
            for (device in listOf(true, false)) {
                assertEquals(name, PlaybackFailure.reasonOf(error, device), PlaybackFailure.reasonOf(wrapped, device))
            }
        }
    }

    @Test
    fun noErrorIsNoError() {
        val player = ErrorPlayer(null)
        val wrapper = CarErrorTextPlayer(player) { "text" }
        assertNull(wrapper.playerError)
        assertNull(controller(session(wrapper)).playerError)
    }

    @Test
    fun theTranslationIsCachedPerErrorInstance() {
        val player = ErrorPlayer(http(404))
        var calls = 0
        val wrapper = CarErrorTextPlayer(player) { calls++; "sentence $calls" }
        val first = wrapper.playerError
        assertSame(first, wrapper.playerError)
        assertEquals(1, calls)
        val next = http(403)
        player.fail(next)
        settle()
        val second = wrapper.playerError
        assertNotNull(second)
        assertEquals("sentence 2", second!!.message)
        assertSame(second, wrapper.playerError)
        assertEquals(2, calls)
        player.fail(null)
        settle()
        assertNull(wrapper.playerError)
    }

    @Test
    fun theWrapperExposesTheRealPlayerAndTheSessionHoldsTheWrapper() {
        val player = ErrorPlayer(http(404))
        val wrapper = CarErrorTextPlayer(player) { "x" }
        val session = session(wrapper)
        assertSame(player, wrapper.wrapped)
        assertSame(wrapper, session.player)
    }

    /**
     * The getter, the state and the events agree: a listener of the session's player and a public controller are told the
     * sentence, with the original's code, cause, timestamp, extras and diagnostics.
     */
    @Test
    fun theGetterTheStateAndTheEventsCarryTheSameTranslatedError() {
        val player = ErrorPlayer(null)
        val wrapper = CarErrorTextPlayer(player) { "sentence for ${PlaybackFailure.httpStatusOf(it)}" }
        val session = session(wrapper)
        val controller = controller(session)
        val onSession = Recorder().also { session.player.addListener(it) }
        val onController = Recorder().also { controller.addListener(it) }

        val next = http(403)
        player.fail(next)
        settle()

        val viaGetter = wrapper.playerError!!
        assertEquals("sentence for 403", viaGetter.message)
        assertSame(viaGetter, session.player.playerError)
        assertEquals(1, onSession.errors.size)
        assertSame(viaGetter, onSession.errors.single())
        assertSame(viaGetter, onSession.changes.single())
        assertEquals(1, onController.errors.size)
        assertEquals(1, onController.changes.size)
        for (received in listOf(onController.errors.single(), controller.playerError!!, onController.changes.single()!!)) {
            assertEquals("sentence for 403", received.message)
            assertEquals(next.errorCode, received.errorCode)
            assertEquals(next.timestampMs, received.timestampMs)
            assertEquals(403, received.extras.getInt(PlaybackDiagnostics.HTTP_STATUS))
            assertEquals(403, PlaybackFailure.httpStatusOf(received))
            assertEquals(PlaybackFailure.reasonOf(next, true), PlaybackFailure.reasonOf(received, true))
            assertEquals(PlaybackFailure.codeForRetryRules(next), PlaybackFailure.codeForRetryRules(received))
        }
        assertNull(viaGetter.cause)
    }

    @Test
    fun theEventCarriesNoneOfTheOriginalExtrasButTheTimestamp() {
        val original = object : PlaybackException("m", null, ERROR_CODE_IO_UNSPECIFIED, android.os.Bundle().apply { putString("k", "v") }, 5L) {}
        val player = ErrorPlayer(null)
        val wrapper = CarErrorTextPlayer(player) { "t" }
        val session = session(wrapper)
        val onSession = Recorder().also { session.player.addListener(it) }
        player.fail(original)
        settle()
        val received = onSession.errors.single()
        assertFalse(received.extras.containsKey("k"))
        assertEquals(5L, received.timestampMs)
        assertNull(received.extras.getString("com.gesaracino.cithara.ORIGINAL_ERROR_MESSAGE"))
    }

    /**
     * One onPlayerError per error object, however the player is otherwise driven while the error stands, and every
     * distinct fatal error is reported ("Fatal errors are reported to the controller automatically when they occur").
     */
    @Test
    fun anErrorIsReportedOnceWhateverElseChangesWhileItStands() {
        val player = ErrorPlayer(null)
        val wrapper = CarErrorTextPlayer(player) { "sentence" }
        val session = session(wrapper)
        val controller = controller(session)
        val onSession = Recorder().also { session.player.addListener(it) }
        val onController = Recorder().also { controller.addListener(it) }

        player.fail(httpAt(404, timestampMs = 1_000L))
        settle()
        player.change { playing = true }
        settle()
        player.change { playing = false }
        settle()
        player.change { positionMs = 4_000 }
        settle()
        player.change { items = 3 }
        settle()
        player.change { items = 2 }
        settle()
        assertEquals(1, onSession.errors.size)
        assertEquals(1, onController.errors.size)
        assertEquals(1, onSession.changes.size)

        // A new error object is a new report; clearing it is one null change.
        player.fail(httpAt(403, timestampMs = 2_000L))
        settle()
        assertEquals(2, onSession.errors.size)
        assertEquals(2, onController.errors.size)
        player.fail(null)
        settle()
        assertEquals(3, onSession.changes.size)
        assertNull(onSession.changes.last())
        assertNull(onController.changes.last())
        assertNull(wrapper.playerError)
        assertNull(controller.playerError)
        assertEquals(2, onSession.errors.size)
    }

    @Test
    fun aTranslationThatThrowsExposesTheGenericSentenceNeverTheOriginalError() {
        val error = http(404)
        val player = ErrorPlayer(null)
        var calls = 0
        val wrapper = CarErrorTextPlayer(player, { "generic" }) { calls++; throw IllegalStateException("no text") }
        val session = session(wrapper)
        val onSession = Recorder().also { session.player.addListener(it) }
        player.fail(error)
        settle()
        assertNotSame(error, wrapper.playerError)
        assertEquals("generic", wrapper.playerError!!.message)
        assertSame(wrapper.playerError, onSession.errors.single())
        assertEquals(404, PlaybackFailure.httpStatusOf(wrapper.playerError!!))
        player.change { items = 2 }
        settle()
        assertEquals(1, calls)
        assertEquals(1, onSession.errors.size)
    }

    /**
     * refresh() asks the wrapper to read the wrapped player again (the documented use of invalidateState): once the
     * main looper has run, the wrapper holds the wrapped player's error. When it does so is not asserted here.
     */
    @Test
    fun afterRefreshTheWrapperReflectsTheWrappedPlayer() {
        val player = ErrorPlayer(null)
        val wrapper = CarErrorTextPlayer(player) { "sentence" }
        assertNull(wrapper.playerError)
        player.fail(http(404))
        wrapper.refresh()
        settle()
        assertEquals("sentence", wrapper.playerError!!.message)
    }

    /**
     * The service's swap, as one main looper message: the old player is stopped and changed, the session takes the new
     * wrapper. Once the main looper has run, the session's player is the new player's state, and the old wrapper's
     * listener is the only one on each player however many swaps follow.
     */
    @Test
    fun aSwapHandsTheSessionTheNewPlayersFreshStateAndKeepsOneListenerEach() {
        val a = Counting(ErrorPlayer(null, "a"))
        val b = Counting(ErrorPlayer(null, "b"))
        val wrappers = mapOf<Player, CarErrorTextPlayer>(
            a to CarErrorTextPlayer(a) { "sentence" },
            b to CarErrorTextPlayer(b) { "sentence" },
        )
        val session = session(wrappers.getValue(a))
        val moves = mutableListOf<Pair<Player?, Player>>()
        var current: Counting = a
        var other: Counting = b
        repeat(5) { round ->
            // In one message: the old player changes, the new one has failed, and the session swaps.
            current.inner.change { items = 4 + round; playing = true }
            other.inner.change { items = 2 + round; error = http(404 + round) }
            handOverSession(session, wrappers.getValue(current), wrappers.getValue(other)) { from, to -> moves += from to to }
            settle()
            val player = session.player
            assertSame(wrappers.getValue(other), player)
            assertEquals("${other.inner.name}-0", player.currentMediaItem!!.mediaId)
            assertEquals(2 + round, player.mediaItemCount)
            assertEquals("sentence", player.playerError!!.message)
            assertEquals(Player.STATE_IDLE, player.playbackState)
            other.inner.change { error = null }
            current = other.also { other = current }
        }
        settle()
        assertEquals(5, moves.size)
        assertSame(wrappers.getValue(a), moves[0].first)
        assertEquals(1, a.live)
        assertEquals(1, b.live)
        assertEquals(1, a.added)
        assertEquals(1, b.added)
    }

    /** An original error with no message goes through the wrapper; classification reads the cause only. */
    @Test
    fun anOriginalErrorWithNoMessageIsClassifiedFromItsCauseOnly() {
        val cause = HttpDataSource.InvalidResponseCodeException(
            503, null, null, emptyMap(), androidx.media3.datasource.DataSpec(android.net.Uri.parse("https://example.org/a")), ByteArray(0)
        )
        val original = PlaybackException(null, cause, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        assertNull(original.message)

        val wrapped = CarErrorTextPlayer(ErrorPlayer(original)) { "Response code: 404 Subsonic error 70" }.playerError!!

        assertTrue(wrapped.extras.getBoolean(PlaybackDiagnostics.CLASSIFIED))
        assertNull(wrapped.cause)
        assertEquals(503, PlaybackFailure.httpStatusOf(wrapped))
        assertEquals(PlaybackFailure.httpStatusOf(original), PlaybackFailure.httpStatusOf(wrapped))
        assertEquals(PlaybackFailure.subsonicCodeOf(original), PlaybackFailure.subsonicCodeOf(wrapped))
        assertEquals(PlaybackFailure.codeForRetryRules(original), PlaybackFailure.codeForRetryRules(wrapped))
    }

    @Test
    fun theOriginalExtrasAreNotKept() {
        val original = object : PlaybackException("m", null, ERROR_CODE_IO_UNSPECIFIED, android.os.Bundle().apply { putString("k", "v") }, 5L) {}
        val wrapped = CarErrorTextPlayer(ErrorPlayer(original)) { "t" }.playerError!!
        assertFalse(wrapped.extras.containsKey("k"))
        assertEquals(5L, wrapped.timestampMs)
    }
}
