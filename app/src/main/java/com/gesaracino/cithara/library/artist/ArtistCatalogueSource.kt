package com.gesaracino.cithara.library.artist

import com.gesaracino.cithara.library.sync.RefreshOrigin
import com.gesaracino.cithara.library.sync.SyncOutcome
import kotlinx.coroutines.flow.Flow

/**
 * What the artist catalogue screen needs from the library layer. [ArtistLibraryRepository] is the
 * implementation; the interface exists so the view model can be tested with a fake.
 */
interface ArtistCatalogueSource {
    /** See [ArtistLibraryRepository.observeArtistIndex]. */
    fun observeArtistIndex(reload: Flow<Unit>): Flow<ArtistCatalogueUiState>

    /** See [ArtistLibraryRepository.refreshArtistIndex]. */
    suspend fun refreshArtistIndex(force: Boolean, origin: RefreshOrigin = RefreshOrigin.AUTOMATIC): SyncOutcome

    /**
     * The read of the screen's pull: asked by the user, whatever is saved. It returns when the index was read, also in
     * network-only mode. See [ArtistLibraryRepository.pullArtistIndex].
     */
    suspend fun pullArtistIndex(): SyncOutcome = refreshArtistIndex(force = true, origin = RefreshOrigin.USER)
}
