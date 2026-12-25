package com.gesaracino.cithara.ui.feedback

import android.app.Activity
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.sync.RefreshResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.shadows.ShadowToast

/**
 * What the user reads after a pull-to-refresh that failed: the offline sentence when the app is
 * offline at that moment, else the generic one. Runs on the JVM with Robolectric (a plain activity
 * is not the main one, so [ActionFeedback] sends the text out as a toast the test can read).
 */
@RunWith(AndroidJUnit4::class)
class RefreshFeedbackTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val realSource = OfflineNotice.offlineSource
    private val realOnAnswered = RefreshFeedback.onServerAnswered

    @After
    fun restoreSource() {
        OfflineNotice.offlineSource = realSource
        RefreshFeedback.onServerAnswered = realOnAnswered
    }

    @org.junit.Before
    fun noDelivery() {
        RefreshFeedback.onServerAnswered = {}
    }

    private fun activity(): Activity = Robolectric.buildActivity(Activity::class.java).setup().get()

    @Test
    fun offlineSaysTheSavedDataIsShown() {
        assertEquals(R.string.offline_refresh, RefreshFeedback.messageFor(offline = true))
    }

    @Test
    fun onlineSaysTheRefreshFailed() {
        assertEquals(R.string.refresh_failed, RefreshFeedback.messageFor(offline = false))
    }

    @Test
    fun theTwoTextsDiffer() {
        assertNotEquals(RefreshFeedback.messageFor(true), RefreshFeedback.messageFor(false))
    }

    @Test
    fun failedWhileOfflineShowsTheOfflineSentence() {
        OfflineNotice.offlineSource = { true }

        RefreshFeedback.failed(activity())

        assertEquals(context.getString(R.string.offline_refresh), ShadowToast.getTextOfLatestToast())
        assertEquals(1, ShadowToast.shownToastCount())
    }

    @Test
    fun failedWhileOnlineShowsTheGenericSentence() {
        OfflineNotice.offlineSource = { false }

        RefreshFeedback.failed(activity())

        assertEquals(context.getString(R.string.refresh_failed), ShadowToast.getTextOfLatestToast())
        assertEquals(1, ShadowToast.shownToastCount())
    }

    @Test
    fun failedReadsTheOfflineStateWhenItIsCalledNotBefore() {
        var offline = false
        OfflineNotice.offlineSource = { offline }
        val activity = activity()

        offline = true
        RefreshFeedback.failed(activity)

        assertEquals(context.getString(R.string.offline_refresh), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun reportDoneSaysNothingAndAsksForTheDeliveryOfWaitingChanges() {
        var delivered = 0
        RefreshFeedback.onServerAnswered = { delivered++ }

        RefreshFeedback.report(activity(), RefreshResult.DONE)

        assertNull(ShadowToast.getLatestToast())
        assertEquals(1, delivered)
    }

    @Test
    fun reportOfAnAnswerWithoutAListSaysNothingAndAsksForTheDeliveryOfWaitingChanges() {
        var delivered = 0
        RefreshFeedback.onServerAnswered = { delivered++ }

        RefreshFeedback.report(activity(), RefreshResult.NO_LIST)

        assertNull(ShadowToast.getLatestToast())
        assertEquals(1, delivered)
    }

    @Test
    fun aPullThatGotNoAnswerAsksForNoDelivery() {
        var delivered = 0
        RefreshFeedback.onServerAnswered = { delivered++ }
        OfflineNotice.offlineSource = { false }

        RefreshFeedback.report(activity(), RefreshResult.OFFLINE)
        RefreshFeedback.report(activity(), RefreshResult.FAILED)
        RefreshFeedback.report(null, RefreshResult.FAILED)

        assertEquals(0, delivered)
    }

    @Test
    fun reportOfflineSaysTheOfflineSentenceWhateverTheStateIs() {
        OfflineNotice.offlineSource = { false }

        RefreshFeedback.report(activity(), RefreshResult.OFFLINE)

        assertEquals(context.getString(R.string.offline_refresh), ShadowToast.getTextOfLatestToast())
        assertEquals(1, ShadowToast.shownToastCount())
    }

    @Test
    fun reportFailedWhileOfflineSaysTheOfflineSentence() {
        OfflineNotice.offlineSource = { true }

        RefreshFeedback.report(activity(), RefreshResult.FAILED)

        assertEquals(context.getString(R.string.offline_refresh), ShadowToast.getTextOfLatestToast())
        assertEquals(1, ShadowToast.shownToastCount())
    }

    @Test
    fun reportFailedWhileOnlineSaysTheGenericSentence() {
        OfflineNotice.offlineSource = { false }

        RefreshFeedback.report(activity(), RefreshResult.FAILED)

        assertEquals(context.getString(R.string.refresh_failed), ShadowToast.getTextOfLatestToast())
        assertEquals(1, ShadowToast.shownToastCount())
    }

    @Test
    fun reportWithoutAnActivityShowsNothing() {
        RefreshFeedback.report(null, RefreshResult.FAILED)
        RefreshFeedback.report(null, RefreshResult.OFFLINE)

        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun withoutAnActivityNothingIsShown() {
        OfflineNotice.offlineSource = { true }

        RefreshFeedback.failed(null)

        assertNull(ShadowToast.getLatestToast())
    }
}
