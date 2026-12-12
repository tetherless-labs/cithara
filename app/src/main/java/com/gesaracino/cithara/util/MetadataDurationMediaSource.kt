package com.gesaracino.cithara.util

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.source.ForwardingTimeline
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.WrappingMediaSource

/**
 * Fills in a song length the underlying stream cannot report itself.
 *
 * Some servers (e.g. gonic) deliver a transcode they performed as a chunked response with no
 * Content-Length, so ExoPlayer cannot derive the track length and the player screen shows 0:00
 * even though every list view, which reads the Subsonic metadata, shows the correct duration.
 * See issue #577.
 *
 * The metadata duration is substituted only while the stream reports none of its own, and stops
 * being applied as soon as ExoPlayer derives one. Single window progressive sources only: the
 * constructor accepts any MediaSource, but only window 0 is inspected.
 */
@OptIn(UnstableApi::class)
class MetadataDurationMediaSource @JvmOverloads constructor(
        childSource: MediaSource,
        /**
         * What the server answered to this song's requests, for a stream from a server (null for a local file, a
         * download and radio). A stream the container says can be sought, but whose answer has no length (a
         * transcode being made) or whose ranges failed, cannot be sought by bytes: its window says so, so the time
         * bar is disabled and no seek restarts the song. See [StreamSeekPolicy].
         */
        private val answers: StreamAnswers? = null
) : WrappingMediaSource(childSource) {

    private val overrideDurationUs: Long = run {
        val seconds = childSource.mediaItem.mediaMetadata.extras?.getInt("duration", 0) ?: 0
        if (seconds > 0) Util.msToUs(seconds.toLong() * 1000L) else C.TIME_UNSET
    }

    override fun onChildSourceInfoRefreshed(newTimeline: Timeline) {
        if (newTimeline.windowCount == 0) {
            refreshSourceInfo(newTimeline)
            return
        }

        val window = newTimeline.getWindow(0, Timeline.Window())
        val fill = shouldFill(window.durationUs, window.isPlaceholder, overrideDurationUs)
        val refuseSeeking = refusesSeeking(window.isSeekable, window.isPlaceholder, answers)
        val timeline =
                if (fill || refuseSeeking) {
                    DurationFillingTimeline(
                            newTimeline,
                            if (fill) overrideDurationUs else C.TIME_UNSET,
                            !refuseSeeking
                    )
                } else {
                    newTimeline
                }
        refreshSourceInfo(timeline)
    }

    companion object {
        /**
         * True only for a real timeline that reports no duration of its own, when the metadata does
         * have one.
         *
         * The placeholder timeline a progressive source publishes first has no duration either, and
         * filling that one would briefly apply the metadata duration to every item on every server.
         */
        @JvmStatic
        fun shouldFill(childDurationUs: Long, isPlaceholder: Boolean, overrideDurationUs: Long): Boolean =
                overrideDurationUs != C.TIME_UNSET &&
                        childDurationUs == C.TIME_UNSET &&
                        !isPlaceholder

        /**
         * True for a real timeline the container says is seekable while the server's answer shows it cannot be
         * sought by bytes (no length, a refused range). Without an answer, nothing is refused.
         */
        @JvmStatic
        fun refusesSeeking(childSeekable: Boolean, isPlaceholder: Boolean, answers: StreamAnswers?): Boolean =
                answers != null && childSeekable && !isPlaceholder &&
                        !StreamSeekPolicy.byteSeekable(answers.plain(0), extractorSeekable = true, rangesFailed = answers.rangesFailed(0))
    }

    /**
     * Fills the window duration and changes nothing else. Also, for a stream that cannot be sought by bytes,
     * makes the window not seekable.
     *
     * The period is deliberately left alone. The duration on screen is read from the window, while
     * a pending resume position is clamped against the period, so filling the period as well would
     * let a server declaring a duration shorter than the audio it sends pull a saved position back
     * to the declared end.
     *
     * Not TranscodingMediaSource's DurationOverridingTimeline, which also forces isSeekable: that
     * is correct for a transcode the client requested by offset, and wrong for one the server chose
     * and offers no seeking for.
     */
    private class DurationFillingTimeline(
            timeline: Timeline,
            private val durationUs: Long,
            private val keepSeekable: Boolean
    ) : ForwardingTimeline(timeline) {

        override fun getWindow(
                windowIndex: Int,
                window: Window,
                defaultPositionProjectionUs: Long
        ): Window {
            super.getWindow(windowIndex, window, defaultPositionProjectionUs)
            if (durationUs != C.TIME_UNSET) window.durationUs = durationUs
            if (!keepSeekable) window.isSeekable = false
            return window
        }
    }
}
