package com.gesaracino.cithara.library.outbox

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.gesaracino.cithara.library.LibraryGraph

/**
 * The wake-up of the earliest retry (`outbox-held-retry`, set at the end of an outbox or like pass: a backed-off row
 * below the attempt limit, or a held uncertain-play retry). It asks the server once and, only when it answers,
 * requests the outbox work and the likes' flush for the active server ([HeldRetryWakeUp]); it runs no pass of
 * its own, so it never runs beside the `favorite-outbox` worker.
 */
class HeldRetryWorker @JvmOverloads constructor(
    context: Context,
    params: WorkerParameters,
    private val wakeUp: suspend () -> Unit = LibraryGraph::runWakeUp,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        wakeUp()
        return Result.success()
    }
}
