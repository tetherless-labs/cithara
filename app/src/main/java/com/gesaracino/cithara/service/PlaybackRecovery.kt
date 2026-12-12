package com.gesaracino.cithara.service

import android.os.Handler
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.gesaracino.cithara.util.PlaybackFailure
import com.gesaracino.cithara.util.PlaybackRecoveryPolicy
import com.gesaracino.cithara.util.PlaybackRecoveryPolicy.Verdict

/**
 * Prepares the phone's own player again after a recoverable network error (#682), within the budget
 * of [PlaybackRecoveryPolicy], and gives up by pausing the player when the budget is spent (BAT-01).
 * Every automatic re-prepare after a network error lives here, except the two offline ones the service makes itself
 * (OUX-3.04, P3-A-01): moving on to a song that plays from the phone, and playing the phone's copy of the current
 * song after a stored re-map (both whitelisted in `PlaybackPrepareAuditTest`). Main thread only; the service forwards
 * the events of its ExoPlayer and nothing of Cast or UPnP.
 *
 * - The first retry is posted, never run inside the error callback: prepare() clears the error at
 *   once, so the session would publish the already prepared state and the screens would never see
 *   the first failure (they could not tell the retry from a first try, and waited a whole window
 *   for the second). Posted, the session sends the error first, then the retry's own states.
 * - There is one pending retry at a time. It is dropped when playback is paused, when the player
 *   leaves idle for any reason, on [reset] and [release]; it does nothing when [allowed] says no
 *   (the service is gone, or the user stopped the player).
 * - The driver marks its own prepare. The next exit from idle that does not follow one is someone
 *   else's (the user pressing Play or Retry, a route change): the episode ends and the budget is
 *   fresh. After giving up, nothing prepares the player until then, not even a network change.
 */
