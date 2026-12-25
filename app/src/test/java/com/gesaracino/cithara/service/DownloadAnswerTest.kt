@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.service

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.util.DownloadRetryWork
import com.gesaracino.cithara.util.DownloadUtil
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import mockwebserver3.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * What an answer to a download does with the song, through the production download manager, HTTP source and
 * media-response guard against a local server: an HTTP 403 and the Subsonic errors that a server sends in place of the
 * audio.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
@OptIn(UnstableApi::class)
class DownloadAnswerTest {
    private val x = DownloadHarness()
    private val host by lazy { x.host("host") }
    private lateinit var workManager: WorkManager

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
        cancelRetries()
        x.restoreRefusalReporter()
        x.tearDown()
        OfflineModeState().establish(online = true)
    }

    private fun page(status: Int) =
        MockResponse.Builder().code(status).addHeader("Content-Type", "text/plain").body("error page").build()

    private fun failed(code: Int, message: String = "No", status: Int = 200) = MockResponse.Builder().code(status)
        .addHeader("Content-Type", "audio/mpeg")
        .body("""<?xml version="1.0" encoding="UTF-8"?><subsonic-response status="failed" version="1.16.1">""" +
            """<error code="$code" message="$message"/></subsonic-response>""")
        .build()

    /** The retry work that was asked for is enqueued, or cancelled: that runs on a thread of its own. */
    private fun retryWorkSettled() {
        val executor = DownloadRetryWork::class.java.getDeclaredField("executor").apply { isAccessible = true }.get(null)
        (executor as ExecutorService).submit {}.get(20, TimeUnit.SECONDS)
    }

    private fun retryScheduled(): Boolean {
        retryWorkSettled()
        return workManager.getWorkInfosForUniqueWork(DownloadRetryWork.UNIQUE_NAME).get().any { !it.state.isFinished }
    }

    private fun cancelRetries() {
        retryWorkSettled()
        workManager.cancelUniqueWork(DownloadRetryWork.UNIQUE_NAME).result.get()
    }

    private fun requests(song: String) = x.seen.count { it.id == song }

    /** Downloads [song] while the server gives [answer], until the download has failed. */
    private fun failsWith(song: String, answer: MockResponse) {
        host.answers = answer
        x.download("S", song)
        x.awaitState("S", song, Download.STATE_FAILED)
        x.afterWrites()
        assertEquals("$song: one request", 1, requests(song))
    }

    private fun assertKept(song: String) {
        assertEquals("$song: waits as failed", Download.STATE_FAILED, x.state("S", song))
        assertTrue("$song: its row stays", x.rows("S").any { it.id == song && it.downloadState == 0 })
    }

    private fun assertEnded(song: String) {
        x.until("$song: its row goes") { x.rows("S").none { it.id == song } }
    }

    private fun assertDownloadedAfter(song: String, again: () -> Unit) {
        host.answers = null
        again()
        x.idle()
        x.awaitState("S", song, Download.STATE_COMPLETED)
        assertEquals("$song: sent once more", 2, requests(song))
    }

    @Test
    fun aForbiddenDownloadWaitsWithoutASignInAndWithoutATimerAndTheRetrySendsIt() {
        for ((song, answer) in listOf("page" to page(403), "error0" to failed(0, status = 403))) {
            failsWith(song, answer)
            assertKept(song)
            assertEquals("$song: no sign-in", emptyList<String>(), x.refusals.toList())
            assertTrue("$song: no scheduled retry", !retryScheduled())
            assertDownloadedAfter(song) { DownloadUtil.retryFailedDownloadsByUser(x.context) }
        }
    }

    @Test
    fun aReconnectSendsAForbiddenDownloadOnceMore() {
        failsWith("s1", page(403))
        DownloadUtil.onReconnect(x.context)
        x.idle()
        x.awaitState("S", "s1", Download.STATE_FAILED)
        assertEquals("sent again by the reconnect", 2, requests("s1"))
        assertKept("s1")
        assertTrue("still no scheduled retry", !retryScheduled())
        host.answers = null
        DownloadUtil.onReconnect(x.context)
        x.idle()
        x.awaitState("S", "s1", Download.STATE_COMPLETED)
        assertEquals(3, requests("s1"))
    }

    @Test
    fun aSignInCodeInThe403AndA401AskForASignIn() {
        failsWith("s41", failed(41, status = 403))
        assertKept("s41")
        x.until("the sign-in state is told") { x.refusals.size == 1 }
        failsWith("s401", failed(50, status = 401))
        assertKept("s401")
        x.until("the sign-in state is told") { x.refusals.size == 2 }
        assertTrue(!retryScheduled())
    }

    @Test
    fun aRefusalOfTheSongEndsItUnderA403AndInPlaceOfTheAudio() {
        val answers = listOf(
            "403-50" to failed(50, status = 403), "403-43" to failed(43, status = 403), "403-70" to failed(70, status = 403),
            "50" to failed(50), "43" to failed(43), "gonic" to failed(70, "view not found"),
        )
        for ((song, answer) in answers) {
            failsWith(song, answer)
            assertEnded(song)
        }
        assertEquals(emptyList<String>(), x.refusals.toList())
    }

    /** The control of the 403: another error status is a passing fault, with the scheduled retry. */
    @Test
    fun aServerErrorSchedulesARetry() {
        failsWith("s1", page(500))
        assertKept("s1")
        assertTrue(retryScheduled())
    }

    @Test
    fun aWordedError0IsNotFinalAndTheSongIsTriedAgain() {
        val wordings = listOf("Not implemented", "Unknown API method", "Requested action download is not supported",
            "Error creating response.")
        for ((index, message) in wordings.withIndex()) {
            val song = "w$index"
            failsWith(song, failed(0, message))
            assertKept(song)
            assertTrue("$message: a retry is scheduled", retryScheduled())
            assertDownloadedAfter(song) { DownloadUtil.retryFailedDownloads(x.context) }
            cancelRetries()
        }
        assertEquals(emptyList<String>(), x.refusals.toList())
    }
}
