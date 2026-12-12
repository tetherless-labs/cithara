package com.gesaracino.cithara.util

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player

/** Why a song did not play, in the words the player has for it. */
enum class PlaybackFailureReason {
    NO_CONNECTION,
    SERVER_STOPPED,
    ACCESS_REFUSED,
    NOT_ON_SERVER,
    UNSUPPORTED_FORMAT,

    /** The server did not accept the sign-in: Subsonic error 40 to 44 in place of the audio. */
    SIGNIN_PROBLEM,

    /** The server answered with a Subsonic error that has no sentence of its own; the code is shown with it. */
    SERVER_ERROR,
    OTHER,
}

/**
 * The rules behind the player's buffering ring and error card, with no Android in them so they can
 * be tested. The service's recovery (#682) and the screens share [isRecoverable].
 */
object PlaybackFailure {
    /** Buffering shorter than this shows nothing, so a quick seek does not flicker the ring. */
    const val BUFFERING_DELAY_MS = 500L

    /**
     * How long, from its first recoverable error, the service may take to mend a stream with its
     * automatic re-prepare before the player says it failed. The card comes sooner when the device
     * has no network or when that re-prepare fails.
     */
    const val RECOVERY_WINDOW_MS = 3_000L

    /** A song that has been buffering this long gets the line "Still trying to reach the server…" next to the ring. */
    const val STILL_TRYING_MS = 10_000L

    /**
     * Errors the service tries to mend by preparing the player again: a network that went away or
     * switched (WiFi to mobile) surfaces as one of these (#682).
     */
    @JvmStatic
    fun isRecoverable(errorCode: Int): Boolean = when (errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> true
        else -> false
    }

    /**
     * Same, with the HTTP status of the error when it has one: a server that answers 502, 503 or 504 is
     * a server that stopped responding for now, which the bounded retry may mend (OUX-3.04).
     */
    @JvmStatic
    fun isRecoverable(errorCode: Int, httpStatus: Int?): Boolean =
        isRecoverable(errorCode) ||
            (errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS && isGatewayStatus(httpStatus))

    /** The same for an exception: its status is read from its texts. */
    @JvmStatic
    fun isRecoverable(error: PlaybackException): Boolean =
        isRecoverable(error.errorCode, httpStatusOf(error))

    /**
     * The error's code as the rules that know only a code ([isRecoverable] of one argument) should read it: a
     * gateway status counts as a network error, anything else is the error's own code. Null for no error.
     */
    @JvmStatic
    fun codeForRetryRules(error: PlaybackException?): Int? = when {
        error == null -> null
        isRecoverable(error) && !isRecoverable(error.errorCode) -> PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        else -> error.errorCode
    }

    /** 502, 503 and 504: the server or the proxy in front of it did not answer properly, for now. */
    @JvmStatic
    fun isGatewayStatus(httpStatus: Int?): Boolean = httpStatus == 502 || httpStatus == 503 || httpStatus == 504

    /** The HTTP status named in the exception's own text or its cause's, or null. */
    @JvmStatic
    fun httpStatusOf(error: PlaybackException): Int? = httpStatusOf(error.message, error.cause?.message)

    /**
     * Whether the ring shows: the user wants the song to play ([playWhenReady]) and the player is
     * waiting for data. A paused player that is loading shows nothing.
     */
    @JvmStatic
    fun isBuffering(playbackState: Int, playWhenReady: Boolean): Boolean =
        playWhenReady && playbackState == Player.STATE_BUFFERING

    private val responseCode = Regex("""\b(?:Response code|HTTP|status)[: ]+(\d{3})\b""", RegexOption.IGNORE_CASE)

    /**
     * The HTTP status named in the texts of an error (`Response code: 404`), or null. The exception
     * reaches the screen over the session, which keeps its code, its message and its cause's class
     * and message, but not the status as a number.
     */
    @JvmStatic
    fun httpStatusOf(vararg messages: String?): Int? =
        messages.firstNotNullOfOrNull { text ->
            text?.let { responseCode.find(it)?.groupValues?.get(1)?.toIntOrNull() }
        }

