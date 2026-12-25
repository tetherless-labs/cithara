package com.gesaracino.cithara.subsonic.protocol

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.google.gson.JsonSyntaxException
import com.google.gson.stream.MalformedJsonException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.experimental.runners.Enclosed
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CancellationException
import javax.net.ssl.SSLHandshakeException

/**
 * ARCH-003: every answer, API or media, gives exactly one [ApiOutcome]. The bodies are made up
 * (no real server, address or credential). Covers SUB-ERR-001 and SUB-ERR-003; recorded answers of the
 * five servers are replayed by [UnsupportedOperationContractTest].
 */
@RunWith(Enclosed::class)
class ApiOutcomeClassifierTest {

    /** Every Subsonic error code, with and without a message, through the API path and through media bytes (JSON and XML). */
    @RunWith(Parameterized::class)
    class SubsonicCodes(private val code: Int, private val message: String?, private val expected: ApiOutcome) {
        @Test
        fun apiAnswerInJson() {
            assertEquals(expected, classifier.classify(success(failedJson(code, message))))
        }

        @Test
        fun mediaBytesInJson() {
            assertEquals(expected, classifier.classifyMedia(200, "audio/mpeg", failedJson(code, message).toByteArray()))
        }

        @Test
        fun mediaBytesInXml() {
            assertEquals(expected, classifier.classifyMedia(200, "text/xml", failedXml(code, message).toByteArray()))
        }

        companion object {
            @JvmStatic
            @Parameterized.Parameters(name = "error {0}, message {1}")
            fun rows(): List<Array<Any?>> = listOf(
                row(0, "Something went wrong", ApiOutcome.ServerError(0, "Something went wrong")),
                row(0, null, ApiOutcome.ServerError(0, null)),
                row(10, "Required parameter is missing.", ApiOutcome.MissingParameter),
                row(10, null, ApiOutcome.MissingParameter),
                row(20, "Incompatible Subsonic REST protocol version. Client must upgrade.", ApiOutcome.VersionMismatch(20)),
                row(20, null, ApiOutcome.VersionMismatch(20)),
                row(30, "Incompatible Subsonic REST protocol version. Server must upgrade.", ApiOutcome.VersionMismatch(30)),
                row(30, null, ApiOutcome.VersionMismatch(30)),
                row(40, "Wrong username or password", ApiOutcome.WrongCredentials),
                row(40, null, ApiOutcome.WrongCredentials),
                row(41, "Token authentication not supported", ApiOutcome.MethodRefused(41)),
                row(41, null, ApiOutcome.MethodRefused(41)),
                row(42, "Provided authentication mechanism not supported", ApiOutcome.MethodRefused(42)),
                row(42, null, ApiOutcome.MethodRefused(42)),
                row(43, "Multiple conflicting authentication mechanisms provided", ApiOutcome.AuthConflict(43)),
                row(43, null, ApiOutcome.AuthConflict(43)),
                row(44, "Invalid API key", ApiOutcome.AuthConflict(44)),
                row(44, null, ApiOutcome.AuthConflict(44)),
                row(50, "User is not authorized for the given operation", ApiOutcome.NotAuthorized),
                row(50, null, ApiOutcome.NotAuthorized),
                row(60, "The trial period is over", ApiOutcome.ServerError(60, "The trial period is over")),
                row(60, null, ApiOutcome.ServerError(60, null)),
                row(70, "Album not found", ApiOutcome.NotFound),
                row(70, null, ApiOutcome.NotFound),
                row(71, "Some code Subsonic does not define", ApiOutcome.ServerError(71, "Some code Subsonic does not define")),
            )

            private fun row(code: Int, message: String?, expected: ApiOutcome): Array<Any?> = arrayOf(code, message, expected)
        }
    }

    /** An HTTP error status with the body that came with it: with or without a Subsonic answer. */
    @RunWith(Parameterized::class)
    class ErrorStatuses(private val name: String, private val status: Int, private val body: String, private val contentType: String, private val expected: ApiOutcome) {
        @Test
        fun apiAnswer() {
            val response = Response.error<ApiResponse>(status, body.toResponseBody(contentType.toMediaType()))
            assertEquals(name, expected, classifier.classify(response))
        }

