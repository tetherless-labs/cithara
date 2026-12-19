package com.gesaracino.cithara.util

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Timeline
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.source.SampleStream
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.gesaracino.cithara.testutil.subsonic.RecordingSwitch
import java.io.File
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
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * MEDIA-007: how a transcoded song is sought, decided from what the server answered (fake children
 * stand for the progressive sources, the answers are the ones MEDIA-005 measured).
 *
 * | answer | seek |
 * |---|---|
 * | length and ranges | bytes, in the one stream |
 * | chunked, the server declares `transcodeOffset`, a network | a child for the position (also for the start position) |
 * | chunked, no `transcodeOffset` | the time bar is disabled |
 * | no network, a local file, a stream the cache holds whole | bytes, never a `timeOffset` request |
 * | an offset the server ignored | not used again; the position shown is the one that plays |
 */
@RunWith(AndroidJUnit4::class)
class TranscodingSeekStrategyTest {

    private val allocator = mock<Allocator>()
    private val periodId = MediaSource.MediaPeriodId(Any())
    private val unset = C.LENGTH_UNSET.toLong()

    /** A fake progressive child: the source, the period it makes and the callbacks the source under test gave them. */
    private class Child(val source: ProgressiveMediaSource, val period: MediaPeriod) {
        val sourceCaller = argumentCaptor<MediaSource.MediaSourceCaller>()
        val periodCallback = argumentCaptor<MediaPeriod.Callback>()
    }

    private inner class Harness(
        durationSeconds: Int = 30,
        uri: String = "http://server/rest/stream?id=song-1&format=mp3&maxBitRate=128",
        val answers: StreamAnswers = StreamAnswers(),
        val offsetDeclared: Boolean = true,
        var network: Boolean = true,
        var heldWhole: Boolean = false,
    ) {
        val children = ArrayList<Child>()
        val requestedOffsets = ArrayList<Int>()
        val factory: ProgressiveMediaSource.Factory = mock<ProgressiveMediaSource.Factory>().also {
            whenever(it.createMediaSource(any())).thenAnswer {
                val source = mock<ProgressiveMediaSource>()
                val period = mock<MediaPeriod>()
                whenever(period.readDiscontinuity()).thenReturn(C.TIME_UNSET)
                whenever(source.createPeriod(any(), any(), any())).thenReturn(period)
                children.add(Child(source, period))
                source
            }
        }
        val caller = mock<MediaSource.MediaSourceCaller>()
        val timelines = ArrayList<Timeline>()
        val item: MediaItem = MediaItem.Builder()
            .setMediaId("song-1")
            .setUri(uri)
            .setMediaMetadata(MediaMetadata.Builder().setExtras(Bundle().apply { putInt("duration", durationSeconds) }).build())
            .build()
        val source = TranscodingMediaSource(
            item, mock<DataSource.Factory>(), factory, answers,
            offsetDeclared = { offsetDeclared },
            hasNetwork = { network },
            heldWhole = { heldWhole },
            streamUri = { _, seconds ->
                requestedOffsets.add(seconds)
                Uri.parse("http://server/rest/stream?id=song-1&format=mp3&maxBitRate=128&timeOffset=$seconds")
            },
        )

        init {
            doAnswer { timelines.add(it.getArgument(1)); null }.whenever(caller).onSourceInfoRefreshed(any(), any())
            source.prepareSource(caller, PlayerId.UNSET, mock<BandwidthMeter>())
            verify(base.source).prepareSource(base.sourceCaller.capture(), any<PlayerId>(), any<BandwidthMeter>())
        }

        val base get() = children[0]

        /** The base stream's first real timeline: [durationUs] unset for a chunked answer, [seekable] what the container says. */
        fun baseTimeline(durationUs: Long, seekable: Boolean) {
            base.sourceCaller.lastValue.onSourceInfoRefreshed(base.source, SinglePeriodTimeline(durationUs, seekable, false, false, null, item))
        }

        fun lastWindow(): Timeline.Window = timelines.last().getWindow(0, Timeline.Window())

        /** The song is sought by the player: a period of the base stream, whose container says [containerSeeksTo]. */
        fun period(containerSeeksTo: Long, startPositionUs: Long = 0): MediaPeriod {
            whenever(base.period.getAdjustedSeekPositionUs(any(), any<SeekParameters>())).thenReturn(containerSeeksTo)
            return source.createPeriod(periodId, allocator, startPositionUs)
        }

        fun recordBaseAnswer(answer: StreamAnswer) = answers.record(0, answer)
    }

