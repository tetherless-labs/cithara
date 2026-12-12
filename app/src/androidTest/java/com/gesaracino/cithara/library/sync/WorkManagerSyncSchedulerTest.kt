package com.gesaracino.cithara.library.sync

import android.content.Context
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestDriver
import androidx.work.testing.WorkManagerTestInitHelper
import com.gesaracino.cithara.library.plays.PlayOutboxWorker
import com.gesaracino.cithara.library.outbox.OutboxWorker
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/**
 * `WorkManagerSyncScheduler` on the test WorkManager (F-2 pattern): a synchronous executor and a
 * worker factory that builds the real workers around fakes that record what they were asked to do.
 */
@RunWith(AndroidJUnit4::class)
class WorkManagerSyncSchedulerTest {
    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    private val syncedServers = mutableListOf<String>()
    private var activeServer = "s1"
    private var playFlushes = 0
    @Volatile private var outboxFlushes = 0
    private var favoriteHold: CompletableDeferred<Unit>? = null

    private lateinit var workManager: WorkManager
    private lateinit var driver: TestDriver
    private lateinit var scheduler: WorkManagerSyncScheduler

    private val runner = LibrarySyncRunner(
        activeServerId = { activeServer },
        serverExists = { true },
        flushOutbox = { SyncOutcome.Success },
        syncStarred = { syncedServers += it; SyncOutcome.Success },
        syncAlbumCatalogue = { SyncOutcome.Success },
        syncArtistIndex = { SyncOutcome.Success },
        syncPlaylistCatalogue = { SyncOutcome.Success },
        syncGenreIndex = { SyncOutcome.Success },
    )

