package com.gesaracino.cithara.library.podcast

import androidx.lifecycle.LiveData
import androidx.lifecycle.asLiveData
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.function.Consumer
import kotlin.coroutines.cancellation.CancellationException
import retrofit2.awaitResponse

/**
 * A queued podcast change as the screens see it. [action] is [PodcastOutbox.ADD], [PodcastOutbox.CHANNEL] or
 * [PodcastOutbox.EPISODE] for a change row, and null for the confirmation marker (which overlays nothing).
 */
data class PendingPodcastAction(
    val revision: String,
    val state: String,
    val action: String? = null,
    val id: String? = null,
    val channelId: String? = null,
    val feedUrl: String? = null,
)

object PodcastOutboxBridge {
    @OptIn(ExperimentalCoroutinesApi::class)
    @JvmStatic fun pending(): LiveData<List<PendingPodcastAction>?> {
        val changes = LibraryGraph.serverChangeCounter
        return combine(ActiveServer.serverId, changes.counts, changes.purgeCompletions) { server, _, _ -> server }
            .flatMapLatest { server ->
                if (server == null) flowOf(null) else {
                    val epoch = changes.current(server)
                    LibraryGraph.podcastOutbox.observe(server).map { rows ->
                        var result: List<PendingPodcastAction>? = null
                        if (ActiveServer.current() == server) changes.deliverIfCurrent(server, epoch, Runnable {
                            result = rows.map { row ->
                                val intent = if (row.kind == PodcastOutbox.KIND) LibraryGraph.podcastOutbox.payload(row) else null
                                PendingPodcastAction(row.revision, row.state, intent?.action, intent?.id, intent?.channelId, intent?.feedUrl)
                            }
                        })
                        result
                    }.onStart { emit(null) }
                }
            }.asLiveData()
    }

    private val refresher by lazy { PodcastRefresher() }

    /** Capture the server-scoped client and discard answers from a replaced server or selection (see [PodcastRefresher]). */
    @JvmStatic @JvmOverloads fun refreshChannels(
        retryIfNotSupported: Boolean,
        includeEpisodes: Boolean = false,
        channelId: String? = null,
        onOutcome: Consumer<Boolean>? = null,
    ): LiveData<List<com.gesaracino.cithara.subsonic.models.PodcastChannel>> =
        refresher.refreshChannels(retryIfNotSupported, includeEpisodes, channelId, onOutcome)

    /**
     * A fresh newest-episodes answer is delivered only to the same server and epoch. [retryIfNotSupported]:
     * as in [refreshChannels]. [onOutcome] gets, once, on the main thread, whether the request failed.
     */
    @JvmStatic @JvmOverloads fun refreshNewest(
        retryIfNotSupported: Boolean = false,
        onOutcome: Consumer<Boolean>? = null,
    ): LiveData<List<com.gesaracino.cithara.subsonic.models.PodcastEpisode>> = refresher.refreshNewest(retryIfNotSupported, onOutcome)

    @JvmStatic fun add(url: String?, callback: Consumer<Boolean>) = submit(callback) { server, epoch ->
        url != null && LibraryGraph.podcastOutbox.add(server, epoch, url)
    }
    @JvmStatic fun removeChannel(id: String?, callback: Consumer<Boolean>) = submit(callback) { server, epoch ->
        id != null && LibraryGraph.podcastOutbox.removeChannel(server, epoch, id)
    }
    @JvmStatic fun removeEpisode(channelId: String?, id: String?, callback: Consumer<Boolean>) = submit(callback) { server, epoch ->
        channelId != null && id != null && LibraryGraph.podcastOutbox.removeEpisode(server, epoch, channelId, id)
    }

    private fun submit(callback: Consumer<Boolean>, operation: suspend (String, Long) -> Boolean) {
        val server = ActiveServer.current()
        if (server == null) { callback.accept(false); return }
        val epoch = LibraryGraph.serverChangeCounter.current(server)
        AppCoroutines.applicationScope.launch {
            val saved = try { operation(server, epoch) } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
            withContext(DefaultDispatcherProvider.main) {
                if (ActiveServer.current() != server || !LibraryGraph.serverChangeCounter.deliverIfCurrent(server, epoch, Runnable { callback.accept(saved) })) callback.accept(false)
            }
        }
    }
}
