package com.gesaracino.cithara.library.album

import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Child

/** Availability of the track list of an album page. */
enum class TracksState {
    /** No fetch of the album has succeeded yet and one is running (or none was tried). Any cached track rows are partial and not shown. */
    LOADING,

    /** The album was fetched successfully at least once (D-3); an album may have no tracks. */
    AVAILABLE,

    /** The album was never fetched successfully and the last attempt failed (for example while offline). */
    UNAVAILABLE,

    /** The album no longer exists on the server (Subsonic error 70) and was dropped from the cache. */
    REMOVED,
}

/**
 * What the album page shows.
 *
 * @property album the album with its extras, or null while nothing is cached for it
 * @property tracks the cached tracks in disc and track order; empty unless [tracksState] is [TracksState.AVAILABLE]
 * @property tracksState whether [tracks] can be trusted, see [TracksState]
 * @property lastRefreshFailed true when [tracksState] is [TracksState.AVAILABLE] (so [tracks] are the
 *   saved ones) and the last refresh of the album failed and is not running again: the saved tracks
 *   are shown with "Couldn't update". It comes from the album's `ALBUM_DETAIL` sync state, so it
 *   also covers a user's forced refresh (pull-to-refresh), which records its failure there. False
 *   for every other state: [TracksState.UNAVAILABLE] already says the load failed.
 * @property savedTracks the songs of this album that are downloaded on this phone for the active
 *   server, in disc and track order; read only while [tracksState] is [TracksState.UNAVAILABLE]
 *   (the album fetch never succeeded and the load is offline or failed), empty otherwise. They are
 *   a part of the album, never the album: [tracks] stays empty (D-3), and a page shows them as
 *   "saved on this phone" only. See [savedOnly].
 */
data class AlbumDetail(
    val album: AlbumID3?,
    val tracks: List<Child>,
    val tracksState: TracksState,
    val lastRefreshFailed: Boolean = false,
    val savedTracks: List<Child> = emptyList(),
) {
    /** True when the page shows [savedTracks] in place of an album it could not load. */
    val savedOnly: Boolean
        get() = tracksState == TracksState.UNAVAILABLE && savedTracks.isNotEmpty()
}
