package com.gesaracino.cithara.diagnostics

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException

/** What streams and Media3 downloads leave in the server log when they are opened. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class ServerLogDataSourceTest {
    private class Sink : ServerEventSink {
        val recorded = mutableListOf<String>()
        override fun isRecording() = true
        override fun addressLabel(url: String) = if (url.startsWith("http://music.example.org")) "local" else null
        override fun record(url: String, address: String, result: String, tookMs: Long) {
            recorded += "$address $result"
        }
    }

    private class Upstream(private val failure: IOException? = null, private val type: String = "audio/flac") : DataSource {
        override fun addTransferListener(transferListener: TransferListener) = Unit
        override fun open(dataSpec: DataSpec): Long {
            failure?.let { throw it }
            return 100
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int) = -1
        override fun getUri(): Uri? = null
        override fun getResponseHeaders(): Map<String, List<String>> = mapOf("Content-Type" to listOf(type))
        override fun close() = Unit
    }

    private val spec = DataSpec(Uri.parse("http://music.example.org/rest/stream?id=1&u=alice&t=token"))

    private fun open(upstream: Upstream, sink: Sink, dataSpec: DataSpec = spec) =
        try {
            ServerLogDataSource(upstream, sink).open(dataSpec)
        } catch (e: IOException) {
            -1L
        }

    @Test
    fun anErrorStatusIsRecorded() {
        val sink = Sink()
        val error = HttpDataSource.InvalidResponseCodeException(404, "Not Found", null, emptyMap(), spec, ByteArray(0))
        assertEquals(-1L, open(Upstream(error), sink))
        assertEquals(listOf("local HTTP 404 Not Found"), sink.recorded)
    }

    @Test
    fun noAnswerIsRecordedThroughMedia3sWrapper() {
        val sink = Sink()
        val error = HttpDataSource.HttpDataSourceException(SocketTimeoutException("connect timed out"), spec,
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, HttpDataSource.HttpDataSourceException.TYPE_OPEN)
        open(Upstream(error), sink)
        assertEquals(listOf("local No answer: connection timed out"), sink.recorded)
    }

    @Test
    fun aTextAnswerWhereAudioWasExpectedIsRecorded() {
        val sink = Sink()
        assertEquals(100L, open(Upstream(type = "application/json"), sink))
        assertTrue(sink.recorded.single().startsWith("local Answered with text instead of audio"))
    }

    @Test
    fun audioACancelledOpenOrAnotherHostLeavesNothing() {
        val sink = Sink()
        open(Upstream(), sink)
        open(Upstream(InterruptedIOException()), sink)
        open(Upstream(IOException("x")), sink, DataSpec(Uri.parse("http://radio.example.net/stream")))
        assertTrue(sink.recorded.isEmpty())
    }
}
