package com.gesaracino.cithara.library.artist

import com.gesaracino.cithara.library.album.CatalogueMode
import com.gesaracino.cithara.library.sync.Freshness
import com.gesaracino.cithara.subsonic.models.ArtistID3

/**
 * What the artist catalogue screen shows. [CatalogueMode] is shared with the album catalogue.
 *
 * @property mode where the data comes from
 * @property artists the artists in index order; they carry no albums
 * @property isRefreshing whether a sync of the artist index is in flight right now
 * @property freshness how old the cached index is
 * @property lastSuccessAt epoch millis of the last successful sync, or null if there was none
 * @property lastErrorCode classified code ([com.gesaracino.cithara.library.remote.RemoteError.code]) of
 *   the last failed sync, or null when the last attempt did not fail
 */
data class ArtistCatalogueUiState(
    val mode: CatalogueMode,
    val artists: List<ArtistID3>,
    val isRefreshing: Boolean,
    val freshness: Freshness,
    val lastSuccessAt: Long?,
    val lastErrorCode: String?,
) {
    /**
     * The outcome of the last load, for the screen's [com.gesaracino.cithara.ui.section.SectionStateLiveData]:
     * the last sync failed (any code, `AUTH` included) and none is running. While one runs, an
     * error from an earlier attempt is stale.
     */
    val loadFailed: Boolean
        get() = lastErrorCode != null && !isRefreshing

    /**
     * The load has an answer to show: artists, an earlier successful sync (an empty answer is an
     * answer), a failed sync that is over, or no session. False only while the first load of an
     * empty cache runs (and while a retry of a failed one runs): the screen is then loading, not
     * "No content".
     */
    val settled: Boolean
        get() = artists.isNotEmpty() ||
            lastSuccessAt != null ||
            (lastErrorCode != null && !isRefreshing) ||
            mode == CatalogueMode.NO_SESSION

    companion object {
        /** State before the first emission of the repository: empty and refreshing. */
        val Initial = ArtistCatalogueUiState(
            mode = CatalogueMode.CACHED,
            artists = emptyList(),
            isRefreshing = true,
            freshness = Freshness.NEVER,
            lastSuccessAt = null,
            lastErrorCode = null,
        )
    }
}
