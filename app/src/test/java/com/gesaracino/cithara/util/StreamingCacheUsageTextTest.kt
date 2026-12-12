package com.gesaracino.cithara.util

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamingCacheUsageTextTest {
    private val kib = 1024L
    private val mib = 1024L * 1024L

    @Test
    fun figureIsTheNumberTheSummaryPutsBeforeMib() {
        assertEquals("< 1", StreamingCacheUsageText.figure(788 * kib))
        assertEquals("0", StreamingCacheUsageText.figure(0))
        assertEquals("5", StreamingCacheUsageText.figure(5 * mib))
    }

    @Test
    fun emptyCacheIsZeroMib() = assertEquals("0 MiB", StreamingCacheUsageText.format(0))

    @Test
    fun oneByteIsUnderOneMib() = assertEquals("< 1 MiB", StreamingCacheUsageText.format(1))

    @Test
    fun smallCacheIsUnderOneMib() = assertEquals("< 1 MiB", StreamingCacheUsageText.format(788 * kib))

    @Test
    fun justBelowOneMibIsUnderOneMib() = assertEquals("< 1 MiB", StreamingCacheUsageText.format(mib - 1))

    @Test
    fun exactlyOneMib() = assertEquals("1 MiB", StreamingCacheUsageText.format(mib))

    @Test
    fun wholeMibRoundsDown() = assertEquals("5 MiB", StreamingCacheUsageText.format((5.4 * mib).toLong()))
}
