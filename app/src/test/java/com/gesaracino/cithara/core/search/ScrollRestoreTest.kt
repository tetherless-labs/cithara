package com.gesaracino.cithara.core.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Back from an album page the results page returns to where it was. */
class ScrollRestoreTest {
    @Test
    fun theFirstResultsOfANewViewGoBackToTheSavedPosition() {
        val restore = ScrollRestore()
        restore.newView()
        assertEquals(700, restore.onRender(hasResults = true, savedY = 700))
    }

    @Test
    fun aSecondDrawOfTheSameViewKeepsItsPosition() {
        val restore = ScrollRestore()
        restore.newView()
        restore.onRender(hasResults = true, savedY = 700)
        assertNull(restore.onRender(hasResults = true, savedY = 700))
    }

    @Test
    fun theTopIsNothingToRestore() {
        val restore = ScrollRestore()
        restore.newView()
        assertNull(restore.onRender(hasResults = true, savedY = 0))
    }

    @Test
    fun aViewBuiltAfterASearchInTheSameFragmentStillRestores() {
        // The fragment instance outlives its views: search, results, open an album, back.
        val restore = ScrollRestore()
        restore.newView()
        restore.pageChanged() // the user searched in the first view
        assertNull(restore.onRender(hasResults = false, savedY = 0)) // loading
        assertNull(restore.onRender(hasResults = true, savedY = 0)) // results of the new search

        restore.newView() // back from the album page: a new view of the same fragment
        assertEquals(700, restore.onRender(hasResults = true, savedY = 700))
    }

    @Test
    fun aSearchOrAChipInTheSameViewDoesNotJumpToTheOldPosition() {
        val restore = ScrollRestore()
        restore.newView()
        restore.pageChanged()
        assertNull(restore.onRender(hasResults = true, savedY = 700))
    }

    @Test
    fun aViewBuiltWhileLoadingOrEmptyDoesNotRestoreLaterResults() {
        val restore = ScrollRestore()
        restore.newView()
        assertNull(restore.onRender(hasResults = false, savedY = 700))
        assertNull(restore.onRender(hasResults = true, savedY = 700))
    }
}
