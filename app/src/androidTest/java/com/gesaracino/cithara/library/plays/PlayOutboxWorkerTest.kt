package com.gesaracino.cithara.library.plays

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.ListenableWorker.Result
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.SyncOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** SYNC-003: the `play-outbox` worker around a fake flush, as `FavoriteOutboxWorkerTest` does for the favorites. */
@RunWith(AndroidJUnit4::class)
class PlayOutboxWorkerTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private var flushes = 0

    private fun run(outcome: SyncOutcome, attempt: Int = 0): Result {
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
                PlayOutboxWorker(appContext, workerParameters) { flushes++; outcome }
        }
        val worker = TestListenableWorkerBuilder<PlayOutboxWorker>(context)
            .setWorkerFactory(factory)
            .setRunAttemptCount(attempt)
            .build()
        return runBlocking { worker.doWork() }
    }

    @Test
    fun successAndSkippedMapToSuccess() {
        assertEquals(Result.success(), run(SyncOutcome.Success))
        assertEquals(Result.success(), run(SyncOutcome.Skipped("empty")))
        assertEquals(Result.success(), run(SyncOutcome.Skipped("scrobbling-off")))
        assertEquals(3, flushes)
    }

    @Test
    fun retryableFailuresMapToRetryBelowTheAttemptCapAndToSuccessAtIt() {
        for (error in listOf(RemoteError.Network, RemoteError.NotNetworkFresh, RemoteError.Http(503), RemoteError.Http(429))) {
            for (attempt in 0 until PlayOutboxWorker.MAX_ATTEMPTS) {
                assertEquals("$error attempt $attempt", Result.retry(), run(SyncOutcome.Failed(error), attempt))
            }
            assertEquals("$error at the cap", Result.success(), run(SyncOutcome.Failed(error), PlayOutboxWorker.MAX_ATTEMPTS))
        }
    }

    @Test
    fun nonRetryableFailuresMapToSuccess() {
        for (error in listOf(RemoteError.Subsonic(40), RemoteError.Subsonic(50), RemoteError.Malformed, RemoteError.Http(404))) {
            assertEquals("$error", Result.success(), run(SyncOutcome.Failed(error)))
        }
    }

    @Test
    fun workManagerConstructorExists() {
        var captured: WorkerParameters? = null
        TestListenableWorkerBuilder<PlayOutboxWorker>(context)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker {
                    captured = workerParameters
                    return PlayOutboxWorker(appContext, workerParameters) { SyncOutcome.Success }
                }
            })
            .build()
        val defaultOnly = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? = null
        }
        val worker = defaultOnly.createWorkerWithDefaultFallback(context, PlayOutboxWorker::class.java.name, captured!!)
        assertTrue(worker is PlayOutboxWorker)
    }
}
