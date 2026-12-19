package com.gesaracino.cithara.service

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi

/**
 * A test player that reports the states Media3's `CastPlayer` reports (from the read-only review of that player): an
 * empty playlist is IDLE; [isLoading][Player.isLoading] is always false; there are no ads; an error only when the Cast
 * context is missing, so IDLE with an empty playlist; `COMMAND_GET_TIMELINE` is always available. The test sets the
 * fields and calls [commit]; the state it builds is checked by [SimpleBasePlayer] itself (an empty playlist only in
 * IDLE or ENDED, an error only in IDLE, the current index inside the playlist), so a combination that real players
 * cannot produce makes the test fail with that check's exception.
 */
@UnstableApi
class CastLikePlayer(val name: String = "cast") : SimpleBasePlayer(Looper.getMainLooper()) {
    var items = 0
    var index = 0
    var playWhenReadyNow = false
    var buffering = false
    var failure: PlaybackException? = null

    override fun getState(): State {
        val playback = when {
            items == 0 || failure != null -> Player.STATE_IDLE
            buffering -> Player.STATE_BUFFERING
            else -> Player.STATE_READY
        }
        return State.Builder()
            .setAvailableCommands(
                Player.Commands.Builder().addAll(
                    Player.COMMAND_PLAY_PAUSE, Player.COMMAND_STOP, Player.COMMAND_GET_TIMELINE,
                    Player.COMMAND_GET_CURRENT_MEDIA_ITEM, Player.COMMAND_GET_METADATA,
                ).build(),
            )
            .setPlaylist((0 until items).map {
                MediaItemData.Builder("$name-$it")
                    .setMediaItem(MediaItem.Builder().setMediaId("$name-$it").setUri("https://example.org/$name/$it").build())
                    .build()
            })
            .setCurrentMediaItemIndex(index)
            .setPlaybackState(playback)
            .setPlayWhenReady(playWhenReadyNow, Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            .setIsLoading(false)
            .setPlayerError(failure)
            .build()
    }

    /** Changes the fields in [block], then asks the player to publish them (`invalidateState()`). */
    fun commit(block: CastLikePlayer.() -> Unit) {
        block()
        invalidateState()
    }
}
