package com.gesaracino.cithara.util

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.gesaracino.cithara.service.DownloadProgressState

/**
 * Copies one song to the download folder (see [FolderDownloads]). The song comes in the tags of
 * the work ([FolderDownloadRequest]). The outcome of the transfer decides the result
 * ([FolderTransferOutcomes.step]):
 * - saved, or already there: `success`
 * - I/O error, timeout, HTTP 5xx, connection lost: `retry`, backing off from 30 s, while the run
 *   count is below [FolderTransferOutcomes.MAX_ATTEMPTS], then `failure`
 * - HTTP 4xx, no folder, folder not writable, no address: `failure`
 * - the app is offline, the server asks to sign in, or "Download only on Wi-Fi" is on and the
 *   network is metered ([DownloadGate.currentWait]): `retry`, without a transfer and without a
 *   notification. While the device has a network the work has no network constraint, because
 *   WorkManager's `CONNECTED` and `UNMETERED` need a validated network, which a LAN-only Wi-Fi never
 *   has (OTH-07); a reconnect schedules the backed-off works at once ([FolderDownloads.retryDeferred]).
 *   With no network at the device at all it has one (see [FolderDownloads.networkType]), so it does
 *   not wake until a network is there.
 *
 * A plain `Worker`, not a coroutine one, on purpose: it runs on WorkManager's own thread pool, a
 * few threads wide, which is what keeps a list of thousands of songs from opening that many
 * connections at once.
 *
 * It never runs in the foreground and never asks to be expedited.
 */
@OptIn(UnstableApi::class)
class FolderDownloadWorker @JvmOverloads constructor(
    context: Context,
    params: WorkerParameters,
    /** What the download waits for now: the app offline, sign-in needed, Wi-Fi only on a metered network. */
    private val waitFor: () -> DownloadRequirements.Wait = { DownloadGate.currentWait() },
    /** What follows a saved song: its covers are kept for the player (SCR-18). */
    private val onSaved: (Context, FolderDownloadRequest) -> Unit = { appContext, request ->
        DownloadArtwork.prefetch(appContext, request.serverId, request.song)
    },
    private val transfer: (Context, FolderDownloadRequest, () -> Boolean) -> FolderTransferOutcome = { appContext, request, stopped ->
        ExternalAudioWriter.transfer(appContext, request.serverId, request.song, request.playlistId, request.playlistName) { stopped() }
    },
) : Worker(context, params) {

    override fun doWork(): Result {
        val request = FolderDownloadRequest.fromTags(tags)
        if (request == null) {
            Log.w(TAG, "no song in the tags of the work")
            return Result.failure()
        }

        val progress = DownloadProgressState.getInstance()
        if (shouldWait()) {
            // Not an attempt of the transfer, and not a transfer that started: no progress update, so no
            // notification is posted per song and per wake. The one waiting notification of the batch was
            // posted when it was queued (P3-D-06).
            Log.i(TAG, "song=${request.song.id} waits for the connection")
            return Result.retry()
        }
        progress.onTransferStarted(applicationContext, request.song.title ?: request.song.id)

        val outcome = try {
            transfer(applicationContext, request) { isStopped }
        } catch (e: Exception) {
            Log.w(TAG, "transfer of ${request.song.id} failed", e)
            FolderTransferOutcomes.forFailure(e, remoteSource = true)
        }

        val step = FolderTransferOutcomes.step(outcome, runAttemptCount)
        Log.i(TAG, "song=${request.song.id} outcome=$outcome attempt=$runAttemptCount step=$step")
        when (step) {
            FolderDownloadStep.DONE -> {
                if (outcome == FolderTransferOutcome.ALREADY_PRESENT) progress.onSkipped(applicationContext)
                else progress.onSuccess(applicationContext)
                runCatching { onSaved(applicationContext, request) }
                    .onFailure { Log.w(TAG, "covers not kept for ${request.song.id}", it) }
            }
            FolderDownloadStep.FAIL -> progress.onFailed(applicationContext)
            // Back to waiting: not downloading, and not done.
            FolderDownloadStep.WAIT_AND_RETRY, FolderDownloadStep.STOP -> progress.onWaiting(applicationContext)
        }
        return FolderTransferOutcomes.result(step)
    }

    /** True when the transfer must not start now. A state that cannot be read is no reason to wait: the transfer tells. */
    private fun shouldWait(): Boolean =
        try {
            waitFor() != DownloadRequirements.Wait.NONE
        } catch (e: RuntimeException) {
            false
        }

    private companion object {
        const val TAG = "FolderDownloadWorker"
    }
}
