package com.gesaracino.cithara.service

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * OBSERVED Media3 behaviour on a device (recorded on 1.9.2 and 1.11.1), not a documented contract. The platform side
 * (what Android Auto reads) of the session's player being a [CarErrorTextPlayer]: does the platform session record the
 * failure, with the sentence, before the retry's states?
 *
 * What is documented (the Media3 guide) is that a fatal error the session's player holds is replicated to the platform
 * session. That an error which a retry clears at once also reaches it, and before the retry's states, rests on the order
 * in which Media3 delivers the player's updates, which Media3 does not document: this test observes it to detect a change
 * in a Media3 upgrade. A failure after an upgrade means "re-read the Media3 documentation and
 * docs/architecture/ANDROID_AUTO_MESSAGES.md", not that the app is wrong: nothing in Cithara depends on it.
 * The record is read from system_server's `MediaSessionService` debug log, as in [NoticeRoutingPlatformTest] (skipped by
 * assumption when the platform does not log it).
 *
 * Each scenario runs twice: with the wrapper (what the service does) and, as a CONTROL, with the raw player directly under
 * the session (what the service did before), so a run shows whether the two differ on the platform side.
 *  - retry: the real [PlaybackRecovery] posts its first retry as in production (`Handler(mainLooper)`, network up);
 *  - stored copy: the error is in one message, the copy's address and prepare() in a later posted one (as after
 *    `lookupCurrentItem`).
 */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class CarErrorTextPlatformRetryTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val main = Looper.getMainLooper()
    private val sentence = "the sentence"
    private val raw = "Source error"

    private class Seen(val state: String, val errorMessage: String?)

    private class LivePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        var state = Player.STATE_IDLE
        var wantsToPlay = false
        var error: PlaybackException? = null
        var uri = "https://example.org/a"

        override fun getState(): State = State.Builder()
            .setAvailableCommands(
                Player.Commands.Builder().addAll(
                    Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP, Player.COMMAND_GET_TIMELINE,
                    Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_METADATA,
                ).build(),
            )
            .setPlaylist(listOf(MediaItemData.Builder("song").setMediaItem(MediaItem.Builder().setMediaId("song").setUri(uri).build()).build()))
            .setPlaybackState(state)
            .setPlayWhenReady(wantsToPlay, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlayerError(error)
            .build()

        override fun handlePrepare(): ListenableFuture<*> {
            error = null
            state = Player.STATE_BUFFERING
            return Futures.immediateVoidFuture()
        }

        override fun handleStop(): ListenableFuture<*> {
            state = Player.STATE_IDLE
            return Futures.immediateVoidFuture()
        }

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
            wantsToPlay = playWhenReady
            return Futures.immediateVoidFuture()
        }

        fun commit(block: LivePlayer.() -> Unit) {
            block()
            invalidateState()
        }
    }

    private var session: MediaSession? = null
    private val sessionId = "car-error-platform-${UUID.randomUUID()}"

    /** The playback states system_server recorded for this test's session, oldest first (see [NoticeRoutingPlatformTest]). */
    private fun recorded(): List<Seen> {
        val fd = instrumentation.uiAutomation.executeShellCommand("logcat -d -v raw -s MediaSessionService:D")
        val text = ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes().toString(Charsets.UTF_8) }
        val state = Regex("""state=([A-Z_]+)\(\d+\)""")
        return text.lineSequence()
            .filter { it.contains("onSessionPlaybackStateChanged") && it.contains("androidx.media3.session.id.$sessionId") }
            .map { line ->
                val error = line.substringAfter("error=", "null").substringBeforeLast('}').trim()
                Seen(state.find(line)?.groupValues?.get(1) ?: "?", error.takeIf { it != "null" })
            }
            .toList()
    }

    private fun <T> onMain(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }

    private fun until(timeoutMs: Long = 5_000, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(25)
        }
        return condition()
    }

    private fun failure() = PlaybackException(raw, null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)

    /**
     * Starts a session playing, marks the log, runs [trigger] on the main thread and returns the states recorded after the
     * mark once the player is playing again. [wrapped] puts the wrapper (sentence) or the raw player under the session.
     */
    private fun run(wrapped: Boolean, trigger: (LivePlayer) -> Unit): List<Seen> {
        val live = LivePlayer()
        onMain {
            val player: Player = if (wrapped) CarErrorTextPlayer(live) { sentence } else live
            session = MediaSession.Builder(context, player).setId(sessionId).build()
            live.commit { wantsToPlay = true; state = Player.STATE_BUFFERING }
            live.commit { state = Player.STATE_READY }
        }
        assumeTrue(
            "the platform does not log MediaSessionService onSessionPlaybackStateChanged at debug level",
            until(5_000) { recorded().any { it.state == "PLAYING" } },
        )
        Thread.sleep(300) // let start-up updates settle before marking
        val mark = recorded().size
        onMain { trigger(live) }
        assertTrue(
            "playing again after the failure: ${recorded().drop(mark).map { "${it.state}/${it.errorMessage}" }}",
            until(8_000) { recorded().drop(mark).let { s -> s.any { it.errorMessage != null } && s.last().state == "PLAYING" } },
        )
        Thread.sleep(300)
        return recorded().drop(mark)
    }

    private fun retry(live: LivePlayer) {
        val recovery = PlaybackRecovery(Handler(main), { true })
        live.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) = recovery.onPlayerError(live, error)
            override fun onPlaybackStateChanged(playbackState: Int) = recovery.onPlaybackStateChanged(live, playbackState)
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = recovery.onPlayWhenReadyChanged(live)
        })
        live.commit { state = Player.STATE_IDLE; error = failure() }
        // READY follows the retry's BUFFERING in a later message.
        Handler(main).postDelayed({ live.commit { state = Player.STATE_READY } }, 300)
    }

    private fun storedCopy(live: LivePlayer) {
        live.commit { state = Player.STATE_IDLE; error = failure() }
        Handler(main).post {
            live.commit { uri = "file:///copy/a.mp3" }
            live.prepare()
        }
        Handler(main).postDelayed({ live.commit { state = Player.STATE_READY } }, 300)
    }

    /** Observed: the error state, carrying [message], is recorded before the first BUFFERING or PLAYING that follows the mark. */
    private fun assertErrorFirst(seen: List<Seen>, message: String) {
        val states = seen.map { "${it.state}/${it.errorMessage}" }
        val error = seen.indexOfFirst { it.state == "ERROR" && it.errorMessage == message }
        val later = seen.indexOfFirst { it.state == "BUFFERING" || it.state == "PLAYING" }
        assertTrue("an ERROR state with '$message' is recorded: $states", error >= 0)
        assertTrue("the error comes before the retry's states: $states", later == -1 || error < later)
    }

    @Test
    fun withTheWrapper_aRecoveryRetryStillShowsThePlatformTheSentenceFirst() {
        val seen = run(wrapped = true, trigger = ::retry)
        assertErrorFirst(seen, sentence)
        assertTrue("no record carries the raw message: ${seen.map { it.errorMessage }}", seen.none { it.errorMessage == raw })
    }

    @Test
    fun withTheWrapper_aStoredCopyRecoveryStillShowsThePlatformTheSentenceFirst() {
        val seen = run(wrapped = true, trigger = ::storedCopy)
        assertErrorFirst(seen, sentence)
        assertTrue("no record carries the raw message: ${seen.map { it.errorMessage }}", seen.none { it.errorMessage == raw })
    }

    /** CONTROL: the raw player directly under the session, as before the wrapper. */
    @Test
    fun control_withoutTheWrapper_aRecoveryRetryShowsThePlatformTheRawErrorFirst() {
        assertErrorFirst(run(wrapped = false, trigger = ::retry), raw)
    }

    /** CONTROL: the raw player directly under the session, as before the wrapper. */
    @Test
    fun control_withoutTheWrapper_aStoredCopyRecoveryShowsThePlatformTheRawErrorFirst() {
        assertErrorFirst(run(wrapped = false, trigger = ::storedCopy), raw)
    }

    @After
    fun release() {
        onMain { session?.release() }
    }
}
