package com.gesaracino.cithara.library.album

import com.gesaracino.cithara.library.sync.Freshness
import com.gesaracino.cithara.subsonic.models.AlbumID3

/** Where the album catalogue comes from. */
enum class CatalogueMode {
    /** Read from the Room cache of the active server, revalidated in the background. */
    CACHED,

    /** No cache is kept (no `server` row, or the kill switch is off): albums are read from the server in memory. */
    NETWORK_ONLY,

    /** There is no active server. */
    NO_SESSION,
}

/**
 * What the album catalogue screen shows.
 *
 * @property mode where the data comes from
 * @property albums the albums in catalogue order; list entries carry no nested extras (D-4)
 * @property isRefreshing whether a sync of the catalogue is in flight right now
 * @property freshness how old the cached catalogue is
 * @property lastSuccessAt epoch millis of the last successful sync, or null if there was none
 * @property lastErrorCode classified code ([com.gesaracino.cithara.library.remote.RemoteError.code]) of
 *   the last failed sync, or null when the last attempt did not fail
 */
data class AlbumCatalogueUiState(
    val mode: CatalogueMode,
    val albums: List<AlbumID3>,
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
     * The load has an answer to show: albums, an earlier successful sync (an empty answer is an
     * answer), a failed sync that is over, or no session. False only while the first load of an
     * empty cache runs (and while a retry of a failed one runs): the screen is then loading, not
     * "No content".
     */
    val settled: Boolean
        get() = albums.isNotEmpty() ||
            lastSuccessAt != null ||
            (lastErrorCode != null && !isRefreshing) ||
            mode == CatalogueMode.NO_SESSION

    companion object {
        /** State before the first emission of the repository: empty and refreshing. */
        val Initial = AlbumCatalogueUiState(
            mode = CatalogueMode.CACHED,
            albums = emptyList(),
            isRefreshing = true,
            freshness = Freshness.NEVER,
            lastSuccessAt = null,
            lastErrorCode = null,
        )
    }
}
