package com.gesaracino.cithara.service

import com.gesaracino.cithara.core.network.ConnectionStatus

/**
 * What the player does when a song fails to play while the app is offline (OUX-3.04): move on to the next song that
 * can play without the server, or stop and say so. Pure, so the rules are tested without a player.
 *
 * It applies only offline. Online, a failure is the recovery's business (a transient error never skips a song).
 *
 * Which song failed is not always the current one: ExoPlayer raises the error of the next item's preparation while the
 * current item is still playing (its last moments). So the failing item is taken to be the current one when it is not
 * playable offline, and the next one when the current one is playable and the next is not.
 *
 * Skipping is bounded: at most one pass over the queue per episode ([skipsSoFar] counts the songs skipped since
 * something last played), so a queue of unplayable songs cannot turn into a runaway.
 */
object OfflineAutoAdvance {

    sealed interface Decision {
        /** Not for this rule: follow the normal recovery. */
        data object Recover : Decision

        /** Seek to [index] and play on; [skipped] songs were passed over. */
        data class SkipTo(val index: Int, val skipped: Int) : Decision

        /** Nothing left that plays offline, or the episode's limit is reached: pause and say so. */
        data object GiveUp : Decision
    }

    /** What the failure becomes in the service (COR-40). */
    enum class Action {
        /** Hand the error to the bounded recovery (its retries, its card, resuming by itself). */
        RECOVER,

        /** Seek to the chosen song and play on. */
        SKIP,

        /** Pause once and say that nothing plays offline; no retry until the person plays again. */
        PAUSE_WITH_NOTICE,
    }

    /**
     * What to do with [decision] given [status]. Giving up pauses only when the device has no network: with a network
     * and a server that does not answer (unreachable, or answering badly) the bounded recovery keeps trying and resumes
     * by itself when the server is back, so a short interruption of a single-song queue does not end in a pause.
     * Skipping to a song on the phone stays right whatever the cause.
     */
    @JvmStatic
    fun actionFor(decision: Decision, status: ConnectionStatus): Action = when (decision) {
        Decision.Recover -> Action.RECOVER
        is Decision.SkipTo -> Action.SKIP
        Decision.GiveUp -> if (status == ConnectionStatus.NoNetwork) Action.PAUSE_WITH_NOTICE else Action.RECOVER
    }

    /**
     * The text of the pause notice. Under repeat-one nothing but the current song is ever tried, so a give-up always
     * means that this song cannot play: saying "the next songs" would be false when later songs are on the phone.
     */
    @JvmStatic
    fun stopNoticeFor(repeatOne: Boolean): Int =
        if (repeatOne) com.gesaracino.cithara.R.string.playback_stopped_offline_this_song
        else com.gesaracino.cithara.R.string.playback_stopped_offline

    /**
     * Whether the failing current song should be re-mapped to its copy on the phone before anything else (P3-A-01):
     * it is stored on the phone but queued with another address ([hasProposal]), and it was not tried yet in this
     * episode ([alreadyTried]), so one re-map cannot loop.
     */
    @JvmStatic
    fun shouldRemapCurrent(hasProposal: Boolean, alreadyTried: Boolean): Boolean = hasProposal && !alreadyTried

    /**
     * [playable] holds, for each queue position, whether the song plays with no server; [currentIndex] is the failing
     * player's current position. [nextOf] gives the position the player moves to after a position, in the player's own
     * order (`Timeline.getNextWindowIndex` with its repeat and shuffle modes), or a negative number for none; it
     * returns the same position under repeat-one. By default the order of the list.
     */
    @JvmStatic
    @JvmOverloads
    fun decide(
        offline: Boolean,
        currentIndex: Int,
        playable: List<Boolean>,
        skipsSoFar: Int,
        nextOf: (Int) -> Int = { if (it + 1 < playable.size) it + 1 else -1 },
    ): Decision {
        if (!offline || currentIndex !in playable.indices) return Decision.Recover
        val currentPlayable = playable[currentIndex]
        val first = nextOf(currentIndex)
        val hasSuccessor = first in playable.indices && first != currentIndex
        // The current song plays and what follows it does too (or nothing follows): this error is not about skipping.
        if (currentPlayable && (!hasSuccessor || playable[first])) return Decision.Recover
        if (skipsSoFar >= playable.size) return Decision.GiveUp

        // The failing song is the current one, or the next one when the current plays; walk on from it, at most once
        // around the queue.
        val failing = if (currentPlayable) first else currentIndex
        var passed = 1
        var candidate = nextOf(failing)
        repeat(playable.size) {
            if (candidate !in playable.indices || candidate == failing) return Decision.GiveUp
            if (playable[candidate]) return Decision.SkipTo(candidate, passed)
            passed++
            candidate = nextOf(candidate)
        }
        return Decision.GiveUp
    }
}
