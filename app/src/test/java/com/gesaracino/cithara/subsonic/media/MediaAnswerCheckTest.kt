package com.gesaracino.cithara.subsonic.media

import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.PushbackInputStream

/**
 * MEDIA-004 (F-03, SUB-ERR-002, SUB-ERR-004): the pure check that the cover fetcher, the cover
 * content provider and folder downloads share with the playback guard. Real images and audio are
 * never refused; a Subsonic error, text and nothing at all are, whatever the content type says.
 */
class MediaAnswerCheckTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun realMediaIsNotRefused() {
        assertNull(MediaAnswerCheck.refusalOf("image/png", IMAGE))
        assertNull(MediaAnswerCheck.refusalOf("audio/mpeg", AUDIO))
        // The bytes decide, not the header: audio served with a text type still plays.
        assertNull(MediaAnswerCheck.refusalOf("text/xml", AUDIO))
        assertNull(MediaAnswerCheck.refusalOf(null, AUDIO))
    }

    @Test
    fun aSubsonicErrorIsRefusedUnderEveryContentType() {
        for (type in listOf("image/jpeg", "audio/mpeg", "text/xml;charset=UTF-8", "application/json", null)) {
            for (body in listOf(ERROR_XML, ERROR_JSON)) {
                val refusal = MediaAnswerCheck.refusalOf(type, body.toByteArray())
                assertNotNull("$type: $body", refusal)
                assertEquals(70, refusal!!.subsonicCode)
                assertTrue(refusal.outcome is ApiOutcome.NotFound)
                assertEquals("Subsonic error 70", refusal.message)
            }
        }
    }

    @Test
    fun anEmptyAnswerAndTextAreRefused() {
        val empty = MediaAnswerCheck.refusalOf("image/jpeg", ByteArray(0))
        assertNotNull(empty)
        assertTrue(empty!!.empty)
        assertNull(empty.subsonicCode)

        val page = MediaAnswerCheck.refusalOf("text/html", "<html><body>Not here</body></html>".toByteArray())
        assertNotNull(page)
        assertFalse(page!!.empty)
    }

    @Test
    fun aRefusalThatWillNotChangeIsFinal_aPassingFaultIsNot() {
        // 70 missing, 50 not authorised, 40 wrong credentials: asking again changes nothing.
        assertTrue(MediaAnswerCheck.refusalOf("audio/mpeg", ERROR_XML.toByteArray())!!.isFinal)
        assertTrue(MediaAnswerCheck.refusalOf("audio/mpeg", errorXml(50).toByteArray())!!.isFinal)
        assertTrue(MediaAnswerCheck.refusalOf("audio/mpeg", errorXml(40).toByteArray())!!.isFinal)
        // A generic server error (0), an empty answer and text may pass.
        assertFalse(MediaAnswerCheck.refusalOf("audio/mpeg", errorXml(0).toByteArray())!!.isFinal)
        assertFalse(MediaAnswerCheck.refusalOf("audio/mpeg", ByteArray(0))!!.isFinal)
        assertFalse(MediaAnswerCheck.refusalOf("text/html", "<p>busy</p>".toByteArray())!!.isFinal)
    }

    /** The words of an error 0 never make it final: a server can use them for a passing fault too. */
    @Test
    fun anError0ThatSaysNotImplementedIsNotFinal() {
        val worded = """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"Not implemented"}}}"""

        assertFalse(MediaAnswerCheck.refusalOf("audio/mpeg", worded.toByteArray())!!.isFinal)
    }

    @Test
    fun theMessageCarriesNoAddressAndNoCredential() {
        val message = MediaAnswerCheck.refusalOf("text/html", "<p>http://host/rest/stream?u=a&p=secret</p>".toByteArray())!!.message
        assertEquals("The server sent text instead of media", message)
    }

    @Test
    fun theStreamVersionPushesTheFirstBytesBack() {
        val big = ByteArray(5000) { (it * 7 + 1).toByte() }
        val stream = PushbackInputStream(ByteArrayInputStream(big), MediaAnswerCheck.HEAD_SIZE)

        assertNull(MediaAnswerCheck.refusalOf("audio/mpeg", stream))

        assertArrayEquals("the answer is read from its start, byte for byte", big, stream.readBytes())
    }

    @Test
    fun theStreamVersionRefusesAnErrorAndHandlesAShortAnswer() {
        val error = PushbackInputStream(ByteArrayInputStream(ERROR_XML.toByteArray()), MediaAnswerCheck.HEAD_SIZE)
        assertEquals(70, MediaAnswerCheck.refusalOf("audio/mpeg", error)!!.subsonicCode)

        val empty = PushbackInputStream(ByteArrayInputStream(ByteArray(0)), MediaAnswerCheck.HEAD_SIZE)
        assertTrue(MediaAnswerCheck.refusalOf("audio/mpeg", empty)!!.empty)

        val tiny = byteArrayOf(0x49, 0x44, 0x33)
        val short = PushbackInputStream(ByteArrayInputStream(tiny), MediaAnswerCheck.HEAD_SIZE)
        assertNull(MediaAnswerCheck.refusalOf("audio/mpeg", short))
        assertArrayEquals(tiny, short.readBytes())
    }

    @Test
    fun theFileVersionRefusesAnErrorStoredAsAnImage() {
        val image = temporaryFolder.newFile("image").apply { writeBytes(IMAGE) }
        val error = temporaryFolder.newFile("error").apply { writeText(ERROR_JSON) }
        val empty = temporaryFolder.newFile("empty")

        assertNull(MediaAnswerCheck.refusalOf(image))
        assertEquals(70, MediaAnswerCheck.refusalOf(error)!!.subsonicCode)
        assertTrue(MediaAnswerCheck.refusalOf(empty)!!.empty)
    }

    @Test
    fun onlyTheStartOfALongAnswerIsLookedAt() {
        // An error after more than HEAD_SIZE bytes of audio-like data is not looked for: only the start decides.
        val body = ByteArray(MediaAnswerCheck.HEAD_SIZE) { 0x10 } + ERROR_XML.toByteArray()
        assertNull(MediaAnswerCheck.refusalOf("audio/mpeg", body))
    }

    private fun errorXml(code: Int) =
        "<?xml version=\"1.0\"?><subsonic-response xmlns=\"http://subsonic.org/restapi\" status=\"failed\" version=\"1.16.1\">" +
            "<error code=\"$code\" message=\"No.\"/></subsonic-response>"

    private companion object {
        const val ERROR_XML = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<subsonic-response xmlns=\"http://subsonic.org/restapi\" status=\"failed\" version=\"1.16.1\">" +
            "<error code=\"70\" message=\"The requested data was not found.\"/></subsonic-response>"

        const val ERROR_JSON = "{\"subsonic-response\":{\"status\":\"failed\",\"version\":\"1.16.1\"," +
            "\"error\":{\"code\":70,\"message\":\"The requested data was not found.\"}}}"

        val AUDIO = ByteArray(4096) { (it * 31 + 7).toByte() }
        val IMAGE = ByteArray(2048) { if (it < 8) byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)[it] else (it * 17 + 3).toByte() }
    }
}