    private val chunked = StreamAnswer(unset, mapOf("Transfer-Encoding" to listOf("chunked"), "Accept-Ranges" to listOf("none")))
    private val withLength = StreamAnswer(721_385, mapOf("Accept-Ranges" to listOf("bytes")))
    private val heldByTheCache = StreamAnswer(721_385, emptyMap())

    // ---- the time bar says what can be done

    @Test
    fun aStreamWithALengthAndRangesIsSeekable() {
        val h = Harness()
        h.recordBaseAnswer(withLength)
        h.baseTimeline(30_000_000, seekable = true)

        assertTrue(h.lastWindow().isSeekable)
    }

    @Test
    fun aChunkedTranscodeIsSeekableWhenTheServerDeclaresTheOffset() {
        val h = Harness()
        h.recordBaseAnswer(chunked)
        h.baseTimeline(C.TIME_UNSET, seekable = false)

        assertTrue(h.lastWindow().isSeekable)
        // The metadata fills the length the stream cannot tell.
        assertEquals(30_000_000L, h.lastWindow().durationUs)
    }

    @Test
    fun aChunkedTranscodeIsNotSeekableWithoutTheExtension() {
        val h = Harness(offsetDeclared = false)
        h.recordBaseAnswer(chunked)
        h.baseTimeline(C.TIME_UNSET, seekable = false)

        assertFalse("the time bar must be disabled, not wrong", h.lastWindow().isSeekable)
        assertEquals(30_000_000L, h.lastWindow().durationUs)
    }

    @Test
    fun aChunkedTranscodeIsNotSeekableWithoutANetwork() {
        val h = Harness(network = false)
        h.recordBaseAnswer(chunked)
        h.baseTimeline(C.TIME_UNSET, seekable = false)

        assertFalse(h.lastWindow().isSeekable)
    }

    @Test
    fun aRefusedRangeMakesAStreamWithALengthUnseekableWhenThereIsNoOffset() {
        val h = Harness(offsetDeclared = false)
        h.recordBaseAnswer(withLength)
        h.answers.recordRangeFailure(0)
        h.baseTimeline(30_000_000, seekable = true)

        assertFalse(h.lastWindow().isSeekable)
    }

    @Test
    fun aStreamTheCacheHoldsWholeIsSeekableOffline() {
        val h = Harness(network = false)
        h.recordBaseAnswer(heldByTheCache)
        h.baseTimeline(30_000_000, seekable = true)

        assertTrue(h.lastWindow().isSeekable)
    }

    @Test
    fun theWindowKeepsTheDurationTheStreamKnows() {
        // Not the metadata's whole seconds: a stream with a length reads its own.
        val h = Harness(durationSeconds = 0)
        h.recordBaseAnswer(withLength)
        h.baseTimeline(30_412_000, seekable = true)

        assertEquals(30_412_000L, h.lastWindow().durationUs)
    }

    // ---- a seek

    @Test
    fun aStreamWithALengthAndRangesIsSoughtByBytesWithNoNewRequest() {
        val h = Harness()
        h.recordBaseAnswer(withLength)
        h.baseTimeline(30_000_000, seekable = true)
        val period = h.period(containerSeeksTo = 17_990_000)
        whenever(h.base.period.seekToUs(18_000_000)).thenReturn(17_990_000)

        val landed = period.seekToUs(18_000_000)

        assertEquals(17_990_000L, landed)
        assertEquals(1, h.children.size)
        assertTrue(h.requestedOffsets.isEmpty())
        verify(h.base.period).seekToUs(18_000_000)
    }

