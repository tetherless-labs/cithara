package com.gesaracino.cithara.util

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.Configuration
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkQuery
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.gesaracino.cithara.service.DownloaderManager
import com.gesaracino.cithara.subsonic.models.Child
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The folder downloads on a real WorkManager, with the test driver: works stay enqueued until a test lets them run. */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class FolderDownloadsTest {
    private lateinit var context: Context
    private lateinit var workManager: WorkManager
    private val workers = WaitingFolderWorkers()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).setWorkerFactory(workers).build(),
        )
        workManager = WorkManager.getInstance(context)
    }

    private fun request(id: String, playlistId: String? = null, playlistName: String? = null, serverId: String = SERVER) =
        FolderDownloadRequest(Child(id).apply { title = "Song $id" }, playlistId, playlistName, serverId)

    private fun works(vararg states: WorkInfo.State): List<WorkInfo> =
        workManager.getWorkInfos(WorkQuery.Builder.fromTags(listOf(FolderDownloads.TAG)).addStates(states.toList()).build()).get()

    private fun enqueue(wifiOnly: Boolean, vararg requests: FolderDownloadRequest): Int =
        FolderDownloads.enqueueNow(workManager, context, requests.toList(), wifiOnly, DownloaderManager.getRemovalGeneration())

    /**
     * WorkManager's CONNECTED and UNMETERED both need a validated network, which a LAN-only Wi-Fi never
     * has (OTH-07): the work has no network constraint and the worker waits for the connection itself.
     */
    @Test
    fun theWorkHasNoNetworkConstraintWhateverTheSetting() {
        assertEquals(NetworkType.NOT_REQUIRED, FolderDownloads.networkType(true))
        assertEquals(NetworkType.NOT_REQUIRED, FolderDownloads.networkType(false))
        assertEquals(NetworkType.NOT_REQUIRED, FolderDownloads.constraints(true).requiredNetworkType)
        assertEquals(NetworkType.NOT_REQUIRED, FolderDownloads.constraints(false).requiredNetworkType)
    }

    /** P3-D-06: with no network at the device the system holds the work (one wake-up when a network appears), not a backoff per song. */
    @Test
    fun withNoNetworkAtAllTheWorkWaitsOnTheSystemForOne() {
        assertEquals(NetworkType.CONNECTED, FolderDownloads.networkType(wifiOnly = false, deviceConnected = false))
        assertEquals(NetworkType.UNMETERED, FolderDownloads.networkType(wifiOnly = true, deviceConnected = false))
        assertEquals(NetworkType.NOT_REQUIRED, FolderDownloads.networkType(wifiOnly = true, deviceConnected = true))
        assertEquals(NetworkType.CONNECTED, FolderDownloads.constraints(false, false).requiredNetworkType)
    }

    @Test
    fun songsQueuedWithNoNetworkNeverRunUntilOneIsThere() {
        assertEquals(3, FolderDownloads.enqueueNow(workManager, context, listOf(request("a"), request("b"), request("c")), false, DownloaderManager.getRemovalGeneration(), deviceConnected = false))

        // Not one run, so not one wake-up and not one notification: they are enqueued with no attempt made.
        val waiting = works(WorkInfo.State.ENQUEUED)
        assertEquals(3, waiting.size)
        assertTrue(waiting.all { it.constraints.requiredNetworkType == NetworkType.CONNECTED })
        assertTrue(waiting.all { it.runAttemptCount == 0 })
        assertEquals(0, workers.runs)
    }

    @Test
    fun aNetworkAtTheDeviceMovesTheWaitingWorksBackToNoConstraintAndAReconnectRunsThem() {
        FolderDownloads.enqueueNow(workManager, context, listOf(request("a"), request("b")), false, DownloaderManager.getRemovalGeneration(), deviceConnected = false)
        val ids = works(WorkInfo.State.ENQUEUED).map { it.id }.toSet()

        // A LAN-only Wi-Fi: connected but never validated, so the system constraint would never be met.
        assertEquals(2, FolderDownloads.updateConstraintsNow(workManager, wifiOnly = false, deviceConnected = true))

        val after = works(WorkInfo.State.ENQUEUED, WorkInfo.State.SUCCEEDED, WorkInfo.State.RUNNING)
        assertEquals("same works", ids, after.map { it.id }.toSet())
        assertTrue(after.all { it.constraints.requiredNetworkType == NetworkType.NOT_REQUIRED })
    }

    @Test
    fun losingTheNetworkPointsTheWaitingWorksAtTheSystemConstraint() {
        enqueue(false, request("a"), request("b"))
        assertEquals(2, works(WorkInfo.State.ENQUEUED).size)

        assertEquals(2, FolderDownloads.updateConstraintsNow(workManager, wifiOnly = false, deviceConnected = false))

        assertTrue(works(WorkInfo.State.ENQUEUED).all { it.constraints.requiredNetworkType == NetworkType.CONNECTED })
        // Nothing more is asked of them: a second look changes nothing.
        assertEquals(0, FolderDownloads.updateConstraintsNow(workManager, wifiOnly = false, deviceConnected = false))
    }

    @Test
    fun theWorksThatBackedOffWhileTheDeviceWasConnectedRunAtOnceWhenTheWaitEnds() {
        enqueue(true, request("a"), request("b"))
        workers.wait = DownloadRequirements.Wait.NONE

        assertEquals(2, FolderDownloads.retryDeferredNow(workManager, wifiOnly = true, deviceConnected = true))

        assertEquals(2, works(WorkInfo.State.SUCCEEDED).size)
    }

    @Test
    fun theWorkOfASongIsUniquePerSongAndTaggedForCancelling() {
        val built = FolderDownloads.buildRequest(request("a"), wifiOnly = true)

        assertTrue(built.tags.contains(FolderDownloads.TAG))
        assertTrue(built.tags.contains("folder-download-song:$SERVER|a"))
        assertEquals("folder-download:$SERVER|a", FolderDownloads.uniqueName(SERVER, "a"))
        assertEquals(NetworkType.NOT_REQUIRED, built.workSpec.constraints.requiredNetworkType)
        assertFalse("never expedited", built.workSpec.expedited)
        assertEquals(30_000L, built.workSpec.backoffDelayDuration)
        assertEquals(androidx.work.BackoffPolicy.EXPONENTIAL, built.workSpec.backoffPolicy)
    }

    @Test
    fun songsAreQueuedAndWaitInsideTheWorkerWhileTheConnectionIsMissing() {
        assertEquals(2, enqueue(true, request("a"), request("b")))

        // Each work ran once, asked for a retry and backs off: still enqueued, never failed.
        val waiting = works(WorkInfo.State.ENQUEUED)
        assertEquals(2, waiting.size)
        assertTrue(waiting.all { it.constraints.requiredNetworkType == NetworkType.NOT_REQUIRED })
        assertTrue(waiting.all { it.runAttemptCount > 0 })
        assertTrue(works(WorkInfo.State.FAILED, WorkInfo.State.SUCCEEDED).isEmpty())
    }

    @Test
    fun withoutAnyWaitTheWorkTransfersAtOnce() {
        workers.wait = DownloadRequirements.Wait.NONE

        enqueue(false, request("a"))

        assertEquals(1, works(WorkInfo.State.SUCCEEDED).size)
    }

    @Test
    fun aReconnectSchedulesTheWorksThatBackedOffAtOnce() {
        enqueue(true, request("a"), request("b"))
        val before = works(WorkInfo.State.ENQUEUED).map { it.id }.toSet()
        // The connection is back: what was backing off runs now instead of at its next backoff time.
        workers.wait = DownloadRequirements.Wait.NONE

        assertEquals(2, FolderDownloads.retryDeferredNow(workManager, wifiOnly = true))

        assertEquals(2, works(WorkInfo.State.SUCCEEDED).size)
        assertTrue(works(WorkInfo.State.ENQUEUED).isEmpty())
        assertTrue("fresh works, not the old ones", works(WorkInfo.State.SUCCEEDED).none { it.id in before })
    }


    @Test
    fun aSongThatAlreadyHasAWorkIsNotQueuedTwice() {
        assertEquals(1, enqueue(true, request("a")))
        assertEquals(0, enqueue(true, request("a")))

        assertEquals(1, works(WorkInfo.State.ENQUEUED).size)
    }

    @Test
    fun aSongListedTwiceIsQueuedOnce() {
        assertEquals(1, enqueue(true, request("a"), request("a")))
    }

    @Test
    fun songsAreNotQueuedWhenEveryDownloadWasRemovedMeanwhile() {
        val before = DownloaderManager.getRemovalGeneration()
        DownloaderManager.markAllRemoved()

        val queued = FolderDownloads.enqueueNow(workManager, context, listOf(request("a")), true, before)

        assertEquals(0, queued)
        assertTrue(works(WorkInfo.State.ENQUEUED).isEmpty())
    }

    /** A work queued before the constraint was dropped (CONNECTED or UNMETERED) waits for a validated network: it is pointed at none. */
    private fun enqueueWithOldConstraint(type: NetworkType, request: FolderDownloadRequest) {
        val builder = androidx.work.OneTimeWorkRequestBuilder<FolderDownloadWorker>()
            .setConstraints(androidx.work.Constraints.Builder().setRequiredNetworkType(type).build())
            .addTag(FolderDownloads.TAG)
        request.tags().forEach { builder.addTag(it) }
        workManager.enqueueUniqueWork(FolderDownloads.uniqueName(request.serverId, request.song.id), androidx.work.ExistingWorkPolicy.KEEP, builder.build())
    }

    @Test
    fun theWaitingWorksOfAnOlderVersionLoseTheirNetworkConstraint() {
        enqueueWithOldConstraint(NetworkType.UNMETERED, request("a", "pl", "Mix"))
        enqueueWithOldConstraint(NetworkType.CONNECTED, request("b"))
        val ids = works(WorkInfo.State.ENQUEUED).map { it.id }.toSet()
        assertEquals(2, ids.size)

        assertEquals(2, FolderDownloads.updateConstraintsNow(workManager, wifiOnly = true))

        val after = works(WorkInfo.State.ENQUEUED, WorkInfo.State.SUCCEEDED, WorkInfo.State.RUNNING)
        assertEquals("same works, not new ones", ids, after.map { it.id }.toSet())
        assertTrue(after.all { it.constraints.requiredNetworkType == NetworkType.NOT_REQUIRED })
        // What the transfer needs survives the update.
        val a = after.first { it.tags.contains("folder-download-song:$SERVER|a") }
        val back = FolderDownloadRequest.fromTags(a.tags)!!
        assertEquals("Song a", back.song.title)
        assertEquals(SERVER, back.serverId)
        assertEquals("pl", back.playlistId)
        assertEquals("Mix", back.playlistName)
    }

    @Test
    fun aWorkWithNoConstraintIsLeftAlone() {
        enqueue(true, request("a"))

        assertEquals(0, FolderDownloads.updateConstraintsNow(workManager, wifiOnly = true))
        assertEquals(0, FolderDownloads.updateConstraintsNow(workManager, wifiOnly = false))
    }

    @Test
    fun aSongIsPendingWhileItsWorkIsEnqueuedAndNotAfterItIsCancelled() {
        enqueue(true, request("a"), request("b"))

        assertEquals(setOf("a", "b"), FolderDownloads.pendingSongIds(workManager, SERVER))
        org.mockito.Mockito.mockStatic(com.gesaracino.cithara.library.server.ActiveServer::class.java).use { active ->
            active.`when`<String?> { com.gesaracino.cithara.library.server.ActiveServer.current() }.thenReturn(SERVER)
            assertTrue(ExternalAudioWriter.isPending("a"))
            assertFalse(ExternalAudioWriter.isPending("z"))
        }

        FolderDownloads.cancel(context, SERVER, listOf("a"))

        assertEquals(setOf("b"), FolderDownloads.pendingSongIds(workManager, SERVER))
    }

    @Test
    fun theSameSongOnTwoServersIsTwoWorksAndEachServerSeesOnlyItsOwn() {
        assertEquals(2, enqueue(true, request("a", serverId = "srv-1"), request("a", serverId = "srv-2")))

        assertEquals(setOf("a"), FolderDownloads.pendingSongIds(workManager, "srv-1"))
        assertEquals(setOf("a"), FolderDownloads.pendingSongIds(workManager, "srv-2"))
        assertTrue(FolderDownloads.pendingSongIds(workManager, "srv-3").isEmpty())

        FolderDownloads.cancel(context, "srv-1", listOf("a"))

        assertTrue(FolderDownloads.pendingSongIds(workManager, "srv-1").isEmpty())
        assertEquals(setOf("a"), FolderDownloads.pendingSongIds(workManager, "srv-2"))
        assertEquals(0, enqueue(true, request("a", serverId = "srv-2")))
        assertEquals(1, enqueue(true, request("a", serverId = "srv-1")))
    }

    @Test
    fun aFinishedWorkIsNotPendingSoTheSongCanBeDownloadedAgain() {
        enqueue(true, request("a"))
        workManager.cancelAllWorkByTag(FolderDownloads.TAG).result.get()

        assertTrue(FolderDownloads.pendingSongIds(workManager, SERVER).isEmpty())
        assertEquals(1, enqueue(true, request("a")))
    }

    @Test
    fun cancellingAllStopsEveryWaitingWork() {
        enqueue(true, request("a"), request("b"), request("c"))

        FolderDownloads.cancelAll(context)

        assertTrue(works(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED).isEmpty())
        assertEquals(3, works(WorkInfo.State.CANCELLED).size)
        assertTrue(FolderDownloads.pendingSongIds(context, SERVER).isEmpty())
    }

    private companion object {
        const val SERVER = "srv-1"
    }
}
