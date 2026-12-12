package com.gesaracino.cithara.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which Home sections are switched on: the sections that are off are not loaded (DB-4). */
class HomeSectorSelectionTest {
    private fun sector(id: String, visible: Boolean) = HomeSector(id, id, visible, 1)

    @Test
    fun withoutASavedListEverySectionIsOn() {
        assertTrue(HomeSectorSelection.isEnabled(null, "discovery"))
    }

    @Test
    fun aSectionThatIsOnIsEnabled() {
        assertTrue(HomeSectorSelection.isEnabled(listOf(sector("discovery", true)), "discovery"))
    }

    @Test
    fun aSectionTheUserTurnedOffKeepsItsEntryButIsNotEnabled() {
        assertFalse(HomeSectorSelection.isEnabled(listOf(sector("discovery", false), sector("shared", true)), "discovery"))
    }

    @Test
    fun aSectionMissingFromTheSavedListIsNotEnabled() {
        assertFalse(HomeSectorSelection.isEnabled(listOf(sector("shared", true)), "discovery"))
    }

    @Test
    fun anEmptySavedListEnablesNothing() {
        assertFalse(HomeSectorSelection.isEnabled(emptyList(), "discovery"))
    }
}
