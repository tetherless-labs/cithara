package com.gesaracino.cithara.util

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.AdtsExtractor
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * MEDIA-007, offline: a transcode the app asked for (ADTS AAC for one) that the player holds whole, in a download or
 * in the streaming cache, is sought by bytes in that data. A container without a table of contents reads as
 * unseekable unless constant-bitrate seeking is on, and then the only seek left was a new `timeOffset` request to the
 * server, which a song played offline cannot make. [DynamicMediaSourceFactory] turns the flag on for transcodes; a
 * stream still being made (no length) stays unseekable by bytes either way.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class TranscodeContainerSeekTest {

    /** 120 ADTS frames (AAC-LC, 44.1 kHz, stereo) of 200 bytes each: about 2.8 s. The payload is not decodable; only the headers are read. */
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

    private fun seekMapOf(extractor: Extractor, bytes: ByteArray, knownLength: Boolean): SeekMap {
        var seekMap: SeekMap? = null
        val output = object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = DiscardingTrackOutput()
            override fun endTracks() {}
            override fun seekMap(seekMap0: SeekMap) {
                seekMap = seekMap0
            }
        }
        val source = ByteArrayDataSource(bytes)
        source.open(DataSpec(Uri.EMPTY))
        val input = DefaultExtractorInput(source, 0, if (knownLength) bytes.size.toLong() else C.LENGTH_UNSET.toLong())
        assertTrue("not ADTS", extractor.sniff(input))
        extractor.init(output)
        val position = PositionHolder()
        var reads = 0
        while (seekMap == null && reads++ < 200) {
            if (extractor.read(input, position) == Extractor.RESULT_END_OF_INPUT) break
        }
        assertNotNull("no seek map", seekMap)
        return seekMap!!
    }

    /**
     * An MP3 as ffmpeg pipes it: frames only, no Xing or Info frame (MPEG-1 layer III, 128 kbps, 44.1 kHz, 417 bytes a frame).
     * Nextcloud Music with ffmpeg delivers this.
     */
    private fun mp3WithoutXing(): ByteArray {
        val frame = 417
        val bytes = ByteArray(frame * 200)
        for (i in 0 until 200) {
            val at = i * frame
            bytes[at] = 0xFF.toByte()
            bytes[at + 1] = 0xFB.toByte()
            bytes[at + 2] = 0x90.toByte()
            bytes[at + 3] = 0x00
        }
        return bytes
    }

    private fun mp3ExtractorOf(constantBitrateSeeking: Boolean): Extractor =
        DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(constantBitrateSeeking).createExtractors()
            .first { it.underlyingImplementation is androidx.media3.extractor.mp3.Mp3Extractor }

    @Test
    fun anMp3WithoutAnXingFrameIsSeekableWithALengthAndNotWithout() {
        // The piped MP3 of Nextcloud Music with ffmpeg: a song that STARTS from the cache (it has a length there) was seekable
        // with the default extractors too, so a fresh start with no network worked before MEDIA-007. What never worked is the
        // item that was prepared while the stream came in chunked: its extractor had decided "unseekable" and keeps it.
        for (flag in listOf(false, true)) {
            assertTrue(seekMapOf(mp3ExtractorOf(flag), mp3WithoutXing(), knownLength = true).isSeekable)
            assertFalse(seekMapOf(mp3ExtractorOf(flag), mp3WithoutXing(), knownLength = false).isSeekable)
        }
    }

    private fun adtsExtractor(constantBitrateSeeking: Boolean): AdtsExtractor =
        DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(constantBitrateSeeking).createExtractors().filterIsInstance<AdtsExtractor>().first()

    @Test
    fun anAdtsStreamWithALengthIsUnseekableWithTheDefaultExtractors() {
        assertFalse(seekMapOf(adtsExtractor(false), adts(), knownLength = true).isSeekable)
    }

    @Test
    fun aTranscodeHeldWholeWithALengthIsSoughtByBytesWithConstantBitrateSeeking() {
        val seekMap = seekMapOf(adtsExtractor(true), adts(), knownLength = true)

        assertTrue(seekMap.isSeekable)
        assertTrue(seekMap.durationUs > 2_000_000)
        // Halfway through the data.
        val point = seekMap.getSeekPoints(seekMap.durationUs / 2).first
        assertTrue("the position is ${point.position}", point.position in 11_000..13_000)
    }

    @Test
    fun aTranscodeStillBeingMadeStaysUnseekableByBytes() {
        // No length: only a request that starts at the position (timeOffset) can seek it.
        assertFalse(seekMapOf(adtsExtractor(true), adts(), knownLength = false).isSeekable)
    }
}
