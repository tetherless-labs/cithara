package com.gesaracino.cithara.util

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.Reachability
import com.gesaracino.cithara.library.server.ActiveServer
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The retry of failed downloads that does not wait for something else to notice the outage and its
 * end. A transport failure keeps the rows of the active server for a retry (OTH-09), and the
 * counted reconnect re-sends them; but a download failure alone never takes the app offline, so
 * with no other request no reconnect is ever counted. This is one bounded one-off work for that
 * case, not polling: it exists only after a failure that kept a row, and it stops by itself. A row
 * kept after an HTTP 403 without a reason schedules none: the server was reached and refused.
 *
 * - Unique name [UNIQUE_NAME], `ExistingWorkPolicy.KEEP`: six failures in a row (one per track)
 *   must not restart the delay each time, or an album that keeps failing would never be tried. A
 *   chain that is waiting or backing off is left alone; one that ended starts a new chain at the
 *   next failure.
 * - No network constraint: WorkManager's `CONNECTED` needs a validated network, which a LAN-only
 *   Wi-Fi never has (see [FolderDownloads.networkType]); the worker asks the server itself.
 * - First run after [INITIAL_DELAY_SECONDS], then exponential backoff from [BACKOFF_SECONDS]; a
 *   retry only while `runAttemptCount` is below [MAX_ATTEMPTS], so the chain spans about
 *   sixteen minutes. After it the counted reconnect and "Retry failed downloads" remain.
 * - Cancelled when the failed rows are sent again ([DownloadUtil.retryFailedDownloads]) and when
 *   the active server's downloads are deleted; a run that finds no failed rows ends in success.
 * - Bounded per outage, not per chain: a small per-server count of runs ([MAX_RUNS], in the
 *   preferences, no backup) stops new chains once spent, and starts again at the server's next
 *   successful download, the user's own "Retry failed downloads", or a counted reconnect (the end
 *   of the outage, so a later outage has its own runs). A probe that merely answers does not give
 *   them back. Without the bound a server that answers while one download keeps failing was asked
 *   again about once a minute for ever.
 */
object DownloadRetryWork {
    private const val LOG_TAG = "DownloadRetryWork"

    const val UNIQUE_NAME = "download-retry"
    const val INITIAL_DELAY_SECONDS = 45L
    const val BACKOFF_SECONDS = 30L

    /** `retry` only while `runAttemptCount` is below this: six runs, about sixteen minutes in all. */
    const val MAX_ATTEMPTS = 5

    // WorkManager's first use opens its database; never on the caller's thread (a download listener).
    private val executor = Executors.newSingleThreadExecutor()

