package com.gesaracino.cithara.ui.feedback

import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.core.network.ServerProblem
import com.gesaracino.cithara.ui.feedback.OfflineNotice.Kind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What is said, and when, for a playlist change and a like while offline. */
class OfflineNoticeTest {
    private val realSource = OfflineNotice.offlineSource
    private val realSignInSource = OfflineNotice.signInNeededSource
    private val realProblemSource = OfflineNotice.serverProblemSource

    @After
    fun restoreSource() {
        OfflineNotice.serverProblemSource = realProblemSource
        OfflineNotice.offlineSource = realSource
        OfflineNotice.signInNeededSource = realSignInSource
    }

    @Test
    fun onlineSaysNothingForAnyKind() {
        for (kind in Kind.values()) {
            assertNull("online, $kind", OfflineNotice.messageFor(offline = false, kind = kind))
        }
    }

    @Test
    fun offlineLikeAddedSaysItIsKeptOnThePhone() {
        assertEquals(R.string.offline_like_added, OfflineNotice.messageFor(offline = true, kind = Kind.LIKE_ADDED))
    }

    @Test
    fun offlineLikeRemovedSaysItIsKeptOnThePhone() {
        assertEquals(R.string.offline_like_removed, OfflineNotice.messageFor(offline = true, kind = Kind.LIKE_REMOVED))
    }

    @Test
    fun everyKindHasItsOwnTextOffline() {
        val ids = Kind.values().map { OfflineNotice.messageFor(offline = true, kind = it) }
        assertEquals(Kind.values().size, ids.toSet().size)
    }

    // The playlist block tests (blocksPlaylistChange, playlistChangeBlockedMessage, playlistFailureMessage)
    // were removed on purpose: OUX-2.09 lets playlists be created and changed offline, so nothing blocks.

    @Test
    fun likeFeedbackWaitsForLocalPersistenceAndReportsSuccessOrFailure() {
        var saved = 0
        var failed = 0
        val success = OfflineNotice.likeFeedback({ saved++ }, { failed++ })
        assertEquals(0, saved)
        OfflineNotice.reportLikeResult(success, true)
        assertEquals(1, saved)
        assertEquals(0, failed)
        val failure = OfflineNotice.likeFeedback({ saved++ }, { failed++ })
        OfflineNotice.reportLikeResult(failure, false)
        assertEquals(1, saved)
        assertEquals(1, failed)
    }

    @Test
    fun theLikeFollowUpOnlyTalksWhileOffline() {
        OfflineNotice.offlineSource = { false }
        // Online at the failure (the server refused or answered): no message, and no activity needed.
        OfflineNotice.likeChangedOffline(null as android.app.Activity?, true)
        OfflineNotice.likeChangedOffline(null as android.app.Activity?, false)
    }
    @Test fun whileSignInIsNeededALikeSaysItIsSentAfterSigningInAgain() {
        for (liked in listOf(true, false)) {
            val kind = if (liked) Kind.LIKE_ADDED else Kind.LIKE_REMOVED
            assertEquals(R.string.sign_in_needed_saved, OfflineNotice.messageFor(offline = false, kind = kind, signInNeeded = true))
            assertEquals(R.string.sign_in_needed_saved, OfflineNotice.likeSavedMessage(false, liked, signInNeeded = true))
            assertNull(OfflineNotice.likeSavedMessage(false, liked, signInNeeded = false))
        }
    }

    @Test fun offlineWinsOverSignInNeeded() {
        assertEquals(R.string.offline_like_added, OfflineNotice.messageFor(offline = true, kind = Kind.LIKE_ADDED, signInNeeded = true))
        assertEquals(R.string.offline_like_removed, OfflineNotice.likeSavedMessage(true, false, signInNeeded = true))
    }

    @Test fun aQueuedChangeSaysItWaitsForSignInOnlyWhileTheFlagIsSet() {
        assertEquals(R.string.share_update_pending, OfflineNotice.queuedMessageFor(false, R.string.share_update_pending))
        assertEquals(R.string.sign_in_needed_saved, OfflineNotice.queuedMessageFor(true, R.string.share_update_pending))
        OfflineNotice.signInNeededSource = { true }
        assertEquals(R.string.sign_in_needed_saved, OfflineNotice.queuedMessage(R.string.podcast_action_pending))
        OfflineNotice.signInNeededSource = { false }
        assertEquals(R.string.podcast_action_pending, OfflineNotice.queuedMessage(R.string.podcast_action_pending))
    }