    @Test
    fun aChunkedTranscodeIsSoughtWithAChildAtTheTimeOffset() {
        val h = Harness()
        h.recordBaseAnswer(chunked)
        h.baseTimeline(C.TIME_UNSET, seekable = false)
        val period = h.period(containerSeeksTo = 0)

        val landed = period.seekToUs(18_400_000)

        // Whole seconds, as the server counts: the position is the one the stream starts at.
        assertEquals(listOf(18), h.requestedOffsets)
        assertEquals(18_000_000L, landed)
        assertEquals(2, h.children.size)
        verify(h.base.source).releasePeriod(h.base.period)
    }

    @Test
    fun aSeekBackToTheStartAfterAnOffsetAsksForTheWholeSong() {
        val h = Harness()
        h.recordBaseAnswer(chunked)
        h.baseTimeline(C.TIME_UNSET, seekable = false)
        val period = h.period(containerSeeksTo = 0)
        period.seekToUs(18_000_000)
        whenever(h.children[1].period.getAdjustedSeekPositionUs(any(), any<SeekParameters>())).thenReturn(0)

        period.seekToUs(0)

        assertEquals(listOf(18, 0), h.requestedOffsets)
    }

    @Test
    fun aChunkedTranscodeIsNotSoughtWhenTheServerDoesNotDeclareTheOffset() {
        val h = Harness(offsetDeclared = false)
        h.recordBaseAnswer(chunked)
        h.baseTimeline(C.TIME_UNSET, seekable = false)
        val period = h.period(containerSeeksTo = 0)

        period.seekToUs(18_000_000)

        assertTrue("no timeOffset request", h.requestedOffsets.isEmpty())
        assertEquals("no second stream", 1, h.children.size)
    }

    @Test
    fun withNoNetworkNoTimeOffsetRequestIsBuilt() {
        val h = Harness()
        h.recordBaseAnswer(chunked)
        h.baseTimeline(C.TIME_UNSET, seekable = false)
        val period = h.period(containerSeeksTo = 0)
        h.network = false

        period.seekToUs(18_000_000)

        assertTrue(h.requestedOffsets.isEmpty())
        assertEquals(1, h.children.size)
        // The time bar is disabled the moment the seek could not be honoured.
        assertFalse(h.lastWindow().isSeekable)
    }

    @Test
    fun aStreamHeldWholeByTheCacheIsNeverSoughtWithAnOffsetEvenIfTheContainerCannotSeek() {
        val h = Harness()
        h.recordBaseAnswer(heldByTheCache)
        h.baseTimeline(30_000_000, seekable = false)
        val period = h.period(containerSeeksTo = 0)

        period.seekToUs(18_000_000)

        assertTrue(h.requestedOffsets.isEmpty())
        assertEquals(1, h.children.size)
        assertFalse(h.lastWindow().isSeekable)
    }

    @Test
    fun aLocalFileIsNeverSoughtWithAnOffset() {
        val h = Harness(uri = "file:///data/user/0/app/files/song-1.mp3")
        h.baseTimeline(C.TIME_UNSET, seekable = false)
        val period = h.period(containerSeeksTo = 0)

        period.seekToUs(18_000_000)

        assertTrue(h.requestedOffsets.isEmpty())
        assertFalse(h.lastWindow().isSeekable)
    }

