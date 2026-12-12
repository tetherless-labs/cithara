package com.gesaracino.cithara.library.artist

import com.gesaracino.cithara.subsonic.models.Child

/**
 * The rule that keeps only the songs of one artist when the tracks of that artist's albums are
 * collected, so a compilation does not bring in the tracks of other artists. It is shared by the
 * online path ([com.gesaracino.cithara.repository.ArtistRepository]) and the cached one
 * ([ArtistLibraryRepository.cachedArtistSongsAsync]).
 */
object ArtistSongFilter {
    /**
     * True when [song] belongs to the target artist: its `artistId` equals [artistId] (when both
     * are known), or else its artist name equals [artistName] ignoring case (when both are known).
     */
    @JvmStatic
    fun keep(song: Child, artistId: String?, artistName: String?): Boolean {
        var keep = false
        val songArtistId = song.artistId
        if (songArtistId != null && artistId != null) {
            keep = songArtistId == artistId
        }
        val songArtist = song.artist
        if (!keep && songArtist != null && artistName != null) {
            keep = songArtist.equals(artistName, ignoreCase = true)
        }
        return keep
    }
}
