package com.gesaracino.cithara.util

import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a starred sync started by the user says, and whether Home's download row goes (OUX-2.10). */
class StarredSyncOutcomeTest {
    @Test
    fun offlineAndNothingLoadedSaysSoAndKeepsTheRow() {
        assertEquals(R.string.starred_sync_offline, StarredSyncOutcome.failureText(StarredSyncOutcome.FAILED, offline = true))
        assertFalse(StarredSyncOutcome.putRowAway(StarredSyncOutcome.FAILED))
    }

    @Test
    fun onlineAndNothingLoadedSaysItFailedAndKeepsTheRow() {
        assertEquals(R.string.starred_sync_failed, StarredSyncOutcome.failureText(StarredSyncOutcome.FAILED, offline = false))
        assertFalse(StarredSyncOutcome.putRowAway(StarredSyncOutcome.FAILED))
    }

    @Test
    fun queuedSongsPutTheRowAwayWithNoFailureText() {
        assertNull(StarredSyncOutcome.failureText(3, offline = false))
        assertNull(StarredSyncOutcome.failureText(3, offline = true))
        assertTrue(StarredSyncOutcome.putRowAway(3))
    }

    @Test
    fun nothingToQueueKeepsTheRowWithoutAFailureText() {
        assertNull(StarredSyncOutcome.failureText(0, offline = false))
        assertFalse(StarredSyncOutcome.putRowAway(0))
    }
}
