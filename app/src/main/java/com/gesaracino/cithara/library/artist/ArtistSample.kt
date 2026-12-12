package com.gesaracino.cithara.library.artist

import com.gesaracino.cithara.subsonic.models.ArtistID3

/**
 * The Artists section of the Library tab: a random sample of the cached artist index and the
 * outcome of its load. The twin of [com.gesaracino.cithara.library.album.AlbumSample].
 *
 * @property artists up to the requested number of artists, in random order; empty when there are none
 * @property loadFailed the index state has an error code (any code, `AUTH` included) and no
 *   sync is running: while one runs, an error from an earlier attempt is stale
 * @property settled the load has an answer: artists, an error, a successful sync, or no session.
 *   False only while the very first load of an empty cache is still running.
 */
data class ArtistSample(
    val artists: List<ArtistID3>,
    val loadFailed: Boolean,
    val settled: Boolean,
)
