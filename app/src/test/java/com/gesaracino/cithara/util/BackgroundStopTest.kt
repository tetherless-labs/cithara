package com.gesaracino.cithara.util

import android.app.ActivityManager.RunningAppProcessInfo
import android.app.ApplicationExitInfo
import com.gesaracino.cithara.util.BackgroundStop.Exit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundStopTest {
    private val pkg = "com.gesaracino.cithara"
    private val playing = RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE

    private val systemReasons = listOf(
        ApplicationExitInfo.REASON_LOW_MEMORY,
        ApplicationExitInfo.REASON_OTHER,
        ApplicationExitInfo.REASON_FREEZER,
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
        ApplicationExitInfo.REASON_SIGNALED,
        ApplicationExitInfo.REASON_UNKNOWN,
    )

    private val ourOwnOrUserReasons = listOf(
        ApplicationExitInfo.REASON_USER_REQUESTED,
        ApplicationExitInfo.REASON_USER_STOPPED,
        ApplicationExitInfo.REASON_EXIT_SELF,
        ApplicationExitInfo.REASON_CRASH,
        ApplicationExitInfo.REASON_CRASH_NATIVE,
        ApplicationExitInfo.REASON_ANR,
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
        ApplicationExitInfo.REASON_PERMISSION_CHANGE,
        ApplicationExitInfo.REASON_DEPENDENCY_DIED,
        ApplicationExitInfo.REASON_PACKAGE_UPDATED,
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE,
    )

    @Test
    fun theConstantsMatchTheAndroidOnes() {
        assertEquals(ApplicationExitInfo.REASON_EXIT_SELF, BackgroundStop.REASON_EXIT_SELF)
        assertEquals(ApplicationExitInfo.REASON_SIGNALED, BackgroundStop.REASON_SIGNALED)
        assertEquals(ApplicationExitInfo.REASON_LOW_MEMORY, BackgroundStop.REASON_LOW_MEMORY)
        assertEquals(ApplicationExitInfo.REASON_CRASH, BackgroundStop.REASON_CRASH)
        assertEquals(ApplicationExitInfo.REASON_CRASH_NATIVE, BackgroundStop.REASON_CRASH_NATIVE)
        assertEquals(ApplicationExitInfo.REASON_ANR, BackgroundStop.REASON_ANR)
        assertEquals(ApplicationExitInfo.REASON_INITIALIZATION_FAILURE, BackgroundStop.REASON_INITIALIZATION_FAILURE)
        assertEquals(ApplicationExitInfo.REASON_PERMISSION_CHANGE, BackgroundStop.REASON_PERMISSION_CHANGE)
        assertEquals(ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE, BackgroundStop.REASON_EXCESSIVE_RESOURCE_USAGE)
        assertEquals(ApplicationExitInfo.REASON_USER_REQUESTED, BackgroundStop.REASON_USER_REQUESTED)
        assertEquals(ApplicationExitInfo.REASON_USER_STOPPED, BackgroundStop.REASON_USER_STOPPED)
        assertEquals(ApplicationExitInfo.REASON_DEPENDENCY_DIED, BackgroundStop.REASON_DEPENDENCY_DIED)
        assertEquals(ApplicationExitInfo.REASON_OTHER, BackgroundStop.REASON_OTHER)
        assertEquals(ApplicationExitInfo.REASON_FREEZER, BackgroundStop.REASON_FREEZER)
        assertEquals(ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE, BackgroundStop.REASON_PACKAGE_STATE_CHANGE)
        assertEquals(ApplicationExitInfo.REASON_PACKAGE_UPDATED, BackgroundStop.REASON_PACKAGE_UPDATED)
        assertEquals(ApplicationExitInfo.REASON_UNKNOWN, BackgroundStop.REASON_UNKNOWN)
        assertEquals(RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE, BackgroundStop.IMPORTANCE_FOREGROUND_SERVICE)
    }

    @Test
    fun aSystemStopWhilePlayingInTheBackgroundCounts() {
        for (reason in systemReasons) {
            assertTrue("reason $reason", BackgroundStop.wasPlaybackStoppedBySystem(reason, playing))
        }
    }

    @Test
    fun whatTheUserOrTheAppDidNeverCounts() {
        for (reason in ourOwnOrUserReasons) {
            assertFalse("reason $reason", BackgroundStop.wasPlaybackStoppedBySystem(reason, playing))
        }
    }

    @Test
    fun aSystemStopWhileNotPlayingDoesNotCount() {
        val others = listOf(
            RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
            RunningAppProcessInfo.IMPORTANCE_VISIBLE,
            RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE,
            RunningAppProcessInfo.IMPORTANCE_SERVICE,
            RunningAppProcessInfo.IMPORTANCE_CACHED,
            RunningAppProcessInfo.IMPORTANCE_GONE,
        )
        for (importance in others) for (reason in systemReasons) {
            assertFalse("reason $reason importance $importance", BackgroundStop.wasPlaybackStoppedBySystem(reason, importance))
        }
    }

    private fun stop(at: Long, process: String? = pkg) =
        Exit(at, process, ApplicationExitInfo.REASON_LOW_MEMORY, playing)

    @Test
    fun onlyExitsNewerThanTheLastCheckAreJudged() {
        assertTrue(BackgroundStop.hasNewSystemStop(listOf(stop(200)), pkg, 100))
        assertFalse(BackgroundStop.hasNewSystemStop(listOf(stop(100)), pkg, 100))
        assertFalse(BackgroundStop.hasNewSystemStop(listOf(stop(50)), pkg, 100))
    }

    @Test
    fun onlyTheMainProcessIsJudged() {
        assertFalse(BackgroundStop.hasNewSystemStop(listOf(stop(200, "$pkg:error_activity")), pkg, 100))
        assertFalse(BackgroundStop.hasNewSystemStop(listOf(stop(200, null)), pkg, 100))
    }

    @Test
    fun aNewerStopIsFoundAmongOlderAndOtherExits() {
        val exits = listOf(
            Exit(300, pkg, ApplicationExitInfo.REASON_USER_REQUESTED, playing),
            stop(250),
            stop(50),
        )
        assertTrue(BackgroundStop.hasNewSystemStop(exits, pkg, 100))
        // After the newest exit was remembered, the same record says nothing.
        assertFalse(BackgroundStop.hasNewSystemStop(exits, pkg, 300))
    }

    @Test
    fun theFirstLookOnlySetsTheBaseline() {
        val verdict = BackgroundStop.judge(listOf(stop(200), stop(100)), pkg, 0, now = 999)
        assertFalse(verdict.stoppedBySystem)
        assertEquals(200, verdict.checkedAt)
        // No exit at all: the baseline is now, so the next exit is judged.
        val empty = BackgroundStop.judge(emptyList(), pkg, 0, now = 999)
        assertFalse(empty.stoppedBySystem)
        assertEquals(999, empty.checkedAt)
    }

    @Test
    fun theNewestExitIsRememberedWhateverItWas() {
        val exits = listOf(Exit(500, "$pkg:error_activity", ApplicationExitInfo.REASON_CRASH, playing), stop(300))
        val verdict = BackgroundStop.judge(exits, pkg, 100, now = 999)
        assertTrue(verdict.stoppedBySystem)
        assertEquals(500, verdict.checkedAt)
        // Judged once: the same record again finds nothing.
        assertFalse(BackgroundStop.judge(exits, pkg, verdict.checkedAt, now = 999).stoppedBySystem)
    }

    @Test
    fun theRememberedTimeNeverGoesBack() {
        val verdict = BackgroundStop.judge(listOf(stop(50)), pkg, 100, now = 999)
        assertFalse(verdict.stoppedBySystem)
        assertEquals(100, verdict.checkedAt)
    }
}
