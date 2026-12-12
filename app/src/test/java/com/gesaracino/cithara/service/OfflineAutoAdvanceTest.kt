package com.gesaracino.cithara.service

import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.core.network.ServerProblem
import com.gesaracino.cithara.service.OfflineAutoAdvance.Decision
import org.junit.Assert.assertEquals
import org.junit.Test

/** OUX-3.04: which song the player moves to when one cannot play offline, and when it stops. */
class OfflineAutoAdvanceTest {

    private fun decide(current: Int, vararg playable: Boolean, offline: Boolean = true, skips: Int = 0) =
        OfflineAutoAdvance.decide(offline, current, playable.toList(), skips)

    @Test
    fun online_isNeverSkipped() {
        assertEquals(Decision.Recover, decide(1, true, false, true, offline = false))
        assertEquals(Decision.Recover, decide(0, false, false, offline = false))
    }

    @Test
    fun anUnplayableCurrentSong_movesToTheNextPlayableOne() {
        // [D1, R1, D2], R1 failed.
        assertEquals(Decision.SkipTo(2, 1), decide(1, true, false, true))
        // Several in a row are passed over in one decision.
        assertEquals(Decision.SkipTo(3, 2), decide(1, true, false, false, true))
    }

    @Test
    fun aPlayableCurrentSongWhoseNextOneCannotPlay_skipsTheFailingNextOnes() {
        // [D, R, D2]: the error is R's, raised while D is still playing.
        assertEquals(Decision.SkipTo(2, 1), decide(0, true, false, true))
    }

    @Test
    fun noPlayableSongLeft_givesUp() {
        assertEquals(Decision.GiveUp, decide(1, true, false, false))
        // [D, R]: D plays, the next cannot.
        assertEquals(Decision.GiveUp, decide(0, true, false))
        assertEquals(Decision.GiveUp, decide(0, false))
    }

    @Test
    fun aPlayableCurrentSongWithAPlayableNextOne_isNotForTheSkip() {
        assertEquals(Decision.Recover, decide(0, true, true))
        // The last song, playable.
        assertEquals(Decision.Recover, decide(1, false, true))
    }

    @Test
    fun theEpisodeBudgetIsTheQueueLength() {
        assertEquals(Decision.SkipTo(2, 1), decide(1, true, false, true, skips = 2))
        assertEquals(Decision.GiveUp, decide(1, true, false, true, skips = 3))
    }

    /** The player's order as a map: position -> the position after it (-1 for none). */
    private fun order(vararg next: Int): (Int) -> Int = { next[it] }

    private fun decideIn(order: (Int) -> Int, current: Int, vararg playable: Boolean, skips: Int = 0) =
        OfflineAutoAdvance.decide(true, current, playable.toList(), skips, order)

    @Test
    fun shuffle_followsThePlayersOrder() {
        // Queue [R0, D1, R2, D3], shuffle order D3, R2, D1, R0: positions 3 -> 2 -> 1 -> 0.
        val shuffled = order(-1, 0, 1, 2)
        // D3 plays and R2's preparation fails: D1 is next in the shuffle order, not "nothing after 3".
        assertEquals(Decision.SkipTo(1, 1), decideIn(shuffled, 3, false, true, false, true))
        // R2 itself failed (current): D1 again, not D3.
        assertEquals(Decision.SkipTo(1, 1), decideIn(shuffled, 2, false, true, false, true))
        // Nothing playable left after D1 in the shuffle order: stop, not a retry.
        assertEquals(Decision.GiveUp, decideIn(shuffled, 1, false, true, false, true))
        assertEquals(Decision.GiveUp, decideIn(shuffled, 0, false, true, false, true))
    }

