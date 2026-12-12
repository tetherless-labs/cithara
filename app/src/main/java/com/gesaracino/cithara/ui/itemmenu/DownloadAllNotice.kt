package com.gesaracino.cithara.ui.itemmenu

import androidx.annotation.StringRes
import com.gesaracino.cithara.R

/**
 * What "Download" in an album sheet says when it has no songs to queue, instead of a tap that does
 * nothing (R2-3). Pure.
 */
object DownloadAllNotice {
    /**
     * [loading]: the tracks have not arrived yet. Offline nothing is requested, so the saved ones
     * are all there is: with none, the app says nothing is saved. Online an empty list means the
     * load failed.
     */
    @JvmStatic
    @StringRes
    fun noSongs(loading: Boolean, offline: Boolean): Int = when {
        loading -> R.string.artist_bottom_sheet_loading_tracks
        offline -> R.string.section_offline_nothing_saved
        else -> R.string.album_tracks_load_failed
    }
}