    @Test
    fun aSeekInTheOffsetStreamIsRelativeToWhereItStarts() {
        // The stream from 18 s has a length (Navidrome sends one for some formats) and ranges.
        val h = Harness()
        h.recordBaseAnswer(chunked)
        h.baseTimeline(C.TIME_UNSET, seekable = false)
        val period = h.period(containerSeeksTo = 0)
        period.seekToUs(18_000_000)
        h.answers.record(18, StreamAnswer(342_368, mapOf("Accept-Ranges" to listOf("bytes"))))
        val child = h.children[1]
        verify(child.period).prepare(child.periodCallback.capture(), any())
        child.periodCallback.lastValue.onPrepared(child.period)
        whenever(child.period.getAdjustedSeekPositionUs(any(), any<SeekParameters>())).thenReturn(5_000_000)
        whenever(child.period.seekToUs(5_000_000)).thenReturn(5_000_000)

        val landed = period.seekToUs(23_000_000)

        assertEquals(23_000_000L, landed)
        verify(child.period).seekToUs(5_000_000)
        assertEquals("no new request", listOf(18), h.requestedOffsets)
    }

    // ---- the start position

    private fun prepareAt(h: Harness, startUs: Long): Pair<MediaPeriod, MediaPeriod.Callback> {
        val period = h.period(containerSeeksTo = 0, startPositionUs = startUs)
        val callback = mock<MediaPeriod.Callback>()
        period.prepare(callback, startUs)
        verify(h.base.period).prepare(h.base.periodCallback.capture(), any())
        return period to callback
    }

    @Test
    fun aSongStartedAtASavedPositionInAChunkedTranscodeStartsThereWithTheOffset() {
        val h = Harness()
        h.recordBaseAnswer(chunked)
        h.baseTimeline(C.TIME_UNSET, seekable = false)
        val (period, callback) = prepareAt(h, 18_000_000)

        h.base.periodCallback.lastValue.onPrepared(h.base.period)

        assertEquals(listOf(18), h.requestedOffsets)
        verify(callback, never()).onPrepared(any())
        // The stream at the offset is what the player waits for.
        val offsetChild = h.children[1]
        verify(offsetChild.period).prepare(offsetChild.periodCallback.capture(), any())
        offsetChild.periodCallback.lastValue.onPrepared(offsetChild.period)
        verify(callback).onPrepared(period)

        // The player then selects the tracks at the start position: the child starts at its own 0.
        whenever(offsetChild.period.selectTracks(any(), any(), any(), any(), any())).thenReturn(0L)
        val position = period.selectTracks(emptyArray<ExoTrackSelection?>(), BooleanArray(0), emptyArray<SampleStream?>(), BooleanArray(0), 18_000_000)
        assertEquals(18_000_000L, position)
        verify(offsetChild.period).selectTracks(any(), any(), any(), any(), org.mockito.kotlin.eq(0L))
    }

    @Test
    fun aSongStartedAtASavedPositionInAStreamSoughtByBytesStartsInThatStream() {
        val h = Harness()
        h.recordBaseAnswer(withLength)
        h.baseTimeline(30_000_000, seekable = true)
        val period = h.period(containerSeeksTo = 17_990_000, startPositionUs = 18_000_000)
        val callback = mock<MediaPeriod.Callback>()
        period.prepare(callback, 18_000_000)
        verify(h.base.period).prepare(h.base.periodCallback.capture(), any())

        h.base.periodCallback.lastValue.onPrepared(h.base.period)

        assertTrue(h.requestedOffsets.isEmpty())
        verify(callback).onPrepared(period)
    }

    @Test
    fun aSongStartedAtASavedPositionWithNoNetworkStartsInTheStreamItHas() {
        val h = Harness()
        h.recordBaseAnswer(chunked)
        h.baseTimeline(C.TIME_UNSET, seekable = false)
        h.network = false
        val (period, callback) = prepareAt(h, 18_000_000)

        h.base.periodCallback.lastValue.onPrepared(h.base.period)

        assertTrue(h.requestedOffsets.isEmpty())
        verify(callback).onPrepared(period)
    }

