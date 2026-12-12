package com.gesaracino.cithara.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker.Result
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** One run of the scheduled retry of failed downloads: ask the server first, send again only when it answers. */
@RunWith(AndroidJUnit4::class)
class DownloadRetryWorkerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private var probes = 0
    private var resends = 0

    private var runsCounted = 0
    private var runCount = 1

    private fun run(
        runAttemptCount: Int = 0,
        failed: Boolean = true,
        reachable: Boolean = true,
        failedAfterProbe: Boolean = failed,
    ): Result {
        var failedChecks = 0
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) =
                DownloadRetryWorker(
                    appContext,
                    workerParameters,
                    hasFailed = { if (failedChecks++ == 0) failed else failedAfterProbe },
                    probe = { probes++; reachable },
                    resend = { resends++; 1 },
                    recordRun = { runsCounted++; runCount },
                )
        }
        val worker = TestListenableWorkerBuilder<DownloadRetryWorker>(context)
            .setRunAttemptCount(runAttemptCount)
            .setWorkerFactory(factory)
            .build()
        return runBlocking { worker.doWork() }
    }

    @Test
    fun withNoFailedRowsItEndsInSuccessWithoutAskingTheServer() {
        assertEquals(Result.success(), run(failed = false))

        assertEquals(0, probes)
        assertEquals(0, resends)
    }

    @Test
    fun aServerThatAnswersGetsTheFailedRowsSentAgainOnce() {
        assertEquals(Result.success(), run(reachable = true))

        assertEquals(1, probes)
        assertEquals(1, resends)
    }

    @Test
    fun aReconnectHookThatSentThemDuringTheProbeLeavesNothingToSendTwice() {
        assertEquals(Result.success(), run(reachable = true, failedAfterProbe = false))

        assertEquals(1, probes)
        assertEquals(0, resends)
    }

    /** P3-D-01: the runs are counted per server across chains, so a server that answers while a download keeps failing is not asked for ever. */
    @Test
    fun theSixthRunStillResendsAndTheSeventhDoesNothing() {
        runCount = DownloadRetryWork.MAX_RUNS
        assertEquals(Result.success(), run())
        assertEquals(1, resends)

        runCount = DownloadRetryWork.MAX_RUNS + 1
        assertEquals(Result.success(), run())

        assertEquals("the seventh run asked nobody and sent nothing", 1, probes)
        assertEquals(1, resends)
        assertEquals("both runs were counted", 2, runsCounted)
    }

    @Test
    fun aRunWithNothingToRetryIsNotCounted() {
        assertEquals(Result.success(), run(failed = false))

        assertEquals(0, runsCounted)
    }

    @Test
    fun aServerThatDoesNotAnswerIsRetriedUntilTheCapThenItStops() {
        assertEquals(Result.retry(), run(runAttemptCount = 0, reachable = false))
        assertEquals(Result.retry(), run(runAttemptCount = DownloadRetryWork.MAX_ATTEMPTS - 1, reachable = false))
        assertEquals(Result.success(), run(runAttemptCount = DownloadRetryWork.MAX_ATTEMPTS, reachable = false))

        assertEquals(3, probes)
        assertEquals(0, resends)
    }
}
