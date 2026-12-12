package com.gesaracino.cithara.util

import android.net.Uri
import androidx.annotation.GuardedBy
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.CompositeMediaSource
import androidx.media3.exoplayer.source.ForwardingTimeline
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator

/**
 * A song the app asked the server to transcode. Where the stream can be sought is decided from the
 * server's answer ([StreamSeekPolicy], MEDIA-007):
 *
 * - A stream with a length and byte ranges (an original the server sent instead, a finished
 *   transcode, a copy in the streaming cache) is sought by bytes, in the one stream.
 * - A chunked transcode that cannot be sought by bytes is sought with `timeOffset`, if the server
 *   declares `transcodeOffset` and there is a network: a child source for the position, also for the
 *   position a song starts at (a saved position, a restored queue).
 * - Otherwise the song cannot be sought and its window says so, which disables the time bar.
 *
 * With no network a `timeOffset` request is never built: it would miss the cache and fail. A server
 * whose answer to a `timeOffset` request shows it ignored the offset (see
 * [StreamSeekPolicy.offsetHonoured]) is not asked again, and the position shown is the one that plays.
 */
@OptIn(UnstableApi::class)
class TranscodingMediaSource(
        mediaItem: MediaItem,
        private val dataSourceFactory: DataSource.Factory,
        private val progressiveMediaSourceFactory: ProgressiveMediaSource.Factory,
        /** What the server answered to the requests of this item; null decides from the container alone. */
        private val answers: StreamAnswers? = null,
        /** The server declares `transcodeOffset`. */
        private val offsetDeclared: () -> Boolean = { true },
        /** The device has a network. */
        private val hasNetwork: () -> Boolean = { true },
        /** The address of the stream of a song from a time offset in whole seconds. */
        private val streamUri: (String, Int) -> Uri = { id, seconds -> MusicUtil.getStreamUri(id, seconds) },
        /**
         * The streaming cache holds this song whole. A stream received chunked is unseekable while it comes in, but
         * once the cache has all of it, opening it again gives a length: it is then sought by bytes in the cache,
         * with or without a network.
         */
        private val heldWhole: () -> Boolean = { false }
) : CompositeMediaSource<Int>() {

    @GuardedBy("this")
    private var mediaItem: MediaItem = mediaItem

    private var durationUs: Long = C.TIME_UNSET

    private val isLocal: Boolean

    // The server answered a timeOffset request with the whole song: no more are made for this item.
    @Volatile
    private var offsetIgnored = false

    // One child for the whole track, prepared once and kept until the source is released. Every
    // period starts from it, so a repeat one loop never starts from a seeked stream. A seek gets
    // its own child, owned by the period that seeked. See #383.
    private var baseSource: MediaSource? = null
    private var baseTimeline: Timeline? = null
    private var nextSeekChildId = BASE_CHILD_ID + 1

    // The duration each seek child reports of itself, by child id (a stream with a length has one).
    private val seekChildDurationsUs = HashMap<Int, Long>()

    init {
        val extras = mediaItem.mediaMetadata.extras
        val uri = mediaItem.localConfiguration?.uri
        isLocal = uri?.scheme == "content" || uri?.scheme == "file"

        // Only apply the override if it's NOT a local file
        if (!isLocal && extras != null && extras.containsKey("duration")) {
            val seconds = extras.getInt("duration")
            if (seconds > 0) {
                durationUs = Util.msToUs(seconds * 1000L)
            }
        }
    }

    @Synchronized
    override fun getMediaItem() = mediaItem

    override fun canUpdateMediaItem(mediaItem: MediaItem): Boolean {
        val current = getMediaItem().localConfiguration ?: return false
        val next = mediaItem.localConfiguration ?: return false
        return next.uri == current.uri &&
                next.imageDurationMs == current.imageDurationMs &&
                next.customCacheKey == current.customCacheKey
    }

    override fun updateMediaItem(mediaItem: MediaItem) {
        synchronized(this) { this.mediaItem = mediaItem }
        baseSource?.updateMediaItem(mediaItem)
    }

    override fun prepareSourceInternal(mediaTransferListener: TransferListener?) {
        super.prepareSourceInternal(mediaTransferListener)
        val source = progressiveMediaSourceFactory.createMediaSource(getMediaItem())
        // Assigned before the child is prepared, because the first timeline refresh can call
        // createPeriod through the player's masking source before this method returns.
        baseSource = source
        prepareChildSource(BASE_CHILD_ID, source)
    }

    override fun releaseSourceInternal() {
        super.releaseSourceInternal()
        baseSource = null
        baseTimeline = null
        seekChildDurationsUs.clear()
    }

    override fun onChildSourceInfoRefreshed(
            childSourceId: Int?,
            mediaSource: MediaSource,
            newTimeline: Timeline
    ) {
        // A seek child streams from an offset, so its window is only the remainder of the track.
        // Only the base child describes the whole track.
        if (childSourceId != BASE_CHILD_ID) {
            if (childSourceId != null && newTimeline.windowCount > 0) {
                seekChildDurationsUs[childSourceId] = newTimeline.getWindow(0, Timeline.Window()).durationUs
            }
            return
        }
        baseTimeline = newTimeline
        publishTimeline()
    }

    /**
     * Tells the player what the base stream is and whether the song can be sought: by bytes, by
     * offset, or not at all. Published again when what it rests on changes (an offset found ignored,
     * no network at a seek).
     */
    private fun publishTimeline() {
        val base = baseTimeline ?: return
        if (baseSource == null) return
        if (base.windowCount == 0) {
            refreshSourceInfo(base)
            return
        }
        val window = base.getWindow(0, Timeline.Window())
        // The placeholder every progressive source publishes first says nothing about the stream yet.
        val seekable =
                if (window.isPlaceholder) window.isSeekable
                else strategyFor(window.isSeekable) != SeekStrategy.NONE
        val timeline =
                if (durationUs != C.TIME_UNSET || seekable != window.isSeekable) {
                    DurationOverridingTimeline(base, durationUs, seekable)
                } else {
                    base
                }
        refreshSourceInfo(timeline)
    }

    private fun strategyFor(extractorSeekable: Boolean) =
            StreamSeekPolicy.decide(
                    answer = answers?.plain(0),
                    extractorSeekable = extractorSeekable,
                    local = isLocal,
                    offsetDeclared = offsetDeclared(),
                    hasNetwork = hasNetwork(),
                    offsetIgnored = offsetIgnored,
                    rangesFailed = answers?.rangesFailed(0) ?: false,
                    cacheHoldsWhole = cacheCanBeReopened()
            )

    /** The cache holds the whole song and the base stream is not already the one read from it (that would repeat for ever). */
    private fun cacheCanBeReopened() = !isLocal && answers?.plain(0)?.servedFromCache != true && heldWhole()

    /** A `timeOffset` request may be made now: never for a local file, offline, or after the server ignored one. */
    private fun canReloadWithOffset() =
            !isLocal && answers?.plain(0)?.servedFromCache != true &&
                    !offsetIgnored && offsetDeclared() && hasNetwork()

    /** The duration of the whole song, from the metadata or else from the base stream. */
    private fun fullDurationUs(): Long {
        if (durationUs != C.TIME_UNSET) return durationUs
        val base = baseTimeline ?: return C.TIME_UNSET
        if (base.windowCount == 0) return C.TIME_UNSET
        return base.getWindow(0, Timeline.Window()).durationUs
    }

    private fun offsetWasIgnored() {
        offsetIgnored = true
        publishTimeline()
    }

    override fun createPeriod(
            id: MediaSource.MediaPeriodId,
            allocator: Allocator,
            startPositionUs: Long
    ): MediaPeriod {
        val source = baseSource ?: throw IllegalStateException("Source not ready")
        val childPeriod = source.createPeriod(id, allocator, startPositionUs)
        return TranscodingMediaPeriod(childPeriod, source, id, allocator, startPositionUs)
    }

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        (mediaPeriod as TranscodingMediaPeriod).release()
    }

    override fun getMediaPeriodIdForChildMediaPeriodId(
            childSourceId: Int?,
            mediaPeriodId: MediaSource.MediaPeriodId
    ) = mediaPeriodId

    private inner class TranscodingMediaPeriod(
            private var currentPeriod: MediaPeriod,
            private var source: MediaSource,
            private val id: MediaSource.MediaPeriodId,
            private val allocator: Allocator,
            private val startPositionUs: Long
    ) : MediaPeriod, MediaPeriod.Callback {

        private var localCallback: MediaPeriod.Callback? = null
        internal var currentOffsetUs: Long = 0
        private var currentOffsetSeconds = 0
        private var isReloading = false
        private var seekChildId: Int? = null

        // The song starts at a position the base stream cannot be sought to: the child for it is made
        // before the period reports it is prepared, so the player never sees the stream from the start.
        private var startChecked = false
        private var reloadingForStart = false
        private var endReported = false

        // Where the tracks are selected when a reload from the cache is prepared (the stream starts at its own 0 otherwise).
        private var restoreAtUs = 0L

        // The offset was ignored by the server: tells the player the stream is where it plays, once.
        private var pendingDiscontinuityUs = C.TIME_UNSET

        private var lastSelections: Array<out ExoTrackSelection?>? = null
        private var lastMayRetainStreamFlags: BooleanArray? = null
        private var activeWrappers: Array<OffsetSampleStream?> = emptyArray()

        fun release() {
            source.releasePeriod(currentPeriod)
            seekChildId?.let {
                releaseChildSource(it)
                seekChildDurationsUs.remove(it)
            }
            seekChildId = null
        }

        override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
            localCallback = callback
            currentPeriod.prepare(this, positionUs)
        }

        override fun maybeThrowPrepareError() {
            // The child of a start position is what the player waits for, so its failure is the player's.
            if (!isReloading || reloadingForStart) currentPeriod.maybeThrowPrepareError()
        }

        override fun getTrackGroups() = currentPeriod.trackGroups

        override fun getStreamKeys(trackSelections: MutableList<ExoTrackSelection>) =
                currentPeriod.getStreamKeys(trackSelections)

        override fun selectTracks(
                selections: Array<out ExoTrackSelection?>,
                mayRetainStreamFlags: BooleanArray,
                streams: Array<SampleStream?>,
                streamResetFlags: BooleanArray,
                positionUs: Long
        ): Long {
            lastSelections = selections
            lastMayRetainStreamFlags = mayRetainStreamFlags

            val childStreams = arrayOfNulls<SampleStream>(streams.size)
            streams.forEachIndexed { i, stream ->
                childStreams[i] = (stream as? OffsetSampleStream)?.childStream
            }

            val startPos =
                    currentPeriod.selectTracks(
                            selections,
                            mayRetainStreamFlags,
                            childStreams,
                            streamResetFlags,
                            positionUs - currentOffsetUs
                    )

            val newWrappers = arrayOfNulls<OffsetSampleStream>(streams.size)
            for (i in streams.indices) {
                val child = childStreams[i]
                if (child == null) {
                    streams[i] = null
                } else {
                    val existingWrapper = streams[i] as? OffsetSampleStream
                    if (existingWrapper != null && existingWrapper.childStream === child) {
                        newWrappers[i] = existingWrapper
                    } else {
                        val wrapper = OffsetSampleStream(child)
                        newWrappers[i] = wrapper
                        streams[i] = wrapper
                    }
                }
            }
            activeWrappers = newWrappers

            return startPos + currentOffsetUs
        }

        override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) {
            if (!isReloading) {
                currentPeriod.discardBuffer(positionUs - currentOffsetUs, toKeyframe)
            }
        }

        override fun readDiscontinuity(): Long {
            if (isReloading) return C.TIME_UNSET
            if (pendingDiscontinuityUs != C.TIME_UNSET) {
                val position = pendingDiscontinuityUs
                pendingDiscontinuityUs = C.TIME_UNSET
                return position
            }
            val discontinuity = currentPeriod.readDiscontinuity()
            return if (discontinuity == C.TIME_UNSET) C.TIME_UNSET
            else discontinuity + currentOffsetUs
        }

        override fun seekToUs(positionUs: Long): Long {
            if (positionUs == 0L && currentOffsetUs == 0L) {
                return currentPeriod.seekToUs(positionUs)
            }

            // A stream with a length and byte ranges, a local file or a copy in the cache is sought
            // where it is, with no new request for a time offset. This also covers the music server
            // that direct plays instead of transcoding.
            val relativeUs = positionUs - currentOffsetUs
            if (relativeUs >= 0 && seeksByBytes(relativeUs)) {
                return currentPeriod.seekToUs(relativeUs) + currentOffsetUs
            }

            // Received chunked, and now whole in the streaming cache: open it again from there, where it has a length.
            if (cacheCanBeReopened()) {
                return reloadFromCache(positionUs)
            }

            if (canReloadWithOffset()) {
                return reloadSource(positionUs, forStart = false)
            }

            // Nothing can honour the seek (the server does not declare transcodeOffset, there is no
            // network, or it ignored the offset). The time bar must not offer it: say so, and let the
            // stream go where it can, with the position it reports.
            publishTimeline()
            return if (isReloading) currentOffsetUs else currentPeriod.seekToUs(maxOf(relativeUs, 0L)) + currentOffsetUs
        }

        /** The stream this period plays can be sought to [relativeUs] of itself by a request from a byte. */
        private fun seeksByBytes(relativeUs: Long): Boolean {
            if (isReloading) return false
            val extractorSeekable = currentPeriod.getAdjustedSeekPositionUs(relativeUs, SeekParameters.DEFAULT) != 0L
            return StreamSeekPolicy.byteSeekable(
                    answers?.plain(currentOffsetSeconds),
                    extractorSeekable,
                    answers?.rangesFailed(currentOffsetSeconds) ?: false
            )
        }

        override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters) =
                positionUs

        override fun getBufferedPositionUs(): Long {
            if (isReloading) return currentOffsetUs
            val buffered = currentPeriod.bufferedPositionUs
            if (buffered == C.TIME_END_OF_SOURCE) {
                // The stream has come in whole: the cache now holds it, which can make the song seekable.
                if (!endReported) {
                    endReported = true
                    publishTimeline()
                }
                return C.TIME_END_OF_SOURCE
            }
            return if (buffered == C.TIME_UNSET) C.TIME_UNSET else buffered + currentOffsetUs
        }

        override fun getNextLoadPositionUs(): Long {
            if (isReloading) return C.TIME_UNSET
            val next = currentPeriod.nextLoadPositionUs
            if (next == C.TIME_END_OF_SOURCE) return C.TIME_END_OF_SOURCE
            return if (next == C.TIME_UNSET) C.TIME_UNSET else next + currentOffsetUs
        }

        override fun reevaluateBuffer(positionUs: Long) {
            if (!isReloading) currentPeriod.reevaluateBuffer(positionUs - currentOffsetUs)
        }

        override fun continueLoading(isLoading: LoadingInfo): Boolean {
            if (isReloading) return false
            val builder = isLoading.buildUpon()
            builder.setPlaybackPositionUs(isLoading.playbackPositionUs - currentOffsetUs)
            return currentPeriod.continueLoading(builder.build())
        }

        override fun isLoading() = isReloading || currentPeriod.isLoading

        override fun onPrepared(mediaPeriod: MediaPeriod) {
            if (isReloading && mediaPeriod == currentPeriod) {
                isReloading = false
                checkTheOffsetWasHonoured()
                if (reloadingForStart) {
                    // No tracks are selected yet: the player does that next, at the start position.
                    reloadingForStart = false
                    localCallback?.onPrepared(this)
                } else {
                    val wanted = restoreAtUs
                    val landed = restoreTracks()
                    restoreAtUs = 0
                    // A stream that could not be sought where it was asked: the position shown is the one that plays.
                    if (wanted > 0 && landed != C.TIME_UNSET && kotlin.math.abs(landed - wanted) > SEEK_SLACK_US) {
                        pendingDiscontinuityUs = landed
                    }
                    localCallback?.onContinueLoadingRequested(this)
                }
            } else if (!startChecked && !isReloading && mediaPeriod == currentPeriod) {
                startChecked = true
                if (startsWhereTheStreamCannotBeSought()) {
                    reloadSource(startPositionUs, forStart = true)
                } else {
                    localCallback?.onPrepared(this)
                }
            } else {
                localCallback?.onPrepared(this)
            }
        }

        // A saved position, with a base stream that cannot be sought to it by bytes: ask for it by offset.
        private fun startsWhereTheStreamCannotBeSought(): Boolean =
                startPositionUs > 0 && currentOffsetUs == 0L &&
                        !seeksByBytes(startPositionUs) && canReloadWithOffset()

        override fun onContinueLoadingRequested(source: MediaPeriod) {
            if (!isReloading) localCallback?.onContinueLoadingRequested(this)
        }

        /**
         * Replaces the period by a new one of the base stream, which now opens from the streaming cache (a length, ranges
         * of its own), and seeks it to [positionUs] when its tracks are selected. No request to the server, no offset.
         */
        private fun reloadFromCache(positionUs: Long): Long {
            val base = baseSource ?: return currentOffsetUs
            isReloading = true
            reloadingForStart = false
            endReported = false
            currentOffsetSeconds = 0
            currentOffsetUs = 0
            restoreAtUs = positionUs

            activeWrappers.forEach { it?.childStream = null }

            source.releasePeriod(currentPeriod)
            seekChildId?.let {
                releaseChildSource(it)
                seekChildDurationsUs.remove(it)
            }
            seekChildId = null

            source = base
            val newPeriod = base.createPeriod(id, allocator, positionUs)
            currentPeriod = newPeriod
            newPeriod.prepare(this, positionUs)
            return positionUs
        }

        /**
         * Replaces the stream by one that starts at [positionUs], in whole seconds as the server counts.
         * Returns the position the new stream starts at, which the period reports.
         */
        private fun reloadSource(positionUs: Long, forStart: Boolean): Long {
            val seconds = (Util.usToMs(positionUs) / 1000).toInt()
            isReloading = true
            reloadingForStart = forStart
            endReported = false
            restoreAtUs = 0
            currentOffsetSeconds = seconds
            currentOffsetUs = Util.msToUs(seconds * 1000L)

            activeWrappers.forEach { it?.childStream = null }

            source.releasePeriod(currentPeriod)
            seekChildId?.let {
                releaseChildSource(it)
                seekChildDurationsUs.remove(it)
            }

            val item = getMediaItem()
            val newUri = streamUri(item.mediaId, seconds)
            val newMediaItem = item.buildUpon().setUri(newUri).build()

            val newSource = progressiveMediaSourceFactory.createMediaSource(newMediaItem)

            val childId = nextSeekChildId++
            seekChildId = childId
            source = newSource
            prepareChildSource(childId, newSource)

            val newPeriod = newSource.createPeriod(id, allocator, 0)
            currentPeriod = newPeriod
            newPeriod.prepare(this, 0)
            return currentOffsetUs
        }

        /**
         * The answer to a `timeOffset` request shows whether the server started the stream there: the
         * stream is shorter than the song (its own duration, or its length against an earlier
         * request's). A server that sent the whole song is not asked again, and this stream is what
         * it is, from its own start.
         */
        private fun checkTheOffsetWasHonoured() {
            val seconds = currentOffsetSeconds
            if (seconds <= 0) return
            val childId = seekChildId
            val streamDurationUs = if (childId != null) seekChildDurationsUs[childId] ?: C.TIME_UNSET else C.TIME_UNSET
            val earlier = answers?.latestKnownLengthBefore(seconds)
            val honoured = StreamSeekPolicy.offsetHonoured(
                    offsetSeconds = seconds,
                    fullDurationUs = fullDurationUs(),
                    streamDurationUs = streamDurationUs,
                    length = answers?.plain(seconds)?.length ?: C.LENGTH_UNSET.toLong(),
                    earlierOffsetSeconds = earlier?.first ?: 0,
                    earlierLength = earlier?.second ?: C.LENGTH_UNSET.toLong()
            )
            if (honoured == false) {
                currentOffsetUs = 0
                currentOffsetSeconds = 0
                if (!reloadingForStart) pendingDiscontinuityUs = 0
                offsetWasIgnored()
            }
        }

        /** Selects the tracks of the new stream again and returns the position they start at (the period's, with the offset), or unset if none. */
        private fun restoreTracks(): Long {
            val selections = lastSelections ?: return C.TIME_UNSET
            val flags = lastMayRetainStreamFlags ?: return C.TIME_UNSET

            // Ensure the selections array size matches activeWrappers size
            // to prevent ArrayIndexOutOfBoundsException during selectTracks
            val validSize = minOf(selections.size, activeWrappers.size)
            if (validSize == 0) return C.TIME_UNSET

            val childStreams = arrayOfNulls<SampleStream>(validSize)
            val streamResetFlags = BooleanArray(validSize)
            val validSelections = selections.sliceArray(0 until validSize)
            val validFlags = flags.sliceArray(0 until validSize)

            val landed = currentPeriod.selectTracks(validSelections, validFlags, childStreams, streamResetFlags, restoreAtUs)

            for (i in 0 until validSize) {
                activeWrappers[i]?.childStream = childStreams[i]
            }
            return landed
        }

        private inner class OffsetSampleStream(var childStream: SampleStream?) : SampleStream {
            override fun isReady() = childStream?.isReady ?: false
            override fun maybeThrowError() {
                childStream?.maybeThrowError()
            }

            override fun readData(
                    formatHolder: FormatHolder,
                    buffer: DecoderInputBuffer,
                    readFlags: Int
            ): Int {
                val stream = childStream ?: return C.RESULT_NOTHING_READ
                val result = stream.readData(formatHolder, buffer, readFlags)
                if (result == C.RESULT_BUFFER_READ && !buffer.isEndOfStream) {
                    buffer.timeUs += currentOffsetUs
                }
                return result
            }

            override fun skipData(positionUs: Long) =
                    childStream?.skipData(positionUs - currentOffsetUs) ?: 0
        }
    }

    /**
     * The base stream's timeline with the song's duration (when the metadata has one, the stream may
     * not) and the verdict on seeking. A stream with no seek of any kind says so, so the player offers none.
     */
    private class DurationOverridingTimeline(
            timeline: Timeline,
            private val durationUs: Long,
            private val seekable: Boolean
    ) : ForwardingTimeline(timeline) {

        override fun getWindow(
                windowIndex: Int,
                window: Window,
                defaultPositionProjectionUs: Long
        ): Window {
            super.getWindow(windowIndex, window, defaultPositionProjectionUs)
            if (durationUs != C.TIME_UNSET) window.durationUs = durationUs
            window.isSeekable = seekable
            window.isDynamic = false
            window.liveConfiguration = null
            return window
        }

        override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period {
            super.getPeriod(periodIndex, period, setIds)
            if (durationUs != C.TIME_UNSET) period.durationUs = durationUs
            return period
        }
    }

    private companion object {
        const val BASE_CHILD_ID = 0

        /** A stream sought by bytes in a constant-bitrate estimate lands near the position; further than this it did not seek. */
        const val SEEK_SLACK_US = 2_000_000L
    }
}
