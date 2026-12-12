package com.gesaracino.cithara.viewmodel

import androidx.annotation.OptIn
import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.switchMap
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.library.catalogue.CatalogueState
import com.gesaracino.cithara.library.sync.SyncOutcome
import java.util.function.Consumer
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.ui.section.SectionStateLiveData

/** Home's playlist row observes the shared catalogue; pin and sort changes are local. */
@OptIn(markerClass = [UnstableApi::class])
class PinnedPlaylistsSection(
    playlistRepository: PlaylistRepository,
    snapshot: LiveData<CatalogueState<Playlist>>,
    isOffline: LiveData<Boolean>,
    sortOrder: String,
    private val refreshCatalogue: (Consumer<SyncOutcome>?) -> Unit,
) {
    private val sort = MutableLiveData(sortOrder)
    private val sorted = sort.switchMap { playlistRepository.getSortedPlaylistsPreview(it, LIMIT) }
    /** The row's playlists; a list with the same playlists in the same order (a resume, a rewrite) is not emitted again. */
    val items: LiveData<List<Playlist>> = distinctUntilChanged(CataloguePlaylistOrder.ordered(snapshot, sorted, LIMIT))
    val state = SectionStateLiveData.catalogue(snapshot, isOffline)

    fun reloadSort(sortOrder: String) { sort.value = sortOrder }
    fun refresh() = refreshCatalogue(null)

    /** A forced pass; [onOutcome] is told how it ended (the catalogue repository delivers it on the main thread). */
    fun refresh(onOutcome: Consumer<SyncOutcome>) = refreshCatalogue(onOutcome)

    companion object {
        const val LIMIT = 20

        /** [Playlist] has no equals, so lists are compared by what the row shows and sorts by. */
        private fun signature(playlists: List<Playlist>): List<List<Any?>> = playlists.map {
            listOf(
                it.serverId, it.id, it.name, it.duration, it.coverArtId, it.songCount, it.changed,
                it.lastPlayed, it.readonly, it.owner, it.comment, it.isUniversal,
            )
        }

        private fun distinctUntilChanged(source: LiveData<List<Playlist>>): LiveData<List<Playlist>> =
            MediatorLiveData<List<Playlist>>().apply {
                var last: List<List<Any?>>? = null
                addSource(source) { list ->
                    val now = signature(list)
                    if (now != last) {
                        last = now
                        value = list
                    }
                }
            }
    }
}