        companion object {
            private const val NONE = ""

            @JvmStatic
            @Parameterized.Parameters(name = "{0}")
            fun rows(): List<Array<Any?>> = listOf(
                row("401 without envelope", 401, NONE, "text/plain", ApiOutcome.Http(401)),
                row("401 with error 40", 401, failedJson(40, "Wrong username or password"), "application/json", ApiOutcome.WrongCredentials),
                row("403 without envelope", 403, "Forbidden", "text/plain", ApiOutcome.Http(403)),
                row("403 with error 50", 403, failedJson(50, null), "application/json", ApiOutcome.NotAuthorized),
                row("404 empty body", 404, NONE, "text/plain", ApiOutcome.Http(404)),
                row("404 plain text", 404, "404 page not found", "text/plain; charset=utf-8", ApiOutcome.Http(404)),
                row("404 html page", 404, "<html><body>Not Found</body></html>", "text/html", ApiOutcome.Http(404)),
                row("404 json that is not a Subsonic answer", 404, """{"timestamp":"2026-01-01","status":404,"error":"Not Found"}""", "application/json", ApiOutcome.Http(404)),
                row("404 with error 70", 404, failedJson(70, "Album not found"), "application/json", ApiOutcome.NotFound),
                row("404 with error 70 view not found", 404, failedJson(70, "view not found"), "application/json", ApiOutcome.NotFound),
                row("404 with plain error 0", 404, failedJson(0, "Something went wrong"), "application/json", ApiOutcome.Http(404)),
                row("404 with a failed answer without a code", 404, """{"subsonic-response":{"status":"failed"}}""", "application/json", ApiOutcome.Http(404)),
                // PROTO-001: Navidrome answers HTTP 410 text/plain to the operations it will never implement
                // (navidrome-0.64.2/getVideos/unsupported-video.json): a status like any other, not remembered.
                row("410 plain text", 410, "This endpoint will not be implemented", "text/plain; charset=utf-8", ApiOutcome.Http(410)),
                row("410 empty", 410, NONE, "text/plain", ApiOutcome.Http(410)),
                row("410 html page", 410, "<html><body>Gone</body></html>", "text/html", ApiOutcome.Http(410)),
                row("410 with error 70", 410, failedJson(70, "Album not found"), "application/json", ApiOutcome.NotFound),
                row("410 with plain error 0", 410, failedJson(0, "Something went wrong"), "application/json", ApiOutcome.Http(410)),
                row("429 plain text", 429, "Too Many Requests", "text/plain", ApiOutcome.Http(429)),
                row("429 with plain error 0", 429, failedJson(0, "Too many requests"), "application/json", ApiOutcome.Http(429)),
                row("500 empty", 500, NONE, "text/plain", ApiOutcome.Http(500)),
                row("500 html", 500, "<html>Internal Server Error</html>", "text/html", ApiOutcome.Http(500)),
                row("500 with error 70", 500, failedJson(70, "Gone"), "application/json", ApiOutcome.NotFound),
                row("501 plain text", 501, "This endpoint is not implemented, but may be in future releases", "text/plain", ApiOutcome.Http(501)),
                row("501 empty", 501, NONE, "text/plain", ApiOutcome.Http(501)),
                row("501 with plain error 0", 501, failedJson(0, "x"), "application/json", ApiOutcome.Http(501)),
                row("501 with error 50", 501, failedJson(50, null), "application/json", ApiOutcome.NotAuthorized),
                row("502", 502, "<html>Bad Gateway</html>", "text/html", ApiOutcome.Http(502)),
                row("504 a server sent (no only-if-cached request)", 504, NONE, "text/plain", ApiOutcome.Http(504)),
            )

            private fun row(name: String, status: Int, body: String, type: String, expected: ApiOutcome): Array<Any?> = arrayOf(name, status, body, type, expected)
        }
    }

    /** A media answer: status, content type and the first bytes. */
    @RunWith(Parameterized::class)
    class MediaAnswers(private val name: String, private val status: Int, private val contentType: String?, private val head: ByteArray, private val expected: ApiOutcome) {
        @Test
        fun media() {
            assertEquals(name, expected, classifier.classifyMedia(status, contentType, head))
        }

