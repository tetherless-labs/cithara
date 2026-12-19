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
 * Watches the phone's own player while the user waits for sound, prepares it again after a recoverable
 * network error (#682) and gives up when the server does not answer in time (BAT-01). The rules, the
 * budgets and the retry delays are those of [PlaybackRecoveryPolicy]; this class is the driver, with a
 * clock, a handler and the player. Every automatic re-prepare after a network error lives here, except the
 * ones the service makes itself to play the current song's own copy on the phone (P3-A-01; whitelisted in
 * `PlaybackPrepareAuditTest`). Main thread only; the service forwards the events of its ExoPlayer and nothing
 * of Cast or UPnP.
 *
 * - Every relevant event (state, playWhenReady, suppression, error, item transition) ends in [reconcile],
 *   which opens or closes the wait of the policy and its watchdog, one posted Runnable. The watchdog fires
 *   at the deadline; if the server answered meanwhile ([lastAnswerAt]) it is posted again for the new
 *   deadline, otherwise the driver gives up: it cancels the pending retry, marks the policy given up and calls
 *   [onGiveUp], which by default pauses and stops the player (stop() keeps the queue, the position and the
 *   error, and releases the loader, so a hung connection ends).
 * - The first retry is posted, never run inside the error callback, so the callback returns before the
 *   player is prepared again. Nothing depends on anyone observing the transient error: the screens and the
 *   failure notices work from the raw player and its eventual state, and a controller may never see an error
 *   that the retry clears at once.
 * - There is one pending retry at a time. It is dropped when the wait closes (a pause, READY, a give-up),
 *   when the player leaves idle for any reason, on [reset] and [release]; it does nothing when [allowed]
 *   says no (the service is gone, or the user stopped the player). With no network none is scheduled; the
 *   watchdog still runs, so a wait with no network ends at its deadline, and a network change prepares the
 *   player while the wait is open.
 * - The driver marks its own prepare. The next exit from idle that does not follow one is someone
 *   else's (the user pressing Play or Retry, a route change): the episode ends, the given-up state is cleared
 *   and the connect budget applies. After giving up, nothing prepares the player until then, not even a
 *   network change or a skip.
 */