    @Test
    fun aSongStartedAtTheBeginningNeverAsksForAnOffset() {
        val h = Harness()
        h.recordBaseAnswer(chunked)
        h.baseTimeline(C.TIME_UNSET, seekable = false)
        val (period, callback) = prepareAt(h, 0)

        h.base.periodCallback.lastValue.onPrepared(h.base.period)

        assertTrue(h.requestedOffsets.isEmpty())
        verify(callback).onPrepared(period)
    }

    @Test
    fun aSongStartedAtASavedPositionFromALocalFileIsNeverGivenAnOffset() {
        val h = Harness(uri = "file:///data/user/0/app/files/song-1.mp3")
        h.baseTimeline(C.TIME_UNSET, seekable = false)
        val (period, callback) = prepareAt(h, 18_000_000)

        h.base.periodCallback.lastValue.onPrepared(h.base.period)

        assertTrue(h.requestedOffsets.isEmpty())
        verify(callback).onPrepared(period)
    }

    // ---- an offset the server ignored

    private fun seekAndDeliver(h: Harness, period: MediaPeriod, seekToUs: Long, streamDurationUs: Long) {
        period.seekToUs(seekToUs)
        val child = h.children.last()
        verify(child.source).prepareSource(child.sourceCaller.capture(), any<PlayerId>(), any<BandwidthMeter>())
        verify(child.period).prepare(child.periodCallback.capture(), any())
        // What the child reports of itself, then that it is prepared (the order the progressive period has).
        child.sourceCaller.lastValue.onSourceInfoRefreshed(
            child.source, SinglePeriodTimeline(streamDurationUs, true, false, false, null, h.item)
        )
        child.periodCallback.lastValue.onPrepared(child.period)
    }

    @Test
    fun aStreamAsLongAsTheWholeSongMeansTheOffsetWasIgnored() {
        val h = Harness()
        h.recordBaseAnswer(chunked)
        h.baseTimeline(C.TIME_UNSET, seekable = false)
        val period = h.period(containerSeeksTo = 0)
        val callback = mock<MediaPeriod.Callback>()
        period.prepare(callback, 0)

        seekAndDeliver(h, period, 18_000_000, streamDurationUs = 30_000_000)

        // The stream plays from its own start: the position the player is told is that one, once.
        assertEquals(0L, period.readDiscontinuity())
        assertEquals(C.TIME_UNSET, period.readDiscontinuity())
        // No more offset seeks for this song, and the time bar says so.
        period.seekToUs(10_000_000)
        assertEquals("only the one request", listOf(18), h.requestedOffsets)
        assertFalse(h.lastWindow().isSeekable)
    }

    @Test
    fun aStreamThatIsTheRestOfTheSongKeepsTheOffsetSeeks() {
        val h = Harness()
        h.recordBaseAnswer(chunked)
        h.baseTimeline(C.TIME_UNSET, seekable = false)
        val period = h.period(containerSeeksTo = 0)
        period.prepare(mock<MediaPeriod.Callback>(), 0)

        seekAndDeliver(h, period, 18_000_000, streamDurationUs = 12_000_000)

        assertEquals(C.TIME_UNSET, period.readDiscontinuity())
        assertTrue(h.lastWindow().isSeekable)
        period.seekToUs(5_000_000)
        assertEquals(listOf(18, 5), h.requestedOffsets)
    }

    @Test
    fun aLengthThatDoesNotShrinkMeansTheOffsetWasIgnored() {
        val h = Harness(durationSeconds = 30)
        // The first request's length is known (the server's transcode cache), the offset one is as long.
        h.recordBaseAnswer(StreamAnswer(481_059, mapOf("Accept-Ranges" to listOf("none"))))
        h.baseTimeline(C.TIME_UNSET, seekable = false)
        val period = h.period(containerSeeksTo = 0)
        period.prepare(mock<MediaPeriod.Callback>(), 0)
        h.answers.record(10, StreamAnswer(481_059, mapOf("Accept-Ranges" to listOf("none"))))

        period.seekToUs(10_000_000)
        val child = h.children.last()
        verify(child.period).prepare(child.periodCallback.capture(), any())
        child.periodCallback.lastValue.onPrepared(child.period)

        assertEquals(0L, period.readDiscontinuity())
        period.seekToUs(20_000_000)
        assertEquals(listOf(10), h.requestedOffsets)
    }