        companion object {
            private val MP3 = bytesOf(0x49, 0x44, 0x33, 0x03, 0x00, 0x00, 0x00, 0x00, 0x21, 0x76, 0xFF, 0xFB, 0x90, 0x44, 0x00, 0x00)
            private val FLAC = "fLaC".toByteArray() + bytesOf(0x00, 0x00, 0x00, 0x22)
            private val JPEG = bytesOf(0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10, 0x4A, 0x46)
            private val NONE = ByteArray(0)
            private val BOM = bytesOf(0xEF, 0xBB, 0xBF)

            @JvmStatic
            @Parameterized.Parameters(name = "{0}")
            fun rows(): List<Array<Any?>> = listOf(
                row("mp3 bytes", 200, "audio/mpeg", MP3, ApiOutcome.Ok),
                row("partial content", 206, "audio/mpeg", MP3, ApiOutcome.Ok),
                row("flac bytes", 200, "audio/flac", FLAC, ApiOutcome.Ok),
                row("image bytes", 200, "image/jpeg", JPEG, ApiOutcome.Ok),
                row("audio bytes with a text/xml type: the bytes decide", 200, "text/xml", MP3, ApiOutcome.Ok),
                row("audio bytes with an application/json type", 200, "application/json", FLAC, ApiOutcome.Ok),
                row("audio bytes without a type", 200, null, MP3, ApiOutcome.Ok),
                row("audio served as octet-stream", 200, "application/octet-stream", MP3, ApiOutcome.Ok),
                row("JSON error as audio/mpeg is still an error", 200, "audio/mpeg", failedJson(70, "Song not found").toByteArray(), ApiOutcome.NotFound),
                row("JSON error as application/json", 200, "application/json", failedJson(40, "Wrong username or password").toByteArray(), ApiOutcome.WrongCredentials),
                row("XML error as text/xml", 200, "text/xml;charset=UTF-8", failedXml(70, "Song not found").toByteArray(), ApiOutcome.NotFound),
                row("XML error as audio/mpeg", 200, "audio/mpeg", failedXml(10, "Required parameter is missing.").toByteArray(), ApiOutcome.MissingParameter),
                row("XML error with a byte order mark and white space", 200, "text/xml", BOM + "\n  ".toByteArray() + failedXml(50, null).toByteArray(), ApiOutcome.NotAuthorized),
                row("error 0 not implemented in media bytes", 200, "text/xml", failedXml(0, "Not implemented").toByteArray(), ApiOutcome.ServerError(0, "Not implemented")),
                row("plain error 0 in media bytes", 200, "text/xml", failedXml(0, "type of id does not contain audio").toByteArray(), ApiOutcome.ServerError(0, "type of id does not contain audio")),
                row("failed answer without a code", 200, "text/xml", """<subsonic-response status="failed"></subsonic-response>""".toByteArray(), ApiOutcome.Malformed),
                row("empty body", 200, "audio/mpeg", NONE, ApiOutcome.Malformed),
                row("empty body without a type", 200, null, NONE, ApiOutcome.Malformed),
                row("ok answer as text/xml", 200, "text/xml", okXml().toByteArray(), ApiOutcome.Malformed),
                row("ok answer as audio/mpeg", 200, "audio/mpeg", okJson().toByteArray(), ApiOutcome.Malformed),
                row("html page as text/html", 200, "text/html", "<html><body>Disabled</body></html>".toByteArray(), ApiOutcome.Malformed),
                row("json that is not a Subsonic answer as application/json", 200, "application/json", """{"hello":"world"}""".toByteArray(), ApiOutcome.Malformed),
                row("404 empty (the item is gone)", 404, null, NONE, ApiOutcome.Http(404)),
                row("404 with text", 404, "text/plain", "not found".toByteArray(), ApiOutcome.Http(404)),
                row("404 with error 70", 404, "text/xml", failedXml(70, "Song not found").toByteArray(), ApiOutcome.NotFound),
                row("400 empty (LMS refuses a request)", 400, null, NONE, ApiOutcome.Http(400)),
                row("401 empty", 401, null, NONE, ApiOutcome.Http(401)),
                row("416 empty", 416, null, NONE, ApiOutcome.Http(416)),
                row("429 with plain error 0", 429, "application/json", failedJson(0, "busy").toByteArray(), ApiOutcome.Http(429)),
                row("500 html", 500, "text/html", "<html>oops</html>".toByteArray(), ApiOutcome.Http(500)),
                row("501", 501, "text/plain", "This endpoint is not implemented".toByteArray(), ApiOutcome.Http(501)),
                // A 410 on a media request is a gone item.
                row("410 plain text (the item is gone)", 410, "text/plain", "This endpoint will not be implemented".toByteArray(), ApiOutcome.Http(410)),
                row("410 empty", 410, null, NONE, ApiOutcome.Http(410)),
            )

            private fun row(name: String, status: Int, type: String?, head: ByteArray, expected: ApiOutcome): Array<Any?> = arrayOf(name, status, type, head, expected)
        }
    }

