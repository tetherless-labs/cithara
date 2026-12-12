package com.gesaracino.cithara.util

import android.app.Activity
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.R
import com.gesaracino.cithara.repository.ArtistRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.ui.feedback.ActionFeedback
import com.gesaracino.cithara.ui.feedback.NotificationPermission
import com.gesaracino.cithara.ui.feedback.OfflineNotice

object ArtistDownload {

    /**
     * Downloads the artist's tracks that are not on the device yet: the same songs as play next and artist sync,
     * the artist's own tracks across its albums. Every outcome ends in a message, including why nothing was queued:
     * a snackbar on the activity, or a toast if the activity is gone by then. Finishes after the menu has closed.
     * Offline (or with the server unreachable) it does not ask the server: it queues the saved tracks at once, and
     * they wait in the Downloads screen until the connection is back (R2-3). Call on the main thread.
     */
    @JvmStatic
    @OptIn(UnstableApi::class)
    fun start(activity: Activity, artistId: String) {
        val appContext = activity.applicationContext
        val offline = OfflineNotice.isOffline()
        // Offline nothing is requested, so there is nothing to wait for: no "Loading tracks".
        if (!offline) ActionFeedback.show(activity, appContext.getString(R.string.artist_bottom_sheet_loading_tracks))

        loadSongs(offline, artistId, ArtistRepository(), onSongs = { songs ->
            if (songs.isEmpty()) {
                ActionFeedback.show(activity, appContext.getString(R.string.artist_download_no_tracks))
            } else {
                // Skips what is downloaded or already requested and honours a custom download folder.
                DownloadUtil.downloadMissing(appContext, songs, null, null) { queued ->
                    // Locked (the trial ended while the tracks loaded): ask for the unlock, never say "already downloaded".
                    if (queued == DownloadUtil.LOCKED) {
                        LockedPrompt.downloadBlocked()
                        return@downloadMissing
                    }
                    ActionFeedback.show(activity, when {
                        queued > 0 -> ActionFeedback.downloadingText(appContext.resources, queued)
                        queued == 0 -> appContext.getString(R.string.artist_download_already_downloaded)
                        else -> appContext.getString(R.string.artist_download_not_started)
                    })
                    if (queued > 0) NotificationPermission.maybeAskForDownloads(activity)
                }
            }
        }, onNone = {
            ActionFeedback.show(activity, appContext.getString(noSongsText(offline)))
        })
    }

    /**
     * The artist's songs for the download: from the saved copy with no request when [offline], else
     * from the server (which falls back to the saved copy, but then queues nothing rather than part
     * of the artist). [onNone] runs when there are none to give: nothing saved, or the load failed.
     */
    @JvmStatic
    fun loadSongs(
        offline: Boolean,
        artistId: String,
        repository: ArtistRepository,
        onSongs: (List<Child>) -> Unit,
        onNone: () -> Unit,
    ) {
        if (offline) {
            repository.getSavedArtistSongs(artistId, null, 0, { songs -> onSongs(songs) }, { onNone() })
            return
        }
        repository.getArtistAllSongs(artistId, object : ArtistRepository.ArtistSongsCallback {
            override fun onSongsCollected(songs: List<Child>) = onSongs(songs)

            // Offline, timed out, or an album failed to load: queue nothing rather than part of the artist.
            override fun onFailed(songs: List<Child>) = onNone()
        })
    }

    /** Why there is nothing to download: nothing is saved while offline, the load failed otherwise. */
    @JvmStatic
    @StringRes
    fun noSongsText(offline: Boolean): Int =
        if (offline) R.string.section_offline_nothing_saved else R.string.artist_download_load_failed
}
