package com.gesaracino.cithara.util

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.preference.PreferenceManager
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.helper.ThemeHelper
import com.gesaracino.cithara.service.MediaService
import com.google.common.util.concurrent.MoreExecutors

/**
 * Applies a settings backup that was already read and checked, and restarts the app.
 *
 * It uses only the application context: leaving the Backup page while the restore runs must not
 * leave the settings written but never applied, so nothing here depends on a fragment or a view.
 */
object SettingsRestore {

    /** How long the music gets to stop and the message to be read before the process ends. */
    private const val RESTART_DELAY_MS = 1500L

    /**
     * Restores [json] (a file [SettingsBackup.fromJson] accepted) and restarts the app.
     * [onApplied] runs on the main thread with the message to show once the data is restored; it
     * is a courtesy and may do nothing when the screen is gone. [onInvalid] runs instead when
     * nothing could be written.
     */
    @OptIn(UnstableApi::class)
    fun apply(appContext: Context, json: String, onApplied: (String) -> Unit, onInvalid: () -> Unit) {
        val main = Handler(Looper.getMainLooper())
        val prefs = PreferenceManager.getDefaultSharedPreferences(appContext)
        val oldLanguage: String? = prefs.getString("language", "default")
        // The saved servers are in the database, which the main thread may not touch.
        Thread {
            val count = SettingsBackup.importSettings(json, prefs, SettingsBackup.keys(appContext))
            if (count < 0) {
                main.post(onInvalid)
                return@Thread
            }
            // A database that fails here must not take the settings that were already restored down with it.
            val servers = runCatching { ServerBackup.restore(json, AppDatabase.getInstance().serverDao()) }
                .getOrDefault(ServerBackup.Restored(added = 0, inFile = 0))
            main.post {
                val message =
                    // A file without servers (an older backup) keeps the message it always had.
                    if (servers.inFile == 0) {
                        appContext.resources.getQuantityString(R.plurals.settings_imported_count, count, count)
                    } else {
                        appContext.resources.getQuantityString(
                            R.plurals.settings_imported_with_servers_count, count, count, servers.added
                        )
                    }
                runCatching { onApplied(message) }
                runCatching { hotReload(appContext, prefs, oldLanguage) }
                stopPlayback(appContext)
                main.postDelayed({ restart(appContext) }, RESTART_DELAY_MS)
            }
        }.start()
    }

    /** What takes effect without waiting for the restart. Must run on the main thread. */
    private fun hotReload(context: Context, prefs: android.content.SharedPreferences, oldLanguage: String?) {
        /* Hot-reload lan remote */
        if (!Preferences.isLanRemoteEnabled()) {
            com.gesaracino.cithara.lan.LanRemoteSession.disconnect()
            com.gesaracino.cithara.lan.LanReceiverService.closePairing()
            context.stopService(Intent(context, com.gesaracino.cithara.lan.LanReceiverService::class.java))
        }

        /* Hot-reload download requirements */
        // The restored "Download only on Wi-Fi" holds queued downloads back or lets them go (DownloadGate).
        DownloadGate.refresh(context)

        /* Hot-reload theme */
        ThemeHelper.applyTheme(
            prefs.getString(Preferences.THEME, ThemeHelper.DEFAULT_MODE) ?: ThemeHelper.DEFAULT_MODE
        )

        /* Hot-reload language */
        // The screen is not recreated: the restart that follows rebuilds it.
        val language = prefs.getString("language", "default")
        if (language != oldLanguage) {
            AppCompatDelegate.setApplicationLocales(
                if ("default" == language) LocaleListCompat.getEmptyLocaleList()
                else LocaleListCompat.forLanguageTags(language!!)
            )
        }
    }

    /**
     * Pauses and stops the player through a controller, the way the rest of the app talks to the
     * music service. The queue is kept, so the music can be picked up again after the restart.
     */
    @OptIn(UnstableApi::class)
    private fun stopPlayback(context: Context) {
        runCatching {
            val future = MediaBrowser.Builder(context, SessionToken(context, ComponentName(context, MediaService::class.java)))
                .buildAsync()
            future.addListener({
                runCatching {
                    val browser = future.get()
                    browser.pause()
                    browser.stop()
                }
                MediaBrowser.releaseFuture(future)
            }, MoreExecutors.directExecutor())
        }
    }

    /** The tracker a restart is waiting on for the app to come back to the front, if any; main thread only. */
    private var waitingOn: ActivityTracker? = null

    /**
     * Restarts the app so everything is rebuilt from the restored settings. Android 10+ blocks an
     * activity start from the background, and Android 14+ also blocks one delivered by an alarm, so
     * a restart is only possible with the app in front. If the user left during the delay, the
     * process is kept and the restart happens the next time an activity resumes with the app really
     * in front (a relaunch of a background activity does not count; if Android kills the process
     * meanwhile, the next cold start already uses the restored settings).
     * "In front" comes from [tracker], which knows at once; the process lifecycle owner lags 700 ms.
     * Must run on the main thread. [exit] ends the process; it is a parameter so tests can replace it.
     */
    internal fun restart(
        context: Context,
        tracker: ActivityTracker = ActivityTracker.shared,
        exit: () -> Unit = { Runtime.getRuntime().exit(0) }
    ) {
        if (tracker.isInFront) {
            if (relaunch(context)) exit()
            return
        }
        if (waitingOn === tracker) return
        waitingOn = tracker
        tracker.onNextResume {
            waitingOn = null
            if (relaunch(context)) exit()
        }
    }

    /** Starts the launch activity in a new task. Returns false if that failed, so the process stays alive. */
    private fun relaunch(context: Context): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        } ?: return false
        return runCatching { context.startActivity(intent) }.isSuccess
    }
}
