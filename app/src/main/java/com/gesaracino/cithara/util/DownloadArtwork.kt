package com.gesaracino.cithara.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.gesaracino.cithara.glide.CustomGlideRequest
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.models.Child

/**
 * The covers of a downloaded song (SCR-18, RT-30). Glide's disk cache is keyed by cover-art id and
 * size, and the player asks for the song's own cover at the player size, which was never loaded for
 * a song that was only ever downloaded: offline the player showed a placeholder. When a download
 * completes, the player-size cover of the song's cover-art id and of its album's is kept in that
 * cache, with the key the player loads by ([CustomGlideRequest.prefetchPlayerCover]; no key change).
 *
 * Skipped while the data-saving setting is on (it makes the loads read the cache only), and for a
 * download of a server that is not the active one: the covers are asked from the active server.
 */
object DownloadArtwork {
    private const val TAG = "DownloadArtwork"

    /** The active server's id. Tests replace it (a static mock of [ActiveServer] does not reach other threads). */
    @Volatile
    @VisibleForTesting
    internal var activeServerSource: () -> String? = { ActiveServer.current() }

    /**
     * Where the album's cover-art id comes from: the saved library, read off the main thread and
     * delivered to the callback. Tests replace it.
     */
    @Volatile
    @VisibleForTesting
    internal var albumCoverSource: (albumId: String, deliver: (String?) -> Unit) -> Unit = { albumId, deliver ->
        LibraryGraph.albumRepository.cachedAlbumAsync(albumId) { album -> deliver(album?.coverArtId) }
    }

    /**
     * Keeps the covers of [song], downloaded from [serverId]. Never throws and never blocks: the
     * album's cover id is read from the saved library and prefetched when it arrives.
     */
    @JvmStatic
    fun prefetch(context: Context, serverId: String, song: Child) {
        try {
            if (Preferences.isDataSavingMode()) return
            if (serverId.isEmpty() || serverId != activeServerSource()) return

            val appContext = context.applicationContext
            val songCover = song.coverArtId?.takeIf { it.isNotEmpty() }
            onMain { CustomGlideRequest.prefetchPlayerCover(appContext, songCover) }

            val albumId = song.albumId?.takeIf { it.isNotEmpty() } ?: return
            albumCoverSource(albumId) { cover ->
                val albumCover = cover?.takeIf { it.isNotEmpty() }
                if (albumCover != null && albumCover != songCover) {
                    onMain { CustomGlideRequest.prefetchPlayerCover(appContext, albumCover) }
                }
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "covers not kept: ${e.javaClass.simpleName}")
        }
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else Handler(Looper.getMainLooper()).post(action)
    }
}
