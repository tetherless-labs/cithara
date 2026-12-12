package com.gesaracino.cithara.ui.playback

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.StringRes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.util.PlaybackErrorGate
import com.gesaracino.cithara.util.PlaybackFailure
import com.gesaracino.cithara.util.PlaybackFailureReason
import com.gesaracino.cithara.util.RestoredQueueGuard

/** What the player screens show about the song that is loading or failed. */
data class PlaybackStatus(
    /**
     * The ring: the user wants it to play and it has been loading for a moment, or waiting for the
     * service's next retry of a failed attempt ([PlayPauseRule.isLoading]).
     */
    val buffering: Boolean = false,
    /** The error card, or the mini player's error line: set only for an error the user should see. */
    val failure: PlaybackFailureReason? = null,
    /** The Subsonic error code the server sent in place of the audio, when [failure] is [PlaybackFailureReason.SERVER_ERROR] or another reason read from one. */
    val failureCode: Int? = null,
    /** The song has been buffering for [PlaybackFailure.STILL_TRYING_MS] with no sign of the server: the screens say "Still trying to reach the server…". */
    val stillTrying: Boolean = false,
) {
    /**
     * The sentence for the failure on the error card, with the server's error number for a
     * [PlaybackFailureReason.SERVER_ERROR]; null when nothing failed.
     */
    fun failureText(context: Context): String? {
        val reason = failure ?: return null
        val code = failureCode
        if (reason == PlaybackFailureReason.SERVER_ERROR && code != null) {
            return context.getString(R.string.playback_server_error_code, code)
        }
        return context.getString(reasonText(reason))
    }

    companion object {
        @JvmField
        val IDLE = PlaybackStatus()

        /**
         * The sentence for a reason on the error card. A [PlaybackFailureReason.SERVER_ERROR] has
         * none that does not need its number: it says "Something went wrong." here, and
         * [failureText] gives the one with the number.
         */
        @JvmStatic
        @StringRes
        fun reasonText(reason: PlaybackFailureReason): Int = when (reason) {
            PlaybackFailureReason.NO_CONNECTION -> R.string.player_error_no_connection
            PlaybackFailureReason.SERVER_STOPPED -> R.string.player_error_server_stopped
            PlaybackFailureReason.ACCESS_REFUSED -> R.string.player_error_access_refused
            PlaybackFailureReason.NOT_ON_SERVER -> R.string.player_error_not_on_server
            PlaybackFailureReason.UNSUPPORTED_FORMAT -> R.string.player_error_unsupported_format
            PlaybackFailureReason.SIGNIN_PROBLEM -> R.string.playback_signin_problem
            PlaybackFailureReason.SERVER_ERROR, PlaybackFailureReason.OTHER -> R.string.player_error_other
        }
    }
}

/** Told what the screens should show; a named interface so Java can pass a method reference. */
fun interface OnStatusChange {
    fun onChange(status: PlaybackStatus)
}

/**
 * Watches a [Player] (the screens' media controller) and tells [onChange], on the main thread,
 * when the buffering ring or an error should show or go.
 *
 * - The ring shows once the player has been loading for [PlaybackFailure.BUFFERING_DELAY_MS], so a
 *   quick seek does not flicker it. Loading is [PlayPauseRule.isLoading]: buffering with
 *   play-when-ready, or idle with an error the service will retry (the wait before each retry),
 *   so the ring does not blink between the attempts. It goes when the service gives up (it
 *   pauses the player), when an error no retry follows arrives, and when playback is back.
 * - An error shows as [PlaybackErrorGate] decides: at once for one the service cannot mend and for
 *   a network error while the device has no network; for a network error with a network, as soon
 *   as the service's automatic re-prepare (#682) has failed too, or when the player is still in
 *   error [PlaybackFailure.RECOVERY_WINDOW_MS] after the first one (the window is not restarted by
 *   later errors), so a stream the re-prepare brings back never flashes the card.
 * - The card of a network error stays up while the service retries (the error is cleared and the
 *   player buffers) and goes when playback is back or the song changes. The card of any other error
 *   goes when the error clears too. The ring may show on top of that card while the retries go on.
 */
