package com.gesaracino.cithara.repository

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.remote.FakeCall
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.api.browsing.BrowsingClient
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumInfo
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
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
 * The notes of an album page (getAlbumInfo2): the plain call (a failed call posts nothing, as it
 * always did) and the reporting overload behind the page's saved notes (a failed call posts nothing
 * and says so, an answer posts and says so; an answer without the notes' container and a server
 * without the operation are failures). The retrofit client is mocked behind `App` (static mock),
 * and [FakeCall] answers synchronously.
 */
class AlbumInfoOverloadTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private fun answer(status: String = ResponseStatus.OK, fill: SubsonicResponse.() -> Unit = {}): Call<ApiResponse> =
        FakeCall(Response.success(ApiResponse().apply { subsonicResponse.status = status; subsonicResponse.fill() }))

    private fun httpError(status: Int = 500): Call<ApiResponse> =
        FakeCall(Response.error(status, "".toResponseBody("text/plain".toMediaType())))

    private fun transportFailure(): Call<ApiResponse> = FakeCall(failure = IOException("offline"))

    private fun <T> withInfoAnswer(call: Call<ApiResponse>, block: () -> T): T {
        val browsing = mock(BrowsingClient::class.java)
        whenever(browsing.getAlbumInfo2(any())).thenReturn(call)
        whenever(browsing.getAlbumInfo2ForRefresh(any())).thenReturn(call)
        val subsonic = mock(Subsonic::class.java)
        whenever(subsonic.browsingClient).thenReturn(browsing)

        mockStatic(App::class.java).use { app ->
            app.`when`<Subsonic> { App.getSubsonicClientInstance(false) }.thenReturn(subsonic)
            return block()
        }
    }

    private fun withNotes(text: String) = answer { albumInfo = AlbumInfo().apply { notes = text } }

    // ---- the reporting overload

    @Test
    fun anAnswerWithNotesPostsThemAndIsNotFailed() {
        val seen = mutableListOf<Boolean>()
        val live = withInfoAnswer(withNotes("A debut")) { AlbumRepository().getAlbumInfo("al1", Consumer { seen += it }) }

        assertEquals("A debut", live.value!!.notes)
        assertEquals(listOf(false), seen)
    }

    @Test
    fun anEmptyInfoIsAnAnswerWithNoNotes() {
        val seen = mutableListOf<Boolean>()
        val live = withInfoAnswer(answer { albumInfo = AlbumInfo() }) { AlbumRepository().getAlbumInfo("al1", Consumer { seen += it }) }

        assertNull("answered, with no notes", live.value!!.notes)
        assertEquals(listOf(false), seen)
    }

    @Test
    fun anOkAnswerWithoutTheInfoPostsNothingAndIsFailed() {
        val seen = mutableListOf<Boolean>()
        val live = withInfoAnswer(answer()) { AlbumRepository().getAlbumInfo("al1", Consumer { seen += it }) }

        assertNull("no value: a caller keeps what it has", live.value)
        assertEquals(listOf(true), seen)
    }

    @Test
    fun aFailedCallPostsNothingAndIsFailed() {
        listOf(httpError(), answer(ResponseStatus.FAILED), transportFailure()).forEach { call ->
            val seen = mutableListOf<Boolean>()
            val live = withInfoAnswer(call) { AlbumRepository().getAlbumInfo("al1", Consumer { seen += it }) }

            assertNull("no value: a caller keeps what it has", live.value)
            assertEquals(listOf(true), seen)
        }
    }

    @Test
    fun aServerWithoutTheOperationIsAFailureAndPostsNothing() {
        listOf(httpError(501), httpError(404), httpError(410), answer(ResponseStatus.FAILED) { error = com.gesaracino.cithara.subsonic.models.Error().apply { code = 0; message = "Not implemented" } }).forEach { call ->
            val seen = mutableListOf<Boolean>()
            val live = withInfoAnswer(call) { AlbumRepository().getAlbumInfo("al1", Consumer { seen += it }) }

            assertNull("no value: a caller keeps what it has", live.value)
            assertEquals(listOf(true), seen)
        }
    }

    @Test
    fun otherHttpErrorsAreStillFailures() {
        listOf(500, 502, 503, 429, 403).forEach { status ->
            val seen = mutableListOf<Boolean>()
            val live = withInfoAnswer(httpError(status)) { AlbumRepository().getAlbumInfo("al1", Consumer { seen += it }) }

            assertNull("$status", live.value)
            assertEquals("$status", listOf(true), seen)
        }
    }

    @Test
    fun theOutcomeIsOptional() {
        val live = withInfoAnswer(withNotes("A debut")) { AlbumRepository().getAlbumInfo("al1", null) }

        assertEquals("A debut", live.value!!.notes)
    }

    // ---- the plain call keeps its behaviour

    @Test
    fun thePlainCallPostsNothingWhenItFailsOrHasNothing() {
        listOf(httpError(), httpError(501), httpError(404), answer(ResponseStatus.FAILED), transportFailure(), answer()).forEach { call ->
            val live = withInfoAnswer(call) { AlbumRepository().getAlbumInfo("al1") }

            assertNull(live.value)
        }
    }

    @Test
    fun thePlainCallPostsTheNotes() {
        val live = withInfoAnswer(withNotes("A debut")) { AlbumRepository().getAlbumInfo("al1") }

        assertEquals("A debut", live.value!!.notes)
    }
}
