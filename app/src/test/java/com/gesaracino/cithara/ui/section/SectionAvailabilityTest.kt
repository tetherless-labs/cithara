package com.gesaracino.cithara.ui.section

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every row of the consistency rule (execution log, Part B), plus the "any" columns spelled out. */
class SectionAvailabilityTest {
    private fun decide(hasData: Boolean, failed: Boolean, offline: Boolean) =
        SectionAvailability.decide(hasData, failed, offline)

    @Test
    fun dataAndNoFailureShowsDataOnlineAndOffline() {
        assertEquals(SectionState.DATA, decide(hasData = true, failed = false, offline = false))
        assertEquals(SectionState.DATA, decide(hasData = true, failed = false, offline = true))
    }

    @Test
    fun dataAndFailureOnlineShowsTheCouldntUpdateNotice() {
        assertEquals(SectionState.DATA_WITH_NOTICE, decide(hasData = true, failed = true, offline = false))
    }

    @Test
    fun dataAndFailureOfflineShowsDataWithoutNotice() {
        assertEquals(SectionState.DATA, decide(hasData = true, failed = true, offline = true))
    }

    // Deliberate split (OUX-2.01): "no data and offline" depends on whether the list is known empty.
    @Test
    fun neverLoadedOfflineIsNotAvailableOfflineWhetherOrNotTheLoadFailed() {
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, decide(hasData = false, failed = true, offline = true))
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, decide(hasData = false, failed = false, offline = true))
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, SectionAvailability.decide(false, false, true, knownEmpty = false))
    }

    @Test
    fun aListKnownToBeEmptyStaysNoContentOffline() {
        assertEquals(SectionState.EMPTY, SectionAvailability.decide(false, false, true, knownEmpty = true))
        assertEquals(SectionState.EMPTY, SectionAvailability.decide(false, true, true, knownEmpty = true))
    }

    @Test
    fun knownEmptyChangesNothingOnTheOtherRows() {
        assertEquals(SectionState.DATA, SectionAvailability.decide(true, false, true, knownEmpty = true))
        assertEquals(SectionState.DATA_WITH_NOTICE, SectionAvailability.decide(true, true, false, knownEmpty = true))
        assertEquals(SectionState.NOTICE_ONLY, SectionAvailability.decide(false, true, false, knownEmpty = true))
        assertEquals(SectionState.EMPTY, SectionAvailability.decide(false, false, false, knownEmpty = true))
    }

    @Test
    fun theDecisionNeverReturnsSavedOnly() {
        for (data in listOf(true, false)) for (failed in listOf(true, false)) for (offline in listOf(true, false)) for (known in listOf(true, false)) {
            assertTrue(SectionAvailability.decide(data, failed, offline, known) != SectionState.DATA_SAVED_ONLY)
        }
    }

    @Test
    fun noDataOnlineAndFailedIsTheNoticeOnly() {
        assertEquals(SectionState.NOTICE_ONLY, decide(hasData = false, failed = true, offline = false))
    }

    @Test
    fun noDataOnlineWithAnEmptyAnswerSaysNoContent() {
        assertEquals(SectionState.EMPTY, decide(hasData = false, failed = false, offline = false))
    }
}
