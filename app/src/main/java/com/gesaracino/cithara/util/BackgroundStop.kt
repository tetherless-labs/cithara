package com.gesaracino.cithara.util

/**
 * Tells, from Android's record of why the app's process ended, whether the system stopped the
 * music in the background. The decision is pure so it can be tested; reading the record
 * (`ActivityManager.getHistoricalProcessExitReasons`, Android 11 and later) is the caller's job.
 */
object BackgroundStop {
    // ApplicationExitInfo.REASON_* and RunningAppProcessInfo.IMPORTANCE_* as ints, so this runs on the JVM.
    const val REASON_EXIT_SELF = 1
    const val REASON_SIGNALED = 2
    const val REASON_LOW_MEMORY = 3
    const val REASON_CRASH = 4
    const val REASON_CRASH_NATIVE = 5
    const val REASON_ANR = 6
    const val REASON_INITIALIZATION_FAILURE = 7
    const val REASON_PERMISSION_CHANGE = 8
    const val REASON_EXCESSIVE_RESOURCE_USAGE = 9
    const val REASON_USER_REQUESTED = 10
    const val REASON_USER_STOPPED = 11
    const val REASON_DEPENDENCY_DIED = 12
    const val REASON_OTHER = 13
    const val REASON_FREEZER = 14
    const val REASON_PACKAGE_STATE_CHANGE = 15
    const val REASON_PACKAGE_UPDATED = 16
    const val REASON_UNKNOWN = 0

    /** RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE: the process was playing in the background. */
    const val IMPORTANCE_FOREGROUND_SERVICE = 125

    private val SYSTEM_REASONS = setOf(
        REASON_LOW_MEMORY,
        REASON_OTHER,
        REASON_FREEZER,
        REASON_EXCESSIVE_RESOURCE_USAGE,
        REASON_SIGNALED,
        REASON_UNKNOWN,
    )

    /** One entry of the exit record, reduced to what the decision reads. */
    data class Exit(val timestamp: Long, val processName: String?, val reason: Int, val importance: Int)

    /**
     * True when the process was running a foreground service (music playing in the background)
     * and the system ended it. Exits the user or the app caused (swipe from recents, force stop,
     * crash, update, ...) are not the system's doing.
     */
    @JvmStatic
    fun wasPlaybackStoppedBySystem(reason: Int, importance: Int): Boolean =
        importance == IMPORTANCE_FOREGROUND_SERVICE && reason in SYSTEM_REASONS

    /**
     * True when one of the exits of the app's main process (not `:error_activity`) that is newer
     * than [lastCheckedAt] was a system stop during playback. Every exit older than or equal to
     * [lastCheckedAt] has been judged before.
     */
    @JvmStatic
    fun hasNewSystemStop(exits: List<Exit>, packageName: String, lastCheckedAt: Long): Boolean =
        exits.any {
            it.timestamp > lastCheckedAt &&
                it.processName == packageName &&
                wasPlaybackStoppedBySystem(it.reason, it.importance)
        }

    /** What one look at the exit record found, and the time to remember so these exits are not judged again. */
    data class Verdict(val stoppedBySystem: Boolean, val checkedAt: Long)

    /**
     * Judges [exits] against [lastCheckedAt], the newest exit looked at before (0 when never).
     * The first look only sets the baseline: the record can hold exits from before this feature
     * existed, and an old stop must not be announced out of the blue. [now] is the baseline when
     * there is no exit at all.
     */
    @JvmStatic
    fun judge(exits: List<Exit>, packageName: String, lastCheckedAt: Long, now: Long): Verdict {
        val newest = maxOf(lastCheckedAt, exits.maxOfOrNull { it.timestamp } ?: 0L)
        val stopped = lastCheckedAt > 0 && hasNewSystemStop(exits, packageName, lastCheckedAt)
        return Verdict(stopped, if (newest > 0) newest else now)
    }
}