    @Test
    fun anAnswerThatTellsNothingKeepsTheOffsetSeeks() {
        val h = Harness()
        h.recordBaseAnswer(chunked)
        h.baseTimeline(C.TIME_UNSET, seekable = false)
        val period = h.period(containerSeeksTo = 0)
        period.prepare(mock<MediaPeriod.Callback>(), 0)

        seekAndDeliver(h, period, 18_000_000, streamDurationUs = C.TIME_UNSET)

        assertEquals(C.TIME_UNSET, period.readDiscontinuity())
        assertTrue(h.lastWindow().isSeekable)
    }

    // ---- Nextcloud Music with ffmpeg (nextcloud-music-3.3.1/stream/measure-ffmpeg-flac-mp3-128*): chunked, a range answers 416,
    // transcodeOffset not declared

    private fun nextcloudAnswer(): StreamAnswer {
        val fixture = FixtureLoader.parse(
            File(RecordingSwitch.defaultOutputRoot(), "nextcloud-music-3.3.1/stream/measure-ffmpeg-flac-mp3-128.json").readText(),
            "subsonic/nextcloud-music-3.3.1/stream/measure-ffmpeg-flac-mp3-128.json"
        )
        val range = FixtureLoader.parse(
            File(RecordingSwitch.defaultOutputRoot(), "nextcloud-music-3.3.1/stream/measure-ffmpeg-flac-mp3-128-range.json").readText(),
            "subsonic/nextcloud-music-3.3.1/stream/measure-ffmpeg-flac-mp3-128-range.json"
        )
        assertEquals(416, range.response.status)
        // The length `open` returns: none when the answer has no Content-Length (the fixture is chunked).
        val length = fixture.response.headers.firstOrNull { it.first.equals("Content-Length", true) }?.second?.toLongOrNull() ?: unset
        assertEquals(unset, length)
        return StreamAnswer(length, fixture.response.headers.groupBy({ it.first }, { it.second }))
    }

    @Test
    fun aSongStartedAtASavedPositionOnAChunkedTranscodeThatRefusesRangesPlaysFromTheStartWithNoRequest() {
        val h = Harness(offsetDeclared = false)
        h.recordBaseAnswer(nextcloudAnswer())
        // The container (an MP3 with a table of contents) reads as seekable: the extractor guard makes the child's seek map
        // unseekable, so its period answers a seek to 0.
        h.baseTimeline(C.TIME_UNSET, seekable = false)
        val (period, callback) = prepareAt(h, 18_000_000)

        h.base.periodCallback.lastValue.onPrepared(h.base.period)

        assertTrue("no timeOffset request", h.requestedOffsets.isEmpty())
        assertEquals("no second stream", 1, h.children.size)
        verify(callback).onPrepared(period)
        whenever(h.base.period.selectTracks(any(), any(), any(), any(), any())).thenReturn(0L)
        val position = period.selectTracks(emptyArray<ExoTrackSelection?>(), BooleanArray(0), emptyArray<SampleStream?>(), BooleanArray(0), 18_000_000)
        assertEquals("the position shown is the one that plays", 0L, position)
        assertFalse(h.lastWindow().isSeekable)
    }

    @Test
    fun aChunkedTranscodeIsNotSeekableWhileItComesInAndSeekableOnceTheCacheHoldsItWhole() {
        val h = Harness(offsetDeclared = false)
        h.recordBaseAnswer(nextcloudAnswer())
        h.baseTimeline(C.TIME_UNSET, seekable = false)
        assertFalse(h.lastWindow().isSeekable)
        val period = h.period(containerSeeksTo = 0)
        period.prepare(mock<MediaPeriod.Callback>(), 0)
        whenever(h.base.period.bufferedPositionUs).thenReturn(C.TIME_END_OF_SOURCE)

        h.heldWhole = true
        // The stream has come in whole: the window is published again.
        period.bufferedPositionUs

        assertTrue(h.lastWindow().isSeekable)
    }

