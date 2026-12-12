package com.gesaracino.cithara.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/** REM-027 (F-026): when the System equalizer row shows, and the reason it gives when it cannot open. */
class SystemEqualizerRowTest {
    @Test
    fun externalWithAHandlerIsEnabled() {
        assertEquals(SystemEqualizerRowState.Enabled, SystemEqualizerRow.stateFor(2, true))
    }

    @Test
    fun externalWithNoHandlerIsShownDisabled() {
        assertEquals(SystemEqualizerRowState.DisabledNoHandler, SystemEqualizerRow.stateFor(2, false))
    }

    @Test
    fun anyOtherChoiceHidesTheRowWhetherOrNotThereIsAHandler() {
        for (choice in listOf(0, 1, 3, 4)) {
            assertEquals(SystemEqualizerRowState.Hidden, SystemEqualizerRow.stateFor(choice, true))
            assertEquals(SystemEqualizerRowState.Hidden, SystemEqualizerRow.stateFor(choice, false))
        }
    }
}
