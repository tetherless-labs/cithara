package com.gesaracino.cithara.ui.feedback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A refusal message is announced once per revision for the session, not on every visit to its screen. */
class ShownRefusalsTest {
    @Test
    fun aRevisionIsAnnouncedOnceAndANewRevisionAgain() {
        val shown = ShownRefusals()
        assertTrue(shown.firstTime("rev-1", "refused"))
        assertFalse("the same refusal on the next visit", shown.firstTime("rev-1", "refused"))
        assertFalse(shown.firstTime("rev-1", "refused"))
        assertTrue("a new tap makes a new revision", shown.firstTime("rev-2", "refused"))
    }

    @Test
    fun theSameRevisionMovingToAnotherStateIsAnnouncedForThatState() {
        val shown = ShownRefusals()
        assertTrue(shown.firstTime("rev-1", "auth"))
        assertTrue(shown.firstTime("rev-1", "refused"))
        assertFalse(shown.firstTime("rev-1", "auth"))
    }

    @Test
    fun theViewModelKeepsOneSetForTheSession() {
        val viewModel = RefusalMessagesViewModel()
        assertSame(viewModel.shown, viewModel.shown)
        assertTrue(viewModel.shown.firstTime("rev-1", "refused"))
        assertFalse("a screen rebuilt later asks the same holder", viewModel.shown.firstTime("rev-1", "refused"))
    }
}
