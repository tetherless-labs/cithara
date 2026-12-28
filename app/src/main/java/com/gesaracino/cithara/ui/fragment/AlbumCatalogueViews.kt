package com.gesaracino.cithara.ui.fragment

import com.gesaracino.cithara.R
import com.gesaracino.cithara.databinding.FragmentAlbumCatalogueBinding
import com.gesaracino.cithara.library.album.AlbumCatalogueUiState
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.viewmodel.PullState

/**
 * What the Albums screen's empty state shows on top of [ScreenViews], which the fragment applies first, when nothing is
 * saved: Retry and what happened, once the app is offline or the last load or pull failed. While a pull runs the
 * spinner is the only sign; after three seconds the page says that the server is taking longer. With saved albums it
 * changes nothing.
 */
object AlbumCatalogueViews {
    /** @return true when the page says what happened: nothing is saved and a pull or its load failed */
    @JvmStatic
    fun apply(bind: FragmentAlbumCatalogueBinding, state: SectionState, albums: AlbumCatalogueUiState, pull: PullState): Boolean {
        return PullPage.apply(
            state, pull, bind.albumCatalogueEmptyLayout, bind.albumCatalogueEmptyTextView, bind.albumCatalogueEmptyRetry,
            emptyText = R.string.section_empty,
            // The catalogue has its own progress view.
            ownsLoading = true,
            loadRunning = albums.isRefreshing,
            nothingSaved = albums.albums.isEmpty() && when (state) {
                SectionState.NOTICE_ONLY, SectionState.UNAVAILABLE_OFFLINE, SectionState.LOADING -> true
                else -> false
            },
        )
    }
}