    /**
     * The wordings in which servers say they lack an operation are plain errors: error 0 is "something went wrong",
     * whatever it says, and Gonic's "view not found" is error 70. No message changes the outcome.
     */
    @RunWith(Parameterized::class)
    class ErrorWordings(private val name: String, private val code: Int, private val message: String, private val expected: ApiOutcome) {
        @Test
        fun apiAnswer() {
            assertEquals(name, expected, classifier.classify(success(failedJson(code, message))))
        }

        @Test
        fun sameShapeInXmlBytes() {
            assertEquals(name, expected, classifier.classifyMedia(200, "text/xml", failedXml(code, message).toByteArray()))
        }

        companion object {
            @JvmStatic
            @Parameterized.Parameters(name = "{0}")
            fun rows(): List<Array<Any?>> = listOf(
                row("LMS Not implemented", 0, "Not implemented"),
                row("LMS Unknown API method", 0, "Unknown API method"),
                row("Nextcloud Music Requested action", 0, "Requested action deletePodcastEpisode is not supported"),
                row("Ampache Error creating response.", 0, "Error creating response."),
                arrayOf("Gonic view not found", 70, "view not found", ApiOutcome.NotFound),
                arrayOf("Not implemented under another code", 50, "Not implemented", ApiOutcome.NotAuthorized),
            )

            private fun row(name: String, code: Int, message: String): Array<Any?> =
                arrayOf(name, code, message, ApiOutcome.ServerError(code, message))
        }
    }

    class Transport {
        @Test
        fun requestsWithoutAnAnswerAreNetworkFailures() {
            val failures = listOf(
                SocketTimeoutException("timeout"),
                SocketTimeoutException("connect timed out"),
                InterruptedIOException("timeout"),
                ConnectException("Failed to connect"),
                UnknownHostException("host"),
                SSLHandshakeException("Trust anchor not found"),
                EOFException("unexpected end of stream"),
                IOException("I/O error"),
                IOException("wrapper", SocketTimeoutException("read timed out")),
            )
            for (failure in failures) {
                val outcome = classifier.classify(failure)
                assertTrue("$failure gave $outcome", outcome is ApiOutcome.Network)
                assertSame(failure, (outcome as ApiOutcome.Network).cause)
            }
        }

        @Test
        fun anAnswerThatCannotBeReadIsMalformed() {
            assertEquals(ApiOutcome.Malformed, classifier.classify(JsonSyntaxException("Expected BEGIN_OBJECT but was STRING")))
            assertEquals(ApiOutcome.Malformed, classifier.classify(MalformedJsonException("Use JsonReader.setLenient(true)")))
            assertEquals(ApiOutcome.Malformed, classifier.classify(IllegalStateException("no wrapper")))
            assertEquals(ApiOutcome.Malformed, classifier.classify(NullPointerException()))
        }

        @Test
        fun cancellationAndErrorsAreNotAnswers() {
            try {
                classifier.classify(CancellationException("scope cancelled"))
                fail("a cancellation must be rethrown")
            } catch (expected: CancellationException) {
                assertEquals("scope cancelled", expected.message)
            }
            try {
                classifier.classify(AssertionError("broken"))
                fail("an Error must be rethrown")
            } catch (expected: AssertionError) {
                assertEquals("broken", expected.message)
            }
        }

        @Test
        fun theNetworkOutcomeDoesNotPutTheCauseMessageInItsText() {
            val secret = "http://music.example.org/rest/ping?u=alice&t=deadbeef&s=salt"
            val text = classifier.classify(IOException(secret)).toString()
            assertEquals("Network(IOException)", text)
            assertFalse(text.contains("alice") || text.contains("deadbeef") || text.contains("example"))
        }
    }

