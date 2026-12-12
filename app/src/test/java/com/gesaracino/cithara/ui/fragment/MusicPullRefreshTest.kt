package com.gesaracino.cithara.ui.fragment

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.MutableLiveData
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.core.network.ManualRefresh
import com.gesaracino.cithara.library.sync.RefreshResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/**
 * What the spinner of the Music tab's pull does and says, with a paused main looper and its fake
 * clock: the hide never later than HIDE_DELAY after onRefresh (3 s after the release), one message per
 * pull, and nothing from an older pull.
 */
@RunWith(AndroidJUnit4::class)
class MusicPullRefreshTest {
    private class Started(val waitMillis: Long, val onForcing: Runnable, val onResult: Consumer<RefreshResult>)

    /** Time from onRefresh to the start of the hide of a capped pull. */
    private val hideDelay = MusicPullRefresh.CAP_MILLIS - MusicPullRefresh.HIDE_MILLIS -
        MusicPullRefresh.SETTLE_MILLIS - MusicPullRefresh.FRAME_MARGIN_MILLIS

    private val offline = MutableLiveData(false)
    private var probesFirst = false
    private val started = mutableListOf<Started>()
    private val hides = mutableListOf<Long>()
    private val reports = mutableListOf<RefreshResult>()
    private val looper = shadowOf(Looper.getMainLooper())

    private val pull = MusicPullRefresh(
        Handler(Looper.getMainLooper()),
        { SystemClock.uptimeMillis() },
        offline,
        { probesFirst },
        { waitMillis, onForcing, onResult -> started += Started(waitMillis, onForcing, onResult) },
        { hides += SystemClock.uptimeMillis() },
        { reports += it },
    )

    private fun advance(millis: Long) = looper.idleFor(millis, TimeUnit.MILLISECONDS)

    private fun setOffline(value: Boolean) {
        offline.value = value
        looper.idle()
    }

    // AC-1
    @Test
    fun anOnlinePullThatGoesOfflineHidesTheSpinnerAtOnceAndSaysItOnce() {
        pull.onRefresh()
        advance(20_000)
        assertTrue(hides.isEmpty())

        val at = SystemClock.uptimeMillis()
        setOffline(true)

        assertEquals(listOf(at), hides)
        assertEquals(listOf(RefreshResult.OFFLINE), reports)

        // The outstanding requests finish later: nothing more happens.
        started.single().onResult.accept(RefreshResult.FAILED)
        assertEquals(1, hides.size)
        assertEquals(listOf(RefreshResult.OFFLINE), reports)
    }

    @Test
    fun aLateDoneAfterTheOfflineMessageDoesNotDeliverAnything() {
        pull.onRefresh()
        setOffline(true)
        started.single().onResult.accept(RefreshResult.DONE)

        assertEquals(listOf(RefreshResult.OFFLINE), reports)
    }

    // AC-2
    @Test
    fun anOnlinePullKeepsTheSpinnerUntilItsResultWithNoCap() {
        pull.onRefresh()
        assertEquals(ManualRefresh.PROBE_GRACE_MILLIS, started.single().waitMillis)

        advance(60_000)
        assertTrue(hides.isEmpty())
        assertTrue(reports.isEmpty())

        started.single().onResult.accept(RefreshResult.DONE)
        assertEquals(1, hides.size)
        assertEquals(listOf(RefreshResult.DONE), reports)
    }

    @Test
    fun anOnlinePullThatFailsGivesOneMessage() {
        pull.onRefresh()
        started.single().onResult.accept(RefreshResult.FAILED)
        started.single().onResult.accept(RefreshResult.FAILED)

        assertEquals(1, hides.size)
        assertEquals(listOf(RefreshResult.FAILED), reports)
    }

    // AC-3
    @Test
    fun anUnreachablePullWithTheProbePendingHidesTheSpinnerByTheDeadlineAndSaysOfflineOnce() {
        probesFirst = true
        offline.value = true
        val start = SystemClock.uptimeMillis()
        pull.onRefresh()
        assertEquals(hideDelay, started.single().waitMillis)

        // ManualRefresh would answer offline at that very moment too.
        advance(hideDelay - 1)
        assertTrue(hides.isEmpty())
        advance(1)
        assertEquals(listOf(start + hideDelay), hides)
        assertEquals(listOf(RefreshResult.OFFLINE), reports)

        started.single().onResult.accept(RefreshResult.OFFLINE)
        assertEquals(1, hides.size)
        assertEquals(listOf(RefreshResult.OFFLINE), reports)
    }

    @Test
    fun theOfflineAnswerArrivingBeforeTheTimerStillGivesOneMessageAndOneHide() {
        probesFirst = true
        offline.value = true
        pull.onRefresh()
        advance(hideDelay)
        started.single().onResult.accept(RefreshResult.OFFLINE)

        assertEquals(1, hides.size)
        assertEquals(listOf(RefreshResult.OFFLINE), reports)
    }

