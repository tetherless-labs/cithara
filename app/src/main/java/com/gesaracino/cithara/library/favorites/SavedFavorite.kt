package com.gesaracino.cithara.library.favorites

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.lifecycle.LiveData
import androidx.lifecycle.map
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.util.FavoriteRegistry
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** A null value means there is no saved row; false means a saved, unstarred row. */
@OptIn(UnstableApi::class)
object SavedFavorite {
    @JvmStatic
    fun observe(kind: FavoriteRegistry.Kind, id: String): LiveData<Boolean?> {
        if (kind == FavoriteRegistry.Kind.SONG) return observeSongs(listOf(id)).map { it[id] }
        return object : LiveData<Boolean?>() {
        private var job: Job? = null
        override fun onActive() {
            val changes = LibraryGraph.serverChangeCounter
            job = AppCoroutines.applicationScope.launch(DefaultDispatcherProvider.main) {
                combine(ActiveServer.serverId, changes.counts, changes.purgeStarts, changes.purgeCompletions) { server, _, _, _ -> server }
                    .collectLatest { server ->
                        value = null
                        if (server == null) return@collectLatest
                        val epoch = changes.current(server)
                        val rows = when (kind) {
                            FavoriteRegistry.Kind.ALBUM -> LibraryGraph.database.libraryAlbumDao().observeAlbum(server, id).map { row -> row?.let { it.starred != null } }
                            FavoriteRegistry.Kind.ARTIST -> LibraryGraph.database.libraryArtistDao().observeArtist(server, id).map { row -> row?.let { it.starred != null } }
                            FavoriteRegistry.Kind.SONG -> LibraryGraph.database.librarySongDao().observeSong(server, id).map { row -> row?.let { it.starred != null } }
                        }
                        rows.collect { saved ->
                            changes.deliverIfCurrent(server, epoch) {
                                if (ActiveServer.current() == server) value = saved
                            }
                        }
                    }
            }
        }
        override fun onInactive() {
            job?.cancel()
            job = null
        }
    }

    }

    /** One query per bounded batch, independent of how many queue rows are composed. */
    @JvmStatic
    fun observeSongs(ids: List<String>): LiveData<Map<String, Boolean>> = object : LiveData<Map<String, Boolean>>() {
        private var job: Job? = null
        private val revision = MutableStateFlow(0L)
        private val registryListener = Runnable { revision.value = revision.value + 1 }
        override fun onActive() {
            if (ids.isEmpty()) { value = emptyMap(); return }
            FavoriteRegistry.addListener(registryListener)
            val changes = LibraryGraph.serverChangeCounter
            val batches = ids.distinct().chunked(400)
            job = AppCoroutines.applicationScope.launch(DefaultDispatcherProvider.main) {
                combine(ActiveServer.serverId, changes.counts, changes.purgeStarts, changes.purgeCompletions) { server, _, _, _ -> server }
                    .collectLatest { server ->
                        value = emptyMap()
                        if (server == null) return@collectLatest
                        val epoch = changes.current(server)
                        val sources = batches.map { LibraryGraph.database.librarySongDao().observeFavorites(server, it) }
                        val rows = if (sources.isEmpty()) flowOf(emptyList()) else combine(sources) { it.flatMap { batch -> batch } }
                        val pending = LibraryGraph.database.librarySongDao().observePendingFavorites(server)
                        val completeness = LibraryGraph.database.librarySyncStateDao().observe(server, "STARRED", "all")
                        combine(rows, pending, completeness, revision) { saved, queued, state, _ ->
                            projectSongFavorites(ids, saved, queued, state?.lastSuccessAt != null)
                        }.distinctUntilChanged().collect { result ->
                            changes.deliverIfCurrent(server, epoch) {
                                if (ActiveServer.current() == server) value = result
                            }
                        }
                    }
            }
        }
        override fun onInactive() { FavoriteRegistry.removeListener(registryListener); job?.cancel(); job = null }
    }

    @JvmStatic
    fun resolve(kind: FavoriteRegistry.Kind, id: String, saved: Boolean?, fallback: Boolean): Boolean =
        if (saved == null) FavoriteRegistry.resolve(kind, id, fallback)
        else FavoriteRegistry.resolveSaved(kind, id, saved)
}

internal fun projectSongFavorites(
    ids: List<String>,
    saved: List<com.gesaracino.cithara.database.library.dao.SavedSongFavorite>,
    queued: List<com.gesaracino.cithara.database.library.dao.PendingSongFavorite>,
    complete: Boolean,
): Map<String, Boolean> {
    val result = if (complete) ids.associateWith {
        FavoriteRegistry.resolveStale(FavoriteRegistry.Kind.SONG, it, false)
    }.toMutableMap() else mutableMapOf()
    saved.forEach { result[it.id] = it.starred != null }
    val wanted = ids.toHashSet()
    queued.forEach { if (it.id in wanted) result[it.id] = it.starred }
    return result.mapValues { (id, value) -> FavoriteRegistry.resolveSaved(FavoriteRegistry.Kind.SONG, id, value) }
}