    @Before
    fun setUp() {
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? =
                when (workerClassName) {
                    LibrarySyncWorker::class.java.name -> LibrarySyncWorker(appContext, workerParameters, runner)
                    PlayOutboxWorker::class.java.name ->
                        PlayOutboxWorker(appContext, workerParameters) { playFlushes++; SyncOutcome.Success }
                    OutboxWorker::class.java.name ->
                        OutboxWorker(appContext, workerParameters, isOffline = { false }) { outboxFlushes++; favoriteHold?.await(); false }
                    else -> null
                }
        }
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder()
                .setMinimumLoggingLevel(Log.DEBUG)
                .setExecutor(SynchronousExecutor())
                .setWorkerFactory(factory)
                .build(),
        )
        workManager = WorkManager.getInstance(context)
        driver = WorkManagerTestInitHelper.getTestDriver(context)!!
        scheduler = WorkManagerSyncScheduler(context)
    }

    private fun infos(name: String): List<WorkInfo> = workManager.getWorkInfosForUniqueWork(name).get()

    private fun single(name: String): WorkInfo {
        val all = infos(name)
        assertEquals("one job for $name", 1, all.size)
        return all.single()
    }

    @Test
    fun ensurePeriodicCreatesOneJobAndUpdateReplacesTheInput() {
        scheduler.ensurePeriodic("s1", NetworkType.CONNECTED)
        scheduler.ensurePeriodic("s2", NetworkType.CONNECTED)

        val info = single(WorkManagerSyncScheduler.PERIODIC)
        assertEquals(WorkInfo.State.ENQUEUED, info.state)

        activeServer = "s2"
        driver.setAllConstraintsMet(info.id)
        driver.setPeriodDelayMet(info.id)

        assertEquals("the run used the updated input", listOf("s2"), syncedServers)
        assertEquals("one periodic job, waiting for the next period", WorkInfo.State.ENQUEUED, single(WorkManagerSyncScheduler.PERIODIC).state)
    }

    @Test
    fun periodicHasTheSpecifiedPeriodAndConstraints() {
        scheduler.ensurePeriodic("s1", NetworkType.UNMETERED)

        val info = single(WorkManagerSyncScheduler.PERIODIC)
        assertEquals(NetworkType.UNMETERED, info.constraints.requiredNetworkType)
        assertTrue(info.constraints.requiresBatteryNotLow())
        assertFalse(info.constraints.requiresCharging())
        val periodicity = info.periodicityInfo
        assertNotNull(periodicity)
        assertEquals(TimeUnit.HOURS.toMillis(24), periodicity!!.repeatIntervalMillis)
        assertEquals(TimeUnit.HOURS.toMillis(6), periodicity.flexIntervalMillis)
    }

    @Test
    fun changingTheNetworkTypeUpdatesTheConstraintInPlace() {
        scheduler.ensurePeriodic("s1", NetworkType.CONNECTED)
        assertEquals(NetworkType.CONNECTED, single(WorkManagerSyncScheduler.PERIODIC).constraints.requiredNetworkType)

        scheduler.ensurePeriodic("s1", NetworkType.UNMETERED)

        assertEquals(NetworkType.UNMETERED, single(WorkManagerSyncScheduler.PERIODIC).constraints.requiredNetworkType)
    }

    @Test
    fun catchUpHasOnlyTheNetworkConstraint() {
        scheduler.requestCatchUp("s1", NetworkType.UNMETERED)

        val info = single(WorkManagerSyncScheduler.CATCH_UP)
        assertEquals(NetworkType.UNMETERED, info.constraints.requiredNetworkType)
        assertFalse(info.constraints.requiresBatteryNotLow())
        assertFalse(info.constraints.requiresCharging())
    }

    @Test
    fun catchUpKeepDeduplicatesAndRunsOnlyOnceTheConstraintsAreMet() {
        scheduler.requestCatchUp("s1", NetworkType.CONNECTED)
        scheduler.requestCatchUp("s2", NetworkType.CONNECTED)

        val info = single(WorkManagerSyncScheduler.CATCH_UP)
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertTrue("it waits for the network", syncedServers.isEmpty())

        driver.setAllConstraintsMet(info.id)

        assertEquals("KEEP kept the first request", listOf("s1"), syncedServers)
        assertEquals(WorkInfo.State.SUCCEEDED, single(WorkManagerSyncScheduler.CATCH_UP).state)
    }

    @Test
    fun favoriteFlushHasTheConnectedConstraintAndTwoRequestsGiveOneJob() {
        scheduler.requestFavoriteFlush()
        scheduler.requestFavoriteFlush()

        val info = single(WorkManagerSyncScheduler.FAVORITES)
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertEquals(NetworkType.CONNECTED, info.constraints.requiredNetworkType)
        assertFalse(info.constraints.requiresBatteryNotLow())
        assertEquals(0, outboxFlushes)

        driver.setAllConstraintsMet(info.id)

        assertEquals("the worker that ran is OutboxWorker (the factory builds no other for this name)", 1, outboxFlushes)
        assertEquals(WorkInfo.State.SUCCEEDED, single(WorkManagerSyncScheduler.FAVORITES).state)
    }

    @Test
    fun aFavoriteRequestThenAnOutboxRequestGiveOneWorkOfTheOutboxWorkerClass() {
        scheduler.requestFavoriteFlush()
        scheduler.requestOutboxFlush()

        val info = single(WorkManagerSyncScheduler.FAVORITES)
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        driver.setAllConstraintsMet(info.id)

        assertEquals("OutboxWorker delivered every kind", 1, outboxFlushes)
        assertEquals(WorkInfo.State.SUCCEEDED, single(WorkManagerSyncScheduler.FAVORITES).state)
    }

    @Test
    fun tenOutboxRequestsGiveOneWorkerWithKeep() {
        repeat(10) { scheduler.requestOutboxFlush() }

        val info = single(WorkManagerSyncScheduler.FAVORITES)
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertEquals(NetworkType.CONNECTED, info.constraints.requiredNetworkType)
        assertEquals(0, outboxFlushes)

        driver.setAllConstraintsMet(info.id)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (outboxFlushes == 0 && System.nanoTime() < deadline) Thread.sleep(10)
        assertEquals("one worker ran", 1, outboxFlushes)
        assertEquals(WorkInfo.State.SUCCEEDED, single(WorkManagerSyncScheduler.FAVORITES).state)
    }

    @Test
    fun anOutboxRequestWhileFavoriteWorkIsRunningIsKeptOutNotAppended() {
        favoriteHold = CompletableDeferred()
        scheduler.requestFavoriteFlush()
        val first = single(WorkManagerSyncScheduler.FAVORITES)
        driver.setAllConstraintsMet(first.id)
        assertEquals(WorkInfo.State.RUNNING, infos(WorkManagerSyncScheduler.FAVORITES).single().state)

        scheduler.requestOutboxFlush()

        assertEquals("KEEP: no second worker is chained", 1, infos(WorkManagerSyncScheduler.FAVORITES).size)
        favoriteHold!!.complete(Unit)
    }

    @Test
    fun playFlushHasTheConnectedConstraintAndTwoRequestsGiveOneJob() {
        scheduler.requestPlayFlush()
        scheduler.requestPlayFlush()

        assertEquals("play-outbox", WorkManagerSyncScheduler.PLAYS)
        val info = single(WorkManagerSyncScheduler.PLAYS)
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertEquals(NetworkType.CONNECTED, info.constraints.requiredNetworkType)
        assertFalse(info.constraints.requiresBatteryNotLow())
        assertEquals(0, playFlushes)

        driver.setAllConstraintsMet(info.id)

        assertEquals(1, playFlushes)
        assertEquals(0, outboxFlushes)
        assertEquals(WorkInfo.State.SUCCEEDED, single(WorkManagerSyncScheduler.PLAYS).state)
    }

    @Test
    fun cancelPlayFlushCancelsOnlyThePlayJob() {
        scheduler.requestFavoriteFlush()
        scheduler.requestPlayFlush()

        scheduler.cancelPlayFlush()

        assertEquals(WorkInfo.State.CANCELLED, single(WorkManagerSyncScheduler.PLAYS).state)
        assertEquals(WorkInfo.State.ENQUEUED, single(WorkManagerSyncScheduler.FAVORITES).state)
    }

    @Test
    fun allFourJobsCarryTheTag() {
        scheduler.ensurePeriodic("s1", NetworkType.CONNECTED)
        scheduler.requestCatchUp("s1", NetworkType.CONNECTED)
        scheduler.requestFavoriteFlush()
        scheduler.requestPlayFlush()

        for (name in listOf(WorkManagerSyncScheduler.PERIODIC, WorkManagerSyncScheduler.CATCH_UP, WorkManagerSyncScheduler.FAVORITES, WorkManagerSyncScheduler.PLAYS)) {
            assertTrue("tag on $name", WorkManagerSyncScheduler.TAG in single(name).tags)
        }
        assertEquals("library-sync", WorkManagerSyncScheduler.TAG)
        assertEquals(4, workManager.getWorkInfosByTag(WorkManagerSyncScheduler.TAG).get().size)
    }

    @Test
    fun cancelPeriodicCancelsTheJob() {
        scheduler.ensurePeriodic("s1", NetworkType.CONNECTED)

        scheduler.cancelPeriodic()

        assertEquals(WorkInfo.State.CANCELLED, single(WorkManagerSyncScheduler.PERIODIC).state)
    }

    @Test
    fun cancelCatchUpAndCancelFavoriteFlushCancelTheirJobs() {
        scheduler.requestCatchUp("s1", NetworkType.CONNECTED)
        scheduler.requestFavoriteFlush()

        scheduler.cancelCatchUp()
        scheduler.cancelFavoriteFlush()

        assertEquals(WorkInfo.State.CANCELLED, single(WorkManagerSyncScheduler.CATCH_UP).state)
        assertEquals(WorkInfo.State.CANCELLED, single(WorkManagerSyncScheduler.FAVORITES).state)
    }

    @Test
    fun cancelPeriodicLeavesTheOtherTwoJobsAlone() {
        scheduler.ensurePeriodic("s1", NetworkType.CONNECTED)
        scheduler.requestCatchUp("s1", NetworkType.CONNECTED)
        scheduler.requestFavoriteFlush()

        scheduler.cancelPeriodic()

        assertEquals(WorkInfo.State.ENQUEUED, single(WorkManagerSyncScheduler.CATCH_UP).state)
        assertEquals(WorkInfo.State.ENQUEUED, single(WorkManagerSyncScheduler.FAVORITES).state)
    }

    @Test
    fun isPeriodicScheduledFollowsTheJob() = runBlocking {
        assertFalse("nothing yet", scheduler.isPeriodicScheduled())

        scheduler.ensurePeriodic("s1", NetworkType.CONNECTED)
        assertTrue("enqueued", scheduler.isPeriodicScheduled())

        scheduler.cancelPeriodic()
        assertFalse("cancelled", scheduler.isPeriodicScheduled())

        scheduler.ensurePeriodic("s1", NetworkType.CONNECTED)
        assertTrue("scheduled again", scheduler.isPeriodicScheduled())
    }

    @Test
    fun theCatchUpDoesNotCountAsThePeriodicJob() = runBlocking {
        scheduler.requestCatchUp("s1", NetworkType.CONNECTED)
        scheduler.requestFavoriteFlush()

        assertFalse(scheduler.isPeriodicScheduled())
    }
}
