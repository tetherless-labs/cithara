package com.gesaracino.cithara.service

import org.junit.Assert.assertEquals
import org.junit.Test

/** The resume point keeps its timing: one second after playback starts, then every fifteen. */
class ResumeSaveScheduleTest {
    @Test
    fun theFirstSaveComesOneSecondAfterPlaybackStarts() {
        assertEquals(1_000L, ResumeSaveSchedule.firstDelayMs(now = 500_000L, lastSaveAt = 0L))
        // Even soon after boot, when the clock itself is below the interval.
        assertEquals(1_000L, ResumeSaveSchedule.firstDelayMs(now = 5_000L, lastSaveAt = 0L))
    }

    @Test
    fun aResumeSoonAfterASaveWaitsForTheRestOfTheFifteenSeconds() {
        assertEquals(10_000L, ResumeSaveSchedule.firstDelayMs(now = 105_000L, lastSaveAt = 100_000L))
        assertEquals(15_000L, ResumeSaveSchedule.firstDelayMs(now = 100_000L, lastSaveAt = 100_000L))
        // Never less than one second, even when the interval is nearly over.
        assertEquals(1_000L, ResumeSaveSchedule.firstDelayMs(now = 114_500L, lastSaveAt = 100_000L))
    }

    @Test
    fun aResumeLongAfterASaveSavesAfterOneSecond() {
        assertEquals(1_000L, ResumeSaveSchedule.firstDelayMs(now = 130_000L, lastSaveAt = 100_000L))
        assertEquals(1_000L, ResumeSaveSchedule.firstDelayMs(now = 115_000L, lastSaveAt = 100_000L))
    }
}
