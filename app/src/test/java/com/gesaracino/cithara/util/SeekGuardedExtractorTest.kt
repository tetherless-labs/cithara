package com.gesaracino.cithara.util

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * MEDIA-007: a container that reads as seekable (here ADTS with constant-bitrate seeking always on, as an MP3 with a table
 * of contents does) is not, when the server's answer has no length: the song would otherwise be asked for from a byte, and
 * Nextcloud Music with ffmpeg answers that with HTTP 416.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class SeekGuardedExtractorTest {

    private fun adts(): ByteArray {
        val frame = 200
        val bytes = ByteArray(frame * 120)
        for (i in 0 until 120) {
            val at = i * frame
            bytes[at] = 0xFF.toByte()
            bytes[at + 1] = 0xF1.toByte()
            bytes[at + 2] = 0x50
            bytes[at + 3] = (0x80 or ((frame shr 11) and 0x03)).toByte()
            bytes[at + 4] = ((frame shr 3) and 0xFF).toByte()
            bytes[at + 5] = (((frame and 0x07) shl 5) or 0x1F).toByte()
            bytes[at + 6] = 0xFC.toByte()
        }
        return bytes
    }

    private fun seekMapOf(answers: StreamAnswers): SeekMap {
        val containers = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true).setConstantBitrateSeekingAlwaysEnabled(true)
        val extractor = SeekGuardedExtractorsFactory(containers, answers).createExtractors().first { it.underlyingImplementation is AdtsExtractor }
        var seekMap: SeekMap? = null
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = DiscardingTrackOutput()
            override fun endTracks() {}
            override fun seekMap(seekMap0: SeekMap) {
                seekMap = seekMap0
            }
        })
        val bytes = adts()
        val source = ByteArrayDataSource(bytes)
        source.open(DataSpec(Uri.EMPTY))
        val input = DefaultExtractorInput(source, 0, C.LENGTH_UNSET.toLong())
        assertTrue(extractor.sniff(input))
        val position = PositionHolder()
        var reads = 0
        while (seekMap == null && reads++ < 200) {
            if (extractor.read(input, position) == Extractor.RESULT_END_OF_INPUT) break
        }
        return seekMap!!
    }

    private val chunked = StreamAnswer(C.LENGTH_UNSET.toLong(), mapOf("Transfer-Encoding" to listOf("chunked")))

    @Test
    fun theContainerAloneReadsAsSeekableWithoutALength() {
        // Without an answer the seek map is the container's own.
        assertTrue(seekMapOf(StreamAnswers()).isSeekable)
    }

    @Test
    fun aChunkedAnswerMakesTheSeekMapUnseekableKeepingTheDuration() {
        val answers = StreamAnswers().also { it.record(0, chunked) }
        val seekMap = seekMapOf(answers)

        assertFalse(seekMap.isSeekable)
        assertEquals(0L, seekMap.getSeekPoints(10_000_000).first.position)
    }

    @Test
    fun anAnswerWithALengthLeavesTheSeekMapAlone() {
        val answers = StreamAnswers().also { it.record(0, StreamAnswer(24_000, mapOf("Accept-Ranges" to listOf("bytes")))) }

        assertTrue(seekMapOf(answers).isSeekable)
    }

    @Test
    fun aRefusedRangeMakesTheSeekMapUnseekable() {
        val answers = StreamAnswers().also {
            it.record(0, StreamAnswer(24_000, mapOf("Content-Type" to listOf("audio/mpeg"))))
            it.recordRangeFailure(0)
        }

        assertFalse(seekMapOf(answers).isSeekable)
    }

    @Test
    fun theCacheHoldsAStreamWholeOnlyWhenItHasAllOfIt() {
        val folder = File(ApplicationProvider.getApplicationContext<android.content.Context>().cacheDir, "seek-guard-" + System.nanoTime())
        val cache = SimpleCache(folder, NoOpCacheEvictor(), StandaloneDatabaseProvider(ApplicationProvider.getApplicationContext()))
        try {
            val uri = Uri.parse("http://server/rest/stream?id=song-1&format=mp3&maxBitRate=64")
            assertFalse(StreamingCacheHolds.whole(cache, uri))
            assertFalse("not a stream address", StreamingCacheHolds.whole(cache, Uri.parse("file:///x.mp3")))
            assertFalse(StreamingCacheHolds.whole(cache, null))
        } finally {
            cache.release()
            folder.deleteRecursively()
        }
    }
}
