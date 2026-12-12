package com.gesaracino.cithara.ui.adapter

import com.gesaracino.cithara.subsonic.models.Child

/**
 * What a track row on an album page says: the disc header only when the album really has several
 * discs, and the artist only when it is not the album's own artist.
 */
object AlbumTrackRows {
    /** How many different discs the tracks are spread over. Tracks without a disc number count for none. */
    @JvmStatic
    fun discCount(songs: List<Child>): Int = songs.mapNotNull { it.discNumber }.toSet().size

    /**
     * The header of a disc goes before its first track in [songs] (the rows on screen), and only for an
     * album of two discs or more ([totalDiscs], counted over all its tracks and not just the visible ones).
     */
    @JvmStatic
    fun showDiscHeader(songs: List<Child>, position: Int, totalDiscs: Int): Boolean {
        val disc = songs.getOrNull(position)?.discNumber ?: return false
        if (totalDiscs < 2) return false
        if (position == 0) return true
        val previous = songs[position - 1].discNumber ?: return false
        return previous < disc
    }

    /**
     * The track's artist goes on its row when it differs from the album artist. When the album
     * artist is unknown nothing says they are the same, so the artist stays.
     */
    @JvmStatic
    fun showArtist(songArtist: String?, albumArtist: String?): Boolean {
        if (songArtist.isNullOrBlank()) return false
        if (albumArtist.isNullOrBlank()) return true
        return !songArtist.trim().equals(albumArtist.trim(), ignoreCase = true)
    }
}
