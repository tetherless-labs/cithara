package com.gesaracino.cithara.library.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The wake-up of a held uncertain-play retry on a real WorkManager (test driver): its own unique work. */
@RunWith(AndroidJUnit4::class)
class HeldRetrySchedulerTest {
    private lateinit var context: Context
    private lateinit var workManager: WorkManager
    private lateinit var scheduler: WorkManagerSyncScheduler

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        workManager = WorkManager.getInstance(context)
        scheduler = WorkManagerSyncScheduler(context)
    }

    private fun infos(name: String): List<WorkInfo> = workManager.getWorkInfosForUniqueWork(name).get()

    @Test
    fun aHoldEnqueuesOneUniqueWakeUpWithTheDelayAndTheNetworkConstraint() {
        scheduler.scheduleHeldRetry(TimeUnit.HOURS.toMillis(1))

        assertEquals("outbox-held-retry", WorkManagerSyncScheduler.HELD_RETRY)
        assertNotEquals(WorkManagerSyncScheduler.FAVORITES, WorkManagerSyncScheduler.HELD_RETRY)
        val info = infos(WorkManagerSyncScheduler.HELD_RETRY).single()
        assertEquals(WorkInfo.State.ENQUEUED, info.state)
        assertEquals(TimeUnit.HOURS.toMillis(1), info.initialDelayMillis)
        assertEquals(NetworkType.CONNECTED, info.constraints.requiredNetworkType)
    }

    @Test
    fun aLaterRequestReplacesTheWakeUpSoTheEarliestHoldWins() {
        scheduler.scheduleHeldRetry(TimeUnit.HOURS.toMillis(1))
        scheduler.scheduleHeldRetry(TimeUnit.MINUTES.toMillis(40))

        val live = infos(WorkManagerSyncScheduler.HELD_RETRY).filter { it.state == WorkInfo.State.ENQUEUED }
        assertEquals(1, live.size)
        assertEquals(TimeUnit.MINUTES.toMillis(40), live.single().initialDelayMillis)
    }

    @Test
    fun noHoldLeftCancelsTheWakeUp() {
        scheduler.scheduleHeldRetry(TimeUnit.HOURS.toMillis(1))
        scheduler.cancelHeldRetry()

        assertTrue(infos(WorkManagerSyncScheduler.HELD_RETRY).none { it.state == WorkInfo.State.ENQUEUED })
    }

    @Test
    fun theWakeUpNeverTouchesTheImmediateOutboxRequests() {
        scheduler.scheduleHeldRetry(TimeUnit.HOURS.toMillis(1))
        scheduler.requestOutboxFlush()
        scheduler.requestOutboxFlush()

        val favorite = infos(WorkManagerSyncScheduler.FAVORITES)
        assertTrue("an immediate request is not swallowed by the wake-up", favorite.any { it.initialDelayMillis == 0L })
        assertEquals(WorkInfo.State.ENQUEUED, infos(WorkManagerSyncScheduler.HELD_RETRY).single().state)
    }
}
