package com.gesaracino.cithara.util

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.ContentMetadata

/**
 * The key the player reads the streaming cache with: [StreamingCacheKeyFactory]'s, except while the
 * app is offline (no network at all, or the server is unreachable: `OfflineMode.current()`) and the
 * song is not fully cached under that key.
 *
 * With no network the app asks for the untranscoded file (`format=raw`, `maxBitRate=0`: there is no
 * network type whose Wi-Fi or mobile setting applies), while a song cached on Wi-Fi or on mobile data
 * is stored under the quality of that network's setting. Without this, a song cached as a 192 kbps
 * mp3 would be a miss offline although its audio is right there. Offline, then, a song that is not
 * fully cached under the exact key is looked up under its other keys (same server, same song, same
 * time offset) and the fully cached one with the most bytes is played. Online the exact key always
 * wins and nothing is substituted: a quality that is asked for is the one that is fetched. The
 * pre-cache writes with [StreamingCacheKeyFactory] itself, so a written entry is always the exact one.
 *
 * With a network up and the server unreachable the address carries the settings of that network, and the exact
 * key still wins when it is fully cached; another quality is substituted only when it is not.
 */
@UnstableApi
class OfflineStreamingCacheKeyFactory(
    private val cache: Cache,
    private val isOffline: () -> Boolean,
) : CacheKeyFactory {
    private val formula = StreamingCacheKeyFactory()

    override fun buildCacheKey(dataSpec: DataSpec): String {
        val exact = formula.buildCacheKey(dataSpec)
        val wanted = StreamingCacheKeyFactory.parse(dataSpec.uri) ?: return exact
        if (!isOffline()) return exact
        if (isFullyCached(exact)) return exact

        val prefix = wanted.songPrefix
        var best: String? = null
        var bestLength = -1L
        for (key in cache.keys) {
            if (!key.startsWith(prefix)) continue
            val rest = key.substring(prefix.length).split('|')
            // bitrate|format|timeOffset: a key of another shape is not this song's.
            if (rest.size != 3 || rest[2] != wanted.timeOffset) continue
            val length = fullLength(key)
            if (length > bestLength) {
                best = key
                bestLength = length
            }
        }
        return best ?: exact
    }

    private fun isFullyCached(key: String): Boolean = fullLength(key) >= 0

    /** The length of the entry when the cache holds all of it, -1 otherwise. */
    private fun fullLength(key: String): Long {
        val length = ContentMetadata.getContentLength(cache.getContentMetadata(key))
        return if (length != C.LENGTH_UNSET.toLong() && length > 0 && cache.isCached(key, 0, length)) length else -1L
    }
}
