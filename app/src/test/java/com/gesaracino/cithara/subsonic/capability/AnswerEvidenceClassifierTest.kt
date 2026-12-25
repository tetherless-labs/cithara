package com.gesaracino.cithara.subsonic.capability

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.google.gson.JsonSyntaxException
import com.google.gson.stream.MalformedJsonException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.CancellationException

/** What [AnswerEvidenceClassifier] reads from raw answers: categories and numbers, never a message. */
class AnswerEvidenceClassifierTest {
    private val converter = Retrofit.Builder()
        .baseUrl("http://localhost/")
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .responseBodyConverter<ApiResponse>(ApiResponse::class.java, emptyArray())

    private fun ok(json: String): Response<ApiResponse> =
        Response.success(converter.convert(json.toResponseBody("application/json".toMediaType()))!!)

    private fun http(status: Int, body: String, type: String = "application/json"): Response<ApiResponse> =
        Response.error(status, body.toResponseBody(type.toMediaType()))

    private fun failed(code: Int, message: String? = "any message") =
        """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code${message?.let { ",\"message\":\"$it\"" } ?: ""}}}}"""

    private fun evidence(response: Response<ApiResponse>) = AnswerEvidenceClassifier.classify(response)

    // --- 2xx answers ---

    @Test
    fun okStatusIsOk() {
        assertEquals(AnswerEvidence.Ok, evidence(ok("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")))
    }

    @Test
    fun aFailedAnswerIsClassifiedByItsCode() {
        val expected = mapOf(
            40 to AnswerEvidence.Authentication(true),
            41 to AnswerEvidence.Authentication(true),
            42 to AnswerEvidence.Authentication(true),
            // 43 (several sign-in methods in one request) is a client error that no sign-in cures.
            43 to AnswerEvidence.ServerError(43, true),
            44 to AnswerEvidence.Authentication(true),
            50 to AnswerEvidence.Authorization(true),
            10 to AnswerEvidence.MissingParameter(true),
            20 to AnswerEvidence.VersionMismatch(20, true),
            30 to AnswerEvidence.VersionMismatch(30, true),
            70 to AnswerEvidence.NotFound(true),
            0 to AnswerEvidence.ServerError(0, true),
            60 to AnswerEvidence.ServerError(60, true),
            999 to AnswerEvidence.ServerError(999, true),
        )
        for ((code, want) in expected) assertEquals("code $code", want, evidence(ok(failed(code))))
    }

    @Test
    fun error0IsAServerErrorWhateverItsMessage() {
        for (message in listOf("Error creating response.", "Not implemented", "Unknown API method", "Requested action x is not supported", null)) {
            assertEquals(message, AnswerEvidence.ServerError(0, true), evidence(ok(failed(0, message))))
        }
    }

    @Test
    fun ampachesExactErrorIsAServerError() {
        val body = """{"subsonic-response":{"status":"failed","version":"1.16.1","type":"ampache","serverVersion":"8.4.0","openSubsonic":true,"error":{"code":0,"message":"Error creating response.","helpUrl":"https://host.invalid/api/subsonic"}}}"""
        assertEquals(AnswerEvidence.ServerError(0, true), evidence(ok(body)))
    }

    @Test
    fun lmsNotImplementedIsAServerError() {
        assertEquals(AnswerEvidence.ServerError(0, true), evidence(ok(failed(0, "Not implemented"))))
    }

    @Test
    fun gonicViewNotFoundIsNotFound() {
        assertEquals(AnswerEvidence.NotFound(true), evidence(ok(failed(70, "view not found"))))
        assertEquals(AnswerEvidence.NotFound(true), evidence(ok(failed(70, "Album not found"))))
    }

    @Test
    fun aFailedAnswerWithoutACodeIsMalformed() {
        assertEquals(AnswerEvidence.Malformed, evidence(ok("""{"subsonic-response":{"status":"failed","version":"1.16.1"}}""")))
    }

    @Test
    fun noWrapperOrAnUnknownStatusIsMalformed() {
        assertEquals(AnswerEvidence.Malformed, evidence(ok("{}")))
        assertEquals(AnswerEvidence.Malformed, evidence(ok("""{"subsonic-response":{"status":"maybe"}}""")))
        assertEquals(AnswerEvidence.Malformed, evidence(ok("""{"subsonic-response":null}""")))
        assertEquals(AnswerEvidence.Malformed, evidence(Response.success<ApiResponse>(null)))
    }

    // --- statuses that are not success ---

    @Test
    fun routeStatusesWithoutASubsonicBodyAreNoRoute() {
        for (status in listOf(404, 410, 501)) {
            assertEquals(AnswerEvidence.NoRoute(status), evidence(http(status, "404 page not found", "text/plain")))
            assertEquals(AnswerEvidence.NoRoute(status), evidence(http(status, "", "text/plain")))
            assertEquals(AnswerEvidence.NoRoute(status), evidence(http(status, "<html>nope</html>", "text/html")))
            assertEquals(AnswerEvidence.NoRoute(status), evidence(http(status, """{"error":"x"}""")))
        }
    }

    @Test
    fun routeStatusesWithASubsonicBodyAreClassifiedByTheCode() {
        for (status in listOf(404, 410, 501)) {
            assertEquals(AnswerEvidence.ServerError(0, true), evidence(http(status, failed(0, "Error creating response."))))
            assertEquals(AnswerEvidence.NotFound(true), evidence(http(status, failed(70))))
            assertEquals(AnswerEvidence.Authorization(true), evidence(http(status, failed(50))))
        }
    }

