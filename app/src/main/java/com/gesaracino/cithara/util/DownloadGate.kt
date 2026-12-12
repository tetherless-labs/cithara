package com.gesaracino.cithara.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadService
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.repository.DownloadRepository
import com.gesaracino.cithara.service.DownloaderManager
import com.gesaracino.cithara.service.DownloaderService
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Holds the downloads of the app's own storage back while they must wait, and lets them go when
 * the wait ends (OTH-07). Media3 has no network requirement while downloads may run
 * (it would need a validated network, see [DownloadRequirements]). [DownloadRequirements.waitFor]
 * says when to wait (the app is offline, the active server asks to sign in, or "Download only on
 * Wi-Fi" is on and the network in use is metered) and [DownloadRequirements.holdFor] how: a wait the
 * requirement expresses (no device network, or Wi-Fi only on a metered network) is the requirement
 * alone with the manager resumed, so Media3 schedules the job that restarts the service when a
 * network appears, even after a process death; a wait it cannot express (a network, but the server
 * unreachable or a sign-in needed) is `pauseDownloads`. A held download stays queued in Media3's
 * index and as a waiting row of the download table, so the Downloads screen lists it.
 *
 * Event-driven, no polling: the status of offline mode and the default network (its metered flag)
 * are collected once, and the "Download only on Wi-Fi" switch and the backup restore call [refresh].
 * `DownloadService.onCreate` resumes the manager, so the service calls [onServiceCreated] to hold it
 * back again at once.
 */
@OptIn(UnstableApi::class)
object DownloadGate {
    private const val TAG = "DownloadGate"

    private val started = AtomicBoolean(false)

    /**
     * What a download waits for, from the four facts: the app is [offline] (no device network or the
     * server unreachable), the server asks to sign in ([signInNeeded]), "Download only on Wi-Fi" is
     * on and the network in use is metered. Pure; [DownloadRequirements.Wait.NONE] means run.
     */
    @JvmStatic
    fun waitFor(offline: Boolean, signInNeeded: Boolean, wifiOnly: Boolean, metered: Boolean): DownloadRequirements.Wait =
        DownloadRequirements.waitFor(offline || signInNeeded, wifiOnly, metered)

    /** What a download started now waits for, read from the live state. Reads and builds offline mode: not for app start. */
    @JvmStatic
    fun currentWait(): DownloadRequirements.Wait {
        val mode = NetworkGraph.offlineMode
        val snapshot = NetworkGraph.networkSnapshot.value
        return waitFor(
            offline = mode.current(),
            signInNeeded = mode.currentStatus() == ConnectionStatus.SignInNeeded,
            wifiOnly = Preferences.isDownloadWifiOnly(),
            metered = snapshot != null && snapshot.metered,
        )
    }

    /**
     * Starts following the connection, once: every change of its status or of the network in use
     * re-applies the hold. Call from the main activity's start (offline mode must not be built at
     * app start) and from the download service.
     */
    @JvmStatic
    fun start(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        AppCoroutines.applicationScope.launch {
            try {
                combine(NetworkGraph.offlineMode.status, NetworkGraph.networkSnapshot) { status, snapshot -> status to snapshot?.metered }
                    .collect { evaluate(appContext) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                started.set(false)
                Log.w(TAG, "not following the connection: ${e.javaClass.simpleName}")
            }
        }
        // A sign-in that clears "Sign in needed": the songs a refusal of the credentials kept are sent again, and the
        // ones the gate held are rebuilt, with the credentials now (P3-D-03, E-03).
        AppCoroutines.applicationScope.launch {
            try {
                followSignIn(NetworkGraph.serverReachability.signInCleared, { ActiveServer.current() }) {
                    DownloadUtil.refreshDownloadCredentials(appContext)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                Log.w(TAG, "not following the sign-in: ${e.javaClass.simpleName}")
            }
        }
    }

    /** Runs [refresh] for every sign-in of the active server that cleared "Sign in needed". Ends only with its scope. */
    internal suspend fun followSignIn(signInCleared: kotlinx.coroutines.flow.Flow<String>, active: () -> String?, refresh: () -> Unit) {
        signInCleared.collect { serverId ->
            if (serverId == active()) {
                try {
                    refresh()
                } catch (e: RuntimeException) {
                    Log.w(TAG, "waiting downloads not refreshed after the sign-in: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    /**
     * The credentials of [serverId] were saved anew (an accepted sign-in, a saved server form): when it is the
     * active server, its waiting downloads are rebuilt with them, off the caller's thread. Idempotent: a request
     * whose address is already current is left alone (E-03).
     */
    @JvmStatic
    fun onCredentialsRenewed(context: Context, serverId: String?) {
        val appContext = context.applicationContext
        AppCoroutines.applicationScope.launch {
            try {
                if (serverId != null && serverId == ActiveServer.current()) DownloadUtil.refreshDownloadCredentials(appContext)
            } catch (e: RuntimeException) {
                Log.w(TAG, "waiting downloads not refreshed for new credentials: ${e.javaClass.simpleName}")
            }
        }
    }

    /** Re-applies the hold now, for a change the collector cannot see (the Wi-Fi-only switch, a restored backup). */
    @JvmStatic
    fun refresh(context: Context) {
        val appContext = context.applicationContext
        AppCoroutines.applicationScope.launch { evaluate(appContext) }
        FolderDownloads.updateConstraints(appContext, Preferences.isDownloadWifiOnly())
    }

    /** The download service has just resumed the manager (its `onCreate` does): hold it back again if it must wait. */
    @JvmStatic
    fun onServiceCreated(context: Context) {
        try {
            apply(DownloadUtil.getDownloadManager(context))
        } catch (e: RuntimeException) {
            Log.w(TAG, "hold not applied: ${e.javaClass.simpleName}")
        }
        start(context)
    }

    private fun evaluate(context: Context) {
        try {
            val queued = hasQueuedRows()
            // Nothing queued and no manager yet: nothing of the manager's to hold or to let go, and it is not built for it.
            val wait = if (queued || DownloadUtil.isDownloadManagerBuilt()) apply(DownloadUtil.getDownloadManager(context)) else currentWait()
            // The works of a chosen download folder wait on the system with no network at all, and wake by themselves
            // (backing off) only while one is there (P3-D-06).
            if (Preferences.getDownloadDirectoryUri() != null) FolderDownloads.updateConstraints(context, Preferences.isDownloadWifiOnly())
            if (wait == DownloadRequirements.Wait.NONE) {
                if (queued) restartService(context)
                // The folder works that backed off while the connection was missing.
                FolderDownloads.retryDeferred(context)
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "hold not evaluated: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Whether the active server has a row that is queued and not downloaded and not failed: a
     * waiting one. (A failed one is sent again by the reconnect or the retry action, not by the gate.)
     */
    private fun hasQueuedRows(): Boolean {
        val server = ActiveServer.current()
        if (server.isNullOrEmpty()) return false
        return DownloadRepository().failedDownloads.any { it.serverId == server && !DownloaderManager.isFailed(server, it.id) }
    }

    /** Pauses or resumes the manager on its own thread, for what the download waits for now. Returns that. */
    private fun apply(manager: DownloadManager): DownloadRequirements.Wait {
        val wait = currentWait()
        val hold = DownloadRequirements.holdFor(wait, NetworkGraph.isDeviceConnected(), Preferences.isDownloadWifiOnly())
        val action = Runnable { applyHold(manager, hold) }
        if (Looper.myLooper() == manager.applicationLooper) action.run() else Handler(manager.applicationLooper).post(action)
        return wait
    }

    /**
     * Sets [hold] on the manager, on its own thread. A wait the requirement expresses is held by it alone
     * (resumed): Media3 then schedules the job that restarts the service when a network appears, also
     * after the process was killed. Only a wait it cannot express (network present, server away or
     * sign-in needed) is a pause. At a cold start the status is not yet known and reads as reachable, so
     * the gate opens; that is safe, as a failing transport keeps the row and retries.
     *
     * The order keeps a download from starting in between (P3-D-10): a pause comes before the
     * requirement is relaxed (going from a Wi-Fi-only hold to a pause on a metered network would let
     * queued songs start for an instant), and a requirement is set before the manager is resumed.
     */
    internal fun applyHold(manager: DownloadManager, hold: DownloadRequirements.Hold) {
        if (hold.paused) {
            manager.pauseDownloads()
            manager.setRequirements(hold.requirements)
        } else {
            manager.setRequirements(hold.requirements)
            manager.resumeDownloads()
        }
    }

    /**
     * Brings the download service back for downloads that were held back: the service stops itself
     * when the manager has nothing to run. Android refuses that from the background; the manager was
     * already resumed above, so the downloads still go on while the process lives.
     */
    private fun restartService(context: Context) {
        try {
            // In the foreground, as every start of the service here: started from the background, the
            // service would later try to promote itself and Android would refuse then (see DownloaderManager.download).
            DownloadService.sendResumeDownloads(context, DownloaderService::class.java, true)
        } catch (e: IllegalStateException) {
            Log.i(TAG, "download service not restarted (app in the background)")
        }
    }
}
