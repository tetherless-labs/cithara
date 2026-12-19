package com.gesaracino.cithara.service

import androidx.media3.common.Player

/**
 * The safety net behind the Play trial lock. The command gate ([playerCommandAllowed]) only sees
 * PLAY_PAUSE requests, but Android Auto item taps, voice requests, continuous play and the LAN receiver
 * start playback by other routes. Whatever the route, the player ends up with playWhenReady or
 * isPlaying turning true, and that is what this decides on. Pause, stop and seek never ask.
 */
object LockGuard {
    /** True when the player started (or is about to start) playing and playback is not [allowed]. */
    @JvmStatic
    fun mustPause(playWhenReady: Boolean, isPlaying: Boolean, allowed: Boolean): Boolean =
        !allowed && (playWhenReady || isPlaying)
}

/**
 * Pauses [player] when it starts playing while the trial is over, then calls [onRefused] so the
 * controllers and the app are told. [isAllowed] is read on every event, so buying the unlock takes effect at once.
 */
class LockGuardListener(
    private val player: Player,
    private val isAllowed: () -> Boolean,
    private val onRefused: () -> Unit,
) : Player.Listener {
    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (playWhenReady) check(playWhenReady = true, isPlaying = false)
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying) check(playWhenReady = player.playWhenReady, isPlaying = true)
    }

    private fun check(playWhenReady: Boolean, isPlaying: Boolean) {
        if (!LockGuard.mustPause(playWhenReady, isPlaying, isAllowed())) return
        player.pause()
        onRefused()
    }
}
