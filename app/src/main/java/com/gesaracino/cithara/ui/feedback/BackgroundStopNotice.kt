package com.gesaracino.cithara.ui.feedback

import android.app.Activity
import android.app.ActivityManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.settings.BackgroundPlayback
import com.gesaracino.cithara.util.BackgroundStop
import com.gesaracino.cithara.util.Preferences
import kotlin.concurrent.thread

/**
 * Once per cold start, looks at why the app's process last ended and, if Android stopped the music
 * in the background, says so with one snackbar that leads to Settings > Playback > Background
 * playback. Android 11 and later only: older versions keep no record, so nothing is shown there.
 */
object BackgroundStopNotice {
    private const val MAX_EXITS = 5
    private const val SHOW_DELAY_MS = 1500L

    @JvmStatic
    fun maybeShow(activity: Activity, openSettings: Runnable) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val context = activity.applicationContext
        // The record comes from the system server, so it is read away from the main thread.
        thread(name = "background-stop-check") {
            val exits = try {
                val manager = context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as? ActivityManager ?: return@thread
                manager.getHistoricalProcessExitReasons(context.packageName, 0, MAX_EXITS)
                    .map { BackgroundStop.Exit(it.timestamp, it.processName, it.reason, it.importance) }
            } catch (e: RuntimeException) {
                return@thread
            }
            val verdict = BackgroundStop.judge(
                exits, context.packageName, Preferences.getBackgroundStopCheckedAt(), System.currentTimeMillis()
            )
            // Remembered before showing, so each exit is judged once.
            Preferences.setBackgroundStopCheckedAt(verdict.checkedAt)
            if (!verdict.stoppedBySystem) return@thread
            if (BackgroundPlayback.current(context) == BackgroundPlayback.State.ALLOWED) return@thread

            Handler(Looper.getMainLooper()).postDelayed({
                val owner = activity as? LifecycleOwner
                if (activity.isFinishing || activity.isDestroyed) return@postDelayed
                if (owner != null && !owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@postDelayed
                ActionFeedback.show(
                    activity,
                    activity.getString(R.string.background_playback_stopped_notice),
                    R.string.menu_settings_button,
                    openSettings,
                )
            }, SHOW_DELAY_MS)
        }
    }
}