    @Test
    fun aSubsonicErrorInXmlOnAnErrorStatusIsReadToo() {
        val xml = """<?xml version="1.0"?><subsonic-response status="failed" version="1.16.1"><error code="70" message="x"/></subsonic-response>"""
        assertEquals(AnswerEvidence.NotFound(true), evidence(http(404, xml, "text/xml")))
    }

    @Test
    fun authenticationStatuses() {
        assertEquals(AnswerEvidence.Authentication(false), evidence(http(401, "no", "text/plain")))
        assertEquals(AnswerEvidence.Authentication(true), evidence(http(401, failed(40))))
        // Without a code that has a documented meaning the status decides: 401 asks for a sign-in, 403 does not.
        assertEquals(AnswerEvidence.Authentication(true), evidence(http(401, failed(0))))
        assertEquals(AnswerEvidence.Authentication(true), evidence(http(401, failed(75))))
        assertEquals(AnswerEvidence.Authentication(true), evidence(http(401, failed(0, "Error creating response."))))
        assertEquals(AnswerEvidence.HttpError(403), evidence(http(403, "")))
        assertEquals(AnswerEvidence.HttpError(403), evidence(http(403, failed(0))))
        assertEquals(AnswerEvidence.HttpError(403), evidence(http(403, failed(75))))
        // Error 50 stays "not authorized" under either status: the account may not, which is not a sign-in problem.
        assertEquals(AnswerEvidence.Authorization(true), evidence(http(403, failed(50))))
        assertEquals(AnswerEvidence.Authorization(true), evidence(http(401, failed(50))))
        assertEquals(AnswerEvidence.Authentication(true), evidence(http(403, failed(41))))
        // A documented code decides under either status.
        assertEquals(AnswerEvidence.NotFound(true), evidence(http(401, failed(70))))
        assertEquals(AnswerEvidence.ServerError(60, true), evidence(http(403, failed(60))))
        assertEquals(AnswerEvidence.ServerError(43, true), evidence(http(401, failed(43))))
    }

    @Test
    fun otherStatusesAreHttpErrors() {
        for (status in listOf(400, 429, 500, 502, 503, 504)) {
            assertEquals(AnswerEvidence.HttpError(status), evidence(http(status, "busy", "text/plain")))
        }
    }

    @Test
    fun aStatusWithAFailedAnswerWithoutACodeFallsBackToTheStatus() {
        val noCode = """{"subsonic-response":{"status":"failed","version":"1.16.1"}}"""
        assertEquals(AnswerEvidence.NoRoute(404), evidence(http(404, noCode)))
        assertEquals(AnswerEvidence.HttpError(500), evidence(http(500, noCode)))
    }

    @Test
    fun theErrorBodyIsNotConsumed() {
        val response = http(404, failed(70))
        evidence(response)
        assertTrue(response.errorBody()!!.string().contains("\"code\":70"))
    }

    @Test
    fun onlyTheStartOfALargeBodyIsRead() {
        val padded = failed(70) + " ".repeat(10_000)
        assertEquals(AnswerEvidence.NotFound(true), evidence(http(404, padded)))
        // A code that starts beyond the first 2048 bytes is not seen.
        val late = """{"pad":"${"x".repeat(3000)}","subsonic-response":{"status":"failed","error":{"code":70}}}"""
        assertEquals(AnswerEvidence.NoRoute(404), evidence(http(404, late)))
    }

    // --- cache-only ---

    @Test
    fun theOnlyIfCachedMissIsCacheOnly() {
        val raw = okhttp3.Response.Builder()
            .request(Request.Builder().url("http://localhost/rest/ping").header("Cache-Control", "only-if-cached").build())
            .protocol(Protocol.HTTP_1_1).code(504).message("Unsatisfiable Request (only-if-cached)")
            .body("".toResponseBody(null)).build()
        assertEquals(AnswerEvidence.CacheOnly, evidence(Response.error("".toResponseBody(null), raw)))
    }

    @Test
    fun aGatewayTimeoutThatIsNotTheCacheMissIsAnHttpError() {
        assertEquals(AnswerEvidence.HttpError(504), evidence(http(504, "gateway", "text/plain")))
    }

    // --- exceptions ---

    @Test
    fun exceptions() {
        assertEquals(AnswerEvidence.Network, AnswerEvidenceClassifier.classify(SocketTimeoutException("t")))
        assertEquals(AnswerEvidence.Network, AnswerEvidenceClassifier.classify(IOException("cut")))
        assertEquals(AnswerEvidence.Malformed, AnswerEvidenceClassifier.classify(MalformedJsonException("bad")))
        assertEquals(AnswerEvidence.Malformed, AnswerEvidenceClassifier.classify(JsonSyntaxException("bad")))
        assertEquals(AnswerEvidence.Malformed, AnswerEvidenceClassifier.classify(IllegalStateException("x")))
    }

    @Test
    fun cancellationAndErrorsAreRethrown() {
        try {
            AnswerEvidenceClassifier.classify(CancellationException("c"))
            fail()
        } catch (_: CancellationException) {
        }
        try {
            AnswerEvidenceClassifier.classify(OutOfMemoryError())
            fail()
        } catch (_: OutOfMemoryError) {
        }
    }

    @Test
    fun malformedJsonFromTheConverterIsMalformed() {
        val error = try {
            converter.convert("{not json".toResponseBody("application/json".toMediaType()))
            null
        } catch (e: Exception) {
            e
        }
        assertEquals(AnswerEvidence.Malformed, AnswerEvidenceClassifier.classify(error!!))
    }
}
