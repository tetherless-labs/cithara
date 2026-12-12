package com.gesaracino.cithara.repository

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Error
import com.gesaracino.cithara.subsonic.models.PlaylistWithSongs
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException

/** The decision of [PlaylistCacheFallback]: pure JVM, no Android and no Room. */
class PlaylistCacheFallbackTest {
    private fun apiResponse(status: String?, playlist: PlaylistWithSongs?, errorCode: Int? = null) = ApiResponse().apply {
        subsonicResponse.status = status
        subsonicResponse.playlist = playlist
        subsonicResponse.error = errorCode?.let { c -> Error().apply { code = c } }
    }

    private fun success(body: ApiResponse?): Response<ApiResponse> = Response.success(body)

    private fun httpError(code: Int): Response<ApiResponse> =
        Response.error(code, "".toResponseBody("application/json".toMediaType()))

    @Test
    fun aTransportFailureFallsBack() {
        assertTrue(PlaylistCacheFallback.shouldFallBack(null, IOException("offline")))
    }

    @Test
    fun aFailureWinsOverAnyResponse() {
        assertTrue(PlaylistCacheFallback.shouldFallBack(success(apiResponse(ResponseStatus.OK, PlaylistWithSongs("p1", null))), IOException("offline")))
    }

    @Test
    fun noResponseFallsBack() {
        assertTrue(PlaylistCacheFallback.shouldFallBack(null, null))
    }

    @Test
    fun anHttpErrorFallsBack() {
        assertTrue(PlaylistCacheFallback.shouldFallBack(httpError(500), null))
    }

    @Test
    fun theSynthetic504OfAnUnsatisfiableCacheOnlyRequestFallsBack() {
        assertTrue(PlaylistCacheFallback.shouldFallBack(httpError(504), null))
    }

    @Test
    fun anEmptyBodyFallsBack() {
        assertTrue(PlaylistCacheFallback.shouldFallBack(success(null), null))
    }

    @Test
    fun aSubsonicErrorOtherThan70FallsBack() {
        assertTrue(PlaylistCacheFallback.shouldFallBack(success(apiResponse(ResponseStatus.FAILED, null, 40)), null))
        assertTrue(PlaylistCacheFallback.shouldFallBack(success(apiResponse(ResponseStatus.FAILED, null, null)), null))
    }

    @Test
    fun anOkReplyWithoutAPlaylistFallsBack() {
        assertTrue(PlaylistCacheFallback.shouldFallBack(success(apiResponse(ResponseStatus.OK, null)), null))
    }

    @Test
    fun error70NotFoundDoesNotFallBack() {
        assertFalse(PlaylistCacheFallback.shouldFallBack(success(apiResponse(ResponseStatus.FAILED, null, 70)), null))
    }

    @Test
    fun aUsableResponseDoesNotFallBack() {
        assertFalse(PlaylistCacheFallback.shouldFallBack(success(apiResponse(ResponseStatus.OK, PlaylistWithSongs("p1", null))), null))
    }
}
