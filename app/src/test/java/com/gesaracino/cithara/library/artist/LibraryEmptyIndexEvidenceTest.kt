@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.artist

import com.gesaracino.cithara.library.errorAnswer
import com.gesaracino.cithara.library.okAnswer
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.scanStatusAnswer
import com.gesaracino.cithara.library.sync.SyncOutcome
import mockwebserver3.MockResponse
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import java.util.concurrent.atomic.AtomicBoolean

/** What the server says after `getArtists` has answered error 70. */
enum class AfterNotFound(
    val clears: Boolean,
    val albums: () -> MockResponse,
    val status: (albumListAsked: Boolean) -> MockResponse = { scanStatusAnswer(false) },
    val albumListIsAsked: Boolean = true,
) {
    EMPTY_CONTAINER(true, { okAnswer(""","albumList2":{}""") }),
    EMPTY_LIST(true, { okAnswer(""","albumList2":{"album":[]}""") }),
    ONE_ALBUM(false, { okAnswer(""","albumList2":{"album":[{"id":"al","name":"A"}]}""") }),
    ERROR_70(false, { errorAnswer(70) }),
    HTTP_500(false, { MockResponse.Builder().code(500).build() }),
    NO_CONTAINER(false, { okAnswer() }),
    NULL_CONTAINER(false, { okAnswer(""","albumList2":null""") }),
    NULL_LIST(false, { okAnswer(""","albumList2":{"album":null}""") }),
    SCAN_RUNNING(false, { okAnswer(""","albumList2":{}""") }, { scanStatusAnswer(true) }, albumListIsAsked = false),
    SCAN_ENDS_BETWEEN(false, { okAnswer(""","albumList2":{}""") }, { asked -> scanStatusAnswer(!asked) }, albumListIsAsked = false),
    STATUS_REFUSED(true, { okAnswer(""","albumList2":{}""") }, { errorAnswer(50) }),
    STATUS_HTTP_500(true, { okAnswer(""","albumList2":{}""") }, { MockResponse.Builder().code(500).build() }),
}

/**
 * Error 70 from `getArtists` alone proves nothing: the saved index of the folder is cleared only
 * when the scan status does not report a scan and the album list of the same folder, asked next,
 * is explicitly empty. An application policy, not a rule of the protocol. The real synchronizer,
 * client and database; synthetic data only.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class LibraryEmptyIndexEvidenceTest(private val after: AfterNotFound, private val folder: String?) : SavedArtistIndexTest() {

    @Before
    fun answerNotFound() {
        saveTheIndexes()
        server.forget()
        val albumListAsked = AtomicBoolean()
        server.on("getArtists") { errorAnswer(70) }
        server.on("getScanStatus") { after.status(albumListAsked.get()) }
        server.on("getAlbumList2") { albumListAsked.set(true); after.albums() }
    }

    @Test
    fun theSavedIndexIsClearedOnlyOnASecondAnswer() {
        val rows = artistRows()
        val likes = rowsOf("favorite")
        val success = indexState(folder).lastSuccessAt
        clock += 60_000

        val outcome = sync(folder)

        if (after.clears) {
            assertEquals("$after", SyncOutcome.Success, outcome)
            assertEquals("$after", emptyList<String>(), listedArtists(listKey(folder)))
            assertEquals("$after: success", clock, indexState(folder).lastSuccessAt)
            assertNull("$after: no error", indexState(folder).lastError)
        } else {
            assertEquals("$after", SyncOutcome.Failed(RemoteError.Subsonic(70)), outcome)
            assertEquals("$after: no row changed", rows, artistRows())
            assertEquals("$after: the last success time", success, indexState(folder).lastSuccessAt)
            assertEquals("$after: the stored error", RemoteError.Subsonic(70).code, indexState(folder).lastError)
        }
        for (other in listOf("f1", "f2", null) - folder) {
            assertEquals("$after: folder $other", saved(other), listedArtists(listKey(other)))
        }
        assertEquals("$after: the other server", listOf("theirs"), listedArtists(listKey("f1"), OTHER_SERVER))
        assertEquals("$after: the waiting like", likes, rowsOf("favorite"))
    }

    @Test
    fun theScanStatusIsAskedBeforeTheAlbumListOfTheSameFolder() {
        sync(folder)

        val expected = listOfNotNull("getArtists", "getScanStatus", "getAlbumList2".takeIf { after.albumListIsAsked })
        assertEquals("$after: requests", expected, server.operations)
        if (!after.albumListIsAsked) return

        val index = server.requests.first().requestUrl!!
        val albums = server.requests.last().requestUrl!!
        assertEquals("$after: the same server", index.host to index.port, albums.host to albums.port)
        assertEquals(
            "$after: the parameters",
            index.queryParameterNames + setOf("type", "size", "offset"),
            albums.queryParameterNames,
        )
        assertEquals("alphabeticalByName", albums.queryParameter("type"))
        assertEquals("1", albums.queryParameter("size"))
        assertEquals("0", albums.queryParameter("offset"))
        assertEquals("$after: the folder", folder, albums.queryParameter("musicFolderId"))
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}, folder {1}")
        fun cases(): List<Array<Any?>> = AfterNotFound.values().flatMap { after -> listOf("f1", null).map { arrayOf<Any?>(after, it) } }
    }
}
