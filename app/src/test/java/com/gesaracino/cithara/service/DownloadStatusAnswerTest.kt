@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.service

import android.content.Context
import android.provider.DocumentsContract
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.ListenableWorker
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.gesaracino.cithara.repository.DownloadRepository
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.media.FolderDocumentsProvider
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.util.DownloadRetryWork
import com.gesaracino.cithara.util.DownloadRetryWorker
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.ExternalAudioReader
import com.gesaracino.cithara.util.FolderDownloads
import com.gesaracino.cithara.util.Preferences
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * BS-011-006: an HTTP 404, 400 or 410 without a Subsonic code, to a download into the app's storage and into a folder
 * the user chose. The app's storage runs the production download manager, HTTP source and media-response guard; the
 * folder runs the production folder work and writer. "Stays as failed" is a row of the download table that is not
 * downloaded: what the Downloads screen lists.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
@OptIn(UnstableApi::class)
class DownloadStatusAnswerTest {
    @get:Rule
    val specification = SpecificationRule()

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val x = DownloadHarness()
    private val host by lazy { x.host("host") }
    private lateinit var workManager: WorkManager
    private var folder: File? = null

    @Before
    fun setUp() {
        OfflineModeState().establish(online = true)
        x.setUp()
        x.recordRefusals()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            ApplicationProvider.getApplicationContext(),
            androidx.work.Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        workManager = WorkManager.getInstance(x.context)
        val entry = x.server("S", host.address)
        x.insert(entry)
        x.signIn(entry)
        x.run()
    }

    @After
    fun tearDown() {
        folderThreadSettled()
        retryWorkSettled()
        workManager.cancelAllWork().result.get()
        x.restoreRefusalReporter()
        x.tearDown()
        ExternalAudioReader.refreshCacheAsync()
        OfflineModeState().establish(online = true)
    }

    // --- the app's storage ---

    @Test
    fun aBare404AndABare400StayAsFailedAndAReconnectAndTheRetrySendThemAgain() {
        for ((song, status) in listOf("s404" to 404, "s400" to 400)) {
            failsWith(song, status)
            assertKept(song)
            assertEquals("$song: no sign-in", emptyList<String>(), x.refusals.toList())

            DownloadUtil.onReconnect(x.context)
            x.idle()
            x.awaitState("S", song, Download.STATE_FAILED)
            assertEquals("$song: sent again by the reconnect", 2, requests(song))
            assertKept(song)

            host.answers = null
            DownloadUtil.retryFailedDownloadsByUser(x.context)
            x.idle()
            x.awaitState("S", song, Download.STATE_COMPLETED)
            assertEquals("$song: sent again by the retry", 3, requests(song))
        }
    }

    @Test
    @KnownDeviation("BS-011-006", "app storage, HTTP 404: a repeat is scheduled")
    fun aBare404SchedulesNoRepeatInTheAppsStorage() = noRepeatIsScheduled(404)

    @Test
    @KnownDeviation("BS-011-006", "app storage, HTTP 400: a repeat is scheduled")
    fun aBare400SchedulesNoRepeatInTheAppsStorage() = noRepeatIsScheduled(400)

    @Test
    @KnownDeviation(
        "BS-011-006",
        "app storage, HTTP 410: \\[the song stays as failed, a repeat is scheduled, sent again by a reconnect or a retry\\]",
    )
    fun a410EndsTheDownloadInTheAppsStorage() {
        failsWith("s1", 410)
        assertEquals("no sign-in", emptyList<String>(), x.refusals.toList())
        downloadRowsWritten()

        val stays = x.rows("S").any { it.id == "s1" }
        val scheduled = retryScheduled()
        DownloadUtil.onReconnect(x.context)
        x.idle()
        DownloadUtil.retryFailedDownloadsByUser(x.context)
        x.idle()

        val problems = listOfNotNull(
            "the song stays as failed".takeIf { stays },
            "a repeat is scheduled".takeIf { scheduled },
            "sent again by a reconnect or a retry".takeIf { requests("s1") > 1 },
        )
        assertTrue("app storage, HTTP 410: $problems", problems.isEmpty())
    }

    /**
     * The app's own timed retry, asked for by a song that could be sent again (an HTTP 503), runs while a song that got
     * a 404 also waits as failed.
     */
    @Test
    @KnownDeviation(
        "BS-011-006",
        "app storage, HTTP 404: requests after the timed retry of another song expected:<1> but was:<2>",
    )
    fun theTimedRetryOfAnotherSongDoesNotSendA404Again() {
        failsWith("s404", 404)
        assertKept("s404")
        failsWith("s503", 503)
        assertTrue("a retry is scheduled for the 503", retryScheduled())

        runTimedRetry()
        x.until("the song with the 503 to be sent again") { requests("s503") >= 2 }
        x.idle()

        assertEquals("app storage, HTTP 404: requests after the timed retry of another song", 1, requests("s404"))
    }

    // --- a folder the user chose ---

    @Test
    fun inAChosenFolderNoneOfTheThreeIsSentAgainByItself() {
        useFolder()
        for ((song, status) in listOf("f404" to 404, "f400" to 400, "f410" to 410)) {
            folderDownloadFails(song, status)
            assertEquals("$song: the work has ended, nothing is scheduled", listOf(WorkInfo.State.FAILED), workStates(song))
            assertFalse("$song: no retry work", retryScheduled())
        }
        assertEquals("no sign-in", emptyList<String>(), x.refusals.toList())
    }

