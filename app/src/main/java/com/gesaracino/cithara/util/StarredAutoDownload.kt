package com.gesaracino.cithara.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.subsonic.models.Child

/**
 * The one decision "a star was saved: download it now?". Every place that stars something calls
 * it once the star is saved, online or offline, so the three "Sync starred ..." switches behave
 * the same from a sheet, a page, the notification heart or Android Auto.
 *
 * Offline is covered by calling it at once: a song goes to the download queue, which holds it
 * while the app is offline or "Download only on Wi-Fi" asks to wait (see [DownloadGate]) and starts
 * it by itself when the network is back. An album or artist takes its songs from the saved
 * library; see [StarredSync.syncAlbum]. Unstarring never calls this, so it never deletes anything.
 */
object StarredAutoDownload {
    enum class Kind { SONG, ALBUM, ARTIST }

    /** What happens when the decision is yes. Replaceable so the decision can be tested alone. */
    internal interface Downloader {
        fun song(context: Context, song: Child)
        fun album(context: Context, albumId: String, force: Boolean)
        fun artist(context: Context, artistId: String, force: Boolean)
    }

    @OptIn(UnstableApi::class)
    private val real = object : Downloader {
        // DownloadUtil and StarredSync want the main thread; the notification heart answers on another one.
        @OptIn(UnstableApi::class)
        override fun song(context: Context, song: Child) = onMain {
            DownloadUtil.downloadMissing(context, listOf(song), null, null) { }
        }

        override fun album(context: Context, albumId: String, force: Boolean) =
            onMain { StarredSync.syncAlbum(context, albumId, force) }

        override fun artist(context: Context, artistId: String, force: Boolean) =
            onMain { StarredSync.syncArtist(context, artistId, force) }

        private fun onMain(block: () -> Unit) {
            if (Looper.myLooper() == Looper.getMainLooper()) block() else Handler(Looper.getMainLooper()).post(block)
        }
    }

    /** A saved star on a song. Call after the star is saved (not for an unstar). */
    @JvmStatic
    fun onSongStarred(context: Context, song: Child?) {
        decide(Kind.SONG, song, null, Preferences.isStarredSyncEnabled(), context, real)
    }

    /** A saved star on an album. */
    @JvmStatic
    fun onAlbumStarred(context: Context, albumId: String?) {
        decide(Kind.ALBUM, null, albumId, Preferences.isStarredAlbumsSyncEnabled(), context, real)
    }

    /** A saved star on an artist. */
    @JvmStatic
    fun onArtistStarred(context: Context, artistId: String?) {
        decide(Kind.ARTIST, null, artistId, Preferences.isStarredArtistsSyncEnabled(), context, real)
    }

    /**
     * An album star the server has just confirmed (an offline star that was sent). The server answered
     * a moment ago, so the songs lookup skips the failure cooldown left by the offline attempt.
     */
    @JvmStatic
    fun onAlbumStarConfirmed(context: Context, albumId: String?) {
        decide(Kind.ALBUM, null, albumId, Preferences.isStarredAlbumsSyncEnabled(), context, real, force = true)
    }

    /** An artist star the server has just confirmed; see [onAlbumStarConfirmed]. */
    @JvmStatic
    fun onArtistStarConfirmed(context: Context, artistId: String?) {
        decide(Kind.ARTIST, null, artistId, Preferences.isStarredArtistsSyncEnabled(), context, real, force = true)
    }

    /** True when the download was started. [enabled] is the switch that belongs to [kind]. */
    internal fun decide(
        kind: Kind, song: Child?, id: String?, enabled: Boolean, context: Context, downloader: Downloader, force: Boolean = false,
    ): Boolean {
        if (!enabled) return false
        when (kind) {
            Kind.SONG -> downloader.song(context, song ?: return false)
            Kind.ALBUM -> downloader.album(context, id?.takeIf { it.isNotEmpty() } ?: return false, force)
            Kind.ARTIST -> downloader.artist(context, id?.takeIf { it.isNotEmpty() } ?: return false, force)
        }
        return true
    }
}
