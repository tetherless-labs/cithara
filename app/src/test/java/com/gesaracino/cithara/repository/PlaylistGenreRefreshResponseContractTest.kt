package com.gesaracino.cithara.repository

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.gesaracino.cithara.library.remote.FakeLibraryApi
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.remote.RemoteResult
import com.gesaracino.cithara.library.remote.successCall
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.test.runTest

/**
 * T1 response-contract evidence for the future repository-owned playlist and genre refreshes.
 * The assertions pin what the recorded JSON actually parses to; the decision table documents
 * which answer shapes a synchronizer may commit. T2 can connect the same cases to RemoteResult.
 */
class PlaylistGenreRefreshResponseContractTest {
    private val gson = Gson()

    private fun recorded(server: String, version: String, operation: String, scenario: String): ApiResponse {
        val fixture = FixtureLoader.load(server, version, operation, scenario)
        assertEquals(com.gesaracino.cithara.testutil.subsonic.Fixture.Source.RECORDED, fixture.metadata.source)
        return gson.fromJson(fixture.response.body.utf8(), ApiResponse::class.java)
    }

    @Test
    fun recordedNonemptyGenreAnswersContainTheCompleteGenresWrapper() {
        listOf(
            Triple("navidrome", "0.64.2", "list"),
            Triple("lms", "3.82.0", "list"),
            Triple("nextcloud-music", "3.3.1", "list"),
            Triple("ampache", "8.4.0", "list"),
            Triple("gonic", "0.23.0", "list"),
        ).forEach { (server, version, scenario) ->
            val response = recorded(server, version, "getGenres", scenario).subsonicResponse
            assertEquals("$server getGenres", ResponseStatus.OK, response.status)
            assertNotNull("$server has a genres wrapper", response.genres)
            assertTrue("$server records nonempty genre data", !response.genres!!.genres.isNullOrEmpty())
        }
    }

    @Test
    fun recordedPlaylistFixturesEstablishEmptyWrapperAndExplicitEmptyListAsCompleteAnswers() {
        // Navidrome and LMS use playlists:{} for no rows; Nextcloud Music uses playlist: [].
        val navidrome = recorded("navidrome", "0.64.2", "getPlaylists", "library-tab").subsonicResponse
        val lms = recorded("lms", "3.82.0", "getPlaylists", "library-tab").subsonicResponse
        val nextcloud = recorded("nextcloud-music", "3.3.1", "getPlaylists", "library-tab").subsonicResponse

        listOf(navidrome, lms, nextcloud).forEach { assertEquals(ResponseStatus.OK, it.status) }
        assertNotNull(navidrome.playlists)
        assertNull(navidrome.playlists!!.playlists)
        assertNotNull(lms.playlists)
        assertNull(lms.playlists!!.playlists)
        assertNotNull(nextcloud.playlists)
        assertEquals(emptyList<Any>(), nextcloud.playlists!!.playlists)

        val nonempty = recorded("navidrome", "0.64.2", "getPlaylists", "ok").subsonicResponse
        assertEquals(ResponseStatus.OK, nonempty.status)
        assertTrue(!nonempty.playlists!!.playlists.isNullOrEmpty())
    }

    @Test
    fun recordedPlaylistFixturesAreClassifiedByTheCanonicalRemoteDataSource() = runTest {
        listOf(
            recorded("navidrome", "0.64.2", "getPlaylists", "library-tab"),
            recorded("lms", "3.82.0", "getPlaylists", "library-tab"),
            recorded("nextcloud-music", "3.3.1", "getPlaylists", "library-tab"),
        ).forEach { response ->
            val remote = LibraryRemoteDataSource(FakeLibraryApi(successCall(response)))
            assertEquals(RemoteResult.Success(emptyList<com.gesaracino.cithara.subsonic.models.Playlist>()), remote.getPlaylists())
        }

        val missingWrapper = gson.fromJson("""{"subsonic-response":{"status":"ok"}}""", ApiResponse::class.java)
        val missingResult = LibraryRemoteDataSource(FakeLibraryApi(successCall(missingWrapper))).getPlaylists()
        assertEquals(RemoteError.Malformed, (missingResult as RemoteResult.Failure).error)

        val failedWithRows = gson.fromJson("""{"subsonic-response":{"status":"failed","playlists":{"playlist":[{"id":"p","name":"P"}]}}}""", ApiResponse::class.java)
        val failedResult = LibraryRemoteDataSource(FakeLibraryApi(successCall(failedWithRows))).getPlaylists()
        assertTrue(failedResult is RemoteResult.Failure)
    }

    @Test
    fun malformedPlaylistAndGenreWrappersFailParsingBeforeTheyCanBecomeEmptyAnswers() {
        listOf(
            """{"subsonic-response":{"status":"ok","playlists":"not-an-object"}}""",
            """{"subsonic-response":{"status":"ok","genres":"not-an-object"}}""",
        ).forEach { malformed ->
            val failure = runCatching { gson.fromJson(malformed, ApiResponse::class.java) }.exceptionOrNull()
            assertNotNull("malformed endpoint wrapper must not parse as an empty list", failure)
        }
    }
}
