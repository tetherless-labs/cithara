package com.gesaracino.cithara.ui.queue

import com.gesaracino.cithara.R
import com.gesaracino.cithara.repository.ActionResult
import com.gesaracino.cithara.ui.feedback.LegacyActionMessages
import org.junit.Assert.assertEquals
import org.junit.Test

/** OUX-2.03: what "Load queue" says when there is no queue to load. Pure JVM. */
class LoadQueueMessageTest {
    @Test
    fun offlineSaysTheQueueCannotBeLoadedOffline() {
        assertEquals(R.string.player_queue_load_offline, LegacyActionMessages.loadQueueTextFor(ActionResult.FAILED, offline = true))
    }

    @Test
    fun aFailureWhileOnlineSaysItCouldNotBeLoaded() {
        assertEquals(R.string.player_queue_load_failed, LegacyActionMessages.loadQueueTextFor(ActionResult.FAILED, offline = false))
    }

    @Test
    fun noSavedQueueIsSaidOnlyForARealEmptyAnswer() {
        assertEquals(R.string.player_queue_no_saved_queue, LegacyActionMessages.loadQueueTextFor(ActionResult.EMPTY, offline = false))
        assertEquals(R.string.player_queue_no_saved_queue, LegacyActionMessages.loadQueueTextFor(ActionResult.EMPTY, offline = true))
    }

    @Test
    fun aQueueThatLoadedHasNothingToSay() {
        assertEquals(0, LegacyActionMessages.loadQueueTextFor(ActionResult.DONE, offline = false))
    }
}
