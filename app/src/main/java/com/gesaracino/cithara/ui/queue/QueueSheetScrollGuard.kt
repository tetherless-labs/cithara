package com.gesaracino.cithara.ui.queue

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity

/**
 * Sits between the Up next list and its bottom sheet, so that only the person's finger moves the sheet.
 *
 * A fast fling that reaches either end of a short queue used to hand what was left of its speed to the sheet, which
 * then threw itself up past its open position (at the end of the list) or down (at the top) and sprang back: quick
 * scrolls made the whole list bounce up and down.
 *
 * - Past the end of the list nothing goes on to the sheet: it is open as far as it goes.
 * - At the top of the list a finger dragging down still pulls the sheet down (to close it), and the speed of that
 *   gesture still goes to the sheet when the finger lifts, so it closes or goes back as before.
 * - What a fling leaves at the top, with no finger on the sheet, is kept by the list.
 */
internal class QueueSheetScrollGuard : NestedScrollConnection {
    /** The current gesture has pulled the sheet down: its release speed is the sheet's. */
    private var pullingSheet = false

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (available.y < 0f) return available
        if (available.y > 0f) {
            if (source != NestedScrollSource.UserInput) return available
            pullingSheet = true
        }
        return Offset.Zero
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        val pulled = pullingSheet
        pullingSheet = false
        return if (pulled) Velocity.Zero else available
    }
}
