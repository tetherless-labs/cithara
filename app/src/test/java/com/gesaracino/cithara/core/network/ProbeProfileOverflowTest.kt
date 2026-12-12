package com.gesaracino.cithara.core.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** F-001: a huge ping-timeout setting must not overflow into a negative probe timeout. */
class ProbeProfileOverflowTest {
    @Test
    fun theBackgroundTimeoutIsNeverNegativeAndNeverAboveTenSeconds() {
        for (t in listOf(0, 1, 5, 60, 1_073_741_824, Int.MAX_VALUE, Int.MIN_VALUE, -1)) {
            val millis = ProbeProfile.BACKGROUND.timeoutMillis(t)
            assertTrue("t=$t gave $millis", millis >= 0)
            assertTrue("t=$t gave $millis", millis <= 10_000L)
        }
    }

    @Test
    fun theBackgroundTimeoutIsTwiceTheSettingUpToTenSecondsForTheAcceptedRange() {
        for (t in 1..60) {
            assertEquals("t=$t", minOf(2 * t, 10) * 1_000L, ProbeProfile.BACKGROUND.timeoutMillis(t))
        }
    }

    @Test
    fun aHugeSettingGivesTheTenSecondCap() {
        assertEquals(10_000L, ProbeProfile.BACKGROUND.timeoutMillis(1_073_741_824))
        assertEquals(10_000L, ProbeProfile.BACKGROUND.timeoutMillis(Int.MAX_VALUE))
    }

    @Test
    fun theUserTimeoutIgnoresTheSetting() {
        assertEquals(12_000L, ProbeProfile.USER.timeoutMillis(Int.MAX_VALUE))
    }
}