    @Test fun theLikeFollowUpUsesTheSignInSourceAtTheMomentOfTheTap() {
        OfflineNotice.offlineSource = { false }
        OfflineNotice.signInNeededSource = { true }
        assertEquals(R.string.sign_in_needed_saved, OfflineNotice.likeSavedMessage(OfflineNotice.isOffline(), true))
    }

    @Test fun aQueuedActionTextFollowsTheStatus() {
        val s = R.string.playlist_editor_dialog_action_save_success
        val p = R.string.playlist_tracks_pending
        val g = R.string.sign_in_needed_saved
        assertEquals(s, QueuedActionText.choose(ConnectionStatus.Online, s, p, g))
        assertEquals(p, QueuedActionText.choose(ConnectionStatus.NoNetwork, s, p, g))
        assertEquals(p, QueuedActionText.choose(ConnectionStatus.Unreachable(FailureCause.CONNECT_REFUSED), s, p, g))
        assertEquals(g, QueuedActionText.choose(ConnectionStatus.SignInNeeded, s, p, g))
        assertEquals(0, QueuedActionText.choose(ConnectionStatus.Online, 0, p, g))
        OfflineNotice.offlineSource = { true }
        assertEquals(p, QueuedActionText.now(s, p))
        OfflineNotice.offlineSource = { false }
        OfflineNotice.signInNeededSource = { true }
        assertEquals(g, QueuedActionText.now(s, p))
        OfflineNotice.signInNeededSource = { false }
        assertEquals(s, QueuedActionText.now(s, p))
    }

    @Test fun aServerThatAnswersBadlyGetsThePendingTextNotTheDoneOne() {
        val s = R.string.playlist_editor_dialog_action_save_success
        val p = R.string.playlist_tracks_pending
        OfflineNotice.offlineSource = { false }
        OfflineNotice.signInNeededSource = { false }
        OfflineNotice.serverProblemSource = { ServerProblem.GatewayError(503) }
        assertEquals(p, QueuedActionText.now(s, p))
        assertEquals(ConnectionStatus.ServerProblem(ServerProblem.GatewayError(503)), QueuedActionText.currentStatus())
        OfflineNotice.serverProblemSource = { null }
        assertEquals(s, QueuedActionText.now(s, p))
    }

    @Test fun anOnlineLikeSaysNothingAndAnOfflineOneSaysItIsKept() {
        OfflineNotice.signInNeededSource = { false }
        assertNull(OfflineNotice.likeSavedMessage(offline = false, liked = true))
        assertNull(OfflineNotice.likeSavedMessage(offline = false, liked = false))
        assertEquals(R.string.offline_like_added, OfflineNotice.likeSavedMessage(true, true))
        assertEquals(R.string.offline_like_removed, OfflineNotice.likeSavedMessage(true, false))
    }

    @Test fun aLikeWhileTheServerAnswersBadlySaysItIsPendingLikeARating() {
        // COR-08: the same status as QueuedActionText.currentStatus.
        OfflineNotice.signInNeededSource = { false }
        val problem = ServerProblem.GatewayError(503)
        assertEquals(R.string.offline_like_added, OfflineNotice.likeSavedMessage(false, true, serverProblem = problem))
        assertEquals(R.string.offline_like_removed, OfflineNotice.likeSavedMessage(false, false, serverProblem = problem))
        assertNull(OfflineNotice.likeSavedMessage(false, true, serverProblem = null))
        OfflineNotice.serverProblemSource = { problem }
        assertEquals(R.string.offline_like_added, OfflineNotice.likeSavedMessage(false, true))
        // Sign-in needed still wins over a server problem.
        assertEquals(R.string.sign_in_needed_saved, OfflineNotice.likeSavedMessage(false, true, signInNeeded = true, serverProblem = problem))
    }

}
