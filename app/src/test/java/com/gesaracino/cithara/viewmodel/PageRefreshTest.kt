package com.gesaracino.cithara.viewmodel

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.SyncOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The outcome mapping and the extras feed shared by the album and the artist page. */
class PageRefreshTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    // ---- the outcome

    @Test
    fun successAndSkippedAreNeverAnnounced() {
        assertFalse(PageRefresh.isAnnouncedFailure(SyncOutcome.Success))
        for (reason in listOf("fresh", "cooldown", "network-only", "no-session", "no-server", "server-gone", "cancelled")) {
            assertFalse(reason, PageRefresh.isAnnouncedFailure(SyncOutcome.Skipped(reason)))
        }
    }

    @Test
    fun everyFailureIsAnnouncedExceptTheServerSayingTheItemIsGone() {
        val announced = listOf(
            RemoteError.Network, RemoteError.NotNetworkFresh, RemoteError.Http(500), RemoteError.Http(404),
            RemoteError.Subsonic(40), RemoteError.Subsonic(50), RemoteError.Subsonic(null), RemoteError.Malformed,
        )
        for (error in announced) assertTrue(error.code, PageRefresh.isAnnouncedFailure(SyncOutcome.Failed(error)))

        assertFalse(PageRefresh.isAnnouncedFailure(SyncOutcome.Failed(RemoteError.Subsonic(70))))
    }

    // ---- the feed

    @Test
    fun theFirstAnswerReplacesTheValueOfTheTargetAndTheObserverGoesAway() {
        val fresh = MutableLiveData<String>()
        val target = MutableLiveData("old")

        PageRefresh.forwardAnswer(fresh, target) { true }
        assertTrue(fresh.hasObservers())
        fresh.value = "new"

        assertEquals("new", target.value)
        assertFalse("nothing is left on the request's LiveData", fresh.hasObservers())
    }

    @Test
    fun aRequestThatNeverAnswersLeavesTheTargetAsItIs() {
        val fresh = MutableLiveData<String>()
        val target = MutableLiveData("old")

        PageRefresh.forwardAnswer(fresh, target) { true }

        assertEquals("old", target.value)
    }

    @Test
    fun theNullAValueStartingLiveDataHoldsIsNotAnAnswer() {
        val fresh = MutableLiveData<String>(null)
        val target = MutableLiveData("old")

        PageRefresh.forwardAnswer(fresh, target) { true }
        assertEquals("old", target.value)

        fresh.value = "new"
        assertEquals("new", target.value)
    }

    @Test
    fun anAnswerForAPageThatIsGoneIsDropped() {
        val fresh = MutableLiveData<String>()
        val target = MutableLiveData<String>()
        var shown = true

        PageRefresh.forwardAnswer(fresh, target) { shown }
        shown = false
        fresh.value = "late"

        assertNull(target.value)
        assertFalse(fresh.hasObservers())
    }
}
