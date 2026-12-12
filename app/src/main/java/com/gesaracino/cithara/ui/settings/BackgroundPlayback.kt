package com.gesaracino.cithara.ui.settings

import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.annotation.StringRes
import androidx.core.net.toUri
import com.gesaracino.cithara.R

/**
 * Whether Android lets the music keep playing with the screen off: the "Background playback" row
 * of Settings > Playback, and the check behind the notice shown after Android stopped the music.
 * It is the system's battery optimization for the app, not a setting of ours, so nothing is stored.
 */
object BackgroundPlayback {
    /** The row on the Playback page. */
    const val KEY = "background_playback"

    /** The page that has it, for the notice's Settings action. */
    const val PAGE_KEY = "page_playback"

    enum class State(@StringRes val summary: Int) {
        /** Exempt from battery optimization and not restricted: the music keeps playing. */
        ALLOWED(R.string.settings_background_playback_summary_allowed),

        /** The user restricted the app's background activity (Android 9 and later). */
        RESTRICTED(R.string.settings_background_playback_summary_restricted),

        /** The default: Android may stop the music on some phones. */
        OPTIMIZED(R.string.settings_background_playback_summary_optimized),
    }

    /** Restricted wins over allowed: a restricted app is stopped whatever its optimization says. */
    @JvmStatic
    fun state(ignoringOptimizations: Boolean, backgroundRestricted: Boolean): State = when {
        backgroundRestricted -> State.RESTRICTED
        ignoringOptimizations -> State.ALLOWED
        else -> State.OPTIMIZED
    }

    @JvmStatic
    fun current(context: Context): State {
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val ignoring = power?.isIgnoringBatteryOptimizations(context.packageName) ?: false
        val activities = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val restricted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            (activities?.isBackgroundRestricted ?: false)
        return state(ignoring, restricted)
    }

    /**
     * Opens the app's page in the system settings, where battery use can be changed. Needs no
     * special permission, unlike asking for the exemption directly. Falls back to the system list
     * of optimized apps on a phone without that page.
     */
    @JvmStatic
    fun openSystemSettings(context: Context) {
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(details)
        } catch (e: ActivityNotFoundException) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (ignored: ActivityNotFoundException) {
                // Nothing on this phone can show it.
            }
        }
    }
}
