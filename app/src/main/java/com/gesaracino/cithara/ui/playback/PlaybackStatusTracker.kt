package com.gesaracino.cithara.ui.playback

import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import com.gesaracino.cithara.util.PlaybackFailure

/** What the player screens show about the song that is loading: the ring. A failure is told by the popup, not here. */
data class PlaybackStatus(
    /**
     * The ring: the user wants it to play and it has been loading for a moment, or waiting for the
     * service's next retry or the network's return ([PlayPauseRule.isLoading]).
     */
    val buffering: Boolean = false,
) {
    companion object {
        @JvmField
        val IDLE = PlaybackStatus()
    }
}

/** Told what the screens should show; a named interface so Java can pass a method reference. */
fun interface OnStatusChange {
    fun onChange(status: PlaybackStatus)
}

/**
 * Watches a [Player] (the screens' media controller) and tells [onChange], on the main thread,
 * when the buffering ring should show or go.
 *
 * The ring shows once the player has been loading for [PlaybackFailure.BUFFERING_DELAY_MS], so a
 * quick seek does not flicker it. Loading is [PlayPauseRule.isLoading]: buffering with
 * play-when-ready, or idle with an error the service retries or waits on (the wait before a retry,
 * or for the network to return; both are bounded by the service), so the ring does not blink
 * between the attempts. It goes when the service gives up (it pauses the player) and when playback
 * is back. Failures are not shown here: the service publishes a notice and the popup tells it.
 */
class PlaybackStatusTracker @JvmOverloads constructor(
    private val onChange: OnStatusChange,
    private val handler: Handler = Handler(Looper.getMainLooper()),
) {
    private var player: Player? = null
    private var status = PlaybackStatus.IDLE
    private var bufferingPending = false

    private val showBuffering = Runnable {
        bufferingPending = false
        if (wantsBuffering()) emit(PlaybackStatus(buffering = true))
    }

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) = updateBuffering()

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = updateBuffering()

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) = updateBuffering()

        override fun onIsPlayingChanged(isPlaying: Boolean) = updateBuffering()

        override fun onPlayerErrorChanged(error: androidx.media3.common.PlaybackException?) = updateBuffering()

        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) = updateBuffering()
    }

    /**
     * Starts watching [player] and reports what it is already doing, even when that is nothing, so
     * a screen that kept a ring from before it was detached clears it.
     */
    fun attach(player: Player) {
        detach()
        this.player = player
        player.addListener(listener)
        updateBuffering()
        onChange.onChange(status)
    }

    /** Stops watching; the next [attach] starts from nothing shown. */
    fun detach() {
        player?.removeListener(listener)
        player = null
        handler.removeCallbacks(showBuffering)
        bufferingPending = false
        status = PlaybackStatus.IDLE
    }

    private fun wantsBuffering(): Boolean {
        val p = player ?: return false
        return PlayPauseRule.isLoading(p)
    }

    private fun updateBuffering() {
        if (wantsBuffering()) {
            if (!status.buffering && !bufferingPending) {
                bufferingPending = true
                handler.postDelayed(showBuffering, PlaybackFailure.BUFFERING_DELAY_MS)
            }
        } else {
            handler.removeCallbacks(showBuffering)
            bufferingPending = false
            if (status.buffering) emit(PlaybackStatus.IDLE)
        }
    }

    private fun emit(next: PlaybackStatus) {
        if (next == status) return
        status = next
        onChange.onChange(next)
    }
}
