package com.gesaracino.cithara.library.artist

import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3

/** Availability of the album list of an artist page. */
enum class AlbumsState {
    /** No fetch of the artist has succeeded yet and one is running (or none was tried). Any cached album rows are partial and not shown. */
    LOADING,

    /** The artist was fetched successfully at least once (D-3); an artist may have no albums. */
    AVAILABLE,

    /** The artist was never fetched successfully and the last attempt failed (for example while offline). */
    UNAVAILABLE,

    /** The artist no longer exists on the server (Subsonic error 70) and was dropped from the cache. */
    REMOVED,
}

/**
 * What the artist page shows.
 *
 * @property artist the artist, or null while nothing is cached for it
 * @property albums the cached albums of the artist in server order, with extras (D-7); empty unless [albumsState] is [AlbumsState.AVAILABLE]
 * @property albumsState whether [albums] can be trusted, see [AlbumsState]
 * @property savedAlbums the saved albums of this artist (by artist id, from any list of the cache),
 *   read only while [albumsState] is [AlbumsState.UNAVAILABLE] (the artist fetch never succeeded and
 *   the load is offline or failed), empty otherwise. A part of the artist's albums, never the list
 *   (D-3): [albums] stays empty, and a page shows them as "saved on this phone" only.
 */
data class ArtistDetail(
    val artist: ArtistID3?,
    val albums: List<AlbumID3>,
    val albumsState: AlbumsState,
    val savedAlbums: List<AlbumID3> = emptyList(),
) {
    /** True when the page shows [savedAlbums] in place of an artist it could not load. */
    val savedOnly: Boolean
        get() = albumsState == AlbumsState.UNAVAILABLE && savedAlbums.isNotEmpty()
}
