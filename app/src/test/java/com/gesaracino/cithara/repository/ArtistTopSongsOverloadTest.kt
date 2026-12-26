package com.gesaracino.cithara.repository

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.remote.FakeCall
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.api.browsing.BrowsingClient
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.subsonic.models.TopSongs
import com.gesaracino.cithara.util.OpenSubsonicExtensionsUtil
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import retrofit2.Call
import retrofit2.Response
import java.io.IOException
import java.util.function.Consumer

/**
 * The top songs of an artist page: the plain call (a failed call posts an empty list, as it
 * always did) and the reporting overload behind the page's refresh (a failed call posts nothing, so
 * the page keeps the songs it shows). The retrofit client is mocked behind `App` (static mock), and
 * [FakeCall] answers synchronously.
 */
class ArtistTopSongsOverloadTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private fun answer(status: String = ResponseStatus.OK, fill: SubsonicResponse.() -> Unit = {}): Call<ApiResponse> =
        FakeCall(Response.success(ApiResponse().apply { subsonicResponse.status = status; subsonicResponse.fill() }))

    private fun httpError(): Call<ApiResponse> =
        FakeCall(Response.error(500, "".toResponseBody("application/json".toMediaType())))

    private fun transportFailure(): Call<ApiResponse> = FakeCall(failure = IOException("offline"))

    private fun <T> withTopSongsAnswer(call: Call<ApiResponse>, block: () -> T): T {
        val browsing = mock(BrowsingClient::class.java)
        whenever(browsing.getTopSongs(any(), any())).thenReturn(call)
        whenever(browsing.getTopSongsForRefresh(any(), any())).thenReturn(call)
        val subsonic = mock(Subsonic::class.java)
        whenever(subsonic.browsingClient).thenReturn(browsing)

        mockStatic(App::class.java).use { app ->
            app.`when`<Subsonic> { App.getSubsonicClientInstance(false) }.thenReturn(subsonic)
            mockStatic(OpenSubsonicExtensionsUtil::class.java).use { extensions ->
                // The name variant of the call: the server declares no extension.
                extensions.`when`<Boolean> { OpenSubsonicExtensionsUtil.supports(any(), any()) }.thenReturn(false)
                return block()
            }
        }
    }

    private fun song(id: String) = Child(id)

    private fun songs(vararg ids: String) = answer { topSongs = TopSongs().apply { songs = ids.map { song(it) } } }

    private fun ids(list: List<Child>?) = list?.map { it.id }

    // ---- the reporting overload

    @Test
    fun anAnswerWithSongsPostsThemAndIsNotFailed() {
        val seen = mutableListOf<Boolean>()
        val live = withTopSongsAnswer(songs("s1", "s2")) {
            ArtistRepository().getTopSongs("r1", "Artist", 20, Consumer { seen += it })
        }

        assertEquals(listOf("s1", "s2"), ids(live.value))
        assertEquals(listOf(false), seen)
    }

    @Test
    fun anAnswerWithoutSongsPostsAnEmptyListAndIsNotFailed() {
        val seen = mutableListOf<Boolean>()
        val live = withTopSongsAnswer(answer { topSongs = TopSongs() }) {
            ArtistRepository().getTopSongs("r1", "Artist", 20, Consumer { seen += it })
        }

        assertEquals(emptyList<String>(), ids(live.value))
        assertEquals(listOf(false), seen)
    }

    @Test
    fun anAnswerWithoutTheTopSongsContainerPostsNothingAndIsFailed() {
        val seen = mutableListOf<Boolean>()
        val live = withTopSongsAnswer(answer()) {
            ArtistRepository().getTopSongs("r1", "Artist", 20, Consumer { seen += it })
        }

        assertNull("no value: a caller keeps the list it has", live.value)
        assertEquals(listOf(true), seen)
    }

    @Test
    fun aFailedCallPostsNothingAndIsFailed() {
        listOf(httpError(), answer(ResponseStatus.FAILED), transportFailure()).forEach { call ->
            val seen = mutableListOf<Boolean>()
            val live = withTopSongsAnswer(call) {
                ArtistRepository().getTopSongs("r1", "Artist", 20, Consumer { seen += it })
            }

            assertNull("no value: a caller keeps the list it has", live.value)
            assertEquals(listOf(true), seen)
        }
    }

    // ---- a server without the operation gave no list: a failure when reporting, an empty list on the plain call

    private fun notSupported(): List<Call<ApiResponse>> = listOf(
        FakeCall(Response.error(501, "Not Implemented".toResponseBody("text/plain".toMediaType()))),
        FakeCall(Response.error(404, "404 page not found".toResponseBody("text/plain".toMediaType()))),
    )

    @Test
    fun aServerWithoutTopSongsIsAFailureAndPostsNothing() {
        val gone = FakeCall(Response.error<ApiResponse>(410, "".toResponseBody("text/plain".toMediaType())))
        val worded = answer(ResponseStatus.FAILED) { error = com.gesaracino.cithara.subsonic.models.Error().apply { code = 0; message = "Not implemented" } }
        (notSupported() + gone + worded).forEach { call ->
            val seen = mutableListOf<Boolean>()
            val live = withTopSongsAnswer(call) {
                ArtistRepository().getTopSongs("r1", "Artist", 20, Consumer { seen += it })
            }

            assertNull("no value: a caller keeps the list it has", live.value)
            assertEquals(listOf(true), seen)
        }
    }

    @Test
    fun otherHttpErrorsAreStillFailures() {
        listOf(500, 502, 503, 429, 403).forEach { status ->
            val seen = mutableListOf<Boolean>()
            val live = withTopSongsAnswer(FakeCall(Response.error(status, "".toResponseBody("text/plain".toMediaType())))) {
                ArtistRepository().getTopSongs("r1", "Artist", 20, Consumer { seen += it })
            }

            assertNull("$status", live.value)
            assertEquals("$status", listOf(true), seen)
        }
    }

    @Test
    fun aSubsonicErrorThatIsNotAMissingOperationIsStillAFailure() {
        val call = FakeCall(Response.success(ApiResponse().apply {
            subsonicResponse.status = ResponseStatus.FAILED
            subsonicResponse.error = com.gesaracino.cithara.subsonic.models.Error().apply { code = 0; message = "something went wrong" }
        }))
        val seen = mutableListOf<Boolean>()
        val live = withTopSongsAnswer(call) { ArtistRepository().getTopSongs("r1", "Artist", 20, Consumer { seen += it }) }

        assertNull(live.value)
        assertEquals(listOf(true), seen)
    }

    @Test
    fun theOutcomeIsOptional() {
        val live = withTopSongsAnswer(songs("s1")) { ArtistRepository().getTopSongs("r1", "Artist", 20, null) }

        assertEquals(listOf("s1"), ids(live.value))
    }

    // ---- the plain call keeps its behaviour

    @Test
    fun thePlainCallStillPostsAnEmptyListWhenItFails() {
        listOf(httpError(), answer(ResponseStatus.FAILED), transportFailure()).forEach { call ->
            val live = withTopSongsAnswer(call) { ArtistRepository().getTopSongs("r1", "Artist", 20) }

            assertEquals(emptyList<String>(), ids(live.value))
        }
    }

    @Test
    fun thePlainCallStillGivesAnEmptyListForAServerWithoutTheOperation() {
        notSupported().forEach { call ->
            val live = withTopSongsAnswer(call) { ArtistRepository().getTopSongs("r1", "Artist", 20) }

            assertEquals(emptyList<String>(), ids(live.value))
        }
    }

    @Test
    fun thePlainCallStartsWithAnEmptyListAndPostsTheSongs() {
        val live = withTopSongsAnswer(songs("s1")) { ArtistRepository().getTopSongs("r1", "Artist", 20) }

        assertEquals(listOf("s1"), ids(live.value))
    }
}
