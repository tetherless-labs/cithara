package com.gesaracino.cithara.library.plays

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.sync.SyncOutcome

/** Migrates legacy pending-play rows without replaying their uncertain server effects.
 * Existing scheduled work is retained across upgrades; the general outbox owns new delivery.
 */
class PlayOutboxWorker @JvmOverloads constructor(
    context: Context,
    params: WorkerParameters,
    private val flush: suspend () -> SyncOutcome = { LibraryGraph.migrateLegacyPlayReports() },
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val outcome = flush()
        val retry = shouldRetry(outcome, runAttemptCount)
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
        private const val TAG = "PlayOutboxWorker"

        /** `retry` only while `runAttemptCount` is below this. */
        const val MAX_ATTEMPTS = 3

        /** The rule of [doWork]: retry a retryable failure while [runAttemptCount] is below [MAX_ATTEMPTS]. */
        internal fun shouldRetry(outcome: SyncOutcome, runAttemptCount: Int): Boolean =
            outcome is SyncOutcome.Failed && outcome.error.retryable && runAttemptCount < MAX_ATTEMPTS
    }
}
