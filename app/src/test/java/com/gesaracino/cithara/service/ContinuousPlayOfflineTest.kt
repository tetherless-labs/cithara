package com.gesaracino.cithara.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

/** OUX-3.03: continuous play is skipped offline and its "running" flag never stays set after a failure. */
class ContinuousPlayOfflineTest {
    private val flag = AtomicBoolean(false)
    private var offline = false
    private var usable = true
    private val run = ContinuousPlayRun(flag, { offline }, { usable })

    @Test
    fun itStartsOnlineAndSetsTheFlag() {
        assertTrue(run.tryStart())
        assertTrue(flag.get())
    }

    @Test
    fun itIsSkippedOfflineAndTheFlagStaysClear() {
        offline = true
        assertFalse(run.tryStart())
        assertFalse(flag.get())
    }

    @Test
    fun itIsSkippedWhenNotUsable() {
        usable = false
        assertFalse(run.tryStart())
        assertFalse(flag.get())
    }

    @Test
    fun aSecondRunDoesNotStartWhileOneIsGoing() {
        assertTrue(run.tryStart())
        assertFalse(run.tryStart())
        assertTrue(flag.get())
    }

    @Test
    fun aFailedRequestResetsTheFlagSoItRunsAgainWhenOnline() {
        assertTrue(run.tryStart())
        run.onOutcome().accept(true)
        assertFalse(flag.get())
        assertTrue(run.tryStart())
    }

    @Test
    fun aSuccessfulOutcomeLeavesTheEndToTheCallerThatHandlesTheSongs() {
        assertTrue(run.tryStart())
        run.onOutcome().accept(false)
        assertTrue(flag.get())
        run.finish()
        assertFalse(flag.get())
    }

    @Test
    fun aRefusedStartDoesNotClearAnotherRunsFlag() {
        assertTrue(run.tryStart())
        offline = true
        assertFalse(run.tryStart())
        assertTrue(flag.get())
    }
}
