package com.gesaracino.cithara.util

import android.content.Context
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download as MediaDownload
import com.gesaracino.cithara.repository.DownloadRepository
import com.gesaracino.cithara.subsonic.models.Child
import java.io.IOException

/**
 * Whether a song can play with no server: the one answer the queue's re-mapping (and later the queue start and the
 * dimmed rows) uses. A song can play from the phone when it is
 *
 * - a completed download: the Room row says completed AND Media3's download index says completed (a row without the
 *   files, or files without the row, is not playable);
 * - a file in the chosen download folder (found by artist, title and album, so it needs the [Child]);
 * - completely held by the streaming cache, under any quality (`StreamingCacheHolds`).
 *
 * "Stored on the phone" is the first two only: the song is addressed by a download address or a folder file, which is
 * what the player reads whatever the connectivity. A song that is only in the streaming cache is playable but keeps its
 * stream address, which the cache key substitution resolves offline ([OfflineStreamingCacheKeyFactory]).
 *
 * The sources are injected so the rules are testable with fakes. Every call does I/O (Room, Media3's index, the cache):
 * call it off the main thread. The batch forms read the Room rows of all the songs in one query.
 */
class OfflinePlayability(
    /** The ids, among [songIds], that have a Room row in the completed state for [serverId]. */
    private val completedRows: (serverId: String, songIds: List<String>) -> Set<String>,
    /** Whether Media3's download index says the download of the song is completed. */
    private val mediaDownloadCompleted: (serverId: String, songId: String) -> Boolean,
    /** Whether the chosen download folder has a file for the song. */
    private val folderHolds: (song: Child) -> Boolean,
    /** Whether the streaming cache holds the whole song under any quality. */
    private val cacheHolds: (serverId: String, songId: String) -> Boolean,
) {
    /** True when the song can play with no server. [song] enables the folder lookup. */
    fun isPlayableOffline(serverId: String, songId: String, song: Child? = null): Boolean =
        classify(serverId, listOf(Entry(songId, song)), includeCache = true).isNotEmpty()

    /** True when the song is a completed download or a folder file. [song] enables the folder lookup. */
    fun isStoredOnPhone(serverId: String, songId: String, song: Child? = null): Boolean =
        classify(serverId, listOf(Entry(songId, song)), includeCache = false).isNotEmpty()

    /** The ids, among [songs], that can play with no server. */
    fun playableOffline(serverId: String, songs: List<Child>): Set<String> =
        classify(serverId, songs.map { Entry(it.id, it) }, includeCache = true)

    /** The ids, among [songs], that are completed downloads or folder files. */
    fun storedOnPhone(serverId: String, songs: List<Child>): Set<String> =
        classify(serverId, songs.map { Entry(it.id, it) }, includeCache = false)

    private class Entry(val id: String, val song: Child?)

    private fun classify(serverId: String, entries: List<Entry>, includeCache: Boolean): Set<String> {
        if (entries.isEmpty()) return emptySet()
        val found = HashSet<String>()
        val rows = completedRows(serverId, entries.map { it.id })
        for (entry in entries) {
            val stored = (entry.id in rows && mediaDownloadCompleted(serverId, entry.id)) ||
                (entry.song != null && folderHolds(entry.song))
            if (stored || (includeCache && cacheHolds(serverId, entry.id))) found.add(entry.id)
        }
        return found
    }

    companion object {
        private const val COMPLETED_ROW = 1

        /** The helper over the app's real sources. */
        @UnstableApi
        @JvmStatic
        fun create(context: Context): OfflinePlayability {
            val appContext = context.applicationContext
            return OfflinePlayability(
                completedRows = { serverId, ids ->
                    DownloadRepository().getDownloads(serverId, ids)
                        .filterValues { it.downloadState == COMPLETED_ROW }.keys
                },
                mediaDownloadCompleted = { serverId, songId ->
                    try {
                        DownloadUtil.getDownloadManager(appContext).downloadIndex
                            .getDownload(DownloadIds.requestId(serverId, songId))?.state == MediaDownload.STATE_COMPLETED
                    } catch (exception: IOException) {
                        false
                    }
                },
                folderHolds = { song ->
                    Preferences.getDownloadDirectoryUri() != null && ExternalAudioReader.getUri(song) != null
                },
                cacheHolds = { serverId, songId ->
                    StreamingCacheHolds.wholeSong(DownloadUtil.getStreamingCacheForPreload(appContext), serverId, songId)
                },
            )
        }
    }
}
