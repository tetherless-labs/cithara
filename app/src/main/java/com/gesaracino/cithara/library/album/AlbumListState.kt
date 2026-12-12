package com.gesaracino.cithara.library.album

import com.gesaracino.cithara.subsonic.models.AlbumID3

/**
 * One server-ranked album list of the Home tab (most played, recently played, recently added)
 * and the outcome of its load.
 *
 * @property albums the list as the server ranked it; empty when there are none
 * @property loadFailed the list's sync state has an error code (any code, `AUTH` included) and no
 *   sync is running: while one runs, an error from an earlier attempt is stale. In network-only
 *   mode: the last request failed.
 * @property settled the load has an answer: albums, an error, a successful sync, or no session.
 *   False only while the very first load of an empty cache is still running.
 */
data class AlbumListState(
    val albums: List<AlbumID3>,
    val loadFailed: Boolean,
    val settled: Boolean,
)
