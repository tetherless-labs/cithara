package com.gesaracino.cithara.subsonic.media

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.ui.playback.PlaybackStatus
import com.gesaracino.cithara.ui.playback.PlaybackStatusTracker
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.PlaybackFailure
import com.gesaracino.cithara.util.PlaybackFailureReason
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.InetAddress

/**
 * MEDIA-003 (F-03, SUB-ERR-002, SUB-ERR-004, SUB-REQ-004): the guard on the HTTP data source of
 * playback and downloads turns a Subsonic error sent in place of audio into a failed open, and lets
 * real audio through byte for byte. The chain behind the player, the streaming cache and the in-app
 * downloads is covered by `MediaErrorAnswerTest`; this class covers the guard itself on a fake
 * upstream, the messages the screens read, and that internet radio is outside it.
 */
@OptIn(ExperimentalOkHttpApi::class, UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class MediaResponseGuardTest {

    // A request line is never printed: the spec's address is a placeholder, never an address of a server.
    private val spec: DataSpec = DataSpec.Builder().setUri(Uri.parse("http://localhost/guard-test")).build()

    private val radioServer = MockWebServer()

    @After
    fun tearDown() {
        runCatching { radioServer.shutdown() }
    }

    /** A data source over [body] that counts what was read from it and what was closed. */
    private class FakeUpstream(
        private val body: ByteArray,
        private val contentType: String?,
        private val maxChunk: Int = Int.MAX_VALUE,
        private val knownLength: Boolean = true,
    ) : DataSource {
        var consumed = 0
            private set
        var opens = 0
            private set
        var closes = 0
            private set
        var readsAfterEnd = 0
            private set

        override fun open(dataSpec: DataSpec): Long {
            opens++
            consumed = 0
            return if (knownLength) body.size.toLong() else C.LENGTH_UNSET.toLong()
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (consumed >= body.size) {
                readsAfterEnd++
                return C.RESULT_END_OF_INPUT
            }
            val count = minOf(length, body.size - consumed, maxChunk)
            System.arraycopy(body, consumed, buffer, offset, count)
            consumed += count
            return count
        }

        override fun addTransferListener(transferListener: TransferListener) {}

        override fun getUri(): Uri? = null

        override fun getResponseHeaders(): Map<String, List<String>> =
            if (contentType == null) emptyMap() else mapOf("content-type" to listOf(contentType))

        override fun close() {
            closes++
        }
    }

    /** Opens, then reads to the end in reads of [readSize]: what the player's loader does. */
    private fun readAll(guard: MediaResponseGuard, readSize: Int = 1000): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(readSize)
        while (true) {
            val read = guard.read(buffer, 0, buffer.size)
            if (read == C.RESULT_END_OF_INPUT) break
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun refused(body: String, contentType: String?): MediaAnswerException {
        val upstream = FakeUpstream(body.toByteArray(), contentType)
        val guard = MediaResponseGuard(upstream)
        val thrown = assertThrows(MediaAnswerException::class.java) { guard.open(spec) }
        assertTrue("the connection is released by the guard: nothing above closes a source whose open failed", upstream.closes >= 1)
        assertTrue("at most the first ${MediaResponseGuard.HEAD_SIZE} bytes are read", upstream.consumed <= MediaResponseGuard.HEAD_SIZE)
        return thrown
    }

    // --- an error answer is refused ---

    @Test
    fun xmlErrorWithTextXml_isRefusedAsNotFound() {
        val thrown = refused(errorXml(70, "The requested data was not found."), "text/xml;charset=UTF-8")
        assertEquals(ApiOutcome.NotFound, thrown.outcome)
        assertEquals(70, thrown.subsonicCode)
        assertEquals(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, thrown.reason)
    }

    @Test
    fun xmlErrorWithAnAudioType_isRefusedAsNotFound() {
        val thrown = refused(errorXml(70, "Song not found"), "audio/mpeg")
        assertEquals(ApiOutcome.NotFound, thrown.outcome)
        assertEquals(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND, thrown.reason)
    }

    @Test
    fun jsonErrorWithAnAudioType_isRefusedAsNotFound() {
        val thrown = refused(errorJson(70, "Song not found"), "audio/mpeg")
        assertEquals(ApiOutcome.NotFound, thrown.outcome)
        assertEquals(70, thrown.subsonicCode)
    }

    @Test
    fun jsonErrorWithoutAContentType_isRefused() {
        val thrown = refused(errorJson(70, "Song not found"), null)
        assertEquals(ApiOutcome.NotFound, thrown.outcome)
    }

    @Test
    fun anErrorAnswerWithPaddingAndAByteOrderMark_isRefused() {
        val body = "﻿\n  " + errorXml(70, "x")
        assertEquals(ApiOutcome.NotFound, refused(body, "audio/mpeg").outcome)
    }

    @Test
    fun anEmptyAnswer_isRefusedAsMalformedAndMayBeRetried() {
        // Ampache answers an unknown id with HTTP 200 and no body.
        val thrown = refused("", "audio/mpeg")
        assertEquals(ApiOutcome.Malformed, thrown.outcome)
        assertNull(thrown.subsonicCode)
        assertEquals(PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE, thrown.reason)
        assertNull("a passing fault is retried by the player's load policy", thrown.cause)
    }

    @Test
    fun anEmptyAnswerOfUnknownLength_isRefused() {
        val upstream = FakeUpstream(ByteArray(0), "audio/mpeg", knownLength = false)
        assertEquals(ApiOutcome.Malformed, assertThrows(MediaAnswerException::class.java) { MediaResponseGuard(upstream).open(spec) }.outcome)
    }

    @Test
    fun anHtmlPageWithATextType_isRefusedAsMalformed() {
        val thrown = refused("<html><body>Bad gateway</body></html>", "text/html")
        assertEquals(ApiOutcome.Malformed, thrown.outcome)
        assertNull(thrown.subsonicCode)
        assertEquals(PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE, thrown.reason)
    }

    @Test
    fun aFailedAnswerWithoutACode_isRefusedAsMalformed() {
        val thrown = refused("<subsonic-response status=\"failed\" version=\"1.16.1\"></subsonic-response>", "text/xml")
        assertEquals(ApiOutcome.Malformed, thrown.outcome)
        assertNull(thrown.subsonicCode)
    }

    // --- the code and the message the screens read ---

    @Test
    fun theErrorCodeOfThePlayer_followsTheKindOfRefusal() {
        val notAllowed = refused(errorXml(50, "Not allowed"), "audio/mpeg")
        assertEquals(ApiOutcome.NotAuthorized, notAllowed.outcome)
        assertEquals(PlaybackException.ERROR_CODE_IO_NO_PERMISSION, notAllowed.reason)

        for (code in 40..44) {
            val thrown = refused(errorXml(code, "Sign-in refused"), "text/xml")
            assertEquals("error $code", PlaybackException.ERROR_CODE_IO_NO_PERMISSION, thrown.reason)
            assertEquals(code, thrown.subsonicCode)
        }

        for (code in listOf(10, 20, 30, 60, 0)) {
            val thrown = refused(errorXml(code, "Something"), "text/xml")
            assertEquals("error $code", PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE, thrown.reason)
            assertEquals(code, thrown.subsonicCode)
        }
    }

    @Test
    fun noRefusalIsANetworkError_soTheServiceNeverRetriesItAsOne() {
        val bodies = listOf(errorXml(70, "x"), errorXml(50, "x"), errorXml(40, "x"), errorXml(0, "x"), "", "<html></html>")
        for (body in bodies) {
            val thrown = refused(body, "text/xml")
            assertFalse("code ${thrown.reason}", PlaybackFailure.isRecoverable(thrown.reason))
        }
    }

    @Test
    fun aSongThatIsGoneOrRefused_isNotRetriedByTheLoadPolicy_butAServerFaultIs() {
        // Media3 does not retry an exception with a FileNotFoundException among its causes.
        for (code in listOf(70, 50, 40, 41, 42, 43, 44, 10, 20, 30)) {
            assertTrue("error $code", refused(errorXml(code, "x"), "text/xml").cause is FileNotFoundException)
        }
        assertNull(refused(errorXml(0, "Something went wrong"), "text/xml").cause)
        assertNull(refused(errorXml(60, "Trial over"), "text/xml").cause)
    }

    @Test
    fun theMessageCarriesTheCodeAndNothingElseOfTheServer() {
        val thrown = refused(errorXml(70, "Song 123 not found in /srv/music/secret"), "text/xml")
        assertEquals("Subsonic error 70", thrown.message)
        // The only way the screens read it: the message, here as the player's source error keeps it.
        assertEquals(70, PlaybackFailure.subsonicCodeOf("Source error", thrown.message))
    }

    @Test
    fun theScreensReadTheReasonFromTheCodeInTheMessage() {
        fun reasonFor(code: Int): PlaybackFailureReason {
            val thrown = refused(errorXml(code, "x"), "text/xml")
            return PlaybackFailure.reasonOf(thrown.reason, null, deviceOnline = true, subsonicCode = PlaybackFailure.subsonicCodeOf(thrown.message))
        }
        assertEquals(PlaybackFailureReason.NOT_ON_SERVER, reasonFor(70))
        assertEquals(PlaybackFailureReason.ACCESS_REFUSED, reasonFor(50))
        for (code in 40..44) assertEquals("error $code", PlaybackFailureReason.SIGNIN_PROBLEM, reasonFor(code))
        for (code in listOf(0, 10, 20, 30, 60)) assertEquals("error $code", PlaybackFailureReason.SERVER_ERROR, reasonFor(code))

        // No code (an empty answer, a page of text): the player's error code decides, and it is no network error.
        val empty = refused("", "audio/mpeg")
        assertEquals(
            PlaybackFailureReason.OTHER,
            PlaybackFailure.reasonOf(empty.reason, null, deviceOnline = true, subsonicCode = PlaybackFailure.subsonicCodeOf(empty.message)),
        )
    }

    @Test
    fun theCodeSurvivesTheMediaSession_andTheCardSaysWhatTheServerSaid() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cases = listOf(
            70 to context.getString(R.string.player_error_not_on_server),
            50 to context.getString(R.string.player_error_access_refused),
            40 to context.getString(R.string.playback_signin_problem),
            44 to context.getString(R.string.playback_signin_problem),
            0 to context.getString(R.string.playback_server_error_code, 0),
            60 to context.getString(R.string.playback_server_error_code, 60),
        )
        for ((code, text) in cases) {
            val thrown = refused(errorXml(code, "x"), "audio/mpeg")
            // What the player raises for a failed load, and what the controller of a screen gets back over the session.
            val raised = PlaybackException("Source error", thrown, thrown.reason)
            val received = PlaybackException.fromBundle(raised.toBundle())

            val subsonicCode = PlaybackFailure.subsonicCodeOf(received.message, received.cause?.message)
            assertEquals("error $code", code, subsonicCode)
            val reason = PlaybackFailure.reasonOf(received.errorCode, PlaybackFailure.httpStatusOf(received.message, received.cause?.message), true, subsonicCode)
            assertEquals("error $code", text, PlaybackStatus(failure = reason, failureCode = subsonicCode).failureText(context))
        }
        assertNull(PlaybackStatus.IDLE.failureText(context))
    }

    @Test
    fun aServerErrorOfTheStream_reachesTheCardWithItsNumber_throughTheTracker() {
        // No fragment test exists for the card: this drives the tracker the fragments use, with the
        // error the controller receives over the session, and reads the sentence the way
        // PlayerControllerFragment.renderPlaybackStatus does (PlaybackStatus.failureText).
        val context = ApplicationProvider.getApplicationContext<Context>()
        val thrown = refused(errorXml(60, "Trial period is over"), "audio/mpeg")
        val received = PlaybackException.fromBundle(PlaybackException("Source error", thrown, thrown.reason).toBundle())

        val player = mock<Player>()
        whenever(player.playbackState).thenReturn(Player.STATE_IDLE)
        whenever(player.playWhenReady).thenReturn(true)
        whenever(player.playerError).thenReturn(received)
        val seen = mutableListOf<PlaybackStatus>()
        val tracker = PlaybackStatusTracker({ true }, { seen += it })
        tracker.attach(player)
        val captor = argumentCaptor<Player.Listener>()
        verify(player).addListener(captor.capture())
        captor.firstValue.onPlayerErrorChanged(received)

        val status = seen.last()
        assertEquals(PlaybackFailureReason.SERVER_ERROR, status.failure)
        assertEquals(60, status.failureCode)
        assertEquals("The server returned error 60.", status.failureText(context))
        tracker.detach()
    }

    // --- real audio passes unchanged ---

    @Test
    fun realAudio_passesByteForByte_whateverTheReadSizes() {
        val audio = ByteArray(100_000) { (it * 31 + 7).toByte() }
        for (readSize in listOf(1, 7, 511, 512, 513, 1000, 8192, 200_000)) {
            val upstream = FakeUpstream(audio, "audio/mpeg")
            val guard = MediaResponseGuard(upstream)
            assertEquals("length is the upstream's", audio.size.toLong(), guard.open(spec))
            assertArrayEquals("read size $readSize", audio, readAll(guard, readSize))
            guard.close()
            assertEquals(1, upstream.closes)
        }
    }

    @Test
    fun realAudio_readsAtMostTheFirst512BytesAhead() {
        val audio = ByteArray(5_000_000) { (it * 31 + 7).toByte() }
        val upstream = FakeUpstream(audio, "audio/mpeg")
        val guard = MediaResponseGuard(upstream)
        guard.open(spec)
        assertEquals(MediaResponseGuard.HEAD_SIZE, upstream.consumed)
        // Whatever the player asks for next comes from the bytes already read, and then from the upstream.
        val first = ByteArray(100)
        assertEquals(100, guard.read(first, 0, 100))
        assertEquals(MediaResponseGuard.HEAD_SIZE, upstream.consumed)
    }

    @Test
    fun realAudio_arrivingInSmallChunks_isStillReadAheadTo512() {
        val audio = ByteArray(10_000) { (it * 31 + 7).toByte() }
        val upstream = FakeUpstream(audio, "audio/mpeg", maxChunk = 100)
        val guard = MediaResponseGuard(upstream)
        guard.open(spec)
        assertEquals(MediaResponseGuard.HEAD_SIZE, upstream.consumed)
        assertArrayEquals(audio, readAll(guard))
    }

    @Test
    fun audioShorterThanTheReadAhead_passes_andEndsWithoutAskingTheUpstreamAgain() {
        val audio = ByteArray(100) { (it + 1).toByte() }
        val upstream = FakeUpstream(audio, "audio/mpeg")
        val guard = MediaResponseGuard(upstream)
        assertEquals(100L, guard.open(spec))
        assertArrayEquals(audio, readAll(guard, 30))
        assertEquals("the end seen while reading ahead is remembered", 1, upstream.readsAfterEnd)
        assertEquals(C.RESULT_END_OF_INPUT, guard.read(ByteArray(10), 0, 10))
        assertEquals(1, upstream.readsAfterEnd)
    }

    @Test
    fun audioServedWithATextXmlType_passes() {
        // The bytes decide, as in the classifier: a server that sends audio with a wrong type still plays.
        val audio = ByteArray(2_000) { (it * 17 + 3).toByte() }
        val guard = MediaResponseGuard(FakeUpstream(audio, "text/xml"))
        guard.open(spec)
        assertArrayEquals(audio, readAll(guard))
    }

    @Test
    fun audioOfUnknownLength_passesAndKeepsTheUnknownLength() {
        val audio = ByteArray(3_000) { (it * 17 + 3).toByte() }
        val guard = MediaResponseGuard(FakeUpstream(audio, "audio/mpeg", knownLength = false))
        assertEquals(C.LENGTH_UNSET.toLong(), guard.open(spec))
        assertArrayEquals(audio, readAll(guard))
    }

    @Test
    fun readingZeroBytes_returnsZero() {
        val guard = MediaResponseGuard(FakeUpstream(ByteArray(2_000) { 1 }, "audio/mpeg"))
        guard.open(spec)
        assertEquals(0, guard.read(ByteArray(10), 0, 0))
    }

    @Test
    fun aSecondOpen_startsAgain_andDoesNotReplayTheFirstHead() {
        val upstream = FakeUpstream(ByteArray(2_000) { (it % 251).toByte() }, "audio/mpeg")
        val guard = MediaResponseGuard(upstream)
        guard.open(spec)
        guard.read(ByteArray(100), 0, 100)
        guard.close()
        guard.open(spec)
        assertArrayEquals(ByteArray(2_000) { (it % 251).toByte() }, readAll(guard))
    }

    @Test
    fun theUriAndHeadersAreTheUpstreams() {
        val upstream = FakeUpstream(ByteArray(2_000) { 1 }, "audio/mpeg")
        val guard = MediaResponseGuard(upstream)
        guard.open(spec)
        assertEquals(upstream.responseHeaders, guard.responseHeaders)
        assertEquals(upstream.uri, guard.uri)
    }

    // --- what it leaves alone ---

    @Test
    fun anOpenThatFailsUpstream_failsAsItDid() {
        val failure = IOException("connect timed out")
        val upstream = object : DataSource by FakeUpstream(ByteArray(0), null) {
            override fun open(dataSpec: DataSpec): Long = throw failure
        }
        val thrown = assertThrows(IOException::class.java) { MediaResponseGuard(upstream).open(spec) }
        assertSame(failure, thrown)
    }

    @Test
    fun aReadAheadThatFails_failsAsItDid_andReleasesTheConnection() {
        val failure = IOException("read timed out")
        var closes = 0
        val upstream = object : DataSource {
            override fun open(dataSpec: DataSpec): Long = C.LENGTH_UNSET.toLong()
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int = throw failure
            override fun addTransferListener(transferListener: TransferListener) {}
            override fun getUri(): Uri? = null
            override fun close() {
                closes++
            }
        }
        assertSame(failure, assertThrows(IOException::class.java) { MediaResponseGuard(upstream).open(spec) })
        assertEquals(1, closes)
    }

    @Test
    fun aHeadRequest_isNotJudged() {
        val head = spec.buildUpon().setHttpMethod(DataSpec.HTTP_METHOD_HEAD).build()
        val upstream = FakeUpstream(ByteArray(0), "audio/mpeg")
        assertEquals(0L, MediaResponseGuard(upstream).open(head))
        assertEquals("nothing was read", 0, upstream.consumed)
    }

    // --- internet radio is outside the guard ---

    @Test
    fun theRadioDataSource_isNotGuarded_andDeliversATextAnswer() {
        // A station's address is not Subsonic: a playlist, or any answer that is text, is the station's
        // answer. The radio factory (DownloadUtil.getHttpDataSourceFactoryForRadio) is built apart from
        // the guarded one; here the same error-shaped text a Subsonic server would send is delivered.
        val body = errorXml(70, "not a Subsonic server")
        radioServer.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "text/xml").body(Buffer().writeUtf8(body)).build())
        radioServer.start(InetAddress.getByName("127.0.0.1"), 0)

        val source = DownloadUtil.getHttpDataSourceFactoryForRadio().createDataSource()
        try {
            source.open(DataSpec.Builder().setUri(Uri.parse(radioServer.url("/station.pls").toString())).build())
            val buffer = ByteArray(4096)
            var total = 0
            while (true) {
                val read = source.read(buffer, total, buffer.size - total)
                if (read == C.RESULT_END_OF_INPUT) break
                total += read
            }
            assertEquals(body, String(buffer, 0, total, Charsets.UTF_8))
        } finally {
            source.close()
        }
    }

    @Test
    fun onlyTheServerFactoryIsGuarded_theRadioFactoriesAreNot() {
        val root = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
        val util = File(root, "src/main/java/com/gesaracino/cithara/util/DownloadUtil.java").readText()

        fun body(signature: String) = util.substringAfter(signature).substringBefore("\n    }")

        assertTrue(body("DataSource.Factory getHttpDataSourceFactory() {").contains("new MediaResponseGuard.Factory("))
        for (radio in listOf("getHttpDataSourceFactoryForRadio() {", "getUpstreamDataSourceFactoryForRadio(Context context) {")) {
            val text = body(radio)
            assertFalse("$radio is not guarded", text.contains("MediaResponseGuard"))
            assertFalse("$radio does not use the server factory", text.contains("getHttpDataSourceFactory()"))
        }
        assertTrue(body("getUpstreamDataSourceFactoryForRadio(Context context) {").contains("getHttpDataSourceFactoryForRadio()"))
    }

    private fun errorXml(code: Int, message: String) =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
            "<subsonic-response xmlns=\"http://subsonic.org/restapi\" status=\"failed\" version=\"1.16.1\">" +
            "<error code=\"$code\" message=\"$message\"/></subsonic-response>"

    private fun errorJson(code: Int, message: String) =
        "{\"subsonic-response\":{\"status\":\"failed\",\"version\":\"1.16.1\",\"error\":{\"code\":$code,\"message\":\"$message\"}}}"
}
