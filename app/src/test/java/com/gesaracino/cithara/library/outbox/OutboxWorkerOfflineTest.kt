package com.gesaracino.cithara.library.outbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.ListenableWorker.Result
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The queued-writes job sends nothing while the app is offline (COR-47): no pass, no attempt counted, no retry and no
 * wake-up (a wake-up is armed only by a pass that ran). Offline here is whatever `OfflineMode.current()` says: no
 * network, or a network with the active server marked unreachable; the worker reads one predicate for both.
 */
@RunWith(AndroidJUnit4::class)
class OutboxWorkerOfflineTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private var passes = 0

    private fun run(offline: Boolean, rowsRemain: Boolean = true, attempt: Int = 0): Result {
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
                OutboxWorker(appContext, workerParameters, isOffline = { offline }) { passes++; rowsRemain }
        }
        val worker = TestListenableWorkerBuilder<OutboxWorker>(context)
            .setWorkerFactory(factory)
            .setRunAttemptCount(attempt)
            .build()
        return runBlocking { worker.doWork() }
    }

    @Test
    fun aRunWhileOfflineSendsNothingAndEndsAsSuccessAtEveryAttempt() {
        for (attempt in 0..OutboxWorker.MAX_ATTEMPTS) {
            assertEquals("attempt $attempt", Result.success(), run(offline = true, rowsRemain = true, attempt = attempt))
        }

        assertEquals("no pass of likes, outbox or playlists ran", 0, passes)
    }

    @Test
    fun aRequestNotedWhileOfflineDoesNotMakeAPassEither() {
        OutboxWorker.noteRequest()

        assertEquals(Result.success(), run(offline = true))

        assertEquals(0, passes)
    }

    @Test
    fun onlineTheRunIsAsBefore() {
        assertEquals(Result.retry(), run(offline = false, rowsRemain = true, attempt = 0))
        assertEquals(1, passes)
        assertEquals(Result.success(), run(offline = false, rowsRemain = false))
        assertEquals(Result.success(), run(offline = false, rowsRemain = true, attempt = OutboxWorker.MAX_ATTEMPTS))
    }
}
