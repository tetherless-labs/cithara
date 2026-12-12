package com.gesaracino.cithara.ui.feedback

import org.junit.Assert.*
import org.junit.Test

class PlaybackSyncNoticeStateTest {
    @Test fun offlineBeforeSaveAnnouncesOnceForRepeatedProgressAndRotation() {
        val state = PlaybackSyncNoticeState()
        assertFalse(state.update(false, true))
        assertTrue(state.update(true, true))
        assertTrue(state.take())
        assertFalse(state.update(true, true))
        assertFalse(state.take())
    }

    @Test fun offlineAfterSaveAnnouncesAndAnotherOfflinePeriodCanAnnounceAgain() {
        val state = PlaybackSyncNoticeState()
        assertFalse(state.update(true, false))
        assertTrue(state.update(true, true))
        assertTrue(state.take())
        assertFalse(state.update(true, false))
        assertTrue(state.update(true, true))
        assertTrue(state.take())
        assertFalse(state.update(false, true))
    }
}
