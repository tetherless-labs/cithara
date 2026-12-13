package com.gesaracino.cithara.service

/**
 * When the current song plays from its own copy on the phone instead of the address it was queued with. Pure, so the
 * rules are tested without a player. The song is never replaced by another one.
 *
 * A song stored on the phone (a completed download or a folder file) can be queued with its stream address, whose
 * cache key never matches the copy (P3-A-01). When it cannot be reached, its copy is played, once per episode.
 */
object StoredCopyFallback {

    /** What a start that is known to be offline does with the current song. */
    enum class StartOutcome {
        /** The song is stored on the phone under another address: play that copy. */
        PLAY_STORED_COPY,

        /** The song plays with no server as it is (or its copy was already tried): let the player load it. */
        LET_IT_LOAD,

        /** Nothing on the phone plays this song: fail now, without waiting for a connection. */
        GIVE_UP,
    }

    /**
     * Whether the current song should be re-mapped to its copy on the phone: it is stored there but queued with
     * another address ([hasProposal]), and it was not tried yet in this episode ([alreadyTried]), so one re-map
     * cannot loop.
     */
    @JvmStatic
    fun shouldPlayStoredCopy(hasProposal: Boolean, alreadyTried: Boolean): Boolean = hasProposal && !alreadyTried

    /**
     * What a play request does when the app is known offline ([offline]) and the current song would have to be
     * streamed. [playable] says it plays with no server as queued; [hasProposal] that its copy on the phone has
     * another address; [alreadyTried] that the copy was already played in this episode. Online it is never the
     * start's business.
     */
    @JvmStatic
    fun startOutcome(offline: Boolean, playable: Boolean, hasProposal: Boolean, alreadyTried: Boolean): StartOutcome = when {
        !offline -> StartOutcome.LET_IT_LOAD
        shouldPlayStoredCopy(hasProposal, alreadyTried) -> StartOutcome.PLAY_STORED_COPY
        playable -> StartOutcome.LET_IT_LOAD
        else -> StartOutcome.GIVE_UP
    }
}
