package com.gesaracino.cithara.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

/** The short texts of the server log, and that they never carry an address or a token. */
class ServerErrorsTest {
    @Test
    fun anErrorStatusIsNamed() {
        assertEquals("HTTP 502 Bad Gateway", ServerErrors.forHttpStatus(502, "Bad Gateway"))
        assertEquals("HTTP 404 Not Found", ServerErrors.forHttpStatus(404, ""))
        assertEquals("HTTP 401 Unauthorized", ServerErrors.forHttpStatus(401, null))
        assertEquals("HTTP 599", ServerErrors.forHttpStatus(599, null))
        assertNull(ServerErrors.forHttpStatus(200, "OK"))
        assertNull(ServerErrors.forHttpStatus(304, "Not Modified"))
    }

    @Test
    fun aRequestWithoutAnswerSaysWhatKind() {
        assertEquals("No answer: connection timed out", ServerErrors.noAnswer(SocketTimeoutException("failed to connect to /192.0.2.54 (port 4533) after 20000ms")))
        assertEquals("No answer: timed out", ServerErrors.noAnswer(SocketTimeoutException("Read timed out")))
        assertEquals("No answer: timed out", ServerErrors.noAnswer(InterruptedIOException("timeout")))
        assertEquals("No answer: unknown host", ServerErrors.noAnswer(UnknownHostException("Unable to resolve host \"music.example.org\"")))
        assertEquals("No answer: connection refused", ServerErrors.noAnswer(ConnectException("Failed to connect to /10.0.2.2:4533").apply { initCause(IOException("ECONNREFUSED (Connection refused)")) }))
        assertEquals("No answer: no route to host", ServerErrors.noAnswer(ConnectException("failed: EHOSTUNREACH (No route to host)")))
        assertEquals("No answer: could not connect", ServerErrors.noAnswer(ConnectException("Failed to connect")))
        assertEquals("No answer: secure connection failed (certificate or TLS)", ServerErrors.noAnswer(SSLHandshakeException("Trust anchor for certification path not found.")))
        assertEquals("No answer: connection lost", ServerErrors.noAnswer(SocketException("Connection reset")))
    }

    @Test
    fun aWrappedFailureIsFollowedToItsCause() {
        val wrapped = IOException("Media3 wrapper", SocketTimeoutException("connect timed out"))
        assertEquals("No answer: connection timed out", ServerErrors.noAnswer(wrapped))
    }

    @Test
    fun aCancelledRequestIsNotTheServersFault() {
        assertNull(ServerErrors.noAnswer(IOException("Canceled")))
        assertNull(ServerErrors.noAnswer(InterruptedIOException()))
        assertNull(ServerErrors.noAnswer(IOException("load cancelled", InterruptedIOException())))
    }

    @Test
    fun noTextKeepsTheExceptionsMessage() {
        // The messages carry the address and could carry the token: only the kind is kept.
        val secret = "http://music.example.org/rest/ping?u=alice&t=deadbeef&s=salt"
        for (e in listOf(IOException(secret), SocketException(secret), ConnectException(secret), UnknownHostException(secret), SocketTimeoutException(secret))) {
            val text = ServerErrors.noAnswer(e).orEmpty()
            assertFalse(text, text.contains("example") || text.contains("alice") || text.contains("deadbeef"))
        }
    }

    @Test
    fun aFailedSubsonicAnswerInJsonGivesCodeAndMessage() {
        val body = """{"subsonic-response":{"status":"failed","version":"1.16.1","type":"navidrome","serverVersion":"0.64.2","openSubsonic":true,"error":{"code":70,"message":"Album not found"}}}"""
        assertEquals("Subsonic error 70: Album not found", ServerErrors.subsonicFailure(body))
        val escaped = """{"subsonic-response":{"status":"failed","error":{"message":"Wrong \"user\" or password","code":40}}}"""
        assertEquals("Subsonic error 40: Wrong \"user\" or password", ServerErrors.subsonicFailure(escaped))
    }

