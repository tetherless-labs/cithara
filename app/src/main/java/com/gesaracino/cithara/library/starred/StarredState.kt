package com.gesaracino.cithara.library.starred

/**
 * One list of starred items (albums, artists or songs) and the outcome of its load. It follows the
 * rules of [com.gesaracino.cithara.library.album.AlbumListState], with the sync state of
 * `SyncResource.STARRED`.
 *
 * @property items the starred items, newest star first (a random sample for the sample variant);
 *   empty when there are none
 * @property loadFailed the starred sync state has an error code (any code, `AUTH` included) and no
 *   sync is running: while one runs, an error from an earlier attempt is stale. In network-only
 *   mode: the last request failed.
 * @property settled the load has an answer: items, an error, a successful sync, or no session.
 *   False only while the very first load of an empty cache is still running.
 */
data class StarredState<T>(
    val items: List<T>,
    val loadFailed: Boolean,
    val settled: Boolean,
)