    @Test
    fun a410EndsTheDownloadInAChosenFolder() {
        useFolder()
        folderDownloadFails("f410", 410)

        assertEquals("the song is not in the list", emptyList<String>(), x.rows("S").map { it.id })
        DownloadUtil.onReconnect(x.context)
        assertEquals("a retry has nothing to send", 0, DownloadUtil.retryFailedDownloadsByUser(x.context))
        x.idle()
        folderThreadSettled()
        assertEquals("the work stays ended", listOf(WorkInfo.State.FAILED), workStates("f410"))
        assertEquals("sent once", 1, requests("f410"))
    }

    @Test
    @KnownDeviation(
        "BS-011-006",
        "chosen folder, HTTP 404: \\[the song does not stay as failed, not sent again by a reconnect or a retry\\]",
    )
    fun aBare404StaysAsFailedInAChosenFolder() = staysAsFailedInAChosenFolder(404)

    @Test
    @KnownDeviation(
        "BS-011-006",
        "chosen folder, HTTP 400: \\[the song does not stay as failed, not sent again by a reconnect or a retry\\]",
    )
    fun aBare400StaysAsFailedInAChosenFolder() = staysAsFailedInAChosenFolder(400)

    // --- what both use ---

    private fun noRepeatIsScheduled(status: Int) {
        failsWith("s1", status)
        assertKept("s1")
        assertEquals("no sign-in", emptyList<String>(), x.refusals.toList())
        assertFalse("app storage, HTTP $status: a repeat is scheduled", retryScheduled())
    }

    private fun staysAsFailedInAChosenFolder(status: Int) {
        useFolder()
        folderDownloadFails("s1", status)

        val listed = x.rows("S").any { it.id == "s1" && it.downloadState == 0 }
        DownloadUtil.onReconnect(x.context)
        DownloadUtil.retryFailedDownloadsByUser(x.context)
        val sentAgain = arrives("s1", 2)

        val problems = listOfNotNull(
            "the song does not stay as failed".takeIf { !listed },
            "not sent again by a reconnect or a retry".takeIf { !sentAgain },
        )
        assertTrue("chosen folder, HTTP $status: $problems", problems.isEmpty())
    }

    /** One run of the app's retry work, with a server that its check finds there. */
    private fun runTimedRetry() {
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters) =
                DownloadRetryWorker(appContext, workerParameters, probe = { true })
        }
        val worker = TestListenableWorkerBuilder<DownloadRetryWorker>(x.context).setWorkerFactory(factory).build()
        runBlocking(Dispatchers.IO) { assertEquals(ListenableWorker.Result.success(), worker.doWork()) }
    }

    /** A status with a page of text: no Subsonic answer. */
    private fun bare(status: Int) =
        MockResponse.Builder().code(status).addHeader("Content-Type", "text/plain").body("error page").build()

    private fun requests(song: String) = x.seen.count { it.id == song }

    private fun failsWith(song: String, status: Int) {
        host.answers = bare(status)
        x.download("S", song)
        x.awaitState("S", song, Download.STATE_FAILED)
        x.afterWrites()
        assertEquals("$song: one request", 1, requests(song))
    }

    private fun assertKept(song: String) {
        assertEquals("$song: waits as failed", Download.STATE_FAILED, x.state("S", song))
        downloadRowsWritten()
        assertTrue("$song: its row stays", x.rows("S").any { it.id == song && it.downloadState == 0 })
    }

    private fun useFolder() {
        val chosen = temporaryFolder.newFolder("download-folder")
        folder = chosen
        FolderDocumentsProvider.folder = chosen
        Robolectric.setupContentProvider(FolderDocumentsProvider::class.java, FolderDocumentsProvider.AUTHORITY)
        Preferences.setDownloadDirectoryUri(
            DocumentsContract.buildTreeDocumentUri(FolderDocumentsProvider.AUTHORITY, FolderDocumentsProvider.ROOT_ID)
                .toString(),
        )
        ExternalAudioReader.refreshCacheAsync()
    }

    private fun workStates(song: String) =
        workManager.getWorkInfosForUniqueWork(FolderDownloads.uniqueName("S", song)).get().map { it.state }

    /** "Download" on a song with a chosen folder, until its work has ended without a file. */
    private fun folderDownloadFails(song: String, status: Int) {
        host.answers = bare(status)
        DownloadUtil.download(x.context, "S", listOf(x.song(song)), null, null)
        x.until("the folder work of $song to end") {
            workStates(song).let { states -> states.isNotEmpty() && states.all { it.isFinished } }
        }
        folderThreadSettled()
        x.afterWrites()
        downloadRowsWritten()
        assertEquals("$song: one request", 1, requests(song))
        assertEquals("$song: no file", emptyList<String>(), folder!!.list().orEmpty().toList())
    }

    /** Whether the server has had [count] requests for [song] within a few seconds. */
    private fun arrives(song: String, count: Int): Boolean {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (requests(song) < count && System.nanoTime() < end) {
            x.idle()
            Thread.sleep(20)
        }
        return requests(song) >= count
    }

    private fun settled(owner: Class<*>, field: String) {
        val executor = owner.getDeclaredField(field).apply { isAccessible = true }.get(null)
        (executor as ExecutorService).submit {}.get(20, TimeUnit.SECONDS)
    }

    private fun downloadRowsWritten() = settled(DownloadRepository::class.java, "DOWNLOAD_WRITE_EXECUTOR")

    private fun folderThreadSettled() = settled(FolderDownloads::class.java, "executor")

    private fun retryWorkSettled() = settled(DownloadRetryWork::class.java, "executor")

    private fun retryScheduled(): Boolean {
        retryWorkSettled()
        return workManager.getWorkInfosForUniqueWork(DownloadRetryWork.UNIQUE_NAME).get().any { !it.state.isFinished }
    }
}
