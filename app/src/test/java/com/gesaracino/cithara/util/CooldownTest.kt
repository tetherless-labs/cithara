package com.gesaracino.cithara.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CooldownTest {

    private var now = 1_000L
    private val cooldown = Cooldown(60_000L) { now }

    @Test
    fun isDueBeforeTheFirstMark() {
        assertTrue(cooldown.isDue())
    }

    @Test
    fun isNotDueRightAfterAMark() {
        cooldown.mark()
        assertFalse(cooldown.isDue())
    }

    @Test
    fun isNotDueJustBeforeThePeriodEnds() {
        cooldown.mark()
        now += 59_999L
        assertFalse(cooldown.isDue())
    }

    @Test
    fun isDueWhenThePeriodHasPassed() {
        cooldown.mark()
        now += 60_000L
        assertTrue(cooldown.isDue())
    }

    @Test
    fun aNewMarkStartsANewPeriod() {
        cooldown.mark()
        now += 70_000L
        cooldown.mark()
        now += 30_000L
        assertFalse(cooldown.isDue())
    }

    @Test
    fun resetMakesItDueAgain() {
        cooldown.mark()
        cooldown.reset()
        assertTrue(cooldown.isDue())
    }

    @Test
    fun aMarkAtClockZeroStillCountsAsMarked() {
        now = 0L
        cooldown.mark()
        assertFalse(cooldown.isDue())
        now = 60_000L
        assertTrue(cooldown.isDue())
    }

    @Test
    fun tryAcquireSucceedsOncePerPeriod() {
        assertTrue(cooldown.tryAcquire())
        assertFalse(cooldown.tryAcquire())
        now += 60_000L
        assertTrue(cooldown.tryAcquire())
        assertFalse(cooldown.isDue())
    }
}
