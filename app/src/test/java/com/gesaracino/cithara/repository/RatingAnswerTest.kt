package com.gesaracino.cithara.repository

import com.gesaracino.cithara.R
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.google.gson.Gson
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * SYNC-005: what the answer to a `setRating` means. Only an answer the server really gave and
 * accepted is [ApiOutcome.Ok]: an `ok` served from the HTTP cache (FU-02: a GET write repeated
 * with the same URL while the phone is offline) is "not sent", and every other answer or failure
 * is something the user is told about. The bodies are made up; the recorded Ampache and Navidrome
 * answers go through the real client in [RatingWriteContractTest].
 */
class RatingAnswerTest {
    private val okBody = """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"test"}}"""

    private fun failedBody(code: Int, message: String) =
        """{"subsonic-response":{"status":"failed","version":"1.16.1","type":"test","error":{"code":$code,"message":"$message"}}}"""

    private fun decode(json: String): ApiResponse = Gson().fromJson(json, ApiResponse::class.java)

    private val request = Request.Builder().url("http://host.invalid/rest/setRating").build()
    private val noBody = "".toResponseBody("text/plain".toMediaType())

    private fun raw(code: Int = 200, network: okhttp3.Response? = null, cache: okhttp3.Response? = null): okhttp3.Response =
        okhttp3.Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("x").body(noBody)
            .apply {
                if (network != null) networkResponse(network)
                if (cache != null) cacheResponse(cache)
            }
            .build()

    /** An answer that came over the network: the server was asked. */
    private fun fromTheServer(json: String): Response<ApiResponse> =
        Response.success(decode(json), raw(network = raw()))

    @Test
    fun anOkAnswerFromTheServerIsOk() {
        assertEquals(ApiOutcome.Ok, RatingAnswer.outcome(fromTheServer(okBody)))
    }

    @Test
    fun anOkAnswerServedFromTheHttpCacheIsNotAStoredRating() {
        val servedByTheCache = Response.success(decode(okBody), raw(cache = raw()))

        assertEquals(ApiOutcome.CacheOnly, RatingAnswer.outcome(servedByTheCache))
    }

    @Test
    fun anOkAnswerWithNeitherANetworkNorACacheResponseIsNotAStoredRating() {
        assertEquals(ApiOutcome.CacheOnly, RatingAnswer.outcome(Response.success(decode(okBody))))
    }

    @Test
    fun theOfflineInterceptorsSyntheticGatewayTimeoutIsNotSent() {
        val onlyIfCached = Request.Builder().url("http://host.invalid/rest/setRating")
            .cacheControl(okhttp3.CacheControl.Builder().onlyIfCached().build()).build()
        val miss = okhttp3.Response.Builder().request(onlyIfCached).protocol(Protocol.HTTP_1_1).code(504)
            .message("Unsatisfiable Request (only-if-cached)").body(noBody).build()

        assertEquals(ApiOutcome.CacheOnly, RatingAnswer.outcome(Response.error<ApiResponse>(noBody, miss)))
    }

    @Test
    fun aRefusalFromTheServerIsAnOutcomeThatIsNotOk() {
        assertEquals(ApiOutcome.MissingParameter, RatingAnswer.outcome(fromTheServer(failedBody(10, "Required parameter is missing."))))
        assertEquals(ApiOutcome.NotAuthorized, RatingAnswer.outcome(fromTheServer(failedBody(50, "Not allowed"))))
        assertEquals(ApiOutcome.NotFound, RatingAnswer.outcome(fromTheServer(failedBody(70, "Not found"))))
    }

    @Test
    fun anHttpErrorFromTheServerIsAnHttpOutcome() {
        val sent = raw(code = 500, network = raw(500))

        assertEquals(ApiOutcome.Http(500), RatingAnswer.outcome(Response.error<ApiResponse>(noBody, sent)))
    }

    @Test
    fun aRequestThatGotNoAnswerIsANetworkOutcome() {
        assertTrue(RatingAnswer.outcome(SocketTimeoutException("timeout")) is ApiOutcome.Network)
        assertTrue(RatingAnswer.outcome(IOException("connection reset")) is ApiOutcome.Network)
    }

    @Test
    fun onlyAStoredRatingHasNothingToTellTheUser() {
        assertEquals(0, RatingAnswer.failureMessage(ApiOutcome.Ok))

        val notStored = listOf(
            ApiOutcome.CacheOnly,
            ApiOutcome.MissingParameter,
            ApiOutcome.NotAuthorized,
            ApiOutcome.NotFound,
            ApiOutcome.ServerError(0, null),
            ApiOutcome.Http(500),
            ApiOutcome.Network(IOException()),
            ApiOutcome.Malformed,
        )
        notStored.forEach { assertEquals("$it", R.string.rating_save_failure, RatingAnswer.failureMessage(it)) }
    }
}
