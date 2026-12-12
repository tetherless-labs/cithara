package com.gesaracino.cithara.service

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** OUX-3.02: which items of the live queue are replaced, and when the current one may be. */
class QueueRemapPlanTest {
    private fun proposal(index: Int, stored: Boolean = true, old: String? = "http://s/stream?id=$index", new: String? = "http://s/download?id=$index") =
        RemapProposal(index, "id$index", old, new, stored)

    @Test
    fun theCurrentItemIsNeverReplacedWhilePlaying() {
        val mayChange = QueueRemapPlan.currentMayChange(isPlaying = true, playbackState = Player.STATE_READY, hasError = false)

        assertFalse(mayChange)
        val chosen = QueueRemapPlan.select(listOf(proposal(0), proposal(1), proposal(2)), currentIndex = 1, currentMayChange = mayChange)
        assertEquals(listOf(0, 2), chosen.map { it.index })
    }

    @Test
    fun theCurrentItemIsReplacedWhenThePlayerIsIdle() {
        val mayChange = QueueRemapPlan.currentMayChange(isPlaying = false, playbackState = Player.STATE_IDLE, hasError = false)

        assertTrue(mayChange)
        assertEquals(listOf(0, 1), QueueRemapPlan.select(listOf(proposal(0), proposal(1)), currentIndex = 1, currentMayChange = mayChange).map { it.index })
    }

    @Test
    fun theCurrentItemIsReplacedWhenThePlayerFailed() {
        assertTrue(QueueRemapPlan.currentMayChange(isPlaying = false, playbackState = Player.STATE_BUFFERING, hasError = true))
    }

    @Test
    fun aPausedOrBufferingPlayerWithoutAnErrorKeepsItsCurrentItem() {
        assertFalse(QueueRemapPlan.currentMayChange(isPlaying = false, playbackState = Player.STATE_READY, hasError = false))
        assertFalse(QueueRemapPlan.currentMayChange(isPlaying = false, playbackState = Player.STATE_BUFFERING, hasError = false))
        assertFalse(QueueRemapPlan.currentMayChange(isPlaying = false, playbackState = Player.STATE_ENDED, hasError = false))
    }

    @Test
    fun onlyChangedItemsAreTouched() {
        val proposals = listOf(
            proposal(0, old = "http://s/download?id=0", new = "http://s/download?id=0"), // already resolved
            proposal(1),
            proposal(2, new = null), // nothing to map to
            proposal(3),
        )

        assertEquals(listOf(1, 3), QueueRemapPlan.select(proposals, currentIndex = 9, currentMayChange = false).map { it.index })
    }

    @Test
    fun aSongNotStoredOnThePhoneIsLeftAlone() {
        val proposals = listOf(proposal(0, stored = false), proposal(1))

        assertEquals(listOf(1), QueueRemapPlan.select(proposals, currentIndex = 9, currentMayChange = false).map { it.index })
    }

    @Test
    fun theResultFollowsTheQueueOrder() {
        val chosen = QueueRemapPlan.select(listOf(proposal(4), proposal(1), proposal(3)), currentIndex = 0, currentMayChange = false)

        assertEquals(listOf(1, 3, 4), chosen.map { it.index })
    }

    @Test
    fun nothingToDoGivesAnEmptyList() {
        assertTrue(QueueRemapPlan.select(emptyList(), currentIndex = 0, currentMayChange = true).isEmpty())
    }
}
