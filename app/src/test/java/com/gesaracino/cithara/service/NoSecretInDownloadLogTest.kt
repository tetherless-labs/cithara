@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.service

import android.provider.DocumentsContract
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.auth.PasswordEncoding
import com.gesaracino.cithara.subsonic.media.FolderDocumentsProvider
import com.gesaracino.cithara.testutil.CapturedLog
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.util.ExternalAudioWriter
import com.gesaracino.cithara.util.FolderTransferOutcome
import com.gesaracino.cithara.util.Preferences
import mockwebserver3.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * BS-004-008 (004-4): a download that succeeds, fails or is redirected writes no user name, password, sign-in parameter
 * or media address to the device log. The app's download manager and its download to a folder, against local servers.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
@OptIn(UnstableApi::class)
class NoSecretInDownloadLogTest {
    private val x = DownloadHarness()
    private val log = CapturedLog()

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Before
    fun setUp() {
        OfflineModeState().establish(online = true)
        x.setUp()
        x.recordRefusals()
        log.start()
    }

    @After
    fun tearDown() {
        log.stop()
        x.restoreRefusalReporter()
        x.tearDown()
    }

    @Test
    fun downloadsLogNoSecretAndNoMediaAddress() {
        val origin = x.host("origin")
        val other = x.host("other")
        val server = signIn(origin)
        x.run()

        ended("1", Download.STATE_COMPLETED)
        origin.answers = MockResponse.Builder().code(404).build()
        ended("2", Download.STATE_FAILED)
        origin.answers = null
        // A step that the app refuses, and one that it takes.
        origin.redirect = { "${other.address}/redirect-target?$it" }
        ended("3", Download.STATE_FAILED)
        assertTrue("harness: the step was not taken", other.seen().isEmpty())
        origin.redirect = { "${other.address}/redirect-target/episode.mp3" }
        ended("4", Download.STATE_COMPLETED)

        assertNothingLogged(server, other)
    }

    @Test
    fun downloadsToAFolderLogNoSecretAndNoMediaAddress() {
        prepareFolder()
        val origin = x.host("origin")
        val other = x.host("other")
        val server = signIn(origin)

        assertEquals(FolderTransferOutcome.SAVED, transfer("1"))
        origin.answers = MockResponse.Builder().code(404).build()
        transfer("2")
        origin.answers = null
        origin.redirect = { "${other.address}/redirect-target?$it" }
        assertEquals("harness: the step was not taken", FolderTransferOutcome.GIVE_UP, transfer("3"))
        origin.redirect = { "${other.address}/redirect-target/episode.mp3" }
        assertEquals(FolderTransferOutcome.SAVED, transfer("4"))

        assertNothingLogged(server, other)
    }

    private fun assertNothingLogged(server: Server, other: DownloadHarness.Host) {
        val marks = listOf(
            CapturedLog.value("the user name", server.username),
            CapturedLog.value("the password", server.password),
            CapturedLog.value("the encoded password", PasswordEncoding.hex(server.password).removePrefix("enc:")),
            "a sign-in parameter" to Regex("""[?&](t|s|p)=[^&\s]{4,}"""),
            "the redirect target" to Regex(":${other.port}\\b|redirect-target"),
            CapturedLog.MEDIA_ADDRESS,
        )
        assertEquals("the device log", emptyList<String>(), log.find(marks))
    }

    private fun DownloadHarness.Host.seen() = x.seen.filter { it.host == label }

    private fun signIn(origin: DownloadHarness.Host): Server {
        val server = x.server("S", origin.address)
        x.insert(server)
        x.signIn(server)
        return server
    }

    private fun ended(songId: String, state: Int) {
        x.download("S", songId)
        x.until("$songId ended") { x.state("S", songId) in listOf(Download.STATE_FAILED, Download.STATE_COMPLETED) }
        x.idle()
        assertEquals("harness: the download of $songId", state, x.state("S", songId))
    }

    private fun prepareFolder() {
        FolderDocumentsProvider.folder = temporaryFolder.newFolder()
        Robolectric.setupContentProvider(FolderDocumentsProvider::class.java, FolderDocumentsProvider.AUTHORITY)
        Preferences.setDownloadDirectoryUri(
            DocumentsContract.buildTreeDocumentUri(FolderDocumentsProvider.AUTHORITY, FolderDocumentsProvider.ROOT_ID).toString(),
        )
    }

    private fun transfer(songId: String): FolderTransferOutcome {
        val executor = Executors.newSingleThreadExecutor()
        try {
            return executor.submit(
                Callable { ExternalAudioWriter.transfer(x.context, "S", x.song(songId), null, null) { false } },
            ).get(60, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }
    }
}
