package com.gesaracino.cithara.util

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters

/**
 * Folder works have no network constraint (OTH-07): the worker itself decides whether to wait. On
 * the work-manager test driver a work with no constraint runs at once, so tests that count the
 * works build their worker through this factory: it waits (asks for a retry) or transfers, as the
 * test says, and never touches the real connection state or the folder.
 */
@OptIn(UnstableApi::class)
class WaitingFolderWorkers(
    /** What the workers wait for; [DownloadRequirements.Wait.NONE] lets them transfer. */
    @Volatile var wait: DownloadRequirements.Wait = DownloadRequirements.Wait.NETWORK,
    @Volatile var outcome: FolderTransferOutcome = FolderTransferOutcome.SAVED,
) : WorkerFactory() {
    /** How many workers were built: each one is a wake-up of the app. */
    val runs: Int get() = built.get()
    private val built = java.util.concurrent.atomic.AtomicInteger()

    override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? =
        if (workerClassName == FolderDownloadWorker::class.java.name) {
            built.incrementAndGet()
            FolderDownloadWorker(
                appContext,
                workerParameters,
                waitFor = { wait },
                onSaved = { _, _ -> },
                transfer = { _, _, _ -> outcome },
            )
        } else {
            null
        }
}
