package com.gesaracino.cithara.util

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.SeekMap

/**
 * Makes the container's seek map agree with the server's answer (MEDIA-007).
 *
 * Some containers read as seekable although the server cannot start a stream at a byte: an MP3 with a table of
 * contents, delivered chunked (no length) by a transcoder that answers a range with HTTP 416 (Nextcloud Music with
 * ffmpeg). The player then asked for that byte when a song started at a saved position, and the request failed. With
 * the server's answer in [answers], a seek map of a stream that cannot be addressed by bytes
 * ([StreamSeekPolicy.byteSeekable]) is replaced by an unseekable one with the same duration: the song starts from the
 * beginning and says so. A stream with a length (an original, a download, a copy in the cache) is left alone.
 */
@UnstableApi
class SeekGuardedExtractorsFactory(
    private val delegate: ExtractorsFactory,
    private val answers: StreamAnswers,
) : ExtractorsFactory {
    override fun createExtractors(): Array<Extractor> = wrap(delegate.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        wrap(delegate.createExtractors(uri, responseHeaders))

    private fun wrap(extractors: Array<Extractor>): Array<Extractor> =
        Array(extractors.size) { SeekGuardedExtractor(extractors[it], answers) }
}

@UnstableApi
class SeekGuardedExtractor(
    private val delegate: Extractor,
    private val answers: StreamAnswers,
) : Extractor by delegate {

    override fun init(output: ExtractorOutput) {
        delegate.init(object : ExtractorOutput by output {
            override fun seekMap(seekMap: SeekMap) = output.seekMap(guard(seekMap))
        })
    }

    private fun guard(seekMap: SeekMap): SeekMap =
        if (seekMap.isSeekable && !StreamSeekPolicy.byteSeekable(answers.plain(0), extractorSeekable = true, rangesFailed = answers.rangesFailed(0))) {
            SeekMap.Unseekable(seekMap.durationUs)
        } else {
            seekMap
        }

    override fun getUnderlyingImplementation(): Extractor = delegate.underlyingImplementation
}

/** Whether the streaming cache holds a stream whole. */
object StreamingCacheHolds {
    /** True when the cache has the whole of the stream at [uri] under the key the player writes it with (`StreamingCacheKeyFactory`). */
    @UnstableApi
    @JvmStatic
    fun whole(cache: Cache, uri: Uri?): Boolean {
        if (uri == null) return false
        val key = StreamingCacheKeyFactory.parse(uri)?.toString() ?: return false
        return wholeUnderKey(cache, key)
    }

    /** True when the cache has the whole of the entry under [key]. */
    @UnstableApi
    @JvmStatic
    fun wholeUnderKey(cache: Cache, key: String): Boolean = try {
        val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
        length > 0 && cache.isCached(key, 0, length)
    } catch (exception: RuntimeException) {
        false
    }

    /**
     * True when the cache has the whole of the song [songId] of [serverId] under any quality (any bitrate and format,
     * from its start): the keys are `server|id|bitrate|format|timeOffset`, and an entry that starts at a time offset
     * is not the whole song.
     */
    @UnstableApi
    @JvmStatic
    fun wholeSong(cache: Cache, serverId: String, songId: String): Boolean = try {
        val prefix = "$serverId|$songId|"
        cache.keys.any { key ->
            if (!key.startsWith(prefix)) return@any false
            val rest = key.substring(prefix.length).split('|')
            rest.size == 3 && (rest[2].isEmpty() || rest[2] == "0") && wholeUnderKey(cache, key)
        }
    } catch (exception: RuntimeException) {
        false
    }
}