    @Test
    fun repeatAll_wrapsAround() {
        val wrap = order(1, 2, 3, 0)
        // [D0, R1, R2, R3]: D0 plays, R1 fails; everything after is remote, the walk wraps back to D0.
        assertEquals(Decision.SkipTo(0, 3), decideIn(wrap, 0, true, false, false, false))
        // [R0, D1, D2, D3]: D3 plays, the wrapped-around R0 fails: D1 is next.
        assertEquals(Decision.SkipTo(1, 1), decideIn(wrap, 3, false, true, true, true))
        // [R0, R1]: nothing plays at all.
        assertEquals(Decision.GiveUp, decideIn(order(1, 0), 0, false, false))
    }

    @Test
    fun repeatAll_aPlayableLastSongWithAPlayableWrap_isNotForTheSkip() {
        assertEquals(Decision.Recover, decideIn(order(1, 0), 1, true, true))
    }

    @Test
    fun repeatOne_anUnplayableCurrentSongGivesUp() {
        val same = order(0, 1, 2)
        assertEquals(Decision.GiveUp, decideIn(same, 1, true, false, true))
        // A playable current song repeating is the recovery's business.
        assertEquals(Decision.Recover, decideIn(same, 1, false, true, false))
    }

    @Test
    fun repeatOne_theStopNoticeIsAboutThisSong_otherwiseAboutTheNextSongs() {
        assertEquals(com.gesaracino.cithara.R.string.playback_stopped_offline_this_song, OfflineAutoAdvance.stopNoticeFor(true))
        assertEquals(com.gesaracino.cithara.R.string.playback_stopped_offline, OfflineAutoAdvance.stopNoticeFor(false))
    }

    @Test
    fun noSuccessorInThePlayersOrder_givesUp() {
        // The player has no next (repeat off, last in the shuffle order) and the current song cannot play.
        assertEquals(Decision.GiveUp, decideIn(order(-1, 0), 0, false, true))
    }

    @Test
    fun givingUpPausesOnlyWithoutANetwork() {
        val unreachable = ConnectionStatus.Unreachable(FailureCause.CONNECT_TIMEOUT)
        assertEquals(OfflineAutoAdvance.Action.PAUSE_WITH_NOTICE, OfflineAutoAdvance.actionFor(Decision.GiveUp, ConnectionStatus.NoNetwork))
        assertEquals(OfflineAutoAdvance.Action.RECOVER, OfflineAutoAdvance.actionFor(Decision.GiveUp, unreachable))
        assertEquals(OfflineAutoAdvance.Action.RECOVER, OfflineAutoAdvance.actionFor(Decision.GiveUp, ConnectionStatus.ServerProblem(ServerProblem.GatewayError(503))))
        assertEquals(OfflineAutoAdvance.Action.RECOVER, OfflineAutoAdvance.actionFor(Decision.GiveUp, ConnectionStatus.Online))
    }

    @Test
    fun skippingAndRecoveringAreTheSameWhateverTheStatus() {
        val unreachable = ConnectionStatus.Unreachable(FailureCause.CONNECT_TIMEOUT)
        for (status in listOf(ConnectionStatus.NoNetwork, unreachable)) {
            assertEquals(OfflineAutoAdvance.Action.SKIP, OfflineAutoAdvance.actionFor(Decision.SkipTo(2, 1), status))
            assertEquals(OfflineAutoAdvance.Action.RECOVER, OfflineAutoAdvance.actionFor(Decision.Recover, status))
        }
    }

    @Test
    fun theCurrentSongIsReMappedOncePerEpisode() {
        assertEquals(true, OfflineAutoAdvance.shouldRemapCurrent(hasProposal = true, alreadyTried = false))
        assertEquals(false, OfflineAutoAdvance.shouldRemapCurrent(hasProposal = true, alreadyTried = true))
        assertEquals(false, OfflineAutoAdvance.shouldRemapCurrent(hasProposal = false, alreadyTried = false))
    }

    @Test
    fun aPositionOutsideTheQueue_isLeftToTheRecovery() {
        assertEquals(Decision.Recover, decide(5, true, false))
        assertEquals(Decision.Recover, decide(-1, true, false))
    }
}
