package com.gesaracino.cithara.util

import androidx.work.ListenableWorker
import java.io.IOException

/** How the transfer of one song to the download folder ended. */
enum class FolderTransferOutcome {
    /** The file is in the folder now. */
    SAVED,

    /** The file was already in the folder, complete. */
    ALREADY_PRESENT,

    /** Failed in a way that can pass: I/O error, timeout, HTTP 5xx, connection lost. */
    RETRY,

    /** Failed in a way trying again cannot fix: HTTP 4xx, no folder, folder not writable, no address. */
    GIVE_UP,

    /** Stopped before it finished: the work was cancelled, or the system stopped it. */
    STOPPED,
}

/** What the worker does with an outcome. */
enum class FolderDownloadStep {
    /** The song is in the folder: `success`. */
    DONE,

    /** Back to waiting for the backoff: `retry`. */
    WAIT_AND_RETRY,

    /** No more tries: `failure`. */
    FAIL,

    /** The work was stopped, which WorkManager handles; the song is not done. */
    STOP,
}

/** The pure rules behind the folder transfer and its worker. */
object FolderTransferOutcomes {
    /** `retry` only while `runAttemptCount` is below this, like the other workers. */
    const val MAX_ATTEMPTS = 5

    /**
     * What an HTTP status means for the transfer, or null when it is not a failure. 4xx is the
     * request itself (not allowed, not found), which the same request will not change; 5xx is
     * the server, which may come back.
     */
    @JvmStatic
    fun forHttpStatus(code: Int): FolderTransferOutcome? =
        when {
            code < 400 -> null
            code < 500 -> FolderTransferOutcome.GIVE_UP
            else -> FolderTransferOutcome.RETRY
        }

    /**
     * What an exception thrown by the transfer means. An I/O error from the server passes (timeout,
     * connection lost, DNS), so it is tried again; from a local source, a file or a document the
     * app already has, trying again reads the same thing. A bad address, a folder the app lost the
     * right to write and anything unexpected will not change.
     */
    @JvmStatic
    fun forFailure(error: Throwable, remoteSource: Boolean): FolderTransferOutcome =
        when {
            error is java.net.MalformedURLException -> FolderTransferOutcome.GIVE_UP
            error is IOException -> if (remoteSource) FolderTransferOutcome.RETRY else FolderTransferOutcome.GIVE_UP
            else -> FolderTransferOutcome.GIVE_UP
        }

    /** What the worker does with [outcome] on its run number [runAttemptCount] (0 for the first). */
    @JvmStatic
    fun step(outcome: FolderTransferOutcome, runAttemptCount: Int): FolderDownloadStep =
        when (outcome) {
            FolderTransferOutcome.SAVED, FolderTransferOutcome.ALREADY_PRESENT -> FolderDownloadStep.DONE
            FolderTransferOutcome.GIVE_UP -> FolderDownloadStep.FAIL
            FolderTransferOutcome.STOPPED -> FolderDownloadStep.STOP
            FolderTransferOutcome.RETRY ->
                if (runAttemptCount < MAX_ATTEMPTS) FolderDownloadStep.WAIT_AND_RETRY else FolderDownloadStep.FAIL
        }

    /** The worker result of [step]. A stopped work has no say: WorkManager ignores what it returns. */
    @JvmStatic
    fun result(step: FolderDownloadStep): ListenableWorker.Result =
        when (step) {
            FolderDownloadStep.DONE -> ListenableWorker.Result.success()
            FolderDownloadStep.WAIT_AND_RETRY -> ListenableWorker.Result.retry()
            FolderDownloadStep.FAIL, FolderDownloadStep.STOP -> ListenableWorker.Result.failure()
        }
}
