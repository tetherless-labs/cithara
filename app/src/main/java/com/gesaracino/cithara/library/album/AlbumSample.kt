package com.gesaracino.cithara.library.album

import com.gesaracino.cithara.subsonic.models.AlbumID3

/**
 * The Albums section of the Library tab: a random sample of the cached catalogue and the outcome
 * of its load.
 *
 * @property albums up to the requested number of albums, in random order; empty when there are none
 * @property loadFailed the catalogue state has an error code (any code, `AUTH` included) and no
 *   sync is running: while one runs, an error from an earlier attempt is stale
 * @property settled the load has an answer: albums, an error, a successful sync, or no session.
 *   False only while the very first load of an empty cache is still running.
 */
data class AlbumSample(
    val albums: List<AlbumID3>,
    val loadFailed: Boolean,
    val settled: Boolean,
)
