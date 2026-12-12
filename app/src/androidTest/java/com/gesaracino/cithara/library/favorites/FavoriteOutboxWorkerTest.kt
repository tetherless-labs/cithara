package com.gesaracino.cithara.library.favorites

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

@RunWith(AndroidJUnit4::class)
class FavoriteOutboxWorkerTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private var flushes = 0

    private fun run(outcome: SyncOutcome, attempt: Int = 0): Result {
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
                FavoriteOutboxWorker(appContext, workerParameters) { flushes++; outcome }
        }
        val worker = TestListenableWorkerBuilder<FavoriteOutboxWorker>(context)
            .setWorkerFactory(factory)
            .setRunAttemptCount(attempt)
            .build()
        return runBlocking { worker.doWork() }
    }

    @Test
    fun successMapsToSuccess() {
        assertEquals(Result.success(), run(SyncOutcome.Success))
        assertEquals(1, flushes)
    }

    @Test
    fun skippedMapsToSuccess() {
        assertEquals(Result.success(), run(SyncOutcome.Skipped("empty")))
        assertEquals(Result.success(), run(SyncOutcome.Skipped("no-server")))
    }

    @Test
    fun retryableFailuresMapToRetryBelowTheAttemptCap() {
        val retryable = listOf(RemoteError.Network, RemoteError.NotNetworkFresh, RemoteError.Http(503), RemoteError.Http(429))
        for (error in retryable) {
            for (attempt in 0 until FavoriteOutboxWorker.MAX_ATTEMPTS) {
                assertEquals("$error attempt $attempt", Result.retry(), run(SyncOutcome.Failed(error), attempt))
            }
        }
    }

    @Test
    fun retryableFailureAtTheAttemptCapMapsToSuccess() {
        assertEquals(Result.success(), run(SyncOutcome.Failed(RemoteError.Network), FavoriteOutboxWorker.MAX_ATTEMPTS))
        assertEquals(Result.success(), run(SyncOutcome.Failed(RemoteError.Network), FavoriteOutboxWorker.MAX_ATTEMPTS + 1))
    }

    @Test
    fun nonRetryableFailuresMapToSuccess() {
        val failures = listOf(RemoteError.Subsonic(40), RemoteError.Subsonic(70), RemoteError.Malformed, RemoteError.Http(404))
        for (error in failures) {
            assertEquals("$error", Result.success(), run(SyncOutcome.Failed(error)))
        }
    }

    @Test
    fun theAttemptCapIsThree() {
        assertEquals(3, FavoriteOutboxWorker.MAX_ATTEMPTS)
    }

    @Test
    fun workManagerConstructorExists() {
        var captured: WorkerParameters? = null
        TestListenableWorkerBuilder<FavoriteOutboxWorker>(context)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker {
                    captured = workerParameters
                    return FavoriteOutboxWorker(appContext, workerParameters) { SyncOutcome.Success }
                }
            })
            .build()
        val defaultOnly = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? = null
        }
        val worker = defaultOnly.createWorkerWithDefaultFallback(context, FavoriteOutboxWorker::class.java.name, captured!!)
        assertTrue(worker is FavoriteOutboxWorker)
    }
}
