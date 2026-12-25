package com.gesaracino.cithara.service

import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadCursor
import androidx.media3.exoplayer.offline.DownloadIndex
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.dao.DownloadDao
import com.gesaracino.cithara.database.dao.ServerDao
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.repository.DownloadRepository
import com.gesaracino.cithara.repository.ServerRepository
import com.gesaracino.cithara.subsonic.media.MediaAnswerException
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.util.DownloadIds
import com.gesaracino.cithara.util.DownloadRetryWork
import com.gesaracino.cithara.util.DownloadUtil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.MockedStatic
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.never
import org.mockito.Mockito.timeout
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import com.gesaracino.cithara.model.Download as DownloadRow
import com.gesaracino.cithara.model.Server

/**
 * Media3 knows a download by `<serverId>|<songId>`. The completion, removal, failure and
 * notification paths turn that id back into the Room row of the right server and song, and the
 * answers to "is it downloaded" are per server. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class DownloaderManagerRequestIdTest {
    private val dao: DownloadDao = mock(DownloadDao::class.java)
    private lateinit var database: MockedStatic<AppDatabase>
    private lateinit var active: MockedStatic<ActiveServer>
    private var activeServer: String? = "A"
    private lateinit var downloadManager: DownloadManager
    private lateinit var index: DownloadIndex
    private lateinit var manager: DownloaderManager

    private val refusals = mutableListOf<String>()
    private val productionReporter = DownloaderManager.authRefusalReporter
    private val productionRefresher = DownloaderManager.credentialRefresher

    @Before
    fun setUp() {
        refusals.clear()
        DownloaderManager.authRefusalReporter = java.util.function.Consumer { refusals += it }
        DownloaderManager.credentialRefresher = java.util.function.UnaryOperator.identity()
        val appDatabase = mock(AppDatabase::class.java)
        whenever(appDatabase.downloadDao()).thenReturn(dao)
        // A failed request is sent again, or its refusal reported, only when it is of its server's saved entry.
        val servers = mock(ServerDao::class.java)
        whenever(servers.getById(any())).thenAnswer {
            Server(it.getArgument(0), "Server", "x", "secret", "https://music.example.test", 0L, false, null)
        }
        whenever(appDatabase.serverDao()).thenReturn(servers)
        database = mockStatic(AppDatabase::class.java)
        database.`when`<AppDatabase> { AppDatabase.getInstance() }.thenReturn(appDatabase)
        active = mockStatic(ActiveServer::class.java)
        active.`when`<String?> { ActiveServer.current() }.thenAnswer { activeServer }

        val cursor = mock(DownloadCursor::class.java)
        whenever(cursor.moveToNext()).thenReturn(false)
        index = mock(DownloadIndex::class.java)
        whenever(index.getDownloads()).thenReturn(cursor)
        downloadManager = mock(DownloadManager::class.java)
        whenever(downloadManager.downloadIndex).thenReturn(index)
        whenever(downloadManager.applicationLooper).thenReturn(Looper.getMainLooper())
        manager = DownloaderManager(ApplicationProvider.getApplicationContext(), mock(DataSource.Factory::class.java), downloadManager)
    }

    @After
    fun tearDown() {
        DownloaderManager.authRefusalReporter = productionReporter
        DownloaderManager.credentialRefresher = productionRefresher
        active.close()
        database.close()
    }

    /** What was given to the threads that write rows, and that judge a refusal by the saved server, has run. */
    private fun writesDone() {
        executor(DownloadRepository::class.java, "DOWNLOAD_WRITE_EXECUTOR").submit {}.get(20, TimeUnit.SECONDS)
        executor(ServerRepository::class.java, "WRITES").submit {}.get(20, TimeUnit.SECONDS)
    }

    /** The retry work asked for so far is enqueued: that runs on a thread of its own. */
    private fun retryScheduled() {
        executor(DownloadRetryWork::class.java, "executor").submit {}.get(20, TimeUnit.SECONDS)
    }

    private fun executor(owner: Class<*>, name: String) =
        owner.getDeclaredField(name).apply { isAccessible = true }.get(null) as ExecutorService

    private fun completed(requestId: String, state: Int = Download.STATE_COMPLETED): Download {
        val request = DownloadRequest.Builder(requestId, Uri.parse("https://music.example.test/rest/download?u=x&id=x")).build()
        // Media3 insists on a failure reason exactly when the download failed.
        val failure = if (state == Download.STATE_FAILED) Download.FAILURE_REASON_UNKNOWN else Download.FAILURE_REASON_NONE
        return Download(request, state, 0L, 0L, 100L, Download.STOP_REASON_NONE, failure)
    }

    @Test
    fun aCompletionReachesTheRowOfItsServerAndSong() {
        DownloaderManager.updateRequestDownload(completed(DownloadIds.requestId("B", "song|9")))

        verify(dao, timeout(5000)).update("B", "song|9")
        verify(dao, never()).update(org.mockito.kotlin.eq("A"), any())
    }

    @Test
    fun aRemovalReachesTheRowOfItsServerAndSong() {
        DownloaderManager.updateRequestDownload(completed(DownloadIds.requestId("B", "s1")))
        assertTrue(manager.isDownloaded("B", "s1"))

        DownloaderManager.removeRequestDownload(completed(DownloadIds.requestId("B", "s1")))

        verify(dao, timeout(5000)).delete("B", "s1")
        assertFalse(manager.isDownloaded("B", "s1"))
    }

    /** The error the media-response guard throws for an error body in place of the audio. */
    private fun refusal(outcome: ApiOutcome) = MediaAnswerException.of(outcome, 70, false)

    @Test
    fun anErrorBodyFailureDropsOnlyTheFailedRowOfItsServer() {
        DownloaderManager.failRequestDownload(
            completed(DownloadIds.requestId("B", "s1"), Download.STATE_FAILED),
            IOException("wrapped", refusal(ApiOutcome.NotFound)),
        )

        verify(dao, timeout(5000)).deleteFailed("B", "s1")
        verify(dao, never()).delete(any(), any())
        assertFalse(DownloaderManager.isFailed("B", "s1"))
    }

    @Test
    fun anIoFailureKeepsTheRowAndTheDownloadForARetry() {
        DownloaderManager.failRequestDownload(
            completed(DownloadIds.requestId("B", "s1"), Download.STATE_FAILED),
            IOException("Unable to connect"),
        )

        writesDone()
        verify(dao, never()).deleteFailed(any(), any())
        verify(dao, never()).delete(any(), any())
        assertTrue(DownloaderManager.isFailed("B", "s1"))
        assertEquals(setOf("s1"), DownloaderManager.failedSongIds("B"))
        assertTrue(DownloaderManager.failedSongIds("A").isEmpty())
        // Kept is not downloaded and not playable: state 0 rows are never read as downloads.
        assertFalse(manager.isDownloaded("B", "s1"))
        assertFalse(manager.isRequested("B", "s1"))
    }

    @Test
    fun aFailureWithNoKnownCauseIsATransportFailure() {
        DownloaderManager.failRequestDownload(completed(DownloadIds.requestId("B", "s1"), Download.STATE_FAILED))

        writesDone()
        verify(dao, never()).deleteFailed(any(), any())
        assertTrue(DownloaderManager.isFailed("B", "s1"))
    }

    @Test
    fun aServerErrorOrAnEmptyAnswerMayBePassingSoItKeepsTheRow() {
        // Final answers (a missing song, a refusal) are dropped; a server error is worth another try.
        DownloaderManager.failRequestDownload(
            completed(DownloadIds.requestId("B", "s1"), Download.STATE_FAILED),
            refusal(ApiOutcome.ServerError(0, "busy")),
        )

        writesDone()
        verify(dao, never()).deleteFailed(any(), any())
        assertTrue(DownloaderManager.isFailed("B", "s1"))
    }

    @Test
    fun aFailedSongThatCompletesOrIsRestartedIsNoLongerFailed() {
        val failed = completed(DownloadIds.requestId("B", "s1"), Download.STATE_FAILED)
        DownloaderManager.failRequestDownload(failed, IOException("reset"))
        assertTrue(DownloaderManager.isFailed("B", "s1"))

        // Media3 queued it again (a retry): it is requested and no longer failed.
        DownloaderManager.restartedRequestDownload(completed(DownloadIds.requestId("B", "s1"), Download.STATE_QUEUED))
        assertFalse(DownloaderManager.isFailed("B", "s1"))
        assertTrue(manager.isRequested("B", "s1"))

        DownloaderManager.failRequestDownload(failed, IOException("reset"))
        DownloaderManager.updateRequestDownload(completed(DownloadIds.requestId("B", "s1")))
        assertFalse(DownloaderManager.isFailed("B", "s1"))
        assertTrue(manager.isDownloaded("B", "s1"))
    }

    /** The rows of a server in the download table, each in [state] (0 is "waiting or failed"). */
    private fun rows(server: String, vararg ids: String, state: Int = 0) {
        whenever(dao.getEveryRowSync(server)).thenReturn(ids.map { id -> DownloadRow(Child(id), server).apply { downloadState = state } }.toMutableList())
    }

    @Test
    fun aReconnectSendsTheActiveServersFailedRequestsAgainWithTheirIds() {
        rows("A", "s1", "s2")
        DownloaderManager.failRequestDownload(completed(DownloadIds.requestId("A", "s1"), Download.STATE_FAILED), IOException("reset"))
        DownloaderManager.failRequestDownload(completed(DownloadIds.requestId("A", "s2"), Download.STATE_FAILED), IOException("reset"))
        DownloaderManager.failRequestDownload(completed(DownloadIds.requestId("B", "s3"), Download.STATE_FAILED), IOException("reset"))

        val sent = manager.retryFailed("A")

        assertEquals("only the server's own", 2, sent)
        // One request goes through the service, the other straight to the manager: each with its <serverId>|<songId> id.
        val viaService = shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).nextStartedService
        assertTrue("the service was started for the first", viaService != null)
        val request = org.mockito.ArgumentCaptor.forClass(DownloadRequest::class.java)
        verify(downloadManager).addDownload(request.capture())
        assertTrue(request.value.id.startsWith("A|"))
        assertTrue(manager.isRequested("A", "s1") && manager.isRequested("A", "s2"))
        assertFalse("another server's failed song is left alone", manager.isRequested("B", "s3"))
    }

    @Test
    fun aRequestAlreadySentAgainIsNotSentTwice() {
        rows("A", "s1")
        DownloaderManager.failRequestDownload(completed(DownloadIds.requestId("A", "s1"), Download.STATE_FAILED), IOException("reset"))
        assertEquals(1, manager.retryFailed("A"))

        // Media3 has not reported the restart yet: the failed entry is still there, but already requested.
        assertEquals(0, manager.retryFailed("A"))
    }

    /** P3-D-02: a failed Media3 entry no row backs (from before this version, or a refused song) is never sent again, and goes from Media3's index. */
    @Test
    fun aFailedEntryWithNoRowIsDroppedAndNeverSentAgain() {
        rows("A", "s1")
        DownloaderManager.failRequestDownload(completed(DownloadIds.requestId("A", "s1"), Download.STATE_FAILED), IOException("reset"))
        DownloaderManager.failRequestDownload(completed(DownloadIds.requestId("A", "old"), Download.STATE_FAILED), IOException("reset"))

        assertEquals("only the song the table waits for", 1, manager.retryFailed("A"))

        verify(downloadManager).removeDownload(DownloadIds.requestId("A", "old"))
        verify(downloadManager, never()).removeDownload(DownloadIds.requestId("A", "s1"))
        assertFalse(DownloaderManager.isFailed("A", "old"))
        assertFalse(manager.isRequested("A", "old"))
        assertTrue(manager.isRequested("A", "s1"))
    }

    @Test
    fun aFailedEntryWhoseRowIsAlreadyDownloadedIsLeftAlone() {
        rows("A", "s1", state = 1)
        DownloaderManager.failRequestDownload(completed(DownloadIds.requestId("A", "s1"), Download.STATE_FAILED), IOException("reset"))

        assertEquals(0, manager.retryFailed("A"))

        verify(downloadManager, never()).removeDownload(any())
        assertNull(shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).nextStartedService)
    }

    private fun refusedWith(code: Int) = androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException(
        code, "refused", null, emptyMap(), androidx.media3.datasource.DataSpec(Uri.parse("https://music.example.test/rest/download")), ByteArray(0),
    )

    /** P3-D-03: the credentials were refused in place of the audio: the row and the failed download stay, the sign-in state is told. */
    @Test
    fun anAnswerOfWrongCredentialsKeepsTheRowTellsTheSignInStateAndSchedulesNoRetry() {
        val workManager = initWorkManager()
        val causes = listOf(
            IOException("wrapped", refusal(ApiOutcome.WrongCredentials)),
            IOException("wrapped", refusal(ApiOutcome.MethodRefused(41))),
            IOException("wrapped", refusal(ApiOutcome.AuthConflict(44))),
            refusedWith(401),
        )
        for ((index, cause) in causes.withIndex()) {
            DownloaderManager.failRequestDownload(completed(DownloadIds.requestId("A", "s$index"), Download.STATE_FAILED), cause)
        }

        writesDone()
        verify(dao, never()).deleteFailed(any(), any())
        assertEquals(setOf("s0", "s1", "s2", "s3"), DownloaderManager.failedSongIds("A"))
        assertEquals("the sign-in state is told once per refusal", causes.size, refusals.size)
        assertTrue(refusals.all { it == "A" })
        retryScheduled()
        assertTrue("no retry of its own: the same credentials cannot work", retryWorkInfos(workManager).isEmpty())
    }

    @Test
    fun anHttp403WithoutAReasonKeepsTheRowAsksForNoSignInAndSchedulesNoRetry() {
        val workManager = initWorkManager()

        DownloaderManager.failRequestDownload(completed(DownloadIds.requestId("A", "s1"), Download.STATE_FAILED), refusedWith(403))

        writesDone()
        verify(dao, never()).deleteFailed(any(), any())
        assertEquals(setOf("s1"), DownloaderManager.failedSongIds("A"))
        assertTrue(refusals.isEmpty())
        retryScheduled()
        assertTrue(retryWorkInfos(workManager).isEmpty())
    }

    /** Error 43 is the app's own mistake, not a sign-in: it ends the download as any refused request does. */
    @Test
    fun error43IsARefusalOfTheRequestAndNoSignInProblem() {
        val cause = IOException("wrapped", refusal(ApiOutcome.AuthConflict(43)))
        assertFalse(DownloaderManager.isAuthRefusal(cause))

        DownloaderManager.failRequestDownload(completed(DownloadIds.requestId("A", "s1"), Download.STATE_FAILED), cause)

        verify(dao, timeout(5000)).deleteFailed("A", "s1")
        assertTrue(refusals.isEmpty())
    }

    @Test
    fun aRefusalOfTheSongItselfOrAServerErrorIsNotAnAuthenticationRefusal() {
        assertFalse(DownloaderManager.isAuthRefusal(IOException("wrapped", refusal(ApiOutcome.NotAuthorized))))
        assertFalse(DownloaderManager.isAuthRefusal(IOException("wrapped", refusal(ApiOutcome.NotFound))))
        assertFalse(DownloaderManager.isAuthRefusal(refusedWith(500)))
        assertFalse(DownloaderManager.isAuthRefusal(refusedWith(404)))
        assertFalse(DownloaderManager.isAuthRefusal(null))

        DownloaderManager.failRequestDownload(
            completed(DownloadIds.requestId("A", "s1"), Download.STATE_FAILED),
            IOException("wrapped", refusal(ApiOutcome.NotAuthorized)),
        )
        verify(dao, timeout(5000)).deleteFailed("A", "s1")
        assertTrue(refusals.isEmpty())
    }

    /** P3-D-03: the re-send builds the address again with the credentials now, and keeps the file's cache key. */
    @Test
    fun aRetryAfterARefusalSendsAFreshRequestWithTheSameIdAndTheFirstAddressAsItsKey() {
        DownloaderManager.credentialRefresher = java.util.function.UnaryOperator { Uri.parse(it.toString().replace("old-token", "new-token")) }
        rows("A", "s1", "s2")
        val first = "https://music.example.test/rest/download?u=x&s=salt&t=old-token&id=s1"
        for (id in listOf("s1", "s2")) {
            val request = DownloadRequest.Builder(DownloadIds.requestId("A", id), Uri.parse(first.replace("s1", id))).build()
            DownloaderManager.failRequestDownload(
                Download(request, Download.STATE_FAILED, 0L, 0L, 100L, Download.STOP_REASON_NONE, Download.FAILURE_REASON_UNKNOWN),
                refusedWith(401),
            )
        }

        assertEquals(2, manager.retryFailed("A"))

        val viaService = shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).nextStartedService
        val sent = mutableListOf(viaService!!.getParcelableExtra<DownloadRequest>("download_request")!!)
        val captor = org.mockito.ArgumentCaptor.forClass(DownloadRequest::class.java)
        verify(downloadManager).addDownload(captor.capture())
        sent += captor.value
        assertEquals(setOf("A|s1", "A|s2"), sent.map { it.id }.toSet())
        for (request in sent) {
            assertTrue(request.uri.toString(), request.uri.toString().contains("t=new-token"))
            assertFalse(request.uri.toString().contains("old-token"))
            assertEquals(first.replace("s1", request.id.substringAfter('|')), request.customCacheKey)
        }
    }

    /** E-03: the downloads the gate held (queued) carry the old token; they are rebuilt with the same id and the first address as key. */
    @Test
    fun queuedRequestsOfTheServerAreRebuiltWithFreshCredentialsSameIdAndCacheKey() {
        DownloaderManager.credentialRefresher = java.util.function.UnaryOperator { Uri.parse(it.toString().replace("old-token", "new-token")) }
        val old = "https://music.example.test/rest/download?u=x&t=old-token&id="
        val current = "https://music.example.test/rest/download?u=x&t=new-token&id=s9"
        fun queued(server: String, id: String, uri: String) = Download(
            DownloadRequest.Builder(DownloadIds.requestId(server, id), Uri.parse(uri)).build(),
            Download.STATE_QUEUED, 0L, 0L, C.LENGTH_UNSET.toLong(), Download.STOP_REASON_NONE, Download.FAILURE_REASON_NONE,
        )
        val items = listOf(
            queued("A", "s1", old + "s1"),
            queued("A", "s2", old + "s2"),
            queued("A", "s9", current), // already current: left alone
            queued("B", "s3", old + "s3"), // another server: left alone
        )
        val cursor = mock(DownloadCursor::class.java)
        var at = -1
        whenever(cursor.moveToNext()).thenAnswer { ++at < items.size }
        whenever(cursor.download).thenAnswer { items[at] }
        whenever(index.getDownloads(Download.STATE_QUEUED)).thenReturn(cursor)

        assertEquals(2, manager.refreshQueuedCredentials("A"))

        val request = org.mockito.kotlin.argumentCaptor<DownloadRequest>()
        verify(downloadManager, timeout(5000).times(2)).addDownload(request.capture())
        assertEquals(setOf("A|s1", "A|s2"), request.allValues.map { it.id }.toSet())
        for (sent in request.allValues) {
            val song = sent.id.substringAfter('|')
            assertTrue(sent.uri.toString().contains("t=new-token"))
            assertEquals("the first address stays the cache key", old + song, sent.customCacheKey)
        }

        // Idempotent: asked again once the requests carry the new token, nothing is rebuilt.
        val updated = items.mapIndexed { i, d ->
            if (i < 2) queued(DownloadIds.parse(d.request.id)!!.serverId, d.request.id.substringAfter('|'), d.request.uri.toString().replace("old-token", "new-token")) else d
        }
        val again = mock(DownloadCursor::class.java)
        var at2 = -1
        whenever(again.moveToNext()).thenAnswer { ++at2 < updated.size }
        whenever(again.download).thenAnswer { updated[at2] }
        whenever(index.getDownloads(Download.STATE_QUEUED)).thenReturn(again)
        assertEquals(0, manager.refreshQueuedCredentials("A"))
    }

    @Test
    fun aRefresherThatFailsLeavesTheRequestAsItWas() {
        DownloaderManager.credentialRefresher = java.util.function.UnaryOperator { throw IllegalStateException("no session") }
        rows("A", "s1")
        DownloaderManager.failRequestDownload(completed(DownloadIds.requestId("A", "s1"), Download.STATE_FAILED), IOException("reset"))

        assertEquals(1, manager.retryFailed("A"))

        val sent = shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).nextStartedService!!
            .getParcelableExtra<DownloadRequest>("download_request")!!
        assertEquals("https://music.example.test/rest/download?u=x&id=x", sent.uri.toString())
        assertNull(sent.customCacheKey)
    }

    /** P3-D-04: the listener that records the downloads belongs to the manager, so a process the service never ran in records them too. */
    @Test
    fun theManagerRecordsCompletionsFailuresAndRemovalsWithoutTheService() {
        val captor = org.mockito.ArgumentCaptor.forClass(DownloadManager.Listener::class.java)
        verify(downloadManager).addListener(captor.capture())
        val listener = captor.value

        listener.onDownloadChanged(downloadManager, completed(DownloadIds.requestId("A", "s1")), null)
        verify(dao, timeout(5000)).update("A", "s1")
        assertTrue(manager.isDownloaded("A", "s1"))

        listener.onDownloadChanged(downloadManager, completed(DownloadIds.requestId("A", "s2"), Download.STATE_FAILED), IOException("reset"))
        assertTrue(DownloaderManager.isFailed("A", "s2"))

        listener.onDownloadChanged(downloadManager, completed(DownloadIds.requestId("A", "s2"), Download.STATE_QUEUED), null)
        assertFalse(DownloaderManager.isFailed("A", "s2"))
        assertTrue(manager.isRequested("A", "s2"))

        listener.onDownloadRemoved(downloadManager, completed(DownloadIds.requestId("A", "s1")))
        verify(dao, timeout(5000)).delete("A", "s1")
        assertFalse(manager.isDownloaded("A", "s1"))
    }

    /** P3-D-01: a successful download gives the server's automatic retries their runs again. */
    @Test
    fun aSuccessfulDownloadResetsTheRunsOfItsServer() {
        com.gesaracino.cithara.util.Preferences.setDownloadRetryRuns("A", 4)
        com.gesaracino.cithara.util.Preferences.setDownloadRetryRuns("B", 4)

        DownloaderManager.updateRequestDownload(completed(DownloadIds.requestId("A", "s1")))

        assertEquals(0, com.gesaracino.cithara.util.Preferences.downloadRetryRuns("A"))
        assertEquals("another server's count is its own", 4, com.gesaracino.cithara.util.Preferences.downloadRetryRuns("B"))
        com.gesaracino.cithara.util.Preferences.setDownloadRetryRuns("B", 0)
    }

    private fun retryWorkInfos(workManager: androidx.work.WorkManager) =
        workManager.getWorkInfosForUniqueWork(com.gesaracino.cithara.util.DownloadRetryWork.UNIQUE_NAME).get()

    private fun initWorkManager(): androidx.work.WorkManager {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            androidx.work.Configuration.Builder().setExecutor(androidx.work.testing.SynchronousExecutor()).build(),
        )
        return androidx.work.WorkManager.getInstance(context)
    }

    @Test
    fun aTransportFailureOfTheActiveServerSchedulesTheRetryAndAnotherServersDoesNot() {
        val workManager = initWorkManager()

        DownloaderManager.failRequestDownload(completed(DownloadIds.requestId("B", "s1"), Download.STATE_FAILED), IOException("reset"))
        retryScheduled()
        assertTrue("another server's failure schedules nothing", retryWorkInfos(workManager).isEmpty())

        DownloaderManager.failRequestDownload(completed(DownloadIds.requestId("A", "s1"), Download.STATE_FAILED), IOException("reset"))
        DownloaderManager.failRequestDownload(completed(DownloadIds.requestId("A", "s2"), Download.STATE_FAILED), IOException("reset"))
        retryScheduled()

        val live = retryWorkInfos(workManager).filter { it.state == androidx.work.WorkInfo.State.ENQUEUED }
        assertEquals("one chain for every failed track", 1, live.size)
        assertEquals(45_000L, live.single().initialDelayMillis)
    }

    @Test
    fun anErrorBodyRefusalSchedulesNoRetry() {
        val workManager = initWorkManager()

        DownloaderManager.failRequestDownload(
            completed(DownloadIds.requestId("A", "s1"), Download.STATE_FAILED),
            IOException("wrapped", refusal(ApiOutcome.NotFound)),
        )
        retryScheduled()

        assertTrue(retryWorkInfos(workManager).isEmpty())
    }

    @Test
    fun withNoFailedRequestsNothingIsSent() {
        assertEquals(0, manager.retryFailed("A"))
        assertNull(shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>()).nextStartedService)
    }

    @Test
    fun anIdInTheOldFormatReachesNoRowAndDoesNotCrash() {
        val old = completed("song-1")

        DownloaderManager.updateRequestDownload(old)
        DownloaderManager.removeRequestDownload(old)
        DownloaderManager.failRequestDownload(old)
        assertNull(DownloaderManager.getDownloadNotificationMessage("song-1"))

        writesDone()
        verify(dao, never()).update(any(), any())
        verify(dao, never()).delete(any(), any())
        verify(dao, never()).deleteFailed(any(), any())
        // Not shown either: it answers for no server's song.
        assertFalse(manager.isDownloaded("A", "song-1"))
        assertFalse(manager.isDownloaded("song-1"))
    }

    @Test
    fun theNotificationTitleIsReadFromTheRowOfTheRequestIdsServer() {
        whenever(dao.getOne("B", "s1")).thenReturn(DownloadRow(Child("s1").apply { title = "On B" }, "B"))
        whenever(dao.getOne("A", "s1")).thenReturn(DownloadRow(Child("s1").apply { title = "On A" }, "A"))

        assertEquals("On B", DownloaderManager.getDownloadNotificationMessage(DownloadIds.requestId("B", "s1")))
    }

    @Test
    fun theSameSongOnTwoServersIsTwoDownloadsAndTheActiveServerSeesItsOwn() {
        DownloaderManager.updateRequestDownload(completed(DownloadIds.requestId("A", "s1")))

        activeServer = "A"
        assertTrue(manager.isDownloaded("s1"))
        activeServer = "B"
        assertFalse("B has not downloaded it", manager.isDownloaded("s1"))

        DownloaderManager.updateRequestDownload(completed(DownloadIds.requestId("B", "s1")))
        assertTrue(manager.isDownloaded("s1"))

        // Removing B's copy leaves A's, and it is there again when A is the active server.
        DownloaderManager.removeRequestDownload(completed(DownloadIds.requestId("B", "s1")))
        assertFalse(manager.isDownloaded("s1"))
        activeServer = "A"
        assertTrue(manager.isDownloaded("s1"))
    }

    @Test
    fun noActiveServerMeansNothingIsDownloadedOrRequested() {
        DownloaderManager.updateRequestDownload(completed(DownloadIds.requestId("A", "s1")))
        activeServer = null

        assertFalse(manager.isDownloaded("s1"))
        assertFalse(manager.isRequested("s1"))
    }

    @Test
    fun areDownloadedAsksForTheGivenServer() {
        DownloaderManager.updateRequestDownload(completed(DownloadIds.requestId("A", "s1")))
        val items = listOf(androidx.media3.common.MediaItem.Builder().setMediaId("s1").build())

        assertTrue(manager.areDownloaded("A", items))
        assertFalse(manager.areDownloaded("B", items))
        activeServer = "A"
        assertTrue(manager.areDownloaded(items))
        activeServer = "B"
        assertFalse(manager.areDownloaded(items))
    }

    @Test
    fun aFailedDownloadIsNotDownloaded() {
        DownloaderManager.updateRequestDownload(completed(DownloadIds.requestId("A", "s1"), Download.STATE_FAILED))

        assertFalse(manager.isDownloaded("A", "s1"))
    }

    /** Each read of the whole index costs as much as it holds, and this runs on the main thread. */
    @Test
    fun severalSongsAskedForAgainUnderNewAddressesReadTheWholeIndexOnce() {
        val index = CountingIndex(earlier("queued"))

        val removed = askAgain(index)

        assertEquals("reads of the whole index for the batch", 1, index.wholeReads)
        assertEquals(listOf("s1", "s2").map { address("earlier", it).toString() }, removed)
    }

    @Test
    fun songsThatReplaceNothingDoNotReadTheWholeIndex() {
        val index = CountingIndex(songs.map { held("A", it, address("now", it), Download.STATE_QUEUED) })

        val removed = askAgain(index)

        assertEquals("reads of the whole index", 0, index.wholeReads)
        assertEquals("reads of the unfinished downloads", 1, index.stateReads)
        assertEquals(emptyList<String>(), removed)
    }

    @Test
    fun whatIsRemovedDoesNotDependOnTheManagerHavingTheNewRequestsAlready() {
        // By the time the whole index is read, the manager holds the new request of every song.
        val index = CountingIndex(earlier("queued"), later = earlier("stored"))

        val removed = askAgain(index)

        assertEquals(listOf("s1", "s2").map { address("earlier", it).toString() }, removed)
    }

    private val songs = listOf("s1", "s2", "s3")

    private fun address(host: String, id: String) = Uri.parse("https://$host.example.test/rest/download?id=$id")

    private fun held(server: String, id: String, key: Uri, state: Int) = Download(
        DownloadRequest.Builder(DownloadIds.requestId(server, id), key).build(), state, 0L, 0L, 100L,
        Download.STOP_REASON_NONE, Download.FAILURE_REASON_NONE,
    )

    /**
     * The songs as the index has them: unfinished under their earlier addresses, or already [stored] under the new
     * ones. Another entry holds a finished download under the address s3 had: what is stored there stays.
     */
    private fun earlier(state: String) =
        songs.map { held("A", it, address(if (state == "stored") "now" else "earlier", it), Download.STATE_QUEUED) } +
            held("B", "s3", address("earlier", "s3"), Download.STATE_COMPLETED)

    /** Asks for the songs under their new addresses; what was removed from storage. */
    private fun askAgain(index: CountingIndex): List<String> {
        val downloadManager = mock(DownloadManager::class.java)
        whenever(downloadManager.downloadIndex).thenReturn(index)
        whenever(downloadManager.applicationLooper).thenReturn(Looper.getMainLooper())
        val manager = DownloaderManager(ApplicationProvider.getApplicationContext(), mock(DataSource.Factory::class.java), downloadManager)
        val removed = mutableListOf<String>()
        index.wholeReads = 0 // not the read of the manager's start
        index.stateReads = 0

        mockStatic(DownloadUtil::class.java).use { util ->
            util.`when`<DownloadManager> { DownloadUtil.getDownloadManager(any()) }.thenReturn(downloadManager)
            util.`when`<Unit> { DownloadUtil.removeStoredData(any(), any()) }.then { removed += it.getArgument<String>(1); Unit }
            val items = songs.map { id ->
                val uri = address("now", id)
                MediaItem.Builder().setMediaId(id).setUri(uri)
                    .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build()).build()
            }

            val queued = manager.download(items, songs.map { com.gesaracino.cithara.model.Download(Child(it), "A") })

            assertEquals(3, queued)
        }
        return removed.sorted()
    }

    /** Counts the reads made on the thread that made it, which is where a download is asked for. */
    private class CountingIndex(private val held: List<Download>, private val later: List<Download> = held) : DownloadIndex {
        private val caller = Thread.currentThread()
        var wholeReads = 0
        var stateReads = 0

        override fun getDownload(id: String) = held.firstOrNull { it.request.id == id }

        override fun getDownloads(vararg states: Int): DownloadCursor {
            if (Thread.currentThread() === caller) {
                if (states.isEmpty()) wholeReads++ else stateReads++
            }
            val found = if (states.isEmpty()) later else held.filter { it.state in states }
            return object : DownloadCursor {
                private var at = -1
                override fun getDownload() = found[at]
                override fun getCount() = found.size
                override fun getPosition() = at
                override fun moveToPosition(position: Int): Boolean {
                    at = position.coerceIn(-1, found.size)
                    return position in found.indices
                }
                override fun isClosed() = false
                override fun close() = Unit
            }
        }
    }

    @Test
    fun aFailedRowNoDownloadBacksIsCleanedForItsOwnServerAtStart() {
        val failedA = DownloadRow(Child("f1"), "A").apply { downloadState = 0 }
        val failedB = DownloadRow(Child("f2"), "B").apply { downloadState = 0 }
        whenever(dao.failedSync).thenReturn(mutableListOf(failedA, failedB))
        val cursor = mock(DownloadCursor::class.java)
        whenever(cursor.moveToNext()).thenReturn(true, false)
        whenever(cursor.download).thenReturn(completed(DownloadIds.requestId("B", "f2"), Download.STATE_DOWNLOADING))
        val index = mock(DownloadIndex::class.java)
        whenever(index.getDownloads()).thenReturn(cursor)
        val downloadManager = mock(DownloadManager::class.java)
        whenever(downloadManager.downloadIndex).thenReturn(index)

        DownloaderManager(ApplicationProvider.getApplicationContext(), mock(DataSource.Factory::class.java), downloadManager)

        // B's f2 is a download Media3 still holds, A's f1 is not: only f1 goes.
        verify(dao, timeout(5000)).deleteFailed("A", "f1")
        writesDone()
        verify(dao, never()).deleteFailed("B", "f2")
    }
}
