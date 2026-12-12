package com.gesaracino.cithara.repository

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.remote.FakeCall
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.api.browsing.BrowsingClient
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.ArtistsID3
import com.gesaracino.cithara.subsonic.models.MusicFolders
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.whenever
import retrofit2.Call
import retrofit2.Response
import java.io.IOException
import java.util.function.Consumer

/**
 * The failure-signal overloads of the repositories behind the Library tab sections. The retrofit
 * clients are mocked behind `App` (static mock), and [FakeCall] answers synchronously.
 */
class SectionLoadOverloadsTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private companion object {
        /** The active server id of the playlist tests. */
        const val SERVER = "s1"

        /** A context-free epoch source for repository requests made by these plain-JVM tests. */
        val changes = ServerChangeCounter()
    }

    // ---- scripted answers

    private fun answer(status: String = ResponseStatus.OK, fill: SubsonicResponse.() -> Unit = {}): Call<ApiResponse> =
        FakeCall(Response.success(ApiResponse().apply { subsonicResponse.status = status; subsonicResponse.fill() }))

    private fun httpError(): Call<ApiResponse> =
        FakeCall(Response.error(500, "".toResponseBody("application/json".toMediaType())))

    private fun transportFailure(): Call<ApiResponse> = FakeCall(failure = IOException("offline"))

    private fun <T> withClients(
        artists: Call<ApiResponse>? = null,
        folders: Call<ApiResponse>? = null,
        block: () -> T,
    ): T {
        val browsing = mock(BrowsingClient::class.java)
        artists?.let { whenever(browsing.artists).thenReturn(it) }
        folders?.let { whenever(browsing.musicFolders).thenReturn(it) }
        val subsonic = mock(Subsonic::class.java)
        whenever(subsonic.browsingClient).thenReturn(browsing)

        mockStatic(App::class.java).use { app ->
            app.`when`<Subsonic> { App.getSubsonicClientInstance(false) }.thenReturn(subsonic)
            mockStatic(ActiveServer::class.java).use { activeServer ->
                activeServer.`when`<String?> { ActiveServer.current() }.thenReturn(SERVER)
                return block()
            }
        }
    }

    private fun outcomes() = mutableListOf<Boolean>()
    private fun MutableList<Boolean>.sink() = Consumer<Boolean> { this += it }

    // ---- artists

    @Test
    fun artistsEmptyAnswerIsNotFailed() {
        val seen = outcomes()
        withClients(artists = answer { artists = ArtistsID3().apply { indices = emptyList() } }) {
            ArtistRepository().getArtists(true, 10, seen.sink())
        }
        assertEquals(listOf(false), seen)
    }

    @Test
    fun artistsHttpErrorStatusFailedAndTransportFailureAreFailed() {
        listOf(httpError(), answer(ResponseStatus.FAILED), transportFailure()).forEach { call ->
            val seen = outcomes()
            withClients(artists = call) { ArtistRepository().getArtists(true, 10, seen.sink()) }
            assertEquals(listOf(true), seen)
        }
    }

    // ---- music folders

    @Test
    fun musicFoldersSuccessEmptyListIsNotFailed() {
        val seen = outcomes()
        val live = withClients(folders = answer { musicFolders = MusicFolders().apply { musicFolders = emptyList() } }) {
            DirectoryRepository().getMusicFolders(seen.sink())
        }
        assertEquals(listOf(false), seen)
        assertNotNull(live.value)
    }

    @Test
    fun musicFoldersHttpErrorStatusFailedAndTransportFailureAreFailed() {
        listOf(httpError(), answer(ResponseStatus.FAILED), transportFailure()).forEach { call ->
            val seen = outcomes()
            withClients(folders = call) { DirectoryRepository().getMusicFolders(seen.sink()) }
            assertEquals(listOf(true), seen)
        }
    }

    // ---- the catalogue screens: the plain (not random) mode of the same overloads

    @Test
    fun catalogueArtistsPostTheFullListAndReportNotFailed() {
        val seen = outcomes()
        val live = withClients(artists = answer {
            artists = ArtistsID3().apply {
                indices = listOf(
                    com.gesaracino.cithara.subsonic.models.IndexID3().apply { artists = listOf(com.gesaracino.cithara.subsonic.models.ArtistID3().apply { name = "A" }) },
                    com.gesaracino.cithara.subsonic.models.IndexID3().apply { artists = listOf(com.gesaracino.cithara.subsonic.models.ArtistID3().apply { name = "B" }) },
                )
            }
        }) { ArtistRepository().getArtists(false, -1, seen.sink()) }
        assertEquals(listOf(false), seen)
        assertEquals(listOf("A", "B"), live.value!!.map { it.name })
    }

    @Test
    fun catalogueArtistsEmptyAnswerPostsAnEmptyListAndIsNotFailed() {
        val seen = outcomes()
        val live = withClients(artists = answer { artists = ArtistsID3().apply { indices = emptyList() } }) {
            ArtistRepository().getArtists(false, -1, seen.sink())
        }
        assertEquals(listOf(false), seen)
        assertEquals(emptyList<Any>(), live.value)
    }

    @Test
    fun catalogueArtistsFailuresAreReported() {
        listOf(httpError(), transportFailure()).forEach { call ->
            val seen = outcomes()
            val live = withClients(artists = call) { ArtistRepository().getArtists(false, -1, seen.sink()) }
            assertEquals(listOf(true), seen)
            assertNull(live.value)
        }
    }

    // ---- the reporting rule: a failure (status=failed included, even with a payload) posts nothing

    private val someArtists = ArtistsID3().apply {
        indices = listOf(com.gesaracino.cithara.subsonic.models.IndexID3().apply {
            artists = listOf(com.gesaracino.cithara.subsonic.models.ArtistID3().apply { id = "1"; name = "A" })
        })
    }
    private val someFolders = MusicFolders().apply {
        musicFolders = listOf(com.gesaracino.cithara.subsonic.models.MusicFolder().apply { id = "1" })
    }
    @Test
    fun statusFailedWithAPayloadPostsNothingAndReportsFailureInEveryReportingOverload() {
        val seen = outcomes()
        val artistsLive = withClients(artists = answer(ResponseStatus.FAILED) { artists = someArtists }) {
            ArtistRepository().getArtists(false, -1, seen.sink())
        }
        val randomArtistsLive = withClients(artists = answer(ResponseStatus.FAILED) { artists = someArtists }) {
            ArtistRepository().getArtists(true, 10, seen.sink())
        }
        val foldersLive = withClients(folders = answer(ResponseStatus.FAILED) { musicFolders = someFolders }) {
            DirectoryRepository().getMusicFolders(seen.sink())
        }
        assertEquals(List(3) { true }, seen)
        listOf(artistsLive, randomArtistsLive, foldersLive).forEach { assertNull(it.value) }
    }

    @Test
    fun statusFailedWithoutAPayloadPostsNothingAndReportsFailureInEveryReportingOverload() {
        val seen = outcomes()
        val lives = listOf(
            withClients(artists = answer(ResponseStatus.FAILED)) { ArtistRepository().getArtists(false, -1, seen.sink()) },
            withClients(folders = answer(ResponseStatus.FAILED)) { DirectoryRepository().getMusicFolders(seen.sink()) },
        )
        assertEquals(List(2) { true }, seen)
        lives.forEach { assertNull(it.value) }
    }

    @Test
    fun httpErrorAndTransportFailurePostNothingInEveryReportingOverload() {
        listOf(httpError(), transportFailure()).forEach { call ->
            val seen = outcomes()
            val lives = listOf(
                withClients(artists = call) { ArtistRepository().getArtists(false, -1, seen.sink()) },
                withClients(artists = call) { ArtistRepository().getArtists(true, 10, seen.sink()) },
                withClients(folders = call) { DirectoryRepository().getMusicFolders(seen.sink()) },
            )
            assertEquals(List(3) { true }, seen)
            lives.forEach { assertNull(it.value) }
        }
    }

    @Test
    fun aValidAnswerWithoutAListPostsAnEmptyListInEveryReportingOverload() {
        val seen = outcomes()
        val lives = listOf(
            withClients(artists = answer()) { ArtistRepository().getArtists(false, -1, seen.sink()) },
            withClients(folders = answer()) { DirectoryRepository().getMusicFolders(seen.sink()) },
        )
        assertEquals(List(2) { false }, seen)
        lives.forEach { assertEquals(emptyList<Any>(), it.value) }
    }

    // ---- the old signatures keep their behaviour: they post whatever the old code posted

    @Test
    fun theGatewayRejectsAStatusFailedPlaylistAnswerForEveryOverload() {
        val artistsNoPayload = withClients(artists = answer(ResponseStatus.FAILED)) { ArtistRepository().getArtists(false, -1) }
        assertEquals("no artists payload: an empty list, as before", emptyList<Any>(), artistsNoPayload.value)

        val artistsWithPayload = withClients(artists = answer(ResponseStatus.FAILED) { artists = someArtists }) {
            ArtistRepository().getArtists(false, -1)
        }
        assertEquals(1, artistsWithPayload.value!!.size)


        val foldersOld = withClients(folders = answer(ResponseStatus.FAILED) { musicFolders = someFolders }) { DirectoryRepository().getMusicFolders() }
        assertEquals(1, foldersOld.value!!.size)

    }

    @Test
    fun theOldSignaturesStillPostNothingWithoutAPayload() {
        assertNull(withClients(folders = answer()) { DirectoryRepository().getMusicFolders() }.value)
    }

    @Test
    fun theOldSignaturesStillWorkWithoutAListener() {
        withClients(artists = transportFailure(), folders = transportFailure()) {
            ArtistRepository().getArtists(true, 10)
            DirectoryRepository().getMusicFolders()
        }
    }
}
