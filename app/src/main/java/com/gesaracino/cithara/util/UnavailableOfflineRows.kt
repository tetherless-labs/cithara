package com.gesaracino.cithara.util

import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.ui.feedback.OfflineNotice
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * OUX-3.03: which songs of a list cannot play with no server, so their rows are dimmed. Empty while online: the rows
 * look as they always did.
 *
 * [OfflinePlayability] reads Room, Media3's index and the cache, so the answer is computed on the I/O dispatcher and
 * delivered to [onChange] on the main thread; a newer request cancels the one in flight. The adapter that owns the rows
 * only has to dim the ids it is given.
 */
class UnavailableOfflineRows(
    private val owner: LifecycleOwner,
    private val onChange: (Set<String>) -> Unit,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val isOffline: () -> Boolean = { OfflineNotice.isOffline() },
    private val serverId: () -> String? = { ActiveServer.current() },
    private val playable: (serverId: String, songs: List<Child>) -> Set<String> = { id, list -> productionPlayable(id, list) },
) {
    private var songs: List<Child> = emptyList()
    private var job: Job? = null

    /** The list now on screen. */
    fun setSongs(songs: List<Child>?) {
        this.songs = songs ?: emptyList()
        refresh()
    }

    /** Recomputes for the current list, for a change of the offline state. */
    fun refresh() {
        job?.cancel()
        if (!isOffline() || songs.isEmpty()) {
            job = null
            onChange(emptySet())
            return
        }
        val list = songs
        job = owner.lifecycleScope.launch(dispatchers.main) {
            val ids = withContext(dispatchers.io) { unavailableIds(isOffline(), serverId(), list, playable) }
            onChange(ids)
        }
    }

    /** Dims again whenever the app goes offline or comes back. */
    fun observeOfflineState() {
        NetworkGraph.offlineMode.isOfflineLiveData().observe(owner) { refresh() }
    }

    companion object {
        /** The production wiring, for Java callers. */
        @JvmStatic
        fun create(owner: LifecycleOwner, onChange: java.util.function.Consumer<Set<String>>) =
            UnavailableOfflineRows(owner, { onChange.accept(it) })

        /** The ids of [songs] that cannot play offline: none while online or when the server is unknown. */
        fun unavailableIds(
            offline: Boolean,
            serverId: String?,
            songs: List<Child>,
            playable: (serverId: String, songs: List<Child>) -> Set<String>,
        ): Set<String> {
            if (!offline || serverId == null || songs.isEmpty()) return emptySet()
            val canPlay = try {
                playable(serverId, songs)
            } catch (exception: RuntimeException) {
                // An unreadable store dims nothing: a row that is wrongly dimmed is worse than one that is not.
                return emptySet()
            }
            return songs.mapNotNull { it.id }.filterTo(HashSet()) { it !in canPlay }
        }

        @androidx.annotation.OptIn(UnstableApi::class)
        internal fun productionPlayable(serverId: String, songs: List<Child>): Set<String> =
            OfflinePlayability.create(App.getContext()).playableOffline(serverId, songs)
    }
}
