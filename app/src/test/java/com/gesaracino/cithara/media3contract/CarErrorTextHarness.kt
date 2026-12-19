package com.gesaracino.cithara.media3contract

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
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
import com.gesaracino.cithara.util.PlaybackFailure
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLooper
import com.gesaracino.cithara.service.CarErrorTextPlayer

/**
 * Shared rig of the CarErrorTextPlayer behaviour and Media3 contract tests: a real session around a [CarErrorTextPlayer],
 * a public [MediaController] and the arrival logs. Subclasses carry the `@RunWith` and the tests.
 */
@androidx.annotation.OptIn(UnstableApi::class)
open class CarErrorTextHarness {
    protected val context: Context = ApplicationProvider.getApplicationContext()
    protected val main = Looper.getMainLooper()

    protected val sessions = mutableListOf<MediaLibrarySession>()
    protected val controllers = mutableListOf<ListenableFuture<MediaController>>()

    @After
    fun release() {
        controllers.forEach { runCatching { it.get().release() } }
        sessions.forEach { it.release() }
    }

    protected fun settle() = repeat(5) {
        ShadowLooper.idleMainLooper()
        Thread.sleep(5)
    }

    protected fun http(status: Int) = PlaybackException(
        "Source error",
        HttpDataSource.InvalidResponseCodeException(
            status, null, null, emptyMap(), androidx.media3.datasource.DataSpec(android.net.Uri.parse("https://example.org/a")), ByteArray(0),
        ),
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
    )

    protected fun sentence(error: PlaybackException) = "sentence ${PlaybackFailure.httpStatusOf(error)}"

    /** A session around [wrapper] and a public controller of it, whose arrivals are recorded from now on. */
    protected inner class Rig(val raw: LivePlayer = LivePlayer(), wrapped: Player? = null) {
        val wrapper = CarErrorTextPlayer(wrapped ?: raw, text = ::sentence)
        val session: MediaLibrarySession = MediaLibrarySession.Builder(context, wrapper, object : MediaLibrarySession.Callback {})
            .setId("behaviour-${sessions.size}").build().also { sessions += it }
        val controller: MediaController
        val arrivals = Arrivals()
        val rawArrivals = Arrivals()
        val wrapperArrivals = Arrivals()

        init {
            val future = MediaController.Builder(context, session.token).buildAsync()
            controllers += future
            val deadline = System.currentTimeMillis() + 10_000
            while (!future.isDone && System.currentTimeMillis() < deadline) {
                ShadowLooper.idleMainLooper()
                Thread.sleep(10)
            }
            settle()
            controller = future.get()
            controller.addListener(arrivals)
            raw.addListener(rawArrivals)
            wrapper.addListener(wrapperArrivals)
        }
    }

    protected fun Rig.running() {
        raw.commit { wantsToPlay = true }
        settle()
        raw.commit { state = Player.STATE_BUFFERING }
        settle()
        raw.commit { state = Player.STATE_READY }
        settle()
        arrivals.log.clear()
        rawArrivals.log.clear()
        wrapperArrivals.log.clear()
    }

    protected fun post(block: () -> Unit) = Handler(main).post(block)

    /** Index of the first entry of [log] that equals [entry], or fails. */
    protected fun at(log: List<String>, entry: String, after: Int = -1): Int {
        val i = log.drop(after + 1).indexOf(entry)
        assertTrue("$entry is missing after $after in $log", i >= 0)
        return i + after + 1
    }
}

/** A player in the manner of ExoPlayer: stop() keeps the error, prepare() clears it and starts buffering. */
class LivePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
    var state = Player.STATE_IDLE
    var wantsToPlay = false
    var error: PlaybackException? = null
    var uri = "https://example.org/a"
    var audioId = C.AUDIO_SESSION_ID_UNSET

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
        .setAudioSessionId(audioId)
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

    /** The player changes by itself, as ExoPlayer does on its playback thread's messages. */
    fun commit(block: LivePlayer.() -> Unit) {
        block()
        invalidateState()
    }
}

class Arrivals : Player.Listener {
    val log = mutableListOf<String>()
    override fun onPlaybackStateChanged(playbackState: Int) { log += "state:$playbackState" }
    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { log += "play:$playWhenReady" }
    override fun onIsPlayingChanged(isPlaying: Boolean) { log += "playing:$isPlaying" }
    override fun onPlayerErrorChanged(error: PlaybackException?) {
        log += if (error == null) "error:null" else "error:${error.message}/${error.errorCode}"
    }
    fun errors() = log.filter { it.startsWith("error:") && it != "error:null" }
}
