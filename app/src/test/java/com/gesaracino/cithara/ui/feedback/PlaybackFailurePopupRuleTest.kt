package com.gesaracino.cithara.ui.feedback

import com.gesaracino.cithara.service.PlaybackFailureNotice
import com.gesaracino.cithara.ui.feedback.PlaybackFailurePopupRule.Step
import com.gesaracino.cithara.util.PlaybackFailureReason
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackFailurePopupRuleTest {
    private val seen = mutableSetOf<Long>()
    private val rule = PlaybackFailurePopupRule { seen.add(it) }

    private fun notice(id: Long) = PlaybackFailureNotice(id, "song", PlaybackFailureReason.NO_CONNECTION, null)

    @Test
    fun aNewNoticeIsShown() {
        assertEquals(Step.Show(notice(1)), rule.onNotice(notice(1), remoteSession = false))
    }

    @Test
    fun theSameNoticeIsNotShownTwice() {
        rule.onNotice(notice(1), false)
        assertEquals(Step.Nothing, rule.onNotice(notice(1), false))
    }

    @Test
    fun aNoticeAnotherScreenAlreadyShowedIsNotShownAgain() {
        seen.add(1)
        assertEquals(Step.Nothing, rule.onNotice(notice(1), false))
    }

    @Test
    fun theBarGoesWhenTheNoticeIsWithdrawn() {
        rule.onNotice(notice(1), false)
        assertEquals(Step.Dismiss, rule.onNotice(null, false))
        assertEquals(Step.Nothing, rule.onNotice(null, false))
    }

    @Test
    fun nothingIsDismissedWhenNothingWasShown() {
        assertEquals(Step.Nothing, rule.onNotice(null, false))
    }

    @Test
    fun aNewerNoticeReplacesTheBarOfTheOlderOne() {
        rule.onNotice(notice(1), false)
        assertEquals(Step.Show(notice(2)), rule.onNotice(notice(2), false))
        assertEquals(Step.Dismiss, rule.onNotice(null, false))
    }

    @Test
    fun aRemoteSessionShowsNothingAndConsumesTheNotice() {
        assertEquals(Step.Nothing, rule.onNotice(notice(1), remoteSession = true))
        // Back on the phone's player, the stale notice is not told.
        assertEquals(Step.Nothing, rule.onNotice(notice(1), remoteSession = false))
    }

    @Test
    fun aRemoteSessionTakesAwayTheBarOfAnOlderNotice() {
        rule.onNotice(notice(1), false)
        assertEquals(Step.Dismiss, rule.onNotice(notice(2), remoteSession = true))
    }

    @Test
    fun aRotationDoesNotRepeatTheBar() {
        rule.onNotice(notice(1), false)
        val recreated = PlaybackFailurePopupRule { seen.add(it) }
        assertEquals(Step.Nothing, recreated.onNotice(notice(1), false))
    }
}
