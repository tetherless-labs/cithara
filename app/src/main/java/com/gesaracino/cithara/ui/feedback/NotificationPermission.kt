package com.gesaracino.cithara.ui.feedback

import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.gesaracino.cithara.util.Preferences

/**
 * The notification permission (Android 13 and later), asked for the first time the user starts a
 * download and never again. Playback does not need it: the media notification and the lock screen
 * controls are exempt. Downloads need it for their progress notification. There is no explanation
 * before the system prompt, since it appears right after the user tapped Download.
 */
object NotificationPermission {
    /** Not used by any other request of the activities (the local network one is 101). */
    const val REQUEST_CODE = 102

    /** The value of `Manifest.permission.POST_NOTIFICATIONS`, spelled out because the constant only exists from API 33. */
    const val PERMISSION = "android.permission.POST_NOTIFICATIONS"

    private const val FIRST_SDK = 33

    /** True on Android 13 and later, when the permission is missing and was never requested. */
    @JvmStatic
    fun shouldAsk(sdkInt: Int, granted: Boolean, alreadyAsked: Boolean): Boolean =
        sdkInt >= FIRST_SDK && !granted && !alreadyAsked

    /**
     * Requests the permission if the user has not been asked yet, for a download the user started.
     * Does nothing when [activity] is null or closing, without using up the one request. Safe to
     * call from any thread.
     */
    @JvmStatic
    fun maybeAskForDownloads(activity: Activity?) {
        if (activity == null) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            askOnMain(activity)
        } else {
            Handler(Looper.getMainLooper()).post { askOnMain(activity) }
        }
    }

    private fun askOnMain(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val granted = Build.VERSION.SDK_INT < FIRST_SDK ||
            ContextCompat.checkSelfPermission(activity, PERMISSION) == PackageManager.PERMISSION_GRANTED
        if (!shouldAsk(Build.VERSION.SDK_INT, granted, Preferences.isNotificationPermissionAsked())) return

        Preferences.setNotificationPermissionAsked()
        ActivityCompat.requestPermissions(activity, arrayOf(PERMISSION), REQUEST_CODE)
    }
}
