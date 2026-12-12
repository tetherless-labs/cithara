package com.gesaracino.cithara.library.favorites

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.sync.SyncOutcome

/**
 * Sends the queued stars and unstars when the network is back, also after the process was killed
 * (P6-T2, D-3). `FavoriteRepository.starLater` enqueues it through
 * `LibraryGraph.requestFavoriteFlushWork()`, in addition to the in-process triggers of Phase 5.
 *
 * - `Failed` with a retryable error (rows stayed queued): `retry` while the attempt count is below
 *   [MAX_ATTEMPTS], then `success`. The next trigger sends them.
 * - every other outcome: `success`
 *
 * Known limitation: the work is unique with `KEEP`, so a star queued while a run is already in
 * progress is not part of that run. The next trigger sends it: app start, a server switch, the
 * next `starLater`, or step 1 of the library sync.
 *
 * It never runs in the foreground and never asks to be expedited (D-5).
 */
class FavoriteOutboxWorker @JvmOverloads constructor(
    context: Context,
    params: WorkerParameters,
    private val flush: suspend () -> SyncOutcome = { LibraryGraph.favoriteOutboxProcessor.flush() },
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val outcome = flush()
        val retry = outcome is SyncOutcome.Failed && outcome.error.retryable && runAttemptCount < MAX_ATTEMPTS
        Log.i(TAG, "outcome=${describe(outcome)} attempt=$runAttemptCount retry=$retry")
        return if (retry) Result.retry() else Result.success()
    }

    private fun describe(outcome: SyncOutcome): String =
        when (outcome) {
            SyncOutcome.Success -> "Success"
            is SyncOutcome.Skipped -> "Skipped(${outcome.reason})"
            is SyncOutcome.Failed -> "Failed(${outcome.error.code})"
        }

    companion object {
        private const val TAG = "FavoriteOutboxWorker"

        /** `retry` only while `runAttemptCount` is below this. */
        const val MAX_ATTEMPTS = 3
    }
}
