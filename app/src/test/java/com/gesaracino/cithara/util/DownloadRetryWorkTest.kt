package com.gesaracino.cithara.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.BackoffPolicy
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The scheduled retry of failed downloads on a real WorkManager (test driver): its own unique, bounded work. */
@RunWith(AndroidJUnit4::class)
class DownloadRetryWorkTest {
    private lateinit var context: Context
    private lateinit var workManager: WorkManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        workManager = WorkManager.getInstance(context)
    }

    private fun infos(): List<WorkInfo> = workManager.getWorkInfosForUniqueWork(DownloadRetryWork.UNIQUE_NAME).get()

    @Test
    fun theWorkHasItsOwnNameAShortDelayNoNetworkConstraintAndAnExponentialBackoff() {
        DownloadRetryWork.scheduleNow(workManager)

        assertEquals("download-retry", DownloadRetryWork.UNIQUE_NAME)
        val info = infos().single()
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertEquals(TimeUnit.SECONDS.toMillis(45), info.initialDelayMillis)
        // WorkManager's CONNECTED needs a validated network, which a LAN-only Wi-Fi never has.
        assertEquals(NetworkType.NOT_REQUIRED, info.constraints.requiredNetworkType)
        val request = DownloadRetryWork.buildRequest()
        assertEquals(BackoffPolicy.EXPONENTIAL, request.workSpec.backoffPolicy)
        assertEquals(TimeUnit.SECONDS.toMillis(30), request.workSpec.backoffDelayDuration)
        assertEquals(DownloadRetryWorker::class.java.name, request.workSpec.workerClassName)
    }

    @Test
    fun aSecondFailureKeepsTheChainInsteadOfRestartingIt() {
        DownloadRetryWork.scheduleNow(workManager)
        val first = infos().single()
        repeat(5) { DownloadRetryWork.scheduleNow(workManager) }

        val live = infos().filter { it.state == WorkInfo.State.ENQUEUED }
        assertEquals(1, live.size)
        assertEquals(first.id, live.single().id)
    }

    private fun waitForChain(): Boolean {
        val deadline = System.currentTimeMillis() + 5000
        while (infos().isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(50)
        Thread.sleep(200)
        return infos().isNotEmpty()
    }

    /** P3-D-01: the runs of a server are counted across chains and across resends; the cap stops new chains, a reset gives them back. */
    @Test
    fun aServerThatHasUsedItsRunsGetsNoNewChainUntilItsCountIsReset() {
        val server = "srv-cap"
        try {
            for (run in 1..DownloadRetryWork.MAX_RUNS) {
                assertEquals(run, DownloadRetryWork.recordRun(server))
                if (run < DownloadRetryWork.MAX_RUNS) {
                    DownloadRetryWork.schedule(context, server)
                    assertTrue("run $run of the budget still schedules", waitForChain())
                    workManager.cancelUniqueWork(DownloadRetryWork.UNIQUE_NAME).result.get()
                    workManager.pruneWork().result.get()
                }
            }
            assertEquals(DownloadRetryWork.MAX_RUNS, DownloadRetryWork.runsSoFar(server))
            workManager.pruneWork().result.get()

            DownloadRetryWork.schedule(context, server)
            Thread.sleep(400)
            assertTrue("the budget is spent: nothing is scheduled", infos().isEmpty())

            DownloadRetryWork.resetRuns(server)
            assertEquals(0, DownloadRetryWork.runsSoFar(server))
            DownloadRetryWork.schedule(context, server)
            assertTrue("a success or a user retry gives the runs back", waitForChain())
        } finally {
            DownloadRetryWork.resetRuns(server)
        }
    }

    /** E-04: the budget is per outage: capped within one, given back when the server is seen reachable again. */
    @Test
    fun aReconnectGivesALaterOutageItsOwnRunsButOneOutageStaysCapped() {
        val server = "srv-outage"
        try {
            repeat(DownloadRetryWork.MAX_RUNS) { DownloadRetryWork.recordRun(server) }
            DownloadRetryWork.schedule(context, server)
            Thread.sleep(400)
            assertTrue("within the outage the cap holds", infos().isEmpty())

            DownloadRetryWork.outageEnded(server)

            assertEquals(0, DownloadRetryWork.runsSoFar(server))
            DownloadRetryWork.schedule(context, server)
            assertTrue("the next outage retries by itself again", waitForChain())
        } finally {
            DownloadRetryWork.resetRuns(server)
        }
    }

    @Test
    fun theRunsAreCountedPerServer() {
        try {
            DownloadRetryWork.recordRun("srv-a")
            DownloadRetryWork.recordRun("srv-a")
            DownloadRetryWork.recordRun("srv-b")

            assertEquals(2, DownloadRetryWork.runsSoFar("srv-a"))
            assertEquals(1, DownloadRetryWork.runsSoFar("srv-b"))
            assertEquals(0, DownloadRetryWork.runsSoFar("srv-c"))
        } finally {
            DownloadRetryWork.resetRuns("srv-a")
            DownloadRetryWork.resetRuns("srv-b")
        }
    }

    @Test
    fun cancellingLeavesNoLiveRetry() {
        DownloadRetryWork.scheduleNow(workManager)
        workManager.cancelUniqueWork(DownloadRetryWork.UNIQUE_NAME).result.get()

        assertTrue(infos().none { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING })
    }

    @Test
    fun theChainIsBoundedAboutSixteenMinutes() {
        // Runs at 45 s, then 30, 60, 120, 240 and 480 s after each retry: six runs.
        val seconds = DownloadRetryWork.INITIAL_DELAY_SECONDS +
            (0 until DownloadRetryWork.MAX_ATTEMPTS).sumOf { DownloadRetryWork.BACKOFF_SECONDS shl it }
        assertTrue(seconds in 14 * 60..18 * 60)
    }
}
