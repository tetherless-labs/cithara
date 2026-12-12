package com.gesaracino.cithara.util

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.os.Bundle

/**
 * Tells at once whether the app is in front. The process lifecycle owner cannot: it reports ON_STOP
 * only 700 ms after the last activity stops, so a Home press just before a restart would still read
 * as "in front". Counting started/stopped activities cannot either: a relaunch of an activity that is
 * not in front (a locale change relaunches the whole task) produces a start with no matching stop, and
 * the count stays above zero for good.
 *
 * So "in front" needs two things: the system says this process is foreground
 * ([processInForeground]), and an activity of ours is the one currently resumed (an identity that is
 * set on resume and cleared on pause or destroy, so it cannot get stuck). Main thread only.
 */
class ActivityTracker(
    /** The system's own view of this process; a parameter so tests can replace it. */
    private val processInForeground: () -> Boolean = { systemSaysForeground() }
) {

    private var resumed: Any? = null
    private val nextResume = mutableListOf<() -> Unit>()

    /** True while one of our activities is resumed and the system reports the process as foreground. */
    val isInFront: Boolean get() = resumed != null && processInForeground()

    /**
     * Runs [action] once, the next time an activity resumes with the app really in front. It does not
     * run for an activity already resumed, nor for a relaunch of an activity that is in the background.
     */
    fun onNextResume(action: () -> Unit) {
        nextResume.add(action)
    }

    internal fun activityResumed(activity: Any) {
        resumed = activity
        if (!processInForeground()) return
        val pending = nextResume.toList()
        nextResume.clear()
        pending.forEach { it() }
    }

    internal fun activityPaused(activity: Any) {
        if (resumed === activity) resumed = null
    }

    /** To register with the application, once. */
    val callbacks = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) = activityResumed(activity)
        override fun onActivityPaused(activity: Activity) = activityPaused(activity)
        override fun onActivityDestroyed(activity: Activity) = activityPaused(activity)
        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) {}
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    }

    companion object {
        val shared = ActivityTracker()

        private fun systemSaysForeground(): Boolean {
            val info = ActivityManager.RunningAppProcessInfo()
            return runCatching {
                ActivityManager.getMyMemoryState(info)
                info.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
            }.getOrDefault(false)
        }
    }
}
