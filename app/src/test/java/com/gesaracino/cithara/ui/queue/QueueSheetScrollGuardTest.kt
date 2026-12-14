package com.gesaracino.cithara.ui.queue

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The Up next list keeps what a fling leaves at its ends, so the bottom sheet is not thrown up or down (a short queue
 * bounced on every quick scroll); a finger dragging down from the top of the list still pulls the sheet and hands it
 * its release speed.
 */
class QueueSheetScrollGuardTest {
    private val guard = QueueSheetScrollGuard()
    private val none = Offset.Zero

    @Test
    fun pastTheEndNothingReachesTheSheet() {
        assertEquals(Offset(0f, -40f), guard.onPostScroll(none, Offset(0f, -40f), NestedScrollSource.UserInput))
        assertEquals(Offset(0f, -40f), guard.onPostScroll(none, Offset(0f, -40f), NestedScrollSource.SideEffect))
    }

    @Test
    fun aFlingThatReachesTheTopDoesNotPullTheSheet() =
        assertEquals(Offset(0f, 55f), guard.onPostScroll(none, Offset(0f, 55f), NestedScrollSource.SideEffect))

    @Test
    fun aFingerDraggingDownFromTheTopPullsTheSheet() =
        assertEquals(Offset.Zero, guard.onPostScroll(none, Offset(0f, 55f), NestedScrollSource.UserInput))

    @Test
    fun whatAFlingLeavesIsKeptByTheList() = runTest {
        guard.onPostScroll(Offset(0f, -300f), Offset(0f, -120f), NestedScrollSource.SideEffect)
        assertEquals(Velocity(0f, -4000f), guard.onPostFling(Velocity.Zero, Velocity(0f, -4000f)))
    }

    @Test
    fun theReleaseSpeedOfAPullGoesToTheSheet() = runTest {
        guard.onPostScroll(none, Offset(0f, 30f), NestedScrollSource.UserInput)
        assertEquals(Velocity.Zero, guard.onPostFling(Velocity.Zero, Velocity(0f, 2500f)))
    }

    @Test
    fun aPullCountsForItsOwnGestureOnly() = runTest {
        guard.onPostScroll(none, Offset(0f, 30f), NestedScrollSource.UserInput)
        guard.onPostFling(Velocity.Zero, Velocity(0f, 2500f))
        // The next gesture is a plain fling: the list keeps its leftover again.
        assertEquals(Velocity(0f, 3000f), guard.onPostFling(Velocity.Zero, Velocity(0f, 3000f)))
    }

    @Test
    fun aScrollTheListUsedUpEntirelyChangesNothing() = runTest {
        assertEquals(Offset.Zero, guard.onPostScroll(Offset(0f, -80f), Offset.Zero, NestedScrollSource.UserInput))
        assertEquals(Velocity.Zero, guard.onPostFling(Velocity(0f, -900f), Velocity.Zero))
    }
}
