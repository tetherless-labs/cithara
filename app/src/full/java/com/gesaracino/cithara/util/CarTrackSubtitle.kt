package com.gesaracino.cithara.util

import com.gesaracino.cithara.ui.adapter.AlbumTrackRows
import java.util.Locale

/**
 * The line under a track's title in an album's track list in the car: its number and its length
 * ("3 · 4:05"), and the artist only when it is not the album's own, so the same name is not
 * repeated on every row.
 */
object CarTrackSubtitle {
    private const val SEPARATOR = " · "

    /** The line, or null when there is nothing to say. Missing parts, and a zero number or length, are left out. */
    @JvmStatic
    fun of(trackNumber: Int?, durationSeconds: Int?, artist: String?, albumArtist: String?): String? {
        val parts = buildList {
            if (trackNumber != null && trackNumber > 0) add(trackNumber.toString())
            if (durationSeconds != null && durationSeconds > 0) add(length(durationSeconds))
            if (AlbumTrackRows.showArtist(artist, albumArtist)) add(artist!!.trim())
        }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(SEPARATOR)
    }

    /** m:ss, or h:mm:ss from an hour on. */
    @JvmStatic
    fun length(seconds: Int): String {
        val h = seconds / 3600
        val m = seconds % 3600 / 60
        val s = seconds % 60
        return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.ROOT, "%d:%02d", m, s)
    }
}
