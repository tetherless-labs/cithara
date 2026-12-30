package com.gesaracino.cithara.util

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.service.DownloadHarness
import com.gesaracino.cithara.service.PlaybackRecovery
import com.gesaracino.cithara.service.ServerAnswerMeter
import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * BS-010-008: a song that loads slowly. The player's real data source (the app's HTTP client, media guard, caches and
 * stall detection) reads from a server that sends when the test says so, and the app's clock of the last answer drives
 * its recovery. The clock of the recovery is Robolectric's, moved by the test. The player is a stand-in that stays in
 * "buffering", the state of the loading ring.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [33])
@OptIn(UnstableApi::class)
class SlowStreamTest {
    private val x = DownloadHarness()
    private val server = PacedServer()
    private val player = mock<Player>()
    private val looper = shadowOf(Looper.getMainLooper())
    private lateinit var meter: ServerAnswerMeter
    private lateinit var recovery: PlaybackRecovery
    private val received = AtomicInteger()
    private var loader: Thread? = null

    @Before
    fun setUp() {
        x.setUp()
        meter = ServerAnswerMeter.create(x.context)
        recovery = PlaybackRecovery(Handler(Looper.getMainLooper()), { true }, lastAnswerAt = { meter.lastAnswerAt })
        whenever(player.playbackState).thenReturn(Player.STATE_BUFFERING)
        whenever(player.playWhenReady).thenReturn(true)
        whenever(player.playbackSuppressionReason).thenReturn(Player.PLAYBACK_SUPPRESSION_REASON_NONE)
        whenever(player.currentMediaItem).thenReturn(MediaItem.Builder().setMediaId("song").build())
    }

    @After
    fun tearDown() {
        recovery.release()
        server.close()
        loader?.join(10_000)
        assertFalse("the loader has ended", loader?.isAlive == true)
        x.tearDown()
    }

    @Test
    fun aServerThatSendsSlowlyButSteadilyIsNeverGivenUp() {
        recovery.onPlaybackStateChanged(player, Player.STATE_BUFFERING)
        load()
        val opened = SystemClock.elapsedRealtime()

        // A part every 7 s, within the 8 s that a song that never played may stay silent.
        repeat(8) {
            advance(7_000)
            send()
            assertFalse("given up while data arrives", recovery.givenUpForConnectivity)
        }
        assertTrue("far longer than the limit", SystemClock.elapsedRealtime() - opened > 6 * 8_000L)
        verify(player, never()).pause()
        verify(player, never()).stop()

        // Then silence: it counts only when it has lasted the whole limit.
        advance(PlaybackRecoveryPolicy.CONNECT_BUDGET_MS - 1)
        assertFalse("still within the limit of silence", recovery.givenUpForConnectivity)
        advance(1)
        assertTrue("silent for the whole limit", recovery.givenUpForConnectivity)
        verify(player).pause()
        verify(player).stop()
    }

    @Test
    fun aServerThatStopsAfterItsFirstAnswerIsGivenUpAfterTheWholeLimit() {
        recovery.onPlaybackStateChanged(player, Player.STATE_BUFFERING)
        advance(3_000)
        load()

        // The answer at 3 s moved the deadline from 8 s to 11 s.
        advance(PlaybackRecoveryPolicy.CONNECT_BUDGET_MS - 1)
        assertFalse("still within the limit of silence", recovery.givenUpForConnectivity)
        advance(1)
        assertTrue("silent for the whole limit", recovery.givenUpForConnectivity)
    }

    /** The client's own limit is of silence, not of the whole transfer. Shortened, so that the test is short. */
    @Test
    fun theMediaClientHasNoLimitOnAWholeTransferOnlyOnSilence() {
        val production = DownloadUtil.buildMediaHttpClient()
        assertEquals("no limit on a whole call", 0, production.callTimeoutMillis)
        val client = production.newBuilder().readTimeout(1_500, TimeUnit.MILLISECONDS).build()

        val sender = thread {
            repeat(12) {
                Thread.sleep(200)
                server.send(PART)
            }
        }
        client.newCall(Request.Builder().url(server.address).build()).execute().use { response ->
            val source = response.body!!.source()
            val started = System.nanoTime()
            source.skip(12L * PART.size)
            assertTrue("longer than the limit", System.nanoTime() - started > TimeUnit.MILLISECONDS.toNanos(1_500))
            assertThrows(SocketTimeoutException::class.java) { source.readByte() }
        }
        sender.join()
    }

    /** Opens the song as the player does and reads what arrives, on a thread of its own; returns once it has answered. */
    private fun load() {
        val item = MediaItem.Builder().setMediaId("song").build()
        val source = StallDetectingDataSource.Factory(DownloadUtil.getCacheDataSourceFactory(x.context), item)
            .createDataSource()
        source.addTransferListener(meter.transferListener)
        server.send(PART)
        loader = thread {
            runCatching {
                source.open(DataSpec(Uri.parse(server.address + "rest/stream?id=song")))
                val buffer = ByteArray(8_192)
                while (true) {
                    val read = source.read(buffer, 0, buffer.size)
                    if (read < 0) break
                    received.addAndGet(read)
                }
            }
            runCatching { source.close() }
        }
        x.until("the first part") { received.get() == PART.size }
        assertEquals("the server has answered", SystemClock.elapsedRealtime(), meter.lastAnswerAt)
    }

    private fun send() {
        val expected = received.get() + PART.size
        server.send(PART)
        x.until("the part") { received.get() == expected }
        assertEquals("the part is an answer of the server", SystemClock.elapsedRealtime(), meter.lastAnswerAt)
    }

    private fun advance(ms: Long) = looper.idleFor(Duration.ofMillis(ms))

    /** Answers one request with a chunked stream, and sends a chunk when told to. */
    private class PacedServer : Closeable {
        private val socket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        private val parts = LinkedBlockingQueue<ByteArray>()
        @Volatile private var accepted: Socket? = null

        val address = "http://127.0.0.1:${socket.localPort}/"

        private val writer = thread {
            runCatching {
                val connection = socket.accept().also { accepted = it }
                val request = connection.getInputStream().bufferedReader()
                while (!request.readLine().isNullOrEmpty()) Unit
                val out = connection.getOutputStream()
                out.write("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nTransfer-Encoding: chunked\r\n\r\n".toByteArray())
                out.flush()
                while (true) {
                    val part = parts.take()
                    if (part.isEmpty()) break
                    out.write("${part.size.toString(16)}\r\n".toByteArray())
                    out.write(part)
                    out.write("\r\n".toByteArray())
                    out.flush()
                }
            }
        }

        fun send(part: ByteArray) = parts.put(part)

        override fun close() {
            parts.put(ByteArray(0))
            runCatching { accepted?.close() }
            socket.close()
            writer.join(5_000)
        }
    }

    private companion object {
        /** More than the media guard looks at, with the start of an audio file. */
        val PART = ByteArray(4_096) { (it % 251).toByte() }.also { "ID3".toByteArray().copyInto(it) }
    }
}
