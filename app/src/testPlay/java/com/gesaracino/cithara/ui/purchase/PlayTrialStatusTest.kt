package com.gesaracino.cithara.ui.purchase

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayTrialStatusTest {
    @Test
    fun aFreshInstallHasSevenDays() {
        val state = PlayTrialStatus.at(nowMillis = 1_000L, firstInstallMillis = 1_000L)

        assertFalse(state.expired)
        assertEquals(7, state.days)
        assertEquals(0, state.hours)
    }

    @Test
    fun remainingTimeIsSplitIntoDaysAndHours() {
        val elapsed = 2L * DAY + 5L * HOUR
        val state = PlayTrialStatus.at(nowMillis = elapsed, firstInstallMillis = 0L)

        assertFalse(state.expired)
        assertEquals(4, state.days)
        assertEquals(19, state.hours)
    }

    @Test
    fun theLastPartialHourIsNamedWithoutRoundingItUp() {
        val state = PlayTrialStatus.at(
            nowMillis = PlayTrialStatus.DURATION_MILLIS - 10L * 60L * 1_000L,
            firstInstallMillis = 0L,
        )

        assertFalse(state.expired)
        assertTrue(state.lessThanOneHour)
    }

    @Test
    fun theTrialExpiresAtExactlySevenDays() {
        val state = PlayTrialStatus.at(
            nowMillis = PlayTrialStatus.DURATION_MILLIS,
            firstInstallMillis = 0L,
        )

        assertTrue(state.expired)
    }

    private companion object {
        const val HOUR = 60L * 60L * 1_000L
        const val DAY = 24L * HOUR
    }
}
