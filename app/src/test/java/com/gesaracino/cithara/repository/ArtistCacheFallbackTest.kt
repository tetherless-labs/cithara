package com.gesaracino.cithara.repository

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.ArtistWithAlbumsID3
import com.gesaracino.cithara.subsonic.models.Error
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException

/** The decision of [ArtistCacheFallback]: pure JVM, no Android and no Room. */
class ArtistCacheFallbackTest {
    private fun apiResponse(status: String?, artist: ArtistWithAlbumsID3?) = ApiResponse().apply {
        subsonicResponse.status = status
        subsonicResponse.artist = artist
    }

    private fun failedWith(code: Int?) = ApiResponse().apply {
        subsonicResponse.status = ResponseStatus.FAILED
        subsonicResponse.error = code?.let { c -> Error().apply { this.code = c } }
    }

    private fun success(body: ApiResponse?): Response<ApiResponse> = Response.success(body)

    @Test
    fun aTransportFailureFallsBack() {
        assertTrue(ArtistCacheFallback.shouldFallBack(null, IOException("offline")))
    }

    @Test
    fun aFailureWinsOverAnyResponse() {
        val ok = success(apiResponse(ResponseStatus.OK, ArtistWithAlbumsID3()))
        assertTrue(ArtistCacheFallback.shouldFallBack(ok, IOException("offline")))
    }

    @Test
    fun noResponseFallsBack() {
        assertTrue(ArtistCacheFallback.shouldFallBack(null, null))
    }

    @Test
    fun httpErrorFallsBack() {
        val body = "".toResponseBody("application/json".toMediaType())
        assertTrue(ArtistCacheFallback.shouldFallBack(Response.error<ApiResponse>(500, body), null))
    }

    @Test
    fun aFailedStatusFallsBackEvenWithAnArtist() {
        val failed = success(apiResponse(ResponseStatus.FAILED, ArtistWithAlbumsID3()))
        assertTrue(ArtistCacheFallback.shouldFallBack(failed, null))
    }

    @Test
    fun error70ArtistNotFoundDoesNotFallBack() {
        assertFalse(ArtistCacheFallback.shouldFallBack(success(failedWith(70)), null))
    }

    @Test
    fun otherSubsonicErrorsFallBack() {
        assertTrue(ArtistCacheFallback.shouldFallBack(success(failedWith(40)), null))
        assertTrue(ArtistCacheFallback.shouldFallBack(success(failedWith(0)), null))
    }

    @Test
    fun aFailedStatusWithoutAnErrorCodeFallsBack() {
        assertTrue(ArtistCacheFallback.shouldFallBack(success(failedWith(null)), null))
        assertTrue(ArtistCacheFallback.shouldFallBack(success(apiResponse(ResponseStatus.FAILED, null).apply {
            subsonicResponse.error = Error()
        }), null))
    }

    @Test
    fun aMissingStatusFallsBack() {
        assertTrue(ArtistCacheFallback.shouldFallBack(success(apiResponse(null, ArtistWithAlbumsID3())), null))
    }

    @Test
    fun aMissingArtistPayloadFallsBack() {
        assertTrue(ArtistCacheFallback.shouldFallBack(success(apiResponse(ResponseStatus.OK, null)), null))
    }

    @Test
    fun anEmptyBodyFallsBack() {
        assertTrue(ArtistCacheFallback.shouldFallBack(success(null), null))
    }

    @Test
    fun aSuccessfulArtistDoesNotFallBack() {
        assertFalse(ArtistCacheFallback.shouldFallBack(success(apiResponse(ResponseStatus.OK, ArtistWithAlbumsID3())), null))
    }

    @Test
    fun aSuccessfulArtistWithoutAlbumsDoesNotFallBack() {
        val artist = ArtistWithAlbumsID3(albums = emptyList())
        assertFalse(ArtistCacheFallback.shouldFallBack(success(apiResponse(ResponseStatus.OK, artist)), null))
    }
}