class PlaybackStatusTracker @JvmOverloads constructor(
    private val deviceOnline: () -> Boolean,
    private val onChange: OnStatusChange,
    private val handler: Handler = Handler(Looper.getMainLooper()),
    /** The app is offline: no network, or the server already known to be unreachable. A recoverable error then shows the card at once. */
    private val appOffline: () -> Boolean = { isAppOffline() },
    /** Errors are not shown: a restored queue nobody asked to play yet (see [RestoredQueueGuard]). */
    private val errorsIgnored: () -> Boolean = { RestoredQueueGuard.isAwaitingFirstPlay() },
) {
    companion object {
        /** Whether the app is offline (OfflineMode): the device has no network, or the server is marked unreachable. */
        @JvmStatic
        fun isAppOffline(): Boolean = try {
            NetworkGraph.offlineMode.current()
        } catch (_: Exception) {
            false
        }

        /** Whether the phone has a network, for "No connection." against "The server stopped responding." */
        @JvmStatic
        fun isDeviceOnline(): Boolean = try {
            NetworkGraph.offlineMode.isDeviceConnected()
        } catch (_: Exception) {
            true
        }
    }

    private var player: Player? = null
    private val gate = PlaybackErrorGate()
    private var status = PlaybackStatus.IDLE
    private var bufferingPending = false

    /** The 10 s wait for "Still trying" is running. */
    private var stillTryingPending = false

    /** The window after the first recoverable error is running. */
    private var checkScheduled = false

    /** The first recoverable error was followed by the service's retry (error cleared or buffering). */
    private var retryStarted = false

    /** The card is for a recoverable error: it stays through the service's retry. */
    private var holdFailure = false

    private val showBuffering = Runnable {
        bufferingPending = false
        if (wantsBuffering()) emit(status.copy(buffering = true))
    }

    // Ten seconds of buffering with the song still not playing.
    private val showStillTrying = Runnable {
        stillTryingPending = false
        val p = player ?: return@Runnable
        if (wantsBuffering() && p.playbackState == Player.STATE_BUFFERING) emit(status.copy(stillTrying = true))
    }

    // The window is over: show the error if the player is still in it. A retry still buffering, or
    // an error already cleared, shows nothing here; the retry's own failure shows the card.
    private val checkFailure = Runnable {
        checkScheduled = false
        val error = player?.playerError ?: return@Runnable
        showFailure(error)
    }

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            when (playbackState) {
                Player.STATE_READY -> recovered()
                Player.STATE_BUFFERING -> if (gate.waitingForRetry) retryStarted = true
                Player.STATE_IDLE -> {
                    // The retry failed again with an error equal to the one before: the controller
                    // may not report an unchanged error, so the state change is the signal.
                    val error = player?.playerError
                    if (error != null && retryStarted) handleError(error)
                }
                // The queue finished: no error to show or wait for; the ring goes below.
                Player.STATE_ENDED -> Unit
            }
            updateBuffering()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = updateBuffering()

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) = updateBuffering()

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) recovered()
        }

        override fun onPlayerErrorChanged(error: PlaybackException?) {
            handleError(error)
            updateBuffering()
        }

        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            recovered()
            updateBuffering()
        }
    }

    /**
     * Starts watching [player] and reports what it is already doing, even when that is nothing, so
     * a screen that kept an error from before it was detached clears it.
     */
    fun attach(player: Player) {
        detach()
        this.player = player
        player.addListener(listener)
        handleError(player.playerError)
        updateBuffering()
        onChange.onChange(status)
    }

    /** Stops watching; the next [attach] starts from nothing shown. */
    fun detach() {
        player?.removeListener(listener)
        player = null
        handler.removeCallbacks(showBuffering)
        handler.removeCallbacks(checkFailure)
        handler.removeCallbacks(showStillTrying)
        bufferingPending = false
        stillTryingPending = false
        checkScheduled = false
        retryStarted = false
        holdFailure = false
        gate.reset()
        status = PlaybackStatus.IDLE
    }

    /**
     * The ring wanted: the player loads or waits for the service's retry. Not while the device has no network and the
     * player is failed: nothing is retried then (the service waits for a network), so a ring would spin for ever.
     */
    private fun wantsBuffering(): Boolean {
        val p = player ?: return false
        if (p.playbackState == Player.STATE_IDLE && p.playerError != null && !deviceOnline()) return false
        return PlayPauseRule.isLoading(p)
    }

    private fun updateBuffering() {
        if (wantsBuffering()) {
            if (!status.buffering && !bufferingPending) {
                bufferingPending = true
                handler.postDelayed(showBuffering, PlaybackFailure.BUFFERING_DELAY_MS)
            }
            if (!status.stillTrying && !stillTryingPending) {
                stillTryingPending = true
                handler.postDelayed(showStillTrying, PlaybackFailure.STILL_TRYING_MS)
            }
        } else {
            handler.removeCallbacks(showBuffering)
            handler.removeCallbacks(showStillTrying)
            bufferingPending = false
            stillTryingPending = false
            if (status.buffering || status.stillTrying) emit(status.copy(buffering = false, stillTrying = false))
        }
    }

    private fun handleError(error: PlaybackException?) {
        // A queue restored at launch that nobody asked to play yet: its failure is not the user's business.
        if (error != null && errorsIgnored()) return
        if (error == null) {
            // The service's retry clears the error before it buffers. The window of the first
            // error keeps running; the card of a recoverable error stays up meanwhile.
            if (gate.waitingForRetry) retryStarted = true
            if (status.failure != null && !holdFailure) emit(status.copy(failure = null, failureCode = null))
            return
        }
        retryStarted = false
        when (gate.onError(error.errorCode, deviceOnline(), PlaybackFailure.httpStatusOf(error), appOffline())) {
            PlaybackErrorGate.Verdict.SHOW_NOW -> {
                handler.removeCallbacks(checkFailure)
                checkScheduled = false
                showFailure(error)
            }
            PlaybackErrorGate.Verdict.CHECK_LATER -> if (!checkScheduled) {
                checkScheduled = true
                handler.postDelayed(checkFailure, PlaybackFailure.RECOVERY_WINDOW_MS)
            }
        }
    }

    private fun showFailure(error: PlaybackException) {
        holdFailure = PlaybackFailure.isRecoverable(error)
        val subsonicCode = PlaybackFailure.subsonicCodeOf(error.message, error.cause?.message)
        // The ring stays while the service still retries (the wait before the next attempt).
        emit(status.copy(buffering = status.buffering && wantsBuffering(), failure = reasonOf(error, subsonicCode), failureCode = subsonicCode))
    }

    /** Playback is back, or it moved to another song: nothing failed any more. */
    private fun recovered() {
        gate.reset()
        handler.removeCallbacks(checkFailure)
        checkScheduled = false
        retryStarted = false
        holdFailure = false
        if (status.failure != null) emit(status.copy(failure = null, failureCode = null))
    }

    private fun reasonOf(error: PlaybackException, subsonicCode: Int?): PlaybackFailureReason =
        PlaybackFailure.reasonOf(
            error.errorCode,
            PlaybackFailure.httpStatusOf(error.message, error.cause?.message),
            deviceOnline(),
            subsonicCode
        )

    private fun emit(next: PlaybackStatus) {
        if (next == status) return
        status = next
        onChange.onChange(next)
    }
}