    @JvmStatic
    fun constraints(): Constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.NOT_REQUIRED).build()

    @JvmStatic
    fun buildRequest(): OneTimeWorkRequest =
        OneTimeWorkRequestBuilder<DownloadRetryWorker>()
            .setConstraints(constraints())
            .setInitialDelay(INITIAL_DELAY_SECONDS, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, BACKOFF_SECONDS, TimeUnit.SECONDS)
            .build()

    /**
     * The runs the server may have in all, from its last successful download or the user's own
     * retry: a chain is bounded by [MAX_ATTEMPTS], this bounds the chains, so a server that answers
     * while a download keeps failing is not asked again and again for ever (P3-D-01).
     */
    const val MAX_RUNS = 6

    /** The automatic runs [serverId] has had since the count was last reset. */
    @JvmStatic
    fun runsSoFar(serverId: String): Int =
        try {
            Preferences.downloadRetryRuns(serverId)
        } catch (e: RuntimeException) {
            0
        }

    /** Counts one run of [serverId]; returns the count including it. */
    @JvmStatic
    fun recordRun(serverId: String): Int {
        val runs = runsSoFar(serverId) + 1
        try {
            Preferences.setDownloadRetryRuns(serverId, runs)
        } catch (e: RuntimeException) {
            Log.w(LOG_TAG, "Retry run not counted", e)
        }
        return runs
    }

    /** A download of [serverId] succeeded, the user asked for the retry, or the server is reachable again after an outage: the budget starts again. Writes only when something was counted. */
    @JvmStatic
    fun resetRuns(serverId: String) {
        try {
            if (Preferences.downloadRetryRuns(serverId) > 0) Preferences.setDownloadRetryRuns(serverId, 0)
        } catch (e: RuntimeException) {
            Log.w(LOG_TAG, "Retry runs not reset", e)
        }
    }

    /** The server is seen reachable again (a counted reconnect): the outage is over, so the next one has its own runs (E-04). */
    @JvmStatic
    fun outageEnded(serverId: String) = resetRuns(serverId)

    /**
     * Called after a failure of [serverId] that kept a row: schedules the chain unless the server has
     * used its [MAX_RUNS] since the last success or user retry. Returns at once.
     */
    @JvmStatic
    fun schedule(context: Context, serverId: String) {
        if (runsSoFar(serverId) >= MAX_RUNS) return
        schedule(context)
    }

    /** Called after a failure that kept a row. Returns at once; the enqueue runs on its own thread. */
    @JvmStatic
    fun schedule(context: Context) {
        val appContext = context.applicationContext
        executor.execute {
            try {
                scheduleNow(WorkManager.getInstance(appContext))
            } catch (e: RuntimeException) {
                Log.w(LOG_TAG, "Download retry not scheduled", e)
            }
        }
    }

    internal fun scheduleNow(workManager: WorkManager) {
        workManager.enqueueUniqueWork(UNIQUE_NAME, ExistingWorkPolicy.KEEP, buildRequest())
    }

    /** Called when no failed row is left to retry (they were sent again, or their server was deleted). */
    @JvmStatic
    fun cancel(context: Context) {
        val appContext = context.applicationContext
        executor.execute {
            try {
                WorkManager.getInstance(appContext).cancelUniqueWork(UNIQUE_NAME)
            } catch (e: RuntimeException) {
                Log.w(LOG_TAG, "Download retry not cancelled", e)
            }
        }
    }
}

/**
 * One run of [DownloadRetryWork]: no failed rows of the active server → success; otherwise the
 * server is asked once through the single-flight probe (a probe that answers after an outage also
 * counts a reconnect, whose hook re-sends the rows), and when it answers the failed rows are sent
 * again; when it does not, `retry` until [DownloadRetryWork.MAX_ATTEMPTS], then success.
 */
@OptIn(UnstableApi::class)
class DownloadRetryWorker @JvmOverloads constructor(
    context: Context,
    params: WorkerParameters,
    /** Whether the active server has failed downloads kept for a retry. */
    private val hasFailed: () -> Boolean = { DownloadUtil.hasFailedDownloads(context) },
    /** Asks the server once; true when it is not marked unreachable afterwards. */
    private val probe: suspend () -> Boolean = {
        NetworkGraph.serverReachability.probeNow()
        NetworkGraph.serverReachability.state.value != Reachability.UNREACHABLE
    },
    /** Sends the failed rows again (the existing path); returns how many. */
    private val resend: () -> Int = { DownloadUtil.retryFailedDownloads(context) },
    /** Counts this run for the active server; returns the count including it. */
    private val recordRun: () -> Int = { ActiveServer.current()?.let { DownloadRetryWork.recordRun(it) } ?: 0 },
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        if (!hasFailed()) return Result.success()
        // The server has used its runs since its last success or user retry: the chains stop (P3-D-01).
        if (recordRun() > DownloadRetryWork.MAX_RUNS) return Result.success()
        if (!probe()) return retryOrStop()
        // The probe may have counted a reconnect, whose hook sent them first: check again.
        if (hasFailed()) resend()
        return Result.success()
    }

    private fun retryOrStop(): Result =
        if (runAttemptCount < DownloadRetryWork.MAX_ATTEMPTS) Result.retry() else Result.success()
}
