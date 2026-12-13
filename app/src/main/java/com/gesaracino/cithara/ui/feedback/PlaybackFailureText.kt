package com.gesaracino.cithara.ui.feedback

import android.content.Context
import com.gesaracino.cithara.R
import com.gesaracino.cithara.service.PlaybackFailureNotice
import com.gesaracino.cithara.util.PlaybackFailureReason

/**
 * The sentence of the popup for a song that did not play. A connectivity reason says "You're offline. Couldn't play
 * this song."; any other says "Couldn't play this song." followed by the reason's own sentence, with the server's
 * error number for a [PlaybackFailureReason.SERVER_ERROR].
 */
object PlaybackFailureText {
    @JvmStatic
    fun text(context: Context, notice: PlaybackFailureNotice): String =
        text(context, notice.reason, notice.subsonicCode)

    @JvmStatic
    fun text(context: Context, reason: PlaybackFailureReason, subsonicCode: Int?): String {
        if (reason == PlaybackFailureReason.NO_CONNECTION || reason == PlaybackFailureReason.SERVER_STOPPED) {
            return context.getString(R.string.player_error_offline)
        }
        val sentence = if (reason == PlaybackFailureReason.SERVER_ERROR && subsonicCode != null) {
            context.getString(R.string.playback_server_error_code, subsonicCode)
        } else {
            context.getString(reasonSentence(reason))
        }
        return context.getString(R.string.player_error_with_reason, sentence)
    }

    private fun reasonSentence(reason: PlaybackFailureReason): Int = when (reason) {
        PlaybackFailureReason.ACCESS_REFUSED -> R.string.player_error_access_refused
        PlaybackFailureReason.NOT_ON_SERVER -> R.string.player_error_not_on_server
        PlaybackFailureReason.UNSUPPORTED_FORMAT -> R.string.player_error_unsupported_format
        PlaybackFailureReason.SIGNIN_PROBLEM -> R.string.playback_signin_problem
        // Connectivity reasons never get here; a server error without a number has no sentence of its own.
        PlaybackFailureReason.NO_CONNECTION, PlaybackFailureReason.SERVER_STOPPED,
        PlaybackFailureReason.SERVER_ERROR, PlaybackFailureReason.OTHER -> R.string.player_error_other
    }
}
