package com.gesaracino.cithara.subsonic.media

import android.content.Context
import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.repository.DownloadRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.ExternalAudioWriter
import com.gesaracino.cithara.util.FolderTransferOutcome
import com.gesaracino.cithara.util.Preferences
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import java.io.File
import java.net.InetAddress
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * MEDIA-004 (F-03, SUB-ERR-002, SUB-ERR-004): what a folder download answers with when the server
 * sends something that is not the song with HTTP 200, and what it leaves behind. The outcome is what
 * the worker acts on (`FolderTransferOutcomes.step`): GIVE_UP ends the song as failed (counted in the
 * batch notification), RETRY backs off and tries again up to the limit. Nothing is left in the folder
 * and no `download` row is written. `MediaErrorAnswerTest` covers the same sink with the three
 * answers; this class covers the outcome per kind of refusal.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class FolderDownloadRefusalTest {
    private val mock = MockWebServer()
    private val answers = ConcurrentHashMap<String, MockResponse>()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var folder: File

    private val context: Context get() = App.getContext()

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                answers[request.requestUrl?.queryParameter("id").orEmpty()] ?: MockResponse.Builder().code(599).build()
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        runBlocking(Dispatchers.IO) { AppDatabase.getInstance().serverDao().insert(subsonic.server()) }

        folder = temporaryFolder.newFolder("download-folder")
        FolderDocumentsProvider.folder = folder
        Robolectric.setupContentProvider(FolderDocumentsProvider::class.java, FolderDocumentsProvider.AUTHORITY)
        Preferences.setDownloadDirectoryUri(
            DocumentsContract.buildTreeDocumentUri(FolderDocumentsProvider.AUTHORITY, FolderDocumentsProvider.ROOT_ID).toString(),
        )
    }

    @After
    fun tearDown() {
        runBlocking(Dispatchers.IO) { AppDatabase.getInstance().serverDao().delete(subsonic.server()) }
        mock.shutdown()
    }

    @Test
    fun aMissingSongIsGivenUp_nothingIsSavedOrRecorded() {
        assertRefused(response("audio/mpeg", errorXml(70)), FolderTransferOutcome.GIVE_UP)
    }

    @Test
    fun aRefusedRequestIsGivenUp() {
        assertRefused(response("text/xml;charset=UTF-8", errorXml(50)), FolderTransferOutcome.GIVE_UP)
        assertRefused(response("audio/mpeg", errorXml(40)), FolderTransferOutcome.GIVE_UP)
    }

    @Test
    fun aJsonErrorSentAsAudioIsGivenUp() {
        val json = "{\"subsonic-response\":{\"status\":\"failed\",\"version\":\"1.16.1\",\"error\":{\"code\":70,\"message\":\"Gone.\"}}}"
        assertRefused(response("audio/mpeg", json), FolderTransferOutcome.GIVE_UP)
    }

    @Test
    fun aPassingFaultIsRetried() {
        // A generic server error (0), an empty answer and a page of text may pass.
        assertRefused(response("audio/mpeg", errorXml(0)), FolderTransferOutcome.RETRY)
        assertRefused(response("audio/mpeg", ""), FolderTransferOutcome.RETRY)
        assertRefused(response("text/html", "<html><body>Busy</body></html>"), FolderTransferOutcome.RETRY)
    }

    @Test
    fun aWordedError0IsRetried() {
        for (message in listOf("Not implemented", "Unknown API method", "Requested action download is not supported",
            "Error creating response.")) {
            assertRefused(response("audio/mpeg", errorXml(0, message)), FolderTransferOutcome.RETRY)
        }
    }

    @Test
    fun gonicsViewNotFoundIsGivenUp() {
        assertRefused(response("audio/mpeg", errorXml(70, "view not found")), FolderTransferOutcome.GIVE_UP)
    }

    @Test
    fun aRealSongIsSavedByteForByte() {
        val audio = ByteArray(4096) { (it * 31 + 7).toByte() }
        answers["song"] = MockResponse.Builder().code(200).addHeader("Content-Type", "audio/mpeg").body(okio.Buffer().write(audio)).build()

        assertEquals(FolderTransferOutcome.SAVED, transfer("song"))

        val saved = folder.listFiles { file -> file.name.contains("Title song") }.orEmpty()
        assertEquals(1, saved.size)
        assertTrue(saved[0].readBytes().contentEquals(audio))
    }

    private fun assertRefused(answer: MockResponse, expected: FolderTransferOutcome) {
        val id = "refused-${answers.size}"
        answers[id] = answer
        assertEquals(expected, transfer(id))
        assertEquals("nothing is left in the folder", 0, folder.listFiles { file -> file.name.contains("Title $id") }.orEmpty().size)
        assertNull("no download row", DownloadRepository().getDownload(id))
    }

    private fun response(contentType: String, body: String): MockResponse =
        MockResponse.Builder().code(200).addHeader("Content-Type", contentType).body(body).build()

    private fun errorXml(code: Int, message: String = "Not available.") =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<subsonic-response xmlns=\"http://subsonic.org/restapi\" status=\"failed\" version=\"1.16.1\">" +
            "<error code=\"$code\" message=\"$message\"/></subsonic-response>"

    private fun transfer(id: String): FolderTransferOutcome {
        val song = Child(id).apply {
            title = "Title $id"
            artist = "Artist"
            album = "Album"
        }
        val executor = Executors.newSingleThreadExecutor()
        try {
            return executor.submit(Callable { ExternalAudioWriter.transfer(context, SubsonicClientRule.DEFAULT_SERVER_ID, { SubsonicClientRule.DEFAULT_SERVER_ID }, song, null, null) { false } }).get(60, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }
    }
}
