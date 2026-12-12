package com.gesaracino.cithara.diagnostics

import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.ConnectException

/**
 * What the library and cover requests leave in the server log. A fake "server" interceptor answers
 * at the end of a real OkHttp chain, so nothing goes on the network.
 */
class ServerLogInterceptorTest {
    private class Sink(var recording: Boolean = true, val ours: Boolean = true) : ServerEventSink {
        val recorded = mutableListOf<Pair<String, String>>()
        override fun isRecording() = recording
        override fun addressLabel(url: String) = if (ours) "remote" else null
        override fun record(url: String, address: String, result: String, tookMs: Long) {
            recorded += address to result
        }
    }

    private val url = "http://music.example.org/rest/getAlbum.view?id=1&u=alice&t=token&s=salt&f=json"

    private fun answer(code: Int, body: String, type: String = "application/json", fromNetwork: Boolean = true) = Interceptor { chain ->
        val request = chain.request()
        val builder = Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message(reason(code))
            .body(body.toResponseBody(type.toMediaType()))
        if (fromNetwork) {
            builder.networkResponse(Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message(reason(code)).build())
        }
        builder.build()
    }

    private fun reason(code: Int) = when (code) {
        200 -> "OK"; 502 -> "Bad Gateway"; 504 -> "Unsatisfiable Request (only-if-cached)"; else -> ""
    }

    private fun call(sink: Sink, server: Interceptor): Response =
        OkHttpClient.Builder().addInterceptor(ServerLogInterceptor(sink)).addInterceptor(server).build()
            .newCall(Request.Builder().url(url).build()).execute()

    @Test
    fun anErrorStatusIsRecordedAndTheAnswerPassesUntouched() {
        val sink = Sink()
        val response = call(sink, answer(502, "<html>bad gateway</html>", "text/html"))
        assertEquals(listOf("remote" to "HTTP 502 Bad Gateway"), sink.recorded)
        assertEquals("<html>bad gateway</html>", response.body.string())
    }

    @Test
    fun aFailedSubsonicAnswerIsRecordedAndTheCallerStillReadsItWhole() {
        val sink = Sink()
        val body = """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":70,"message":"Album not found"}}}"""
        val response = call(sink, answer(200, body))
        assertEquals(listOf("remote" to "Subsonic error 70: Album not found"), sink.recorded)
        assertEquals(body, response.body.string())
    }

    @Test
    fun aGoodAnswerLeavesNothing() {
        val sink = Sink()
        call(sink, answer(200, """{"subsonic-response":{"status":"ok"}}"""))
        call(sink, answer(200, "binary", "image/jpeg"))
        assertTrue(sink.recorded.isEmpty())
    }

    @Test
    fun noAnswerIsRecordedAndTheFailureReachesTheCaller() {
        val sink = Sink()
        try {
            call(sink, Interceptor { throw ConnectException("Failed to connect: ECONNREFUSED") })
            fail("the failure must reach the caller")
        } catch (e: ConnectException) {
            // expected
        }
        assertEquals(listOf("remote" to "No answer: connection refused"), sink.recorded)
    }

    @Test
    fun aCancelledCallLeavesNothing() {
        val sink = Sink()
        try {
            call(sink, Interceptor { chain ->
                chain.call().cancel()
                throw IOException("Canceled")
            })
        } catch (e: IOException) {
            // expected
        }
        assertTrue(sink.recorded.isEmpty())
    }

    @Test
    fun anAnswerFromTheCacheIsNotTheServers() {
        // The offline interceptor's only-if-cached miss comes back as a 504 without a network response.
        val sink = Sink()
        call(sink, answer(504, "", fromNetwork = false))
        assertTrue(sink.recorded.isEmpty())
    }

    @Test
    fun anotherHostOrALogThatIsOffLeavesNothing() {
        val off = Sink(recording = false)
        call(off, answer(502, "x", "text/plain"))
        assertTrue(off.recorded.isEmpty())

        val elsewhere = Sink(ours = false)
        call(elsewhere, answer(502, "x", "text/plain"))
        assertTrue(elsewhere.recorded.isEmpty())
    }
}
