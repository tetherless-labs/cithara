package com.gesaracino.cithara.ui.playback

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import com.gesaracino.cithara.util.PlaybackFailure

/**
 * The one rule for the play/pause icon, used by the full player and the mini player, so they always
 * agree, and for what a tap on it does.
 *
 * - **Pause** while the user wants the song to play: it plays, it loads, or it failed with an error
 *   the service's recovery will retry (#682), so the icon does not flip between the attempts.
 * - **Play** when the player is paused, when the queue ended, when playback is suppressed (the
 *   audio focus was lost), when it is stopped, and after an error that no retry follows. A
 *   non-recoverable error leaves `playWhenReady` true, so it needs the error to tell; and when the
 *   recovery gives up it pauses the player, so `playWhenReady` false is the signal.
 *
 * "A retry will follow" is read from what the controller already mirrors, with no extra message from
 * the service: the error is one the service mends ([PlaybackFailure.isRecoverable]) and the user still
 * wants playback. The recovery's budget lives in the service, but its end is a pause, which reaches
 * the controller as a `playWhenReady` change, so the rule is always right once the pause is mirrored.
 * Only the moment between the last failed attempt and that pause (one posted message and one
 * round trip over the session) can show Pause for a few milliseconds more than it should.
 */
@androidx.annotation.OptIn(UnstableApi::class)
object PlayPauseRule {

    /**
     * Whether the service will prepare the player again by itself: it failed with a recoverable
     * error, the user wants playback, and playback is not suppressed.
     */
    @JvmStatic
    fun retryExpected(playWhenReady: Boolean, errorCode: Int?, suppressionReason: Int): Boolean =
        playWhenReady &&
            suppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
            errorCode != null &&
            PlaybackFailure.isRecoverable(errorCode)

    /** Whether the icon is Pause (true) or Play (false). [errorCode] is the player error's code, or null. */
    @JvmStatic
    fun showsPause(playWhenReady: Boolean, playbackState: Int, errorCode: Int?, suppressionReason: Int): Boolean {
        if (!playWhenReady) return false
        if (suppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE) return false
        return when (playbackState) {
            Player.STATE_ENDED -> false
            Player.STATE_IDLE -> retryExpected(playWhenReady, errorCode, suppressionReason)
            else -> true
        }
    }

    @JvmStatic
    fun showsPause(player: Player): Boolean = showsPause(
        player.playWhenReady, player.playbackState, PlaybackFailure.codeForRetryRules(player.playerError), player.playbackSuppressionReason,
    )

    /**
     * The icon is Pause but sound is not playing yet: the player loads, or waits for the retry of a
     * failed attempt. The screens draw the loading ring for this (after a short delay, see
     * [PlaybackStatusTracker]).
     */
    @JvmStatic
    fun isLoading(playWhenReady: Boolean, playbackState: Int, errorCode: Int?, suppressionReason: Int): Boolean =
        showsPause(playWhenReady, playbackState, errorCode, suppressionReason) && playbackState != Player.STATE_READY

    @JvmStatic
    fun isLoading(player: Player): Boolean = isLoading(
        player.playWhenReady, player.playbackState, PlaybackFailure.codeForRetryRules(player.playerError), player.playbackSuppressionReason,
    )

    /**
     * Whether [events] carry something the icon or the button's enabled state depends on: play when
     * ready, the playback state, the error, the suppression, the commands or the queue.
     */
    @JvmStatic
    fun changedBy(events: Player.Events): Boolean = events.containsAny(
        Player.EVENT_PLAY_WHEN_READY_CHANGED,
        Player.EVENT_PLAYBACK_STATE_CHANGED,
        Player.EVENT_PLAYER_ERROR,
        Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED,
        Player.EVENT_IS_PLAYING_CHANGED,
        Player.EVENT_AVAILABLE_COMMANDS_CHANGED,
        Player.EVENT_TIMELINE_CHANGED,
    )

    /**
     * A tap on the button: it does what its icon shows, so Pause pauses and Play plays (preparing a
     * stopped or failed player first, and starting an ended queue again). Play first checks the server
     * when it is marked unreachable ([PlayRequest]), so a server that came back is not treated as offline.
     */
    @JvmStatic
    fun onTap(player: Player?) {
        if (player == null) return
        if (showsPause(player)) Util.handlePauseButtonAction(player) else PlayRequest.request(player)
    }
}
