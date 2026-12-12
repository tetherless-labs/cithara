package com.gesaracino.cithara.util

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.activity.MainActivity

/**
 * The pure decision: a refused play is explained by a notification only when playback is locked, no
 * screen of the app is in front (an open app shows the unlock dialog instead) and the person allowed
 * notifications.
 */
internal fun shouldPostTrialEndedNotice(locked: Boolean, appInFront: Boolean, permissionGranted: Boolean): Boolean =
    locked && !appInFront && permissionGranted

/**
 * Tells the user why a play from outside the app (media notification, headphones, a media key) did
 * nothing after the Play trial: the player stays paused and, with no screen open, nothing else would
 * say so. One fixed id, so repeated refusals update the same notification instead of stacking.
 */
object TrialEndedNotice {
    internal const val CHANNEL_ID = "purchase_and_trial"
    internal const val NOTIFICATION_ID = 7302

    /** Posts the notice when [shouldPostTrialEndedNotice] says so. Never asks for the permission. */
    @JvmStatic
    fun postIfNeeded(context: Context) {
        val allowed = hasPermission(context)
        if (!shouldPostTrialEndedNotice(AppAccess.state() == AccessState.Locked, ActivityTracker.shared.isInFront, allowed)) return
        runCatching { post(context) }
    }

    // MainActivity is marked opt-in by media3 lint (it uses unstable APIs); only its class literal is used here.
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    internal fun post(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, context.getString(R.string.purchase_channel_name), NotificationManager.IMPORTANCE_LOW)
            )
        }
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: Intent(context, MainActivity::class.java)
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val open = PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_cithara)
                .setContentTitle(context.getString(R.string.trial_ended_notice_title))
                .setContentText(context.getString(R.string.trial_ended_notice_text))
                .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.trial_ended_notice_text)))
                .setContentIntent(open)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .build()
        )
    }

    /** Removes the notice: the app was opened, or the unlock dialog is showing, or the app got unlocked. */
    @JvmStatic
    fun cancel(context: Context) {
        runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
    }

    private fun hasPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
}