    // AC-4
    @Test
    fun anUnreachablePullWhoseProbeAnswersKeepsRefreshingAndHidesAtTheDeadlineWithoutAMessage() {
        probesFirst = true
        offline.value = true
        val start = SystemClock.uptimeMillis()
        pull.onRefresh()

        advance(500)
        started.single().onForcing.run()
        setOffline(false)
        advance(hideDelay - 500)

        assertEquals(listOf(start + hideDelay), hides)
        assertTrue(reports.isEmpty())

        advance(10_000)
        started.single().onResult.accept(RefreshResult.DONE)
        assertEquals(1, hides.size)
        assertEquals(listOf(RefreshResult.DONE), reports)
    }

    @Test
    fun aFailedResultAfterTheDeadlineIsReportedOnce() {
        probesFirst = true
        offline.value = true
        pull.onRefresh()
        started.single().onForcing.run()
        setOffline(false)
        advance(hideDelay)

        started.single().onResult.accept(RefreshResult.FAILED)
        assertEquals(listOf(RefreshResult.FAILED), reports)
    }

    @Test
    fun aPullThatEndsBeforeTheDeadlineLeavesNoTimerBehind() {
        probesFirst = true
        offline.value = true
        pull.onRefresh()
        started.single().onForcing.run()
        setOffline(false)
        started.single().onResult.accept(RefreshResult.DONE)

        advance(10_000)
        assertEquals(1, hides.size)
        assertEquals(listOf(RefreshResult.DONE), reports)
    }

    // AC-5
    @Test
    fun anUnreachablePullWhoseProbeFailsEarlyAnswersAtOnceWithOneMessage() {
        probesFirst = true
        offline.value = true
        pull.onRefresh()
        advance(300)

        val at = SystemClock.uptimeMillis()
        started.single().onResult.accept(RefreshResult.OFFLINE)

        assertEquals(listOf(at), hides)
        assertEquals(listOf(RefreshResult.OFFLINE), reports)
        advance(10_000)
        assertEquals(1, hides.size)
        assertEquals(1, reports.size)
    }

    // AC-6
    @Test
    fun aPullWithoutANetworkAnswersOfflineAtOnceWithNoTimer() {
        offline.value = true
        pull.onRefresh()
        assertEquals(ManualRefresh.PROBE_GRACE_MILLIS, started.single().waitMillis)
        started.single().onResult.accept(RefreshResult.OFFLINE)

        assertEquals(1, hides.size)
        assertEquals(listOf(RefreshResult.OFFLINE), reports)
        advance(10_000)
        assertEquals(1, hides.size)
        assertEquals(1, reports.size)
    }

    // AC-7
    @Test
    fun anOlderPullsResultNeverTouchesANewerPull() {
        pull.onRefresh()
        started[0].onResult.accept(RefreshResult.DONE)
        hides.clear()
        reports.clear()

        pull.onRefresh()
        started[0].onResult.accept(RefreshResult.FAILED)

        assertTrue(hides.isEmpty())
        assertTrue(reports.isEmpty())

        started[1].onResult.accept(RefreshResult.DONE)
        assertEquals(1, hides.size)
        assertEquals(listOf(RefreshResult.DONE), reports)
    }

    @Test
    fun anOlderPullsTimerNeverTouchesANewerPull() {
        probesFirst = true
        offline.value = true
        pull.onRefresh()
        started[0].onForcing.run()
        setOffline(false)
        advance(1_000)
        // The first pull ends; the user pulls again before its old timer would have fired.
        started[0].onResult.accept(RefreshResult.DONE)
        hides.clear()
        reports.clear()
        probesFirst = false
        pull.onRefresh()

        advance(5_000)
        assertTrue(hides.isEmpty())
        assertTrue(reports.isEmpty())
    }

    @Test
    fun anOlderPullsOfflineTransitionNeverTouchesANewerPull() {
        pull.onRefresh()
        started[0].onResult.accept(RefreshResult.DONE)
        pull.onRefresh()
        hides.clear()
        reports.clear()

        setOffline(true)
        // The new pull is the one that watches: it speaks once, the old one is silent.
        assertEquals(1, hides.size)
        assertEquals(listOf(RefreshResult.OFFLINE), reports)
        started[0].onResult.accept(RefreshResult.FAILED)
        started[1].onResult.accept(RefreshResult.FAILED)
        assertEquals(1, reports.size)
    }

    // R4, destroyed view
    @Test
    fun aDestroyedViewIsNeverTouchedButTheResultStillSpeaksOnce() {
        pull.onRefresh()
        pull.onViewDestroyed()

        setOffline(true)
        advance(10_000)
        assertTrue(hides.isEmpty())
        assertTrue(reports.isEmpty())

        started.single().onResult.accept(RefreshResult.FAILED)
        started.single().onResult.accept(RefreshResult.FAILED)
        assertTrue(hides.isEmpty())
        assertEquals(listOf(RefreshResult.FAILED), reports)
    }

    @Test
    fun aDestroyedViewReleasesTheTimer() {
        probesFirst = true
        offline.value = true
        pull.onRefresh()
        pull.onViewDestroyed()

        advance(10_000)
        assertTrue(hides.isEmpty())
        assertTrue(reports.isEmpty())
        assertFalse(offline.hasObservers())
    }
}
