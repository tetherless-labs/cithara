package com.gesaracino.cithara.ui.rating

import com.gesaracino.cithara.library.rating.RatingState
import org.junit.Assert.assertEquals
import org.junit.Test

class RatingPresentationTest {
    @Test fun noRowShowsNoStarsAndNoLabel() {
        assertEquals(RatingDisplay(0, false), RatingPresentation.resolve(null, null))
    }

    @Test fun noRowShowsTheItemsOwnValueNeverPending() {
        assertEquals(RatingDisplay(4, false), RatingPresentation.resolve(null, 4))
    }

    @Test fun aRowIgnoresTheFallback() {
        assertEquals(RatingDisplay(5, true), RatingPresentation.resolve(
            RatingState(desired = 5, confirmed = 2, state = "pending", revision = "rev-1"), 1))
        assertEquals(RatingDisplay(2, false), RatingPresentation.resolve(
            RatingState(desired = 5, confirmed = 2, state = "refused", revision = "rev-2"), 1))
        assertEquals(RatingDisplay(0, false), RatingPresentation.resolve(
            RatingState(desired = 5, confirmed = null, state = "refused", revision = "rev-3"), 4))
        assertEquals(RatingDisplay(3, false), RatingPresentation.resolve(
            RatingState(desired = 3, confirmed = 3, state = RatingState.CONFIRMED, revision = "rev-4"), 1))
    }

    @Test fun aPendingRatingShowsItsDesiredStarsAndTheLabel() {
        val restored = RatingState(desired = 5, confirmed = 2, state = "pending", revision = "rev-1")

        assertEquals(RatingDisplay(5, true), RatingPresentation.resolve(restored, null))
    }
}
