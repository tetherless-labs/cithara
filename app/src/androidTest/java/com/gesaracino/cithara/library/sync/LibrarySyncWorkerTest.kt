package com.gesaracino.cithara.library.sync

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ListenableWorker
import androidx.work.ListenableWorker.Result
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.LibrarySyncRunner.RunResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibrarySyncWorkerTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    private val ranFor = mutableListOf<String>()

    private fun runnerReturning(result: RunResult): LibrarySyncRunner {
        // The steps are stubbed so that the runner ends with the wanted result.
        return when (result) {
            RunResult.SUCCESS -> stubRunner()
            RunResult.RETRY -> stubRunner(flush = SyncOutcome.Failed(RemoteError.Network))
            RunResult.SKIPPED_NOT_ACTIVE -> stubRunner(active = "other")
            RunResult.SKIPPED_NO_SERVER -> stubRunner(exists = false)
            RunResult.STOPPED_AUTH -> stubRunner(flush = SyncOutcome.Failed(RemoteError.Subsonic(40)))
        }
    }

    private fun stubRunner(
        active: String? = SERVER,
        exists: Boolean = true,
        flush: SyncOutcome = SyncOutcome.Success,
    ) = LibrarySyncRunner(
        activeServerId = { active },
        serverExists = { exists },
        flushOutbox = { flush },
        syncStarred = { ranFor += it; SyncOutcome.Success },
        syncAlbumCatalogue = { SyncOutcome.Success },
        syncArtistIndex = { SyncOutcome.Success },
        syncPlaylistCatalogue = { SyncOutcome.Success },
        syncGenreIndex = { SyncOutcome.Success },
    )

    private fun build(runner: LibrarySyncRunner, attempt: Int = 0, input: Boolean = true): LibrarySyncWorker {
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker =
                LibrarySyncWorker(appContext, workerParameters, runner)
        }
        val builder = TestListenableWorkerBuilder<LibrarySyncWorker>(context)
            .setWorkerFactory(factory)
            .setRunAttemptCount(attempt)
        if (input) builder.setInputData(workDataOf(LibrarySyncWorker.KEY_SERVER_ID to SERVER))
        return builder.build()
    }

    private fun run(result: RunResult, attempt: Int = 0): Result =
        runBlocking { build(runnerReturning(result), attempt).doWork() }

    @Test
    fun successMapsToSuccess() {
        assertEquals(Result.success(), run(RunResult.SUCCESS))
        assertEquals(listOf(SERVER), ranFor)
    }

    @Test
    fun notActiveMapsToSuccess() {
        assertEquals(Result.success(), run(RunResult.SKIPPED_NOT_ACTIVE))
    }

    @Test
    fun noServerMapsToSuccess() {
        assertEquals(Result.success(), run(RunResult.SKIPPED_NO_SERVER))
    }

    @Test
    fun authMapsToSuccess() {
        assertEquals(Result.success(), run(RunResult.STOPPED_AUTH))
    }

    @Test
    fun retryMapsToRetryBelowTheAttemptCap() {
        for (attempt in 0..2) {
            assertEquals("attempt $attempt", Result.retry(), run(RunResult.RETRY, attempt))
        }
    }

    @Test
    fun retryAtTheAttemptCapMapsToSuccess() {
        assertEquals(Result.success(), run(RunResult.RETRY, attempt = 3))
        assertEquals(Result.success(), run(RunResult.RETRY, attempt = 4))
    }

    @Test
    fun missingServerIdMapsToFailure() {
        val worker = build(runnerReturning(RunResult.SUCCESS), input = false)
        assertEquals(Result.failure(), runBlocking { worker.doWork() })
        assertTrue(ranFor.isEmpty())
    }

    @Test
    fun workManagerConstructorExists() {
        // Capture real WorkerParameters, then create the worker the way WorkManager's default
        // factory does: by reflection through the (Context, WorkerParameters) constructor.
        var captured: WorkerParameters? = null
        TestListenableWorkerBuilder<LibrarySyncWorker>(context)
            .setWorkerFactory(object : WorkerFactory() {
                override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker {
                    captured = workerParameters
                    return LibrarySyncWorker(appContext, workerParameters, stubRunner())
                }
            })
            .build()
        // A factory that creates nothing: only the reflective fallback remains.
        val defaultOnly = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? = null
        }
        val worker = defaultOnly
            .createWorkerWithDefaultFallback(context, LibrarySyncWorker::class.java.name, captured!!)
        assertTrue(worker is LibrarySyncWorker)
    }

    private companion object {
        const val SERVER = "s1"
    }
}
