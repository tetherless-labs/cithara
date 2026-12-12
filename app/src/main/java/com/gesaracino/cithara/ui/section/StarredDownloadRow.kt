package com.gesaracino.cithara.ui.section

import android.content.res.Resources
import com.gesaracino.cithara.R

/** The starred songs, albums and artists that are not downloaded yet; 0 for a type whose sync is off. */
data class MissingStarred(val songs: Int, val albums: Int, val artists: Int) {
    val total: Int get() = songs + albums + artists

    /** "12 starred songs and 2 albums": the parts that apply, joined as the language does. */
    fun describeCounts(resources: Resources): String {
        val parts = buildList {
            if (songs > 0) add(resources.getQuantityString(R.plurals.home_download_songs, songs, songs))
            if (albums > 0) add(resources.getQuantityString(R.plurals.home_download_albums, albums, albums))
            if (artists > 0) add(resources.getQuantityString(R.plurals.home_download_artists, artists, artists))
        }
        return when (parts.size) {
            0 -> ""
            1 -> parts[0]
            2 -> resources.getString(R.string.list_join_two, parts[0], parts[1])
            else -> resources.getString(R.string.list_join_three, parts[0], parts[1], parts[2])
        }
    }

    /** "12 starred songs and 2 albums aren't downloaded", the text of the download row. */
    fun describe(resources: Resources): String =
        resources.getQuantityString(R.plurals.home_download_missing, total, describeCounts(resources))
}

/**
 * Whether the user has put away the download row of Home. The row stays away until the app process
 * restarts, or until more is missing than when it was put away. Nothing is stored: a new process
 * starts with the row available again.
 */
object StarredDownloadRow {
    private var dismissed: MissingStarred? = null

    /** Puts the row away for [missing]: dismissed, or just downloaded. */
    @JvmStatic
    fun dismiss(missing: MissingStarred) {
        dismissed = missing
    }

    /** True while no count has grown past the ones the row was put away for. */
    @JvmStatic
    fun isDismissed(missing: MissingStarred): Boolean {
        val gone = dismissed ?: return false
        return missing.songs <= gone.songs && missing.albums <= gone.albums && missing.artists <= gone.artists
    }

    /** For tests: a new process. */
    internal fun forget() {
        dismissed = null
    }
}