class PlaybackRecovery @JvmOverloads constructor(
    private val handler: Handler,
    private val allowed: () -> Boolean,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val policy: PlaybackRecoveryPolicy = PlaybackRecoveryPolicy(clock),
    /** Whether the device has a network. With none, no retry is scheduled: the network-change hook retries (OUX-3.04). */
    private val hasNetwork: () -> Boolean = { true },
    /** When playback data last came from the network ([ServerAnswerMeter.lastAnswerAt]), null if it never did. */
    private val lastAnswerAt: () -> Long? = { null },
    /** What giving up does to the player. The policy is already given up when it runs. */
    private val onGiveUp: (Player) -> Unit = { it.pause(); it.stop() },
    /**
     * Called right after a wait opens; [connecting] is true when it is a first connection (the connect budget),
     * false when playback was interrupted (the reconnect budget). The service uses it to end a start it knows
     * cannot work (offline, nothing on the phone) without waiting for the deadline.
     */
    private val onWaitOpened: (player: Player, connecting: Boolean) -> Unit = { _, _ -> },
) {
    companion object {
        private const val TAG = "PlaybackRecovery"
    }

    private var released = false

    /** The player is idle (it failed or was stopped); an exit from idle is then the next state change. */
    private var idle = false

    /** Set just before our own prepare(), consumed by the exit from idle it causes. */
    private var ownPrepare = false

    /** The player is idle with a failure being mended (a recoverable error, or a skip made during a wait). */
    private var mendingIdle = false

    /** The id of the song the player is on, to tell another song from the same one replaced in place. */
    private var lastMediaId: String? = null

    private var pendingPlayer: Player? = null

    /** The pending retry needs the player's error to still be there (not after a skip). */
    private var pendingRequiresError = true

    private var watchPlayer: Player? = null

    /**
     * The last error found the device with no network, or a retry came due without one, so nothing is
     * scheduled: the next network change prepares the player while the wait is open.
     */
    private var parkedForNetwork = false

    /** The wait ended because the server did not answer in time. Always for connectivity. */
    val givenUpForConnectivity: Boolean get() = policy.givenUp

    private val retryRunnable = Runnable {
        val player = pendingPlayer ?: return@Runnable
        pendingPlayer = null
        if (released || !allowed() || !policy.waiting) return@Runnable
        if (!hasNetwork()) {
            // The network went while the retry waited: the network-change hook retries.
            parkedForNetwork = true
            return@Runnable
        }
        prepare(player, pendingRequiresError)
    }

    private val watchdogRunnable: Runnable = Runnable {
        val player = watchPlayer ?: return@Runnable
        if (released || !policy.waiting) return@Runnable
        val remaining = policy.deadline(lastAnswerAt()) - clock()
        if (remaining > 0) {
            // The server answered inside the window, which moved the deadline.
            handler.postDelayed(watchdogRunnable, remaining)
            return@Runnable
        }
        Log.w(TAG, "Giving up: the server did not answer within ${policy.budget} ms")
        giveUp(player)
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
        lastMediaId = player.currentMediaItem?.mediaId
        parkedForNetwork = false
        if (!PlaybackFailure.isRecoverable(errorCode, httpStatus)) {
            // Not ours to mend: the wait and the episode are over.
            mendingIdle = false
            policy.reset()
            cancelWatchdog()
            return
        }
        mendingIdle = true
        reconcile(player)
        if (!policy.waiting) return
        if (!hasNetwork()) {
            // A retry without a network cannot work and costs a wake-up: wait for the network-change hook.
            Log.d(TAG, "No network: no retry scheduled")
            parkedForNetwork = true
            return
        }
        when (val verdict = policy.nextRetry()) {
            Verdict.RetryNow -> schedule(player, 0L)
            is Verdict.RetryAfter -> schedule(player, verdict.delayMs)
            Verdict.Stay -> Unit
        }
    }

    fun onPlaybackStateChanged(player: Player, state: Int) {
        if (released) return
        // The song the player is on, so that a later transition to the same id is not taken for another song.
        if (lastMediaId == null) lastMediaId = player.currentMediaItem?.mediaId
        if (state == Player.STATE_IDLE) {
            idle = true
            reconcile(player)
            return
        }
        mendingIdle = false
        if (idle) {
            idle = false
            cancelPending()
            if (ownPrepare) {
                ownPrepare = false
            } else {
                policy.onPreparedByOthers()
                parkedForNetwork = false
            }
        }
        if (state == Player.STATE_READY) {
            policy.onReady()
            cancelWatchdog()
        }
        reconcile(player)
    }

    fun onPlayWhenReadyChanged(player: Player) = reconcile(player)

    fun onPlaybackSuppressionReasonChanged(player: Player) = reconcile(player)

    /**
     * Another song started ([mediaId] is the new item's id, null when the queue was cleared). A skip
     * on an idle player does not prepare it, so a skip during a wait prepares the next song at once,
     * with a new episode and the connect budget. After giving up nothing is prepared.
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
        if (!changed) return
        val waiting = policy.waiting
        cancelPending()
        policy.onItemChanged()
        if (waiting) {
            policy.closeWait()
            cancelWatchdog()
        }
        if (waiting && mediaId != null && !policy.givenUp && wantsPlayback(player) &&
            player.playbackState == Player.STATE_IDLE
        ) {
            // The skip may already have cleared the player's error; it is idle and wants playing.
            mendingIdle = true
            reconcile(player)
            schedule(player, 0L, requiresError = false)
            return
        }
        reconcile(player)
    }

    /**
     * The network changed (or the address was rechecked): a failed player is prepared at once instead
     * of waiting, but only while a wait is open and has not given up.
     */
    fun onNetworkChanged(player: Player) {
        if (released || policy.givenUp || !policy.waiting || !allowed()) return
        if (player.playbackState != Player.STATE_IDLE || player.playerError == null) return
        parkedForNetwork = false
        cancelPending()
        prepare(player, requireError = true)
    }

    /** The player is replaced: forget everything about the old one. */
    fun reset() {
        cancelPending()
        cancelWatchdog()
        policy.reset()
        idle = false
        ownPrepare = false
        mendingIdle = false
        lastMediaId = null
        parkedForNetwork = false
    }

    /** The service is going: nothing runs after this. */
    fun release() {
        reset()
        released = true
    }

    private fun wantsPlayback(player: Player) =
        player.playWhenReady &&
            player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
            allowed()

    /** Opens or closes the wait from the player's current state. */
    private fun reconcile(player: Player) {
        if (released) return
        val state = player.playbackState
        val soundMissing = state == Player.STATE_BUFFERING ||
            (state == Player.STATE_IDLE && (mendingIdle || player.playerError?.let { PlaybackFailure.isRecoverable(it) } == true))
        val shouldWait = soundMissing && !policy.givenUp && wantsPlayback(player)
        if (shouldWait) {
            if (policy.waiting) return
            policy.openWait()
            watchPlayer = player
            handler.removeCallbacks(watchdogRunnable)
            val delay = policy.deadline(lastAnswerAt()) - clock()
            handler.postDelayed(watchdogRunnable, maxOf(delay, 0L))
            onWaitOpened(player, policy.budget == PlaybackRecoveryPolicy.CONNECT_BUDGET_MS)
        } else if (policy.waiting) {
            policy.closeWait()
            cancelPending()
            cancelWatchdog()
        }
    }

    /**
     * Ends the wait now as the watchdog does at the deadline: the retry and the watchdog are cancelled, the policy
     * is given up and [onGiveUp] runs. For a start the service knows cannot work. Ignored once released or given up.
     */
    fun giveUpNow(player: Player) {
        if (released || policy.givenUp) return
        giveUp(player)
    }

    private fun giveUp(player: Player) {
        cancelPending()
        cancelWatchdog()
        policy.giveUp()
        mendingIdle = false
        onGiveUp(player)
    }

    private fun schedule(player: Player, delayMs: Long, requiresError: Boolean = true) {
        pendingPlayer = player
        pendingRequiresError = requiresError
        if (delayMs <= 0L) handler.post(retryRunnable) else handler.postDelayed(retryRunnable, delayMs)
    }

    private fun cancelPending() {
        handler.removeCallbacks(retryRunnable)
        pendingPlayer = null
    }

    private fun cancelWatchdog() {
        handler.removeCallbacks(watchdogRunnable)
        watchPlayer = null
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
