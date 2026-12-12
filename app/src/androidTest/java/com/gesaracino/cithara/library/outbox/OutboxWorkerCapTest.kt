package com.gesaracino.cithara.library.outbox

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.ListenableWorker.Result
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** The outbox worker retries only below the attempt cap (OUX-3.06); the reconnect and start-up triggers take over. */
@RunWith(AndroidJUnit4::class)
class OutboxWorkerCapTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private var passes = 0

    private fun run(rowsRemain: Boolean, attempt: Int): Result {
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
                OutboxWorker(appContext, workerParameters, isOffline = { false }) { passes++; rowsRemain }
        }
        val worker = TestListenableWorkerBuilder<OutboxWorker>(context)
            .setWorkerFactory(factory)
            .setRunAttemptCount(attempt)
            .build()
        return runBlocking { worker.doWork() }
    }

    @Test
    fun aRetryBelowTheCapMapsToRetry() {
        for (attempt in 0 until OutboxWorker.MAX_ATTEMPTS) {
            assertEquals("attempt $attempt", Result.retry(), run(rowsRemain = true, attempt = attempt))
        }
    }

    @Test
    fun aRetryAtTheCapMapsToSuccess() {
        assertEquals(Result.success(), run(rowsRemain = true, attempt = OutboxWorker.MAX_ATTEMPTS))
        assertEquals(Result.success(), run(rowsRemain = true, attempt = OutboxWorker.MAX_ATTEMPTS + 1))
    }

    @Test
    fun nothingRemainingMapsToSuccessAtAnyAttempt() {
        assertEquals(Result.success(), run(rowsRemain = false, attempt = 0))
        assertEquals(Result.success(), run(rowsRemain = false, attempt = OutboxWorker.MAX_ATTEMPTS))
    }

    @Test
    fun aRequestDuringAPassMakesTheWorkerGoRoundAgain() {
        var first = true
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
                OutboxWorker(appContext, workerParameters, isOffline = { false }) {
                    passes++
                    if (first) { first = false; OutboxWorker.noteRequest() }
                    false
                }
        }
        val worker = TestListenableWorkerBuilder<OutboxWorker>(context).setWorkerFactory(factory).build()
        assertEquals(Result.success(), runBlocking { worker.doWork() })
        assertEquals(2, passes)
    }
}
