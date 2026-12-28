package com.gesaracino.cithara.ui.fragment

import android.view.View
import android.widget.TextView
import com.gesaracino.cithara.databinding.FragmentLibraryBinding
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.ui.section.SectionViews
import com.gesaracino.cithara.viewmodel.PullState

/**
 * What the Library tab's views show for the states of its five sections and its pull. While a pull runs no section says
 * "Loading…": the spinner is the sign. When no section has anything saved, the tab says one thing above them: after
 * three seconds that the server is taking longer, and once the pull has ended what happened, with Retry.
 */
object LibraryViews {
    /** @return true when the tab says what happened: no section has anything saved and a pull failed */
    @JvmStatic
    fun apply(
        bind: FragmentLibraryBinding,
        folders: SectionState?,
        albums: SectionState?,
        artists: SectionState?,
        genres: SectionState?,
        playlists: SectionState?,
        pull: PullState?,
    ): Boolean {
        val sections = listOf(
            Section(folders, bind.libraryMusicFolderSector, bind.musicFolderRecyclerView, bind.musicFolderNotice),
            Section(albums, bind.libraryAlbumSector, bind.albumRecyclerView, bind.albumNotice),
            Section(artists, bind.libraryArtistSector, bind.artistRecyclerView, bind.artistNotice),
            Section(genres, bind.libraryGenresSector, bind.genreRecyclerView, bind.genreNotice),
            Section(playlists, bind.libraryPlaylistSector, bind.playlistRecyclerView, bind.playlistNotice),
        )
        sections.forEach { it.state?.let { state -> SectionViews.apply(state, it.sector, it.content, it.notice) } }

        return PullPage.applySections(sections.map { it.state to it.notice }, pull, bind.libraryPullNotice, bind.libraryPullRetry)
    }

    private class Section(val state: SectionState?, val sector: View, val content: View, val notice: TextView)
}
