package com.gesaracino.cithara.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsGroupingTest {
    private val rows = listOf(
        RowKind.PLAIN, // search bar
        RowKind.PLAIN, // account
        RowKind.HEADER,
        RowKind.CARD,
        RowKind.CARD,
        RowKind.CARD,
        RowKind.HEADER,
        RowKind.CARD,
        RowKind.HEADER,
        RowKind.CARD,
        RowKind.CARD,
        RowKind.PLAIN, // sign out
    )

    private fun corners(position: Int) = SettingsGrouping.corners(
        previous = rows.getOrNull(position - 1),
        current = rows[position],
        next = rows.getOrNull(position + 1),
    )

    @Test
    fun rowsThatAreNotCardsHaveNoCorners() {
        for (position in listOf(0, 1, 2, 6, 8, 11)) assertNull(position.toString(), corners(position))
    }

    @Test
    fun theFirstRowOfAGroupIsRoundedOnTop() {
        val first = corners(3)!!
        assertTrue(first.roundTop)
        assertFalse(first.roundBottom)
    }

    @Test
    fun aRowInTheMiddleHasOnlyInnerCorners() {
        val middle = corners(4)!!
        assertFalse(middle.roundTop)
        assertFalse(middle.roundBottom)
    }

    @Test
    fun theLastRowOfAGroupIsRoundedAtTheBottom() {
        val last = corners(5)!!
        assertFalse(last.roundTop)
        assertTrue(last.roundBottom)
    }

    @Test
    fun aGroupOfOneIsRoundedOnBothSides() {
        val single = corners(7)!!
        assertTrue(single.roundTop)
        assertTrue(single.roundBottom)
    }

    @Test
    fun theEndsOfTheListCloseTheirGroup() {
        val onlyRow = SettingsGrouping.corners(null, RowKind.CARD, null)!!
        assertEquals(true, onlyRow.roundTop)
        assertEquals(true, onlyRow.roundBottom)
        val lastRow = SettingsGrouping.corners(RowKind.CARD, RowKind.CARD, null)!!
        assertEquals(false, lastRow.roundTop)
        assertEquals(true, lastRow.roundBottom)
    }
}
