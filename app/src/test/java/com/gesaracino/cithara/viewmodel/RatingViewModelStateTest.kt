package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.feedback.OfflineNotice
import com.gesaracino.cithara.library.rating.RatingItemType
import com.gesaracino.cithara.library.rating.RatingState
import com.gesaracino.cithara.library.rating.RatingSubmission
import com.gesaracino.cithara.library.rating.RatingTarget
import com.gesaracino.cithara.ui.rating.RatingDisplay
import com.gesaracino.cithara.ui.rating.RatingPresentation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.function.Consumer
import androidx.test.ext.junit.runners.AndroidJUnit4

@RunWith(AndroidJUnit4::class)
class RatingViewModelStateTest {
    @get:Rule val instant = InstantTaskExecutorRule()

    private class Submission : RatingSubmission {
        var target = RatingTarget("server-a", 7)
        val sources = mutableMapOf<Triple<RatingTarget, RatingItemType, String>, MutableLiveData<RatingState?>>()
        val routed = mutableListOf<RatingTarget?>()
        var deferred: Consumer<Boolean>? = null
        var defer = false
        override fun captureTarget() = target
        override fun observe(target: RatingTarget, type: RatingItemType, id: String): LiveData<RatingState?> =
            sources.getOrPut(Triple(target, type, id)) { MutableLiveData(null) }
        override fun submit(type: RatingItemType, id: String, rating: Int, result: Consumer<Boolean>) = result.accept(true)
        override fun submit(target: RatingTarget?, type: RatingItemType, id: String, rating: Int, result: Consumer<Boolean>) {
            routed += target
            if (defer) deferred = result else result.accept(true)
        }
    }

    private fun model(submission: Submission) = RatingViewModel(
        ApplicationProvider.getApplicationContext<Application>(), submission,
    )

    private fun source(s: Submission, id: String = "song") =
        s.sources.getOrPut(Triple(s.target, RatingItemType.SONG, id)) { MutableLiveData(null) }

    @Test fun aConfirmedRowShowsItsStarsWithNoNetworkInvolved() {
        val submitter = Submission()
        source(submitter).value = RatingState(0, 4, RatingState.CONFIRMED, "rev-0")
        val states = mutableListOf<RatingState?>()
        model(submitter).observeRating(submitter.target, RatingItemType.SONG, "song").observeForever { states += it }

        assertEquals(RatingDisplay(4, false), RatingPresentation.resolve(states.last(), null))
    }

    @Test fun noRowShowsNoStars() {
        val submitter = Submission()
        val states = mutableListOf<RatingState?>()
        model(submitter).observeRating(submitter.target, RatingItemType.SONG, "song").observeForever { states += it }

        assertEquals(RatingDisplay(0, false), RatingPresentation.resolve(states.lastOrNull(), null))
    }

    @Test fun aPendingRowShowsThePendingStarsAndTheLabel() {
        val submitter = Submission()
        source(submitter).value = RatingState(5, 2, "pending", "rev-1")
        val states = mutableListOf<RatingState?>()
        model(submitter).observeRating(submitter.target, RatingItemType.SONG, "song").observeForever { states += it }

        assertEquals(RatingDisplay(5, true), RatingPresentation.resolve(states.last(), null))
    }

    @Test fun aRefusedRowShowsTheConfirmedStarsAndQueuesNoMessageAsTheActivityReportsIt() {
        val submitter = Submission()
        val model = model(submitter)
        val dialog = mutableListOf<RatingState?>()
        val player = mutableListOf<RatingState?>()
        model.observeRating(submitter.target, RatingItemType.SONG, "song").observeForever { dialog += it }
        model.observeRating(submitter.target, RatingItemType.SONG, "song").observeForever { player += it }

        source(submitter).value = RatingState(5, 2, "refused", "rev-2")

        assertEquals(RatingDisplay(2, false), RatingPresentation.resolve(dialog.last(), null))
        assertEquals(RatingDisplay(2, false), RatingPresentation.resolve(player.last(), null))
        // The refusal is reported once, naming the item, by the activity (RatingRefusalPromptTest), not by the screens.
        assertEquals(0, model.takeFailureMessage())

        source(submitter).value = RatingState(5, 2, "refused", "rev-2")
        source(submitter).value = RatingState(3, 2, "refused", "rev-3")
        assertEquals(0, model.takeFailureMessage())
    }

    @Test fun aRatingForAnOldServerGenerationIsNotSubmitted() {
        val submitter = Submission()
        val model = model(submitter)
        val old = submitter.target
        submitter.target = RatingTarget("server-a", 8)
        var saved: Boolean? = null

        model.rate(old, RatingItemType.SONG, "song", 5) { saved = it }

        assertEquals(false, saved)
        assertEquals(emptyList<RatingTarget?>(), submitter.routed)
    }

    @Test fun aScreenObservationRoutesTheEditToItsCapturedTarget() {
        val submitter = Submission()
        val model = model(submitter)
        val target = submitter.target

        model.rate(target, RatingItemType.SONG, "song", 5, null)

        assertEquals(listOf(target), submitter.routed)
    }

    @Test fun acknowledgementDoesNotReportRefusal() {
        val submitter = Submission()
        val model = model(submitter)
        val states = mutableListOf<RatingState?>()
        model.observeRating(submitter.target, RatingItemType.SONG, "song").observeForever { states += it }
        source(submitter).value = RatingState(0, 0, RatingState.CONFIRMED, "ack")

        assertEquals(RatingDisplay(0, false), RatingPresentation.resolve(states.last(), null))
        assertEquals(0, model.takeFailureMessage())
    }

    @Test fun anObservationWithoutATargetEmitsNothing() {
        val submitter = Submission()
        val states = mutableListOf<RatingState?>()
        model(submitter).observeRating(null, RatingItemType.SONG, "song").observeForever { states += it }
        assertNull(states.lastOrNull())
        assertFalse(states.isNotEmpty())
    }

    @Test fun offlineRatingFeedbackWaitsForDurableSave() {
        val submitter = Submission().apply { defer = true }
        val model = model(submitter)
        OfflineNotice.offlineSource = { true }
        try {
            model.rate(submitter.target, RatingItemType.SONG, "song", 3, null)
            assertEquals(0, model.takeFailureMessage())
            submitter.deferred!!.accept(true)
            assertEquals(R.string.rating_offline_saved, model.takeFailureMessage())
            assertEquals(0, model.takeFailureMessage())
            model.rate(submitter.target, RatingItemType.SONG, "song", 3, null)
            submitter.deferred!!.accept(false)
            assertEquals(R.string.rating_save_failure, model.takeFailureMessage())
            assertEquals(0, model.takeFailureMessage())
        } finally {
            OfflineNotice.offlineSource = { com.gesaracino.cithara.core.network.NetworkGraph.offlineMode.current() }
        }
    }
}
