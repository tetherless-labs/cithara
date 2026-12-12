package com.gesaracino.cithara.util

import android.net.Uri
import android.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheKeyFactory

/**
 * Cache key for the streaming cache based on what identifies the audio bytes
 * (server + song id + requested transcode quality) instead of the full URL.
 *
 * The full URL is a bad key: it carries the auth token/salt and whichever of the
 * two server addresses (local vs public) is currently in use, so the same already
 * cached track becomes a cache miss - and a duplicate cache entry - as soon as any
 * of those change. maxBitRate/format stay part of the key because a different
 * transcode really is different audio.
 *
 * The key is built from the address alone and never from [DataSpec.key] (FU-38). An outer
 * `CacheDataSource` (the read-only one over the download cache, which finds a downloaded song by
 * its address) puts its own key, the whole address, on the request it passes down, so honouring
 * that key made the player read and write under the address while the pre-cache wrote under this
 * formula: the two never shared an entry, a new sign-in made every cached song a miss, and the
 * credentials ended up in the cache index. Nothing in the app sets a key of its own for a stream
 * (`setCustomCacheKey`, `DataSpec.Builder.setKey`), so there is no deliberate key to keep. The
 * download cache is not touched: it has its own key factory (the address).
 */
private const val TAG = "StreamingCacheKeyFactory"

@UnstableApi
class StreamingCacheKeyFactory : CacheKeyFactory {
    override fun buildCacheKey(dataSpec: DataSpec): String =
        parse(dataSpec.uri)?.toString() ?: dataSpec.uri.toString()

    /** The parts of the key of a stream address: [toString] is the key itself, `server|id|bitrate|format|timeOffset`. */
    class StreamKey(
        val server: String,
        val id: String,
        val bitrate: String,
        val format: String,
        val timeOffset: String,
    ) {
        /** What every key of the song [id] of [server] starts with. */
        val songPrefix: String get() = "$server|$id|"

        override fun toString(): String = "$server|$id|$bitrate|$format|$timeOffset"
    }

    companion object {
        /** The key parts of a Subsonic stream address, or null when [uri] is not one (no id, opaque, `file:`, `content:`, ...). */
        fun parse(uri: Uri): StreamKey? {
            val scheme = uri.scheme
            if (scheme != "http" && scheme != "https") return null

            val id = try {
                uri.getQueryParameter("id")
            } catch (exception: UnsupportedOperationException) {
                // opaque uri, cannot be parsed for query parameters
                Log.d(TAG, "Opaque URI, falling back to URL-based cache key", exception)
                null
            } ?: return null

            return StreamKey(
                server = Preferences.getServerId().orEmpty(),
                id = id,
                bitrate = uri.getQueryParameter("maxBitRate").orEmpty(),
                format = uri.getQueryParameter("format").orEmpty(),
                timeOffset = uri.getQueryParameter("timeOffset").orEmpty(),
            )
        }
    }
}
