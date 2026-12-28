package com.gesaracino.cithara.library.album

import com.gesaracino.cithara.library.sync.RefreshOrigin
import com.gesaracino.cithara.library.sync.SyncOutcome
import kotlinx.coroutines.flow.Flow

/**
 * What the album catalogue screen needs from the library layer. [AlbumLibraryRepository] is the
 * implementation; the interface exists so the view model can be tested with a fake.
 */
interface AlbumCatalogueSource {
    /** See [AlbumLibraryRepository.observeCatalogue]. */
    fun observeCatalogue(reload: Flow<Unit>): Flow<AlbumCatalogueUiState>

    /** See [AlbumLibraryRepository.refreshCatalogue]. */
    suspend fun refreshCatalogue(force: Boolean, origin: RefreshOrigin = RefreshOrigin.AUTOMATIC): SyncOutcome

    /**
     * The read of the screen's pull: asked by the user, whatever is saved. It returns when the catalogue was read, also
     * in network-only mode. See [AlbumLibraryRepository.pullCatalogue].
     */
    suspend fun pullCatalogue(): SyncOutcome = refreshCatalogue(force = true, origin = RefreshOrigin.USER)
}
