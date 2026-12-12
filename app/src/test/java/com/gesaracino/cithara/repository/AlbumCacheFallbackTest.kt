package com.gesaracino.cithara.repository

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumWithSongsID3
import com.gesaracino.cithara.subsonic.models.Error
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException

/** The decision of [AlbumCacheFallback]: pure JVM, no Android and no Room. */
class AlbumCacheFallbackTest {
    private fun apiResponse(status: String?, album: AlbumWithSongsID3?) = ApiResponse().apply {
        subsonicResponse.status = status
        subsonicResponse.album = album
    }

    private fun failedWith(code: Int?) = ApiResponse().apply {
        subsonicResponse.status = ResponseStatus.FAILED
        subsonicResponse.error = code?.let { c -> Error().apply { this.code = c } }
    }

    private fun success(body: ApiResponse?): Response<ApiResponse> = Response.success(body)

    @Test
    fun aTransportFailureFallsBack() {
        assertTrue(AlbumCacheFallback.shouldFallBack(null, IOException("offline")))
    }

    @Test
    fun aFailureWinsOverAnyResponse() {
        val ok = success(apiResponse(ResponseStatus.OK, AlbumWithSongsID3()))
        assertTrue(AlbumCacheFallback.shouldFallBack(ok, IOException("offline")))
    }

    @Test
    fun noResponseFallsBack() {
        assertTrue(AlbumCacheFallback.shouldFallBack(null, null))
    }

    @Test
    fun httpErrorFallsBack() {
        val body = "".toResponseBody("application/json".toMediaType())
        assertTrue(AlbumCacheFallback.shouldFallBack(Response.error<ApiResponse>(500, body), null))
    }

    @Test
    fun aFailedStatusFallsBackEvenWithAnAlbum() {
        val failed = success(apiResponse(ResponseStatus.FAILED, AlbumWithSongsID3()))
        assertTrue(AlbumCacheFallback.shouldFallBack(failed, null))
    }

    @Test
    fun error70AlbumNotFoundDoesNotFallBack() {
        assertFalse(AlbumCacheFallback.shouldFallBack(success(failedWith(70)), null))
    }

    @Test
    fun otherSubsonicErrorsFallBack() {
        assertTrue(AlbumCacheFallback.shouldFallBack(success(failedWith(40)), null))
        assertTrue(AlbumCacheFallback.shouldFallBack(success(failedWith(0)), null))
    }

    @Test
    fun aFailedStatusWithoutAnErrorCodeFallsBack() {
        assertTrue(AlbumCacheFallback.shouldFallBack(success(failedWith(null)), null))
        assertTrue(AlbumCacheFallback.shouldFallBack(success(apiResponse(ResponseStatus.FAILED, null).apply {
            subsonicResponse.error = Error()
        }), null))
    }

    @Test
    fun aMissingStatus() {
        assertTrue(AlbumCacheFallback.shouldFallBack(success(apiResponse(null, AlbumWithSongsID3())), null))
    }

    @Test
    fun aMissingAlbumPayloadFallsBack() {
        assertTrue(AlbumCacheFallback.shouldFallBack(success(apiResponse(ResponseStatus.OK, null)), null))
    }

    @Test
    fun anEmptyBodyFallsBack() {
        assertTrue(AlbumCacheFallback.shouldFallBack(success(null), null))
    }

    @Test
    fun aSuccessfulAlbumDoesNotFallBack() {
        assertFalse(AlbumCacheFallback.shouldFallBack(success(apiResponse(ResponseStatus.OK, AlbumWithSongsID3())), null))
    }

    @Test
    fun aSuccessfulAlbumWithoutTracksDoesNotFallBack() {
        val album = AlbumWithSongsID3(songs = emptyList())
        assertFalse(AlbumCacheFallback.shouldFallBack(success(apiResponse(ResponseStatus.OK, album)), null))
    }
}