    private fun chunkedAndHeldWhole(network: Boolean = false): Pair<Harness, MediaPeriod> {
        val h = Harness(offsetDeclared = false, network = network, heldWhole = true)
        h.recordBaseAnswer(nextcloudAnswer())
        h.baseTimeline(C.TIME_UNSET, seekable = false)
        val period = h.period(containerSeeksTo = 0)
        period.prepare(mock<MediaPeriod.Callback>(), 0)
        return h to period
    }

    @Test
    fun aSeekOfAChunkedTranscodeTheCacheHoldsWholeReopensItFromTheCacheWithNoRequestAndNoNetwork() {
        val (h, period) = chunkedAndHeldWhole(network = false)
        assertTrue("seekable offline", h.lastWindow().isSeekable)

        val landed = period.seekToUs(3_000_000)

        assertEquals(3_000_000L, landed)
        assertTrue("no timeOffset request", h.requestedOffsets.isEmpty())
        // The same base source makes a second period, which opens from the cache.
        verify(h.base.source, times(2)).createPeriod(any(), any(), any())
        assertEquals("no new child source", 1, h.children.size)
        verify(h.base.source).releasePeriod(h.base.period)
    }

    @Test
    fun theReopenedStreamIsSelectedAtTheSeekPositionAndShownWhereItLands() {
        val (h, period) = chunkedAndHeldWhole()
        val callbacks = argumentCaptor<MediaPeriod.Callback>()
        // The tracks the player had selected.
        whenever(h.base.period.selectTracks(any(), any(), any(), any(), any())).thenReturn(0L)
        period.selectTracks(emptyArray<ExoTrackSelection?>(), BooleanArray(0), emptyArray<SampleStream?>(), BooleanArray(0), 0)

        period.seekToUs(3_000_000)
        verify(h.base.period, times(2)).prepare(callbacks.capture(), any())
        // The cache has a length now: the new period is a seekable one.
        h.answers.record(0, StreamAnswer(481_059, emptyMap()))
        callbacks.lastValue.onPrepared(h.base.period)

        // Nothing was selected before (no tracks), so nothing is asked of the child; no discontinuity is reported.
        assertEquals(C.TIME_UNSET, period.readDiscontinuity())
    }

    @Test
    fun aStreamNotInTheCacheIsNotReopenedAndAStreamAlreadyReadFromItIsNotReopenedAgain() {
        val h = Harness(offsetDeclared = false)
        h.recordBaseAnswer(nextcloudAnswer())
        h.baseTimeline(C.TIME_UNSET, seekable = false)
        val period = h.period(containerSeeksTo = 0)
        period.prepare(mock<MediaPeriod.Callback>(), 0)

        period.seekToUs(3_000_000)
        verify(h.base.source, times(1)).createPeriod(any(), any(), any())

        // Whole in the cache, but the base stream is the one that came from it (a length, no response) and cannot be sought.
        h.heldWhole = true
        h.answers.record(0, StreamAnswer(481_059, emptyMap()))
        period.seekToUs(5_000_000)
        verify(h.base.source, times(1)).createPeriod(any(), any(), any())
        assertTrue(h.requestedOffsets.isEmpty())
    }

    // ---- the loop and the release

    @Test
    fun theSeekChildIsReleasedWithItsPeriod() {
        val h = Harness()
        h.recordBaseAnswer(chunked)
        h.baseTimeline(C.TIME_UNSET, seekable = false)
        val period = h.period(containerSeeksTo = 0)
        period.seekToUs(18_000_000)

        h.source.releasePeriod(period)

        verify(h.children[1].source).releasePeriod(h.children[1].period)
        verify(h.children[1].source, times(1)).releaseSource(any())
    }
}