    class Offline {
        @Test
        fun theSyntheticOfflineAnswerIsCacheOnly() {
            assertEquals(ApiOutcome.CacheOnly, classifier.classify(offlineMiss()))
        }

        @Test
        fun theSignalIsTheStructureNotTheMessage() {
            assertEquals(ApiOutcome.CacheOnly, classifier.classify(offlineMiss(message = "something else entirely")))
            assertEquals(ApiOutcome.CacheOnly, classifier.classify(offlineMiss(message = "")))
        }

        @Test
        fun aGatewayTimeoutTheServerSentIsHttp() {
            // It went through the network: it has a network response.
            val sent = okhttp3.Response.Builder().request(request()).protocol(Protocol.HTTP_1_1).code(504).message("Gateway Timeout").body(NO_BODY).build()
            assertEquals(ApiOutcome.Http(504), classifier.classify(Response.error(NO_BODY, offlineMiss(network = sent).raw())))
            assertFalse(ApiOutcomeClassifier.isOfflineCacheMiss(offlineMiss(network = sent).raw()))
        }

        @Test
        fun aGatewayTimeoutWithoutAnOnlyIfCachedRequestIsHttp() {
            assertEquals(ApiOutcome.Http(504), classifier.classify(offlineMiss(onlyIfCached = false)))
            assertEquals(ApiOutcome.Http(504), classifier.classify(Response.error(504, NO_BODY)))
        }

        @Test
        fun aCachedSuccessIsClassifiedByItsBody() {
            val cached = okhttp3.Response.Builder().request(request(onlyIfCached = true)).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(NO_BODY).build()
            val raw = okhttp3.Response.Builder().request(request(onlyIfCached = true)).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(NO_BODY).cacheResponse(cached).build()
            assertEquals(ApiOutcome.Ok, classifier.classify(Response.success(decode(okJson()), raw)))
        }

        private fun offlineMiss(
            message: String = "Unsatisfiable Request (only-if-cached)",
            onlyIfCached: Boolean = true,
            network: okhttp3.Response? = null,
        ): Response<ApiResponse> {
            val raw = okhttp3.Response.Builder()
                .request(request(onlyIfCached))
                .protocol(Protocol.HTTP_1_1)
                .code(504)
                .message(message)
                .body(NO_BODY)
                .sentRequestAtMillis(-1L)
                .receivedResponseAtMillis(System.currentTimeMillis())
                .apply { if (network != null) networkResponse(network) }
                .build()
            return Response.error(NO_BODY, raw)
        }
    }

    class AnswersFromTheApi {
        @Test
        fun anOkAnswerIsOk() {
            assertEquals(ApiOutcome.Ok, classifier.classify(success(okJson())))
        }

        @Test
        fun anOkAnswerIsOkWhateverItCarries() {
            // Whether the wrapper holds what the caller wanted is the caller's rule (library sync: an empty result).
            assertEquals(ApiOutcome.Ok, classifier.classify(success("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")))
            assertEquals(ApiOutcome.Ok, classifier.classify(success("""{"subsonic-response":{"status":"ok","albumList2":{}}}""")))
        }

        @Test
        fun noBodyOrNoWrapperIsMalformed() {
            assertEquals(ApiOutcome.Malformed, classifier.classify(Response.success<ApiResponse>(null)))
            // A body without the wrapper keeps ApiResponse's default: a failed answer with no error.
            assertEquals(ApiOutcome.Malformed, classifier.classify(success("{}")))
            assertEquals(ApiOutcome.Malformed, classifier.classify(success("""{"subsonic-response":null}""")))
        }

        @Test
        fun aStatusThatIsNeitherOkNorFailedIsMalformed() {
            assertEquals(ApiOutcome.Malformed, classifier.classify(success("""{"subsonic-response":{"status":"pending"}}""")))
            assertEquals(ApiOutcome.Malformed, classifier.classify(success("""{"subsonic-response":{"version":"1.16.1"}}""")))
        }

        @Test
        fun aFailedAnswerWithoutACodeIsMalformed() {
            assertEquals(ApiOutcome.Malformed, classifier.classify(success("""{"subsonic-response":{"status":"failed"}}""")))
            assertEquals(ApiOutcome.Malformed, classifier.classify(success("""{"subsonic-response":{"status":"failed","error":{"message":"x"}}}""")))
        }

