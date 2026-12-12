package com.gesaracino.cithara.util

import android.app.AlarmManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * With the app in front the restart is the direct start that always worked. When the user left during
 * the delay, Android 10+ blocks a background start (and Android 14+ an alarm-delivered one), so the
 * restart waits for the app to come back to the front: no start, no alarm and no exit until then.
 */
@RunWith(AndroidJUnit4::class)
class SettingsRestoreRelaunchTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val app get() = context as android.app.Application

    private var exits = 0
    private val exit: () -> Unit = { exits++ }

    private var foreground = true
    private val tracker = ActivityTracker { foreground }
    private val a = Any()
    private val b = Any()

    /** What the system and the callbacks report when the user presses Home. */
    private fun goHome() {
        tracker.activityPaused(a)
        tracker.activityPaused(b)
        foreground = false
    }

    private fun comeBack() {
        foreground = true
        tracker.activityResumed(a)
    }

    @Before
    fun launcherActivityExists() {
        val launch = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.packageName)
        val info = android.content.pm.ResolveInfo().apply {
            activityInfo = android.content.pm.ActivityInfo().apply {
                packageName = context.packageName
                name = "com.gesaracino.cithara.activity.MainActivity"
            }
        }
        shadowOf(context.packageManager).addResolveInfoForIntent(launch, info)
        shadowOf(context.packageManager).addOrUpdateActivity(info.activityInfo)
    }

    private val alarms get() = shadowOf(context.getSystemService(Context.ALARM_SERVICE) as AlarmManager)

    @Test
    fun inFrontTheLaunchActivityIsStartedDirectlyAndTheProcessExitsOnce() {
        tracker.activityResumed(a)

        SettingsRestore.restart(context, tracker, exit)

        val started = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(context.packageName, started.component?.packageName)
        assertNull("one start only", shadowOf(app).nextStartedActivity)
        assertNull(alarms.nextScheduledAlarm)
        assertEquals(1, exits)
    }

    @Test
    fun inTheBackgroundNothingHappensUntilTheAppIsInFrontAgain() {
        foreground = false
        SettingsRestore.restart(context, tracker, exit)

        assertNull("no background start", shadowOf(app).nextStartedActivity)
        assertNull("no alarm", alarms.nextScheduledAlarm)
        assertEquals("process kept", 0, exits)

        comeBack()

        val started = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(context.packageName, started.component?.packageName)
        assertEquals(1, exits)

        // The observer is gone: leaving and coming back again does not restart a second time.
        goHome()
        comeBack()
        assertNull(shadowOf(app).nextStartedActivity)
        assertEquals(1, exits)
    }

    @Test
    fun homeJustBeforeTheRestartIsDeferredUntilTheUserComesBack() {
        // The process owner reports ON_STOP only 700 ms after the last activity stops, so it still says
        // STARTED just after Home, so the restart does not consult it: only the tracker counts.
        tracker.activityResumed(a)
        goHome()

        SettingsRestore.restart(context, tracker, exit)

        assertNull("no start while leaving", shadowOf(app).nextStartedActivity)
        assertEquals("no exit while leaving", 0, exits)

        comeBack()

        assertNotNull(shadowOf(app).nextStartedActivity)
        assertNull("one start only", shadowOf(app).nextStartedActivity)
        assertEquals(1, exits)
    }

    @Test
    fun relaunchWithoutAStopDoesNotLeaveTheAppInFront() {
        // A locale change relaunches A (in front) and B (behind it): B starts and resumes with no stop.
        tracker.activityResumed(a)
        tracker.activityResumed(b)
        tracker.activityPaused(a)
        // Home pressed: B pauses too, and the system says background.
        tracker.activityPaused(b)
        foreground = false

        assertFalse(tracker.isInFront)
        SettingsRestore.restart(context, tracker, exit)
        assertNull("no background start", shadowOf(app).nextStartedActivity)
        assertEquals(0, exits)
    }

    @Test
    fun relaunchOfABackgroundActivityDoesNotTriggerTheDeferredRestart() {
        foreground = false
        SettingsRestore.restart(context, tracker, exit)

        // An activity resumes (a relaunch) while the system still says background: nothing happens.
        tracker.activityResumed(b)
        assertNull(shadowOf(app).nextStartedActivity)
        assertEquals(0, exits)

        // A real return: resumed and foreground.
        foreground = true
        tracker.activityResumed(a)
        assertNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(1, exits)
    }

    @Test
    fun resumedActivityWithABackgroundProcessIsNotInFront() {
        tracker.activityResumed(a)
        foreground = false
        assertFalse(tracker.isInFront)
        foreground = true
        assertTrue(tracker.isInFront)
    }

    @Test
    fun twoRestartsWhileWaitingStartAndExitOnce() {
        foreground = false
        SettingsRestore.restart(context, tracker, exit)
        SettingsRestore.restart(context, tracker, exit)
        comeBack()

        assertNotNull(shadowOf(app).nextStartedActivity)
        assertNull("one start only", shadowOf(app).nextStartedActivity)
        assertEquals(1, exits)
    }

    @Test
    fun whenTheStartFailsTheProcessIsKept() {
        val failing = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) = throw SecurityException("blocked")
        }

        tracker.activityResumed(a)
        SettingsRestore.restart(failing, tracker, exit)
        assertEquals("in front, start fails", 0, exits)

        goHome()
        SettingsRestore.restart(failing, tracker, exit)
        comeBack()
        assertEquals("on return, start fails", 0, exits)
    }
}
