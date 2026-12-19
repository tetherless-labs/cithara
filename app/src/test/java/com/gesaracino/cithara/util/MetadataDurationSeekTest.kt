package com.gesaracino.cithara.util

import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * MEDIA-007: a direct stream (an original, or a song whose format the app did not ask for) is sought by bytes
 * when its answer has a length; a chunked answer the container reads as seekable has its time bar disabled.
 * Direct play with a length is unchanged.
 */
@RunWith(AndroidJUnit4::class)
class MetadataDurationSeekTest {

    private val item = MediaItem.Builder()
        .setMediaId("song-1")
        .setUri("http://server/rest/stream?id=song-1")
        .setMediaMetadata(MediaMetadata.Builder().setExtras(Bundle().apply { putInt("duration", 30) }).build())
        .build()

    private fun windowOf(answers: StreamAnswers?, durationUs: Long, seekable: Boolean): Timeline.Window {
        val child = mock<MediaSource>()
        whenever(child.mediaItem).thenReturn(item)
        val timelines = ArrayList<Timeline>()
        val caller = mock<MediaSource.MediaSourceCaller>()
        doAnswer { timelines.add(it.getArgument(1)); null }.whenever(caller).onSourceInfoRefreshed(any(), any())
        val source = MetadataDurationMediaSource(child, answers)
        source.prepareSource(caller, PlayerId.UNSET, mock<BandwidthMeter>())
        val childCaller = argumentCaptor<MediaSource.MediaSourceCaller>()
        verify(child).prepareSource(childCaller.capture(), any<PlayerId>(), any<BandwidthMeter>())
        childCaller.lastValue.onSourceInfoRefreshed(child, SinglePeriodTimeline(durationUs, seekable, false, false, null, item))
        return timelines.last().getWindow(0, Timeline.Window())
    }

    @Test
    fun anOriginalWithALengthStaysSeekable() {
        val answers = StreamAnswers().also { it.record(0, StreamAnswer(240_268, mapOf("Accept-Ranges" to listOf("bytes")))) }

        val window = windowOf(answers, 30_000_000, seekable = true)

        assertTrue(window.isSeekable)
        assertEquals(30_000_000L, window.durationUs)
    }

    @Test
    fun aChunkedAnswerThatTheContainerReadsAsSeekableIsNotSeekable() {
        val answers = StreamAnswers().also { it.record(0, StreamAnswer(C.LENGTH_UNSET.toLong(), mapOf("Transfer-Encoding" to listOf("chunked")))) }

        val window = windowOf(answers, C.TIME_UNSET, seekable = true)

        assertFalse(window.isSeekable)
        // The metadata still gives the length of the song.
        assertEquals(30_000_000L, window.durationUs)
    }

    @Test
    fun aRangeTheServerRefusedMakesTheStreamUnseekable() {
        val answers = StreamAnswers().also {
            it.record(0, StreamAnswer(240_268, mapOf("Content-Type" to listOf("audio/mpeg"))))
            it.recordRangeFailure(0)
        }

        assertFalse(windowOf(answers, 30_000_000, seekable = true).isSeekable)
    }

    @Test
    fun aStreamWithNoAnswerKeepsWhatTheContainerSays() {
        // A local file, a download, radio: no probe.
        assertTrue(windowOf(null, 30_000_000, seekable = true).isSeekable)
        assertFalse(windowOf(null, 30_000_000, seekable = false).isSeekable)
    }

    @Test
    fun aStreamTheCacheHoldsWholeStaysSeekableWithoutANetwork() {
        val answers = StreamAnswers().also { it.record(0, StreamAnswer(481_059, emptyMap())) }

        assertTrue(windowOf(answers, 30_000_000, seekable = true).isSeekable)
    }

    @Test
    fun aStreamTheContainerCannotSeekIsNeverMadeSeekable() {
        val answers = StreamAnswers().also { it.record(0, StreamAnswer(240_268, mapOf("Accept-Ranges" to listOf("bytes")))) }

        assertFalse(windowOf(answers, 30_000_000, seekable = false).isSeekable)
    }
}
