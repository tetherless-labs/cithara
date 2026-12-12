package com.gesaracino.cithara.util

/**
 * Decides how often the service may prepare the phone's player again after a recoverable network
 * error (#682), so that a server that never answers cannot keep the player, its wake lock and its
 * Wi-Fi lock busy for ever (BAT-01). No Android in here, so the rules can be tested; the clock is
 * injected and must count time asleep (the service passes `SystemClock.elapsedRealtime`).
 *
 * An **episode** starts at the first error and has a budget: at most [MAX_RETRIES] retries, waiting
 * [RETRY_DELAYS_MS] (0, 5 s, 15 s, 30 s) before each, and no retry may start later than [BUDGET_MS]
 * after the episode's first error. When the budget is spent the verdict is [Verdict.GiveUp] and the
 * policy stays [givenUp] until the player leaves idle because of someone else
 * ([onLeftIdleByOthers]).
 *
 * Two timelines, the first error at 0 s (a retry starts at the moment the error arrives, plus its wait):
 * - A server that times out, each attempt failing 35 s after it starts: retries start at 0, 40 and
 *   90 s; the error at 125 s finds the next retry would start at 155 s, past 150 s, and gives up.
 * - A server that refuses, each attempt failing 3 s after it starts: retries start at 0, 8, 26 and
 *   59 s; the error at 62 s finds all four retries used and gives up.
 *
 * A new episode (fresh budget) starts when none is open, when the previous one ended (gave up, or
 * the player left idle because of someone else), when another media item started ([onItemChanged]),
 * and when playback had been ready for [HELD_MS] before the error. A stream that is ready and fails
 * again within [HELD_MS] stays in its episode, so one that plays a few seconds and stalls cannot loop
 * for ever.
 *
 * A player that is not meant to play (`playWhenReady` false) gets the one immediate retry of its
 * episode and then [Verdict.Stay]: it is never given up, so a network change shortly after the error
 * may still prepare it.
 */
class PlaybackRecoveryPolicy(private val clock: () -> Long) {

    companion object {
        /** The wait before the first, second, third and fourth retry of an episode. */
        val RETRY_DELAYS_MS: List<Long> = listOf(0L, 5_000L, 15_000L, 30_000L)

        /** Retries per episode. */
        val MAX_RETRIES: Int = RETRY_DELAYS_MS.size

        /** No retry starts later than this after the first error of its episode. */
        const val BUDGET_MS = 150_000L

        /** Playback that was ready this long before an error earns a fresh episode. */
        const val HELD_MS = 60_000L
    }

    sealed interface Verdict {
        /** Prepare the player now (the service posts it, never inside the error callback). */
        data object RetryNow : Verdict

        /** Prepare the player after [delayMs]; ask again with [onRetryDue] when it comes due. */
        data class RetryAfter(val delayMs: Long) : Verdict

        /** The budget is spent: pause the player and prepare nothing more until someone else does. */
        data object GiveUp : Verdict

        /** Do nothing. */
        data object Stay : Verdict
    }

    private var episodeStartedAt: Long? = null
    private var retries = 0
    private var readySince: Long? = null

    /** The budget of the current episode is spent; nothing prepares until the player leaves idle. */
    var givenUp: Boolean = false
        private set

    /** The player failed with a recoverable error while it [playWhenReady] or not. */
    fun onError(playWhenReady: Boolean): Verdict {
        val now = clock()
        val held = readySince?.let { now - it >= HELD_MS } == true
        readySince = null
        val start = episodeStartedAt
        if (start == null || givenUp || held) {
            episodeStartedAt = now
            retries = 0
            givenUp = false
        }

        if (!playWhenReady) {
            if (retries > 0) return Verdict.Stay
            retries++
            return Verdict.RetryNow
        }

        if (retries >= MAX_RETRIES) return giveUp()
        val delay = RETRY_DELAYS_MS[retries]
        if (now + delay - (episodeStartedAt ?: now) > BUDGET_MS) return giveUp()
        retries++
        return if (delay == 0L) Verdict.RetryNow else Verdict.RetryAfter(delay)
    }

    /**
     * A retry that was waiting has come due. The phone may have slept through the wait, so the
     * budget is checked again: past it, give up instead of preparing.
     */
    fun onRetryDue(playWhenReady: Boolean): Verdict {
        val start = episodeStartedAt ?: return Verdict.Stay
        if (givenUp || !playWhenReady) return Verdict.Stay
        if (clock() - start > BUDGET_MS) return giveUp()
        return Verdict.RetryNow
    }

    /** The player reached READY. */
    fun onReady() {
        if (readySince == null) readySince = clock()
    }

    /**
     * Another media item started. Ends the episode, unless it already gave up: then the player stays
     * paused and given up until it leaves idle ([onLeftIdleByOthers]).
     */
    fun onItemChanged() {
        if (givenUp) return
        endEpisode()
    }

    /** The player left idle for a reason of its own (the user, a route change): a fresh start. */
    fun onLeftIdleByOthers() {
        givenUp = false
        endEpisode()
    }

    fun reset() {
        givenUp = false
        endEpisode()
    }

    private fun giveUp(): Verdict {
        givenUp = true
        return Verdict.GiveUp
    }

    private fun endEpisode() {
        episodeStartedAt = null
        retries = 0
        readySince = null
    }
}