    private val subsonicError = Regex("""\bSubsonic error[: ]+(\d{1,5})\b""", RegexOption.IGNORE_CASE)

    /**
     * The code of the Subsonic error named in the texts of an error (`Subsonic error 70`, what
     * `MediaAnswerException` says when the server answered a stream with an error), or null.
     */
    @JvmStatic
    fun subsonicCodeOf(vararg messages: String?): Int? =
        messages.firstNotNullOfOrNull { text ->
            text?.let { subsonicError.find(it)?.groupValues?.get(1)?.toIntOrNull() }
        }

    /**
     * What to tell the user. A Subsonic error the server sent in place of the audio
     * ([subsonicCode]) comes first: 70 is a song that is gone, 50 a refused access, 40 to 44 a sign-in
     * the server did not accept, any other code a server error shown with its number. Then a network
     * error with the device offline is "no connection"; the other network errors are the server not
     * answering; 401 and 403 are a refused access; 404, 410 and a missing file are a song that is
     * gone; a decoder that cannot read the file is a format.
     */
    @JvmStatic
    @JvmOverloads
    fun reasonOf(errorCode: Int, httpStatus: Int?, deviceOnline: Boolean, subsonicCode: Int? = null): PlaybackFailureReason {
        when (subsonicCode) {
            null -> Unit
            70 -> return PlaybackFailureReason.NOT_ON_SERVER
            50 -> return PlaybackFailureReason.ACCESS_REFUSED
            in 40..44 -> return PlaybackFailureReason.SIGNIN_PROBLEM
            else -> return PlaybackFailureReason.SERVER_ERROR
        }
        when (httpStatus) {
            401, 403 -> return PlaybackFailureReason.ACCESS_REFUSED
            404, 410 -> return PlaybackFailureReason.NOT_ON_SERVER
            502, 503, 504 -> return PlaybackFailureReason.SERVER_STOPPED
        }
        return when (errorCode) {
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> PlaybackFailureReason.NOT_ON_SERVER
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> PlaybackFailureReason.ACCESS_REFUSED
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED ->
                if (deviceOnline) PlaybackFailureReason.SERVER_STOPPED else PlaybackFailureReason.NO_CONNECTION
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> PlaybackFailureReason.UNSUPPORTED_FORMAT
            else -> PlaybackFailureReason.OTHER
        }
    }
}

/**
 * Decides when an error reaches the user. Any error the service cannot mend is shown at once. So is
 * a recoverable one when the device has no network or the server is already known to be unreachable
 * (the automatic retry cannot succeed) and one that fails a second time in a row (the retry failed). The first recoverable error with a network
 * is left to the service's retry: it is shown only if it is still there once
 * [PlaybackFailure.RECOVERY_WINDOW_MS] has passed. [reset] when playback is back (ready, playing)
 * or the song changes.
 */
class PlaybackErrorGate {
    enum class Verdict {
        /** Show the error card now. */
        SHOW_NOW,

        /** Wait [PlaybackFailure.RECOVERY_WINDOW_MS] and show it only if the error is still there. */
        CHECK_LATER,
    }

    private var recoverableFailures = 0

    /** Whether a first recoverable failure is waiting for the service's retry. */
    val waitingForRetry: Boolean
        get() = recoverableFailures == 1

    /**
     * [httpStatus] is the error's HTTP status when it has one; [appOffline] is the app's offline state
     * (no network, or the server already marked unreachable).
     */
    fun onError(errorCode: Int, deviceOnline: Boolean = true, httpStatus: Int? = null, appOffline: Boolean = false): Verdict {
        if (!PlaybackFailure.isRecoverable(errorCode, httpStatus)) return Verdict.SHOW_NOW
        recoverableFailures++
        return if (!deviceOnline || appOffline || recoverableFailures >= 2) Verdict.SHOW_NOW else Verdict.CHECK_LATER
    }

    fun reset() {
        recoverableFailures = 0
    }
}
