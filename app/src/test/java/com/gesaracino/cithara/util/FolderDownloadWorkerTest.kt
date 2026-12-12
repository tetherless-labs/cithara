package com.gesaracino.cithara.util

import android.app.NotificationManager
import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker.Result
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import com.gesaracino.cithara.service.DownloadProgressState
import com.gesaracino.cithara.subsonic.models.Child
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.io.IOException

@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class FolderDownloadWorkerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val seen = mutableListOf<FolderDownloadRequest>()

    @Before
    fun connected() {
        // The tests assume a connected device: the process-wide network state is order-dependent.
        DownloadProgressState.setDeviceConnectedSourceForTest { true }
    }

    @After
    fun tearDown() {
        DownloadProgressState.getInstance().clear(context)
        DownloadProgressState.setDeviceConnectedSourceForTest(null)
    }

    private val saved = mutableListOf<FolderDownloadRequest>()

    private fun run(
        runAttemptCount: Int = 0,
        tags: Set<String> = FolderDownloadRequest(Child("s1").apply { title = "One" }, "pl", "Mix").tags(),
        wait: DownloadRequirements.Wait = DownloadRequirements.Wait.NONE,
        transfer: (FolderDownloadRequest) -> FolderTransferOutcome,
    ): Result {
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) =
                FolderDownloadWorker(
                    appContext,
                    workerParameters,
                    waitFor = { wait },
                    onSaved = { _, request -> saved += request },
                ) { _, request, _ ->
                    seen += request
                    transfer(request)
                }
        }
        val worker = TestListenableWorkerBuilder<FolderDownloadWorker>(context)
            .setTags(tags.toList())
            .setRunAttemptCount(runAttemptCount)
            .setWorkerFactory(factory)
            .build()
        return worker.doWork()
    }

    private fun progressNotification() =
        shadowOf(context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .getNotification(DownloadProgressState.EXTERNAL_PROGRESS_NOTIFICATION_ID)

    @Test
    fun theTransferGetsTheSongAndThePlaylistFromTheTagsOfTheWork() {
        run { FolderTransferOutcome.SAVED }

        val request = seen.single()
        assertEquals("s1", request.song.id)
        assertEquals("pl", request.playlistId)
        assertEquals("Mix", request.playlistName)
    }

    /** OTH-07: no network constraint on the work, so the worker itself waits while the app is offline. */
    @Test
    fun offlineTheWorkerAsksForARetryWithoutTransferring() {
        assertEquals(Result.retry(), run(wait = DownloadRequirements.Wait.NETWORK) { error("must not transfer") })
        assertEquals(Result.retry(), run(wait = DownloadRequirements.Wait.WIFI) { error("must not transfer") })
        assertEquals(emptyList<FolderDownloadRequest>(), seen)
    }

    /** P3-D-06: a wake that only finds the app offline posts nothing and does not touch the batch's progress. */
    @Test
    fun aWaitingWakePostsNoNotificationAndLeavesTheBatchAlone() {
        val notifications = shadowOf(context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
        DownloadProgressState.getInstance().onEnqueue(context)
        DownloadProgressState.getInstance().onTransferStarted(context, "Another song") // a transfer already running
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancelAll()

        assertEquals(Result.retry(), run(wait = DownloadRequirements.Wait.NETWORK) { error("must not transfer") })
        assertEquals(Result.retry(), run(runAttemptCount = 3, wait = DownloadRequirements.Wait.WIFI) { error("must not transfer") })

        assertEquals("nothing is posted per song and per wake", 0, notifications.allNotifications.size)
        // The running transfer is still counted as running: a wake that did not start must not end it.
        DownloadProgressState.getInstance().onSuccess(context)
        assertNull("the batch is done", progressNotification())
    }

    @Test
    fun waitingForTheConnectionNeverCountsTowardTheFailureCap() {
        // Far past the cap of real attempts: a wait is still a retry, never a failure.
        assertEquals(Result.retry(), run(runAttemptCount = 50, wait = DownloadRequirements.Wait.NETWORK) { error("must not transfer") })
    }

    @Test
    fun aSavedSongHasItsCoversKept() {
        run { FolderTransferOutcome.SAVED }

        assertEquals("s1", saved.single().song.id)
    }

    @Test
    fun aFailedSongHasNoCoversKept() {
        run { FolderTransferOutcome.GIVE_UP }

        assertEquals(emptyList<FolderDownloadRequest>(), saved)
    }

    @Test
    fun aSavedSongIsASuccess() {
        assertEquals(Result.success(), run { FolderTransferOutcome.SAVED })
    }

    @Test
    fun aSongAlreadyInTheFolderIsASuccess() {
        assertEquals(Result.success(), run { FolderTransferOutcome.ALREADY_PRESENT })
    }

    @Test
    fun aRetryOutcomeAsksForARetryOnTheFirstFiveRuns() {
        for (attempt in 0 until 5) {
            assertEquals("run $attempt", Result.retry(), run(attempt) { FolderTransferOutcome.RETRY })
        }
    }

    @Test
    fun aRetryOutcomeFailsOnceTheCapIsReached() {
        assertEquals(Result.failure(), run(5) { FolderTransferOutcome.RETRY })
    }

    @Test
    fun givingUpFailsOnTheFirstRun() {
        assertEquals(Result.failure(), run(0) { FolderTransferOutcome.GIVE_UP })
    }

    @Test
    fun anIoErrorThrownByTheTransferIsRetried() {
        assertEquals(Result.retry(), run { throw IOException("reset") })
    }

    @Test
    fun anUnexpectedErrorThrownByTheTransferFailsTheWork() {
        assertEquals(Result.failure(), run { throw IllegalStateException("bug") })
    }

    @Test
    fun aWorkWithoutASongInItsTagsFailsWithoutTransferring() {
        assertEquals(Result.failure(), run(tags = setOf("folder-download")) { error("must not transfer") })
    }

    @Test
    fun aSongWaitingForARetryIsNotShownAsDownloading() {
        DownloadProgressState.getInstance().onEnqueue(context)

        run { FolderTransferOutcome.RETRY }

        assertNull(progressNotification())
    }

    @Test
    fun aRunningTransferIsShownAsDownloading() {
        DownloadProgressState.getInstance().onEnqueue(context)
        var during: Any? = null

        run {
            during = progressNotification()
            FolderTransferOutcome.SAVED
        }

        assertNotNull(during)
        assertNull("done: no progress left", progressNotification())
    }

    @Test
    fun aQueuedSongThatHasNotStartedIsNotShownAsDownloading() {
        DownloadProgressState.getInstance().onEnqueue(context)
        DownloadProgressState.getInstance().onEnqueue(context)

        assertNull(progressNotification())
    }

    @Test
    fun clearingTheProgressRemovesTheNotification() {
        DownloadProgressState.getInstance().onEnqueue(context)
        DownloadProgressState.getInstance().onTransferStarted(context, "One")
        assertNotNull(progressNotification())

        DownloadProgressState.getInstance().clear(context)

        assertNull(progressNotification())
    }
}
