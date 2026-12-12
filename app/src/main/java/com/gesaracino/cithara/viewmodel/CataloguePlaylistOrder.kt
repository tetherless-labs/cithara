package com.gesaracino.cithara.viewmodel

import androidx.lifecycle.LiveData
import androidx.lifecycle.MediatorLiveData
import com.gesaracino.cithara.library.catalogue.CatalogueState
import com.gesaracino.cithara.subsonic.models.Playlist

/** Applies the DAO's pin-aware order to the same server's coherent catalogue snapshot. */
object CataloguePlaylistOrder {
    @JvmStatic
    fun ordered(snapshot: LiveData<CatalogueState<Playlist>>, sorted: LiveData<List<Playlist>>, limit: Int): LiveData<List<Playlist>> =
        MediatorLiveData<List<Playlist>>().apply {
            fun update() {
                val state = snapshot.value ?: return
                val rows = state.rows.associateBy { it.id }
                val ids = LinkedHashSet<String>()
                sorted.value.orEmpty().filter { it.serverId == state.serverId && rows.containsKey(it.id) }.forEach { ids.add(it.id) }
                state.rows.forEach { ids.add(it.id) }
                value = ids.take(limit).mapNotNull(rows::get)
            }
            addSource(snapshot) { update() }
            addSource(sorted) { update() }
        }
}