        @Test
        fun theErrorBodyIsStillReadableAfterwards() {
            val response = Response.error<ApiResponse>(404, failedJson(70, "Album not found").toResponseBody("application/json".toMediaType()))
            assertEquals(ApiOutcome.NotFound, classifier.classify(response))
            assertEquals(failedJson(70, "Album not found"), response.errorBody()!!.string())
        }

        @Test
        fun anErrorBodyIsOnlyReadFromItsStart() {
            val long = failedJson(70, "x".repeat(10_000))
            // The message is cut by the read limit, so the envelope has no readable error: the status decides.
            val response = Response.error<ApiResponse>(404, long.toResponseBody("application/json".toMediaType()))
            assertEquals(ApiOutcome.Http(404), classifier.classify(response))
        }

        @Test
        fun anXmlBodyTheJsonConverterCannotReadIsMalformed() {
            val failure = convertFailure("""<?xml version="1.0"?><subsonic-response status="ok" version="1.16.1"/>""")
            // MalformedJsonException is an IOException: it must not be taken for a network failure.
            assertTrue("the converter should fail on XML", failure is MalformedJsonException)
            assertEquals(ApiOutcome.Malformed, classifier.classify(failure!!))
        }

        @Test
        fun anEmptyBodyTheJsonConverterCannotReadIsOneOutcome() {
            // Retrofit's Gson converter has no document to read and throws an EOFException, which
            // is an IOException like a connection cut in the middle of the body: Network (retryable).
            // The classifier cannot tell them apart without reading the exception's text. A 204,
            // which Retrofit gives a null body, is Malformed (noBodyOrNoWrapperIsMalformed).
            val failure = convertFailure("")
            assertTrue("the converter should fail on an empty body", failure is EOFException)
            assertTrue(classifier.classify(failure!!) is ApiOutcome.Network)
        }

        @Test
        fun forSubsonicErrorWithoutACodeIsMalformed() {
            assertEquals(ApiOutcome.Malformed, classifier.forSubsonicError(null, "x"))
        }
    }

}

// Helpers shared by the nested classes. Top level, not a companion: Enclosed runs every nested class, and a companion has no tests.
private val classifier = ApiOutcomeClassifier.DEFAULT
private val NO_BODY = "".toResponseBody(null)

private val converter = Retrofit.Builder()
    .baseUrl("http://localhost/")
    .addConverterFactory(GsonConverterFactory.create())
    .build()
    .responseBodyConverter<ApiResponse>(ApiResponse::class.java, emptyArray())

private fun request(onlyIfCached: Boolean = false): Request = Request.Builder()
    .url("http://localhost/rest/ping")
    .apply { if (onlyIfCached) header("Cache-Control", "public, only-if-cached, max-stale=2592000") }
    .build()

private fun decode(json: String): ApiResponse = converter.convert(json.toResponseBody("application/json".toMediaType()))!!

private fun convertFailure(body: String): Throwable? = try {
    converter.convert(body.toResponseBody("application/json".toMediaType()))
    null
} catch (e: Exception) {
    e
}

private fun success(json: String): Response<ApiResponse> = Response.success(decode(json))

private fun okJson() = """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"test"}}"""

private fun okXml() = """<?xml version="1.0" encoding="UTF-8"?><subsonic-response xmlns="http://subsonic.org/restapi" status="ok" version="1.16.1"/>"""

private fun failedJson(code: Int?, message: String?): String {
    val fields = listOfNotNull(code?.let { "\"code\":$it" }, message?.let { "\"message\":\"$it\"" })
    return """{"subsonic-response":{"status":"failed","version":"1.16.1","type":"test","error":{${fields.joinToString(",")}}}}"""
}

private fun failedXml(code: Int?, message: String?): String {
    val attributes = listOfNotNull(code?.let { "code=\"$it\"" }, message?.let { "message=\"$it\"" })
    return """<?xml version="1.0" encoding="UTF-8"?><subsonic-response xmlns="http://subsonic.org/restapi" status="failed" version="1.16.1"><error ${attributes.joinToString(" ")}/></subsonic-response>"""
}

private fun bytesOf(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }
