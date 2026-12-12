package com.gesaracino.cithara.library.sync

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.sync.LibrarySyncRunner.RunResult

/**
 * Runs one [LibrarySyncRunner] pass for the server in the [KEY_SERVER_ID] input (D-9).
 *
 * - missing input: `failure`
 * - `RETRY`: `retry` while the attempt count is below [MAX_ATTEMPTS], then `success` and the next
 *   period (or the next trigger) tries again
 * - every other result, including `STOPPED_AUTH` (the error stays in `library_sync_state` for the
 *   UI, no retry storm): `success`
 *
 * It never runs in the foreground, never asks to be expedited (D-5), and never touches downloads
 * or playback. WorkManager creates it through the `(Context, WorkerParameters)` constructor.
 */
class LibrarySyncWorker @JvmOverloads constructor(
    context: Context,
    params: WorkerParameters,
    private val runner: LibrarySyncRunner = LibraryGraph.syncRunner,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val serverId = inputData.getString(KEY_SERVER_ID)
        if (serverId.isNullOrEmpty()) {
            Log.w(TAG, "no server id in the input")
            return Result.failure()
        }
        val result = runner.run(serverId)
        Log.i(TAG, "result=$result attempt=$runAttemptCount")
        return if (result == RunResult.RETRY && runAttemptCount < MAX_ATTEMPTS) {
            Result.retry()
        } else {
            Result.success()
        }
    }

    companion object {
        private const val TAG = "LibrarySyncWorker"

        /** Input key: the id of the server to sync. */
        const val KEY_SERVER_ID = "serverId"

        /** `RETRY` becomes `Result.retry()` only while `runAttemptCount` is below this. */
        const val MAX_ATTEMPTS = 3
    }
}
