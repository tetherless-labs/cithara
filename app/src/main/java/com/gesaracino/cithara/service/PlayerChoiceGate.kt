package com.gesaracino.cithara.service

import androidx.media3.common.PlaybackParameters
import com.gesaracino.cithara.util.Constants

/**
 * Which player choices apply to which kind of item. Radio and podcasts are one-item queues, so the
 * music choices (continuous play, the saved podcast speed) must not leak into them.
 */
object PlayerChoiceGate {

    /** A radio station: tagged in the extras by older versions, by the "ir-" id prefix by newer ones. */
    fun isRadio(type: String?, mediaId: String?): Boolean =
        type == Constants.MEDIA_TYPE_RADIO || mediaId?.startsWith("ir-") == true

    fun isPodcast(type: String?): Boolean = type == Constants.MEDIA_TYPE_PODCAST

    /**
     * Whether the end of the queue starts continuous play: the switch is on, nothing else handled the
     * item, and the last item is neither a radio station nor a podcast episode (their id means nothing
     * to "similar songs", and the random fallback would append music after a station).
     */
    fun shouldContinuePlay(enabled: Boolean, handled: Boolean, type: String?, mediaId: String?): Boolean =
        enabled && !handled && !isRadio(type, mediaId) && !isPodcast(type)

    /**
     * What the player runs at: a radio station always at 1.0x with normal pitch, whatever speed is saved
     * (the speed button is hidden there); any other item at the saved speed with [pitch]. The saved
     * setting itself is never changed.
     */
    fun playbackParameters(isRadio: Boolean, savedSpeed: Float, pitch: Float): PlaybackParameters =
        if (isRadio) PlaybackParameters.DEFAULT else PlaybackParameters(savedSpeed, pitch)

    /**
     * Whether a media-item transition puts the speed rule back in force: on radio (1.0x) and when leaving
     * radio (the saved speed returns). Between two non-radio items it does not, so a speed that a LAN
     * remote set without saving it is kept for the next songs.
     */
    fun shouldReapplySpeed(prevWasRadio: Boolean, nowIsRadio: Boolean): Boolean = prevWasRadio || nowIsRadio
}