class PlaybackRecovery @JvmOverloads constructor(
    private val handler: Handler,
    private val allowed: () -> Boolean,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val policy: PlaybackRecoveryPolicy = PlaybackRecoveryPolicy(clock),
    /** Whether the device has a network. With none, no retry is scheduled: the network-change hook retries (OUX-3.04). */
    private val hasNetwork: () -> Boolean = { true },
) {
    companion object {
        private const val TAG = "PlaybackRecovery"

        /** A network change prepares a failed player only while its error is younger than this. */
        const val RESTART_AFTER_ERROR_WINDOW_MS = 60_000L
    }

    private var released = false

    /** The player is idle (it failed or was stopped); an exit from idle is then the next state change. */
    private var idle = false

    /** Set just before our own prepare(), consumed by the exit from idle it causes. */
    private var ownPrepare = false

    /** When the last error arrived, for the network-change window. */
    private var lastErrorAt: Long? = null

    /** The id of the song the player is on, to tell another song from the same one replaced in place. */
    private var lastMediaId: String? = null

    private var pendingPlayer: Player? = null

    /** The pending retry was waited for: the policy is asked again when it comes due. */
    private var pendingAsksPolicy = false

    /** The pending retry needs the player's error to still be there (not after a skip). */
    private var pendingRequiresError = true

    /**
     * The last error found the device with no network, so nothing was scheduled: the next network change
     * prepares the player whatever the age of its error (the wait for a network has no budget, it costs nothing).
     */
    private var parkedForNetwork = false

    private val retryRunnable = Runnable {
        val player = pendingPlayer ?: return@Runnable
        pendingPlayer = null
        if (released || !allowed()) return@Runnable
        if (!pendingAsksPolicy) {
            prepare(player, pendingRequiresError)
            return@Runnable
        }
        if (!hasNetwork()) {
            // The network went while the retry waited: the network-change hook retries.
            parkedForNetwork = true
            return@Runnable
        }
        when (policy.onRetryDue(player.playWhenReady)) {
            Verdict.RetryNow -> prepare(player, requireError = true)
            Verdict.GiveUp -> {
                Log.w(TAG, "Giving up: the retry came due after the budget")
                player.pause()
            }
            else -> Unit
        }
    }

    /** The player failed with [error]; its HTTP status tells a 503 (worth a retry) from a 404 (not). */
    fun onPlayerError(player: Player, error: PlaybackException) =
        onPlayerError(player, error.errorCode, PlaybackFailure.httpStatusOf(error))

    @JvmOverloads
    fun onPlayerError(player: Player, errorCode: Int, httpStatus: Int? = null) {
        if (released) return
        idle = true
        ownPrepare = false
        cancelPending()
        lastErrorAt = clock()
        lastMediaId = player.currentMediaItem?.mediaId
        parkedForNetwork = false
        if (!PlaybackFailure.isRecoverable(errorCode, httpStatus)) {
            // Not ours to mend: the episode is over. A network change may still try within the window.
            policy.reset()
            return
        }
        if (!hasNetwork()) {
            // A retry without a network cannot work and costs a wake-up: wait for the network-change hook.
            Log.d(TAG, "No network: no retry scheduled")
            parkedForNetwork = true
            return
        }
        when (val verdict = policy.onError(player.playWhenReady)) {
            Verdict.RetryNow -> schedule(player, 0L, asksPolicy = false)
            is Verdict.RetryAfter -> schedule(player, verdict.delayMs, asksPolicy = true)
            Verdict.GiveUp -> {
                Log.w(TAG, "Giving up: the server did not answer within the retry budget")
                // Posted like the first retry; the policy already refuses every prepare meanwhile.
                handler.post { if (!released && policy.givenUp) player.pause() }
            }
            Verdict.Stay -> Unit
        }
    }

    fun onPlaybackStateChanged(player: Player, state: Int) {
        if (released) return
        if (state == Player.STATE_IDLE) {
            idle = true
            return
        }
        if (state == Player.STATE_READY) policy.onReady()
        if (!idle) return
        idle = false
        cancelPending()
        if (ownPrepare) {
            ownPrepare = false
        } else {
            policy.onLeftIdleByOthers()
            lastErrorAt = null
            parkedForNetwork = false
        }
    }

    fun onPlayWhenReadyChanged(playWhenReady: Boolean) {
        if (!playWhenReady) cancelPending()
    }

    /**
     * Another song started ([mediaId] is the new item's id, null when the queue was cleared). A skip
     * on an idle player does not prepare it, so a skip during a wait prepares the next song at once,
     * with a fresh budget. After giving up nothing changes.
     *
     * The player also reports a transition when the current item is replaced in place with the same
     * id (a radio title from the stream, the Android Auto start index, a heart from the notification).
     * That is the same song: it must neither renew the budget (a radio stream that plays a few
     * seconds, gets a title and drops would loop for ever) nor retry at once.
     */
    fun onMediaItemTransition(player: Player, mediaId: String?) {
        if (released) return
        val changed = mediaId != lastMediaId
        lastMediaId = mediaId
        if (!changed || policy.givenUp) return
        val waiting = pendingPlayer != null
        cancelPending()
        policy.onItemChanged()
        if (waiting && mediaId != null) {
            // The skip may already have cleared the player's error; it is idle and wants playing.
            schedule(player, 0L, asksPolicy = false, requiresError = false)
        }
    }

    /**
     * The network changed (or the address was rechecked): a failed player with a young error is
     * prepared at once instead of waiting. Never after giving up.
     */
    fun onNetworkChanged(player: Player) {
        if (released || policy.givenUp || !allowed()) return
        if (player.playbackState != Player.STATE_IDLE || player.playerError == null) return
        val failedAt = lastErrorAt ?: return
        if (!parkedForNetwork && clock() - failedAt >= RESTART_AFTER_ERROR_WINDOW_MS) {
            Log.d(TAG, "Player error is too old to restart")
            return
        }
        parkedForNetwork = false
        cancelPending()
        prepare(player, requireError = true)
    }

    /** The player is replaced: forget everything about the old one. */
    fun reset() {
        cancelPending()
        policy.reset()
        idle = false
        ownPrepare = false
        lastErrorAt = null
        lastMediaId = null
        parkedForNetwork = false
    }

    /** The service is going: nothing runs after this. */
    fun release() {
        reset()
        released = true
    }

    private fun schedule(player: Player, delayMs: Long, asksPolicy: Boolean, requiresError: Boolean = true) {
        pendingPlayer = player
        pendingAsksPolicy = asksPolicy
        pendingRequiresError = requiresError
        if (delayMs <= 0L) handler.post(retryRunnable) else handler.postDelayed(retryRunnable, delayMs)
    }

    private fun cancelPending() {
        handler.removeCallbacks(retryRunnable)
        pendingPlayer = null
    }

    /** The single place where the service prepares a failed player by itself. */
    private fun prepare(player: Player, requireError: Boolean) {
        if (released || !allowed() || policy.givenUp) return
        if (player.playbackState != Player.STATE_IDLE) return
        if (requireError && player.playerError == null) return
        ownPrepare = true
        player.prepare()
    }
}
