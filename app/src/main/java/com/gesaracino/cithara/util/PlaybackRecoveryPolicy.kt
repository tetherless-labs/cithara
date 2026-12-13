package com.gesaracino.cithara.util

/**
 * Decides how long the service lets the phone's player wait for the server, and how often it may
 * prepare the player again after a recoverable network error (#682), so that a server that never
 * answers cannot keep the player, its wake lock and its Wi-Fi lock busy for ever (BAT-01). No Android
 * in here, so the rules can be tested; the clock is injected and must count time asleep (the service
 * passes `SystemClock.elapsedRealtime`).
 *
 * A **wait** is open while the user wants playback and sound is not coming: `playWhenReady` is true,
 * playback is not suppressed, and the player is buffering, or idle after a recoverable error. The
 * driver ([com.gesaracino.cithara.service.PlaybackRecovery]) opens and closes it ([openWait],
 * [closeWait]) on every relevant event; READY, a pause, a suppression and a non-recoverable error close it.
 *
 * - The **budget** of a wait is fixed when it opens: [CONNECT_BUDGET_MS] (8 s) when the current item has
 *   not reached READY since it became current, or since the user's last prepare from idle; the item is
 *   being *connected*. [RECONNECT_BUDGET_MS] (12 s) when it has: playback was interrupted and is being
 *   *reconnected*.
 * - The **deadline** is the later of the start of the wait and the last answer of the server, plus the
 *   budget ([deadline]). "Answer" means a network transfer of playback data started or delivered bytes
 *   (`ServerAnswerMeter`), so a slow stream that keeps delivering data moves the deadline for ever and is
 *   never failed. When the deadline passes unanswered the driver gives up ([giveUp]): it pauses and stops
 *   the player (position and queue kept), and nothing prepares it again until someone else does
 *   (the user's Play or Retry, even when the network comes back).
 * - Retries inside a wait wait [RETRY_DELAYS_MS] (0, 1 s, 2 s, 4 s, 4 s), at most [MAX_RETRIES]
 *   ([nextRetry]). Once they are spent nothing more is prepared: the player waits for the deadline.
 *   A retry that would start after the deadline is not refused here: the watchdog decides when to give up.
 * - The retry count belongs to an **episode**. READY closes a wait but not the episode: a new wait that
 *   starts within [HELD_MS] of the READY keeps the count (with a fresh deadline and the reconnect budget),
 *   so a stream that plays a few seconds and drops cannot loop for ever. After [HELD_MS] of READY the next
 *   wait starts a fresh episode. Another media item ([onItemChanged]), and a prepare by someone else
 *   ([onPreparedByOthers], the user's Play or Retry) also end it; the latter clears the given-up state and
 *   counts as a new start (connect budget).
 *
 * A player that is not meant to play (`playWhenReady` false) has no wait and no retry at all.
 *
 * Two timelines, a wait that opens at 0 s on an item that never played (deadline 8 s):
 * - A server that refuses each attempt after 1 s: retries start at 1 s (the first error, no wait), 3 s
 *   and 6 s; no answer ever arrives, so the watchdog gives up at 8 s.
 * - A server that accepts the connection and sends bytes now and then: each answer moves the deadline to
 *   8 s after it, so the wait goes on as long as data keeps coming and ends 8 s after the last of it.
 */
class PlaybackRecoveryPolicy(private val clock: () -> Long) {

    companion object {
        /** The wait before the first, second, third, fourth and fifth retry of an episode. */
        val RETRY_DELAYS_MS: List<Long> = listOf(0L, 1_000L, 2_000L, 4_000L, 4_000L)

        /** Retries per episode. */
        val MAX_RETRIES: Int = RETRY_DELAYS_MS.size

        /** The server may stay silent this long while an item that never played is connecting. */
        const val CONNECT_BUDGET_MS = 8_000L

        /** The server may stay silent this long while an item that played is reconnecting. */
        const val RECONNECT_BUDGET_MS = 12_000L

        /** Playback that was ready this long before a wait earns a fresh episode. */
        const val HELD_MS = 60_000L
    }

    sealed interface Verdict {
        /** Prepare the player now (the service posts it, never inside the error callback). */
        data object RetryNow : Verdict

        /** Prepare the player after [delayMs]. */
        data class RetryAfter(val delayMs: Long) : Verdict

        /** The retries of the episode are spent: wait for the deadline. */
        data object Stay : Verdict
    }

    private var waitStartedAt = 0L
    private var budgetMs = CONNECT_BUDGET_MS
    private var retries = 0
    private var reachedReady = false
    private var readySince: Long? = null

    /** A wait is open. */
    var waiting: Boolean = false
        private set

    /**
     * The server did not answer in time; nothing prepares until someone else prepares the player
     * ([onPreparedByOthers]) or [reset]. The give-up is always for connectivity.
     */
    var givenUp: Boolean = false
        private set

    /** The budget of the open wait (or of the last one). */
    val budget: Long get() = budgetMs

    /** Opens a wait, unless one is open: fixes its start, its budget and the episode it belongs to. */
    fun openWait() {
        if (waiting) return
        val now = clock()
        if (readySince?.let { now - it >= HELD_MS } == true) retries = 0
        readySince = null
        budgetMs = if (reachedReady) RECONNECT_BUDGET_MS else CONNECT_BUDGET_MS
        waitStartedAt = now
        waiting = true
    }

    /** Closes the wait without giving up (paused, suppressed, stopped, ready, a non-recoverable error). */
    fun closeWait() {
        waiting = false
    }

    /** When the open wait ends unless the server answers: the later of its start and [lastAnswerAt], plus the budget. */
    fun deadline(lastAnswerAt: Long?): Long = maxOf(waitStartedAt, lastAnswerAt ?: Long.MIN_VALUE) + budgetMs

    /** The retry to make after a recoverable error inside an open wait. Counts it. */
    fun nextRetry(): Verdict {
        if (retries >= MAX_RETRIES) return Verdict.Stay
        val delay = RETRY_DELAYS_MS[retries]
        retries++
        return if (delay == 0L) Verdict.RetryNow else Verdict.RetryAfter(delay)
    }

    /** The player reached READY: the item is connected, the wait is over, the episode goes on. */
    fun onReady() {
        reachedReady = true
        if (readySince == null) readySince = clock()
        waiting = false
    }

    /** Another media item started: a new episode with the connect budget. A given-up state stays. */
    fun onItemChanged() {
        retries = 0
        reachedReady = false
        readySince = null
    }

    /** Someone else prepared the player (the user's Play or Retry, a route change): a fresh start. */
    fun onPreparedByOthers() {
        givenUp = false
        onItemChanged()
    }

    /** The server did not answer in time: the wait ends and nothing prepares until [onPreparedByOthers]. */
    fun giveUp() {
        givenUp = true
        waiting = false
    }

    fun reset() {
        givenUp = false
        waiting = false
        onItemChanged()
    }
}
