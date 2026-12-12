package com.gesaracino.cithara.util

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import java.util.concurrent.ConcurrentHashMap

/** How a stream is sought, decided by [StreamSeekPolicy.decide]. */
enum class SeekStrategy {
    /** A new request from that byte (a range), or a read of the local copy: a length and ranges, a file, the cache. */
    BYTES,

    /** A new request that starts at the position (`timeOffset`, OpenSubsonic `transcodeOffset`). */
    TIME_OFFSET,

    /** No seek is possible: the time bar is disabled instead of restarting the song. */
    NONE,
}

/**
 * What the server's answer to one stream request tells about seeking: the length the data source
 * returned from `open` ([C.LENGTH_UNSET] for a chunked answer, or when it could not be told) and the
 * response headers (empty when the bytes came from a cache).
 */
class StreamAnswer(val length: Long, headers: Map<String, List<String>> = emptyMap()) {
    /** A length is known: a file or a finished transcode, not a stream that is still being made. */
    val lengthKnown: Boolean = length != C.LENGTH_UNSET.toLong() && length > 0

    /**
     * The bytes come from a cache that holds the whole stream (a download, the streaming cache): a length and no
     * response, so no headers. Such a stream is sought in the local data, never by a new request to the server.
     */
    val servedFromCache: Boolean = lengthKnown && headers.isEmpty()

    /** The server says it does not do byte ranges (`Accept-Ranges: none`, what Navidrome and Gonic send for a transcode they are still making). */
    val rangesDeclinedByHeader: Boolean =
        headers.entries.any { (name, values) -> "Accept-Ranges".equals(name, ignoreCase = true) && values.any { it.trim().equals("none", ignoreCase = true) } }
}

/**
 * The answers of the server for one media item, by the `timeOffset` (whole seconds, 0 without one) of the
 * request, as [AnswerProbingDataSource] sees them. Only a request that starts at the first byte is an
 * answer to "what does the server send for this stream"; a ranged one is what a seek by bytes costs.
 */
class StreamAnswers {
    private val plain = ConcurrentHashMap<Int, StreamAnswer>()
    private val failedRanges = ConcurrentHashMap.newKeySet<Int>()

    /** The answer to the latest request from the first byte of the stream asked at [offsetSeconds], or null before there is one. */
    fun plain(offsetSeconds: Int = 0): StreamAnswer? = plain[offsetSeconds]

    /** A request from a byte in the middle of that stream was refused with HTTP 416 (Nextcloud Music's transcode does that). */
    fun rangesFailed(offsetSeconds: Int = 0): Boolean = failedRanges.contains(offsetSeconds)

    /** The offset and length of the answer with the largest offset below [offsetSeconds] that has a length, or null. */
    fun latestKnownLengthBefore(offsetSeconds: Int): Pair<Int, Long>? =
        plain.entries
            .filter { it.key < offsetSeconds && it.value.lengthKnown }
            .maxByOrNull { it.key }
            ?.let { it.key to it.value.length }

    internal fun record(offsetSeconds: Int, answer: StreamAnswer) {
        plain[offsetSeconds] = answer
    }

    internal fun recordRangeFailure(offsetSeconds: Int) {
        failedRanges.add(offsetSeconds)
    }
}

/**
 * Where the seek strategy comes from (MEDIA-007, F-13): the answer, not the request and not the kind of
 * server.
 *
 * | the stream | strategy |
 * |---|---|
 * | a local file, or any stream with a length and byte ranges (an original, a finished transcode, a copy in the cache) | [SeekStrategy.BYTES] |
 * | chunked, no length, or ranges refused (a transcode being made): the server declares `transcodeOffset` and there is a network | [SeekStrategy.TIME_OFFSET] |
 * | the same, but the server does not declare it, there is no network, or a reload showed it ignored the offset | [SeekStrategy.NONE] |
 *
 * A local file or a stream whose bytes come whole from a cache ([StreamAnswer.servedFromCache]) never gets
 * a `timeOffset` request, with or without a network: it is sought by bytes, or not at all.
 */
object StreamSeekPolicy {

