package com.gesaracino.cithara.util

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.scheduler.Requirements
import kotlinx.coroutines.launch
import org.junit.Test
import org.mockito.Mockito.inOrder
import org.mockito.Mockito.mock

/** The order in which the gate sets what a download waits for on the manager (P3-D-10). */
@OptIn(UnstableApi::class)
class DownloadGateTest {
    private val manager: DownloadManager = mock(DownloadManager::class.java)

    @Test
    fun aPauseComesBeforeTheRequirementIsRelaxed() {
        // From a Wi-Fi-only hold on a metered network to a pause (server away, sign-in needed): relaxing first
        // would let the queued songs start for an instant.
        DownloadGate.applyHold(manager, DownloadRequirements.Hold(DownloadRequirements.NONE, paused = true))

        val order = inOrder(manager)
        order.verify(manager).pauseDownloads()
        order.verify(manager).setRequirements(DownloadRequirements.NONE)
        order.verifyNoMoreInteractions()
    }

    @Test
    fun aRequirementIsSetBeforeTheManagerIsResumed() {
        val network = Requirements(Requirements.NETWORK)

        DownloadGate.applyHold(manager, DownloadRequirements.Hold(network, paused = false))

        val order = inOrder(manager)
        order.verify(manager).setRequirements(network)
        order.verify(manager).resumeDownloads()
        order.verifyNoMoreInteractions()
    }

    /** E-03: a cleared sign-in of the active server refreshes the waiting downloads; another server's does not. */
    @Test
    fun aClearedSignInOfTheActiveServerRefreshesTheWaitingDownloads() = kotlinx.coroutines.test.runTest {
        val cleared = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 4)
        var refreshed = 0
        val job = launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            DownloadGate.followSignIn(cleared, { "A" }) { refreshed++ }
        }
        cleared.emit("B")
        org.junit.Assert.assertEquals(0, refreshed)
        cleared.emit("A")
        org.junit.Assert.assertEquals(1, refreshed)
        job.cancel()
    }

    @Test
    fun noWaitSetsNoRequirementAndResumes() {
        DownloadGate.applyHold(manager, DownloadRequirements.Hold(DownloadRequirements.NONE, paused = false))

        val order = inOrder(manager)
        order.verify(manager).setRequirements(DownloadRequirements.NONE)
        order.verify(manager).resumeDownloads()
    }

    @Test
    fun theHoldsTheSchedulerNeedsStayTheRequirementAlone() {
        // No device network, or Wi-Fi only on a metered network: resumed, the requirement alone (Media3 schedules
        // the job that restarts the service only while it waits for a requirement and is not paused).
        for (wait in listOf(DownloadRequirements.Wait.NETWORK, DownloadRequirements.Wait.WIFI)) {
            val hold = DownloadRequirements.holdFor(wait, deviceConnected = wait == DownloadRequirements.Wait.WIFI, wifiOnly = false)
            org.junit.Assert.assertFalse("$wait is held by the requirement alone", hold.paused)
            org.junit.Assert.assertTrue("$wait has a requirement", hold.requirements.requirements != 0)
        }
    }
}