    @Test
    fun aFailedSubsonicAnswerInXmlGivesCodeAndMessage() {
        val body = """<?xml version="1.0" encoding="UTF-8"?><subsonic-response xmlns="http://subsonic.org/restapi" status="failed" version="1.16.1"><error code="10" message="Required parameter &quot;id&quot; is missing"/></subsonic-response>"""
        assertEquals("Subsonic error 10: Required parameter \"id\" is missing", ServerErrors.subsonicFailure(body))
    }

    @Test
    fun aSuccessfulOrUnreadableAnswerIsNoError() {
        assertNull(ServerErrors.subsonicFailure("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""))
        assertNull(ServerErrors.subsonicFailure("<html>502 Bad Gateway</html>"))
        assertNull(ServerErrors.subsonicFailure(""))
        assertEquals("Subsonic error", ServerErrors.subsonicFailure("""{"subsonic-response":{"status":"failed""""))
    }

    @Test
    fun aFailedAnswerIsReadAsDataWithTheCodeAndMessageAsTheServerWroteThem() {
        val json = """{"subsonic-response":{"status":"failed","error":{"code":70,"message":"Wrong \"id\""}}}"""
        assertEquals(ServerErrors.Failure("70", "Wrong \"id\""), ServerErrors.parseFailure(json))
        assertEquals(70, ServerErrors.parseFailure(json)!!.code)

        val xml = """<subsonic-response status="failed"><error code="0" message="Not implemented"/></subsonic-response>"""
        assertEquals(ServerErrors.Failure("0", "Not implemented"), ServerErrors.parseFailure(xml))

        val long = """{"subsonic-response":{"status":"failed","error":{"code":0,"message":"${"x".repeat(500)}"}}}"""
        assertEquals(500, ServerErrors.parseFailure(long)!!.message!!.length) // the log text cuts it, the data does not
    }

    @Test
    fun aFailedAnswerWithoutAReadableErrorHasNoCodeAndNoMessage() {
        val none = ServerErrors.Failure(null, null)
        assertEquals(none, ServerErrors.parseFailure("""{"subsonic-response":{"status":"failed""""))
        assertEquals(none, ServerErrors.parseFailure("""<subsonic-response status="failed"></subsonic-response>"""))
        assertNull(none.code)
        assertNull(ServerErrors.Failure("99999999999", "x").code) // not an Int, still kept as text
        assertEquals("Subsonic error 99999999999: x", ServerErrors.subsonicFailure("""{"subsonic-response":{"status":"failed","error":{"code":99999999999,"message":"x"}}}"""))
    }

    @Test
    fun aSuccessfulOrOtherAnswerHasNoFailure() {
        assertNull(ServerErrors.parseFailure("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""))
        assertNull(ServerErrors.parseFailure("<html>502 Bad Gateway</html>"))
        assertNull(ServerErrors.parseFailure(""))
        assertNull(ServerErrors.parseFailure(null))
    }

    @Test
    fun aLongMessageIsCut() {
        val body = """{"subsonic-response":{"status":"failed","error":{"code":0,"message":"${"x".repeat(500)}"}}}"""
        assertEquals("Subsonic error 0: ".length + 200, ServerErrors.subsonicFailure(body)!!.length)
    }

    @Test
    fun requestNamesComeFromThePath() {
        assertEquals("getAlbum", ServerErrors.requestName("/rest/getAlbum.view"))
        assertEquals("stream", ServerErrors.requestName("/navidrome/rest/stream"))
        assertEquals("ping", ServerErrors.requestName("/rest/ping/"))
        assertEquals("-", ServerErrors.requestName(null))
    }

    @Test
    fun onlyJsonAndXmlAnswersAreLookedInto() {
        assertTrue(ServerErrors.isTextAnswer("application/json; charset=utf-8"))
        assertTrue(ServerErrors.isTextAnswer("text/xml"))
        assertFalse(ServerErrors.isTextAnswer("audio/flac"))
        assertFalse(ServerErrors.isTextAnswer("image/jpeg"))
        assertFalse(ServerErrors.isTextAnswer(null))
    }
}