    /**
     * @param answer the plain answer of the server for this stream, null when none was seen (a local file, a test)
     * @param extractorSeekable the container, read by the extractor, can be sought at all (an MP3 without a table of contents cannot)
     * @param rangesFailed a ranged request of this stream was refused (HTTP 416)
     */
    @JvmStatic
    fun decide(
        answer: StreamAnswer?,
        extractorSeekable: Boolean,
        local: Boolean,
        offsetDeclared: Boolean,
        hasNetwork: Boolean,
        offsetIgnored: Boolean,
        rangesFailed: Boolean = false,
        /**
         * The streaming cache holds this stream whole (it was received chunked and has finished). The player opens it
         * again from the cache, where it has a length: a seek by bytes in local data, preferred to a request to the server.
         */
        cacheHoldsWhole: Boolean = false,
    ): SeekStrategy {
        // A file on the device, a download or the whole stream in the streaming cache: the local data, with
        // or without a network, and never a request for a time offset (it would be a stream the cache does not have).
        if (local || answer?.servedFromCache == true) {
            return if (extractorSeekable && !rangesFailed) SeekStrategy.BYTES else SeekStrategy.NONE
        }

        // No answer seen: nothing contradicts the container. With one, a stream without a length cannot be
        // addressed by bytes whatever the container says, and a refused range cannot be used.
        val byteRanges = extractorSeekable && !rangesFailed && (answer == null || answer.lengthKnown)
        if (cacheHoldsWhole && !byteRanges) return SeekStrategy.BYTES
        val offsetUsable = offsetDeclared && hasNetwork && !offsetIgnored

        return when {
            // A server that says no to ranges but sends a length still gets a seek by bytes if the offset is no
            // option: the HTTP source reads on to the position, which is slow but lands where it should.
            byteRanges && !(answer?.rangesDeclinedByHeader ?: false) -> SeekStrategy.BYTES
            offsetUsable -> SeekStrategy.TIME_OFFSET
            byteRanges -> SeekStrategy.BYTES
            else -> SeekStrategy.NONE
        }
    }

    /** The stream can be sought by bytes, whatever the offset: used for a period that is already playing. */
    @JvmStatic
    fun byteSeekable(answer: StreamAnswer?, extractorSeekable: Boolean, rangesFailed: Boolean = false): Boolean =
        extractorSeekable && !rangesFailed && (answer == null || answer.lengthKnown)

    /**
     * Whether a stream asked at [offsetSeconds] honoured the offset, or null when the answer cannot tell.
     *
     * The honoured stream is shorter than the whole song by about the offset: its own duration (the
     * extractor reads it from a stream with a length), or its length against that of a request that
     * started earlier ([earlierOffsetSeconds], [earlierLength]; the whole stream is offset 0). A stream
     * that is not clearly shorter, by at least half of what the offset takes off, ignored the offset.
     */
    @JvmStatic
    fun offsetHonoured(
        offsetSeconds: Int,
        fullDurationUs: Long,
        streamDurationUs: Long,
        length: Long,
        earlierOffsetSeconds: Int,
        earlierLength: Long,
    ): Boolean? {
        if (offsetSeconds <= earlierOffsetSeconds) return null
        val takenOffUs = (offsetSeconds - earlierOffsetSeconds) * 1_000_000L

        if (fullDurationUs != C.TIME_UNSET && fullDurationUs > 0 && streamDurationUs != C.TIME_UNSET && streamDurationUs > 0) {
            val expectedDurationUs = fullDurationUs - offsetSeconds * 1_000_000L
            // Half way between "the offset was ignored" (the whole song) and "honoured" (the rest of it).
            return streamDurationUs <= expectedDurationUs + takenOffUs / 2
        }

        if (length > 0 && earlierLength > 0) {
            val shrink = if (fullDurationUs != C.TIME_UNSET && fullDurationUs > 0) takenOffUs.toDouble() / fullDurationUs else 0.1
            return length <= earlierLength * (1.0 - shrink / 2)
        }
        return null
    }

