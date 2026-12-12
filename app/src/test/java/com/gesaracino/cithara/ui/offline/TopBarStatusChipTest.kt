package com.gesaracino.cithara.ui.offline

import com.gesaracino.cithara.ui.offline.TopBarStatusChip.Mode
import org.junit.Assert.assertEquals
import org.junit.Test

/** The chip's margins from given geometry (px at 3x: a 64 dp bar is 192 px, the 48 dp chip view 144 px). */
class TopBarStatusChipTest {

    @Test
    fun underTheTitleTheVisibleChipStartsAtTheTitlesBottomPlusTheGap() {
        // Title at x 180, its text view ends at 138 px in a 192 px bar; the 144 px chip view has 30 px above the visible chip.
        val margins = TopBarStatusChip.underTitle(
            titleStart = 180, titleBottom = 138, toolbarHeight = 192, chipInset = 30, gap = 3, endReserve = 0,
        )

        assertEquals(180, margins.start)
        assertEquals(0, margins.end)
        assertEquals(0, margins.bottom)
        val visibleTop = 192 + margins.top + 30
        assertEquals("the visible chip starts 3 px under the title", 138 + 3, visibleTop)
    }

    @Test
    fun underTheTitleTheAreaEndsAboutTenDpUnderTheVisibleChip() {
        val margins = TopBarStatusChip.underTitle(180, 138, 192, 30, 3, 0)

        val chipViewBottom = 192 + margins.top + 144 + margins.bottom
        val visibleBottom = 192 + margins.top + 30 + 84
        assertEquals("the touch target's 30 px (10 dp) under the visible chip", visibleBottom + 30, chipViewBottom)
    }

    @Test
    fun aTallerTitleOnlyMovesTheChipDown() {
        val normal = TopBarStatusChip.underTitle(180, 138, 192, 30, 3, 0)
        val large = TopBarStatusChip.underTitle(180, 162, 192, 30, 3, 0)

        assertEquals(24, large.top - normal.top)
    }

    @Test
    fun inTheTitleSlotTheChipIsCentredInTheRowAndTheNetHeightIsZero() {
        val margins = TopBarStatusChip.inTitleSlot(titleStart = 180, toolbarHeight = 192, chipHeight = 144, endReserve = 120)

        assertEquals(180, margins.start)
        assertEquals(120, margins.end)
        assertEquals("net height 0", 0, margins.top + 144 + margins.bottom)
        assertEquals("centred in the row", (192 - 144) / 2, 192 + margins.top)
    }

    @Test
    fun theSlotIsCentredAndNetZeroForOddSizesToo() {
        val margins = TopBarStatusChip.inTitleSlot(titleStart = 100, toolbarHeight = 191, chipHeight = 144, endReserve = 0)

        assertEquals(0, margins.top + 144 + margins.bottom)
        val chipTop = 191 + margins.top
        assertEquals("centred within a pixel", 0, Math.abs((191 - 144) / 2 - chipTop).coerceAtMost(1) - Math.abs((191 - 144) / 2 - chipTop))
    }

    @Test
    fun theModeFollowsTheNameAndTheSearch() {
        assertEquals(Mode.IN_TITLE_SLOT, TopBarStatusChip.modeFor(nameInBar = false, searchOpen = false))
        assertEquals(Mode.UNDER_TITLE, TopBarStatusChip.modeFor(nameInBar = true, searchOpen = false))
        assertEquals(Mode.UNDER_TITLE, TopBarStatusChip.modeFor(nameInBar = false, searchOpen = true))
        assertEquals(Mode.UNDER_TITLE, TopBarStatusChip.modeFor(nameInBar = true, searchOpen = true))
    }
}