    /** The `timeOffset` of a stream address in whole seconds, 0 when it has none. */
    @JvmStatic
    fun offsetSecondsOf(uri: Uri?): Int =
        try {
            uri?.getQueryParameter("timeOffset")?.toIntOrNull() ?: 0
        } catch (exception: UnsupportedOperationException) {
            0
        }
}

/**
 * Notes, for [StreamAnswers], what the server answers to every request from the first byte (its length and
 * headers) and whether a ranged request was refused with HTTP 416. It sits above everything else in the
 * chain, so what it sees is what the player gets, from the server or from the cache.
 */
@UnstableApi
class AnswerProbingDataSource(
    private val upstream: DataSource,
    private val answers: StreamAnswers,
) : DataSource {
    private var offsetSeconds = 0
    private var fromFirstByte = false
    private var length = C.LENGTH_UNSET.toLong()
    private var headersSeen = true
    private var remaining = C.LENGTH_UNSET.toLong()

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        offsetSeconds = StreamSeekPolicy.offsetSecondsOf(dataSpec.uri)
        fromFirstByte = dataSpec.position == 0L
        headersSeen = true
        remaining = C.LENGTH_UNSET.toLong()
        // A server that answered a range with HTTP 416 is not asked again: the stream is read from its start up to the byte.
        return openSkipping(dataSpec, if (!fromFirstByte && answers.rangesFailed(offsetSeconds)) dataSpec.position else 0L)
    }

    /** Opens [dataSpec], from its start and reading on to its position when [skip] is above 0 (a server that cannot do ranges). */
    private fun openSkipping(dataSpec: DataSpec, skip: Long): Long {
        val spec = if (skip > 0) dataSpec.buildUpon().setPosition(0).setLength(C.LENGTH_UNSET.toLong()).build() else dataSpec
        var opened = try {
            upstream.open(spec)
        } catch (exception: java.io.IOException) {
            if (!fromFirstByte && skip == 0L && refusedRange(exception)) {
                // The server refuses ranges (Nextcloud Music's transcode: HTTP 416): remember, and read the stream on to the byte.
                answers.recordRangeFailure(offsetSeconds)
                try {
                    upstream.close()
                } catch (ignored: java.io.IOException) {
                }
                return openSkipping(dataSpec, dataSpec.position)
            }
            throw exception
        }
        if (skip > 0) {
            skipBytes(skip)
            if (opened != C.LENGTH_UNSET.toLong()) opened = maxOf(opened - skip, 0L)
        }
        if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            remaining = dataSpec.length
            opened = remaining
        }
        if (fromFirstByte) {
            length = opened
            val headers = upstream.responseHeaders
            answers.record(offsetSeconds, StreamAnswer(opened, headers))
            // With the streaming cache on the response may only arrive inside read.
            headersSeen = headers.isNotEmpty()
        }
        return opened
    }

    private fun skipBytes(count: Long) {
        val scratch = ByteArray(8 * 1024)
        var left = count
        while (left > 0) {
            val read = upstream.read(scratch, 0, minOf(scratch.size.toLong(), left).toInt())
            if (read == C.RESULT_END_OF_INPUT) {
                throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            }
            left -= read
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val wanted = if (remaining == C.LENGTH_UNSET.toLong()) length else minOf(length.toLong(), remaining).toInt()
        val read = upstream.read(buffer, offset, wanted)
        if (read > 0 && remaining != C.LENGTH_UNSET.toLong()) remaining -= read
        if (!headersSeen) {
            val headers = upstream.responseHeaders
            if (headers.isNotEmpty()) {
                headersSeen = true
                answers.record(offsetSeconds, StreamAnswer(this.length, headers))
            }
        }
        return read
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() = upstream.close()

    private fun refusedRange(exception: Throwable): Boolean {
        var cause: Throwable? = exception
        var depth = 0
        while (cause != null && depth++ < 8) {
            if (cause is HttpDataSource.InvalidResponseCodeException && cause.responseCode == 416) return true
            cause = cause.cause
        }
        return false
    }

    class Factory(
        private val upstream: DataSource.Factory,
        private val answers: StreamAnswers,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = AnswerProbingDataSource(upstream.createDataSource(), answers)
    }
}
