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

data class PendingPodcastAction(val revision: String, val state: String)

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
                            result = rows.map { PendingPodcastAction(it.revision, it.state) }
                        })
                        result
                    }.onStart { emit(null) }
                }
            }.asLiveData()
    }

    /** Capture the server-scoped client and discard answers from a replaced server or selection. */
    @JvmStatic @JvmOverloads fun refreshChannels(
        retryIfNotSupported: Boolean,
        includeEpisodes: Boolean = false,
        channelId: String? = null,
        onOutcome: Consumer<Boolean>? = null,
    ): LiveData<List<com.gesaracino.cithara.subsonic.models.PodcastChannel>> {
        val result = androidx.lifecycle.MutableLiveData<List<com.gesaracino.cithara.subsonic.models.PodcastChannel>>()
        val server = ActiveServer.current() ?: run { onOutcome?.accept(true); return result }
        val changes = LibraryGraph.serverChangeCounter
        val epoch = changes.current(server)
        AppCoroutines.applicationScope.launch(DefaultDispatcherProvider.io) {
            var answer: List<com.gesaracino.cithara.subsonic.models.PodcastChannel>? = null
            // The outcome for [onOutcome]: true unless the server answered (a server that does not have the operation answered with nothing).
            var failed = true
            changes.commitIfCurrentSuspending(server, epoch) {
                val caps = com.gesaracino.cithara.subsonic.profile.Capabilities(serverId = { server })
                if (retryIfNotSupported) caps.forget("getPodcasts")
                if (!caps.shouldCall("getPodcasts")) {
                    answer = emptyList()
                    failed = false
                    return@commitIfCurrentSuspending
                }
                val response = try {
                    kotlinx.coroutines.withTimeoutOrNull(110_000) {
                        LibraryGraph.remoteFactory.clientForServer(server)?.podcastClient?.getPodcastsFresh(includeEpisodes, channelId)?.let {
                            it.awaitResponse()
                        }
                    }
                } catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: return@commitIfCurrentSuspending
                val outcome = com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier.DEFAULT.classify(response)
                caps.record("getPodcasts", outcome)
                if (outcome is com.gesaracino.cithara.subsonic.protocol.ApiOutcome.Ok &&
                    response.raw().networkResponse != null && response.raw().cacheResponse == null) {
                    // An ok answer without a list is the server's empty list.
                    answer = response.body()?.subsonicResponse?.podcasts?.channels ?: emptyList()
                    failed = false
                } else if (outcome is com.gesaracino.cithara.subsonic.protocol.ApiOutcome.NotSupported) {
                    answer = emptyList()
                    failed = false
                }
            }
            withContext(DefaultDispatcherProvider.main) {
                var delivered = false
                if (ActiveServer.current() == server) delivered = changes.deliverIfCurrent(server, epoch, Runnable {
                    delivered = true
                    answer?.let { result.value = it }
                })
                // An answer for a server or an epoch that is no longer current is not an answer for the screen.
                onOutcome?.accept(failed || !delivered)
            }
        }
        return result
    }

    /**
     * A fresh newest-episodes answer is delivered only to the same server and epoch. [retryIfNotSupported]:
     * as in [refreshChannels]. [onOutcome] gets, once, on the main thread, whether the request failed.
     */
    @JvmStatic @JvmOverloads fun refreshNewest(
        retryIfNotSupported: Boolean = false,
        onOutcome: Consumer<Boolean>? = null,
    ): LiveData<List<com.gesaracino.cithara.subsonic.models.PodcastEpisode>> {
        val result = androidx.lifecycle.MutableLiveData<List<com.gesaracino.cithara.subsonic.models.PodcastEpisode>>()
        val server = ActiveServer.current() ?: run { onOutcome?.accept(true); return result }
        val changes = LibraryGraph.serverChangeCounter
        val epoch = changes.current(server)
        AppCoroutines.applicationScope.launch(DefaultDispatcherProvider.io) {
            var answer: List<com.gesaracino.cithara.subsonic.models.PodcastEpisode>? = null
            var failed = true
            changes.commitIfCurrentSuspending(server, epoch) {
                val caps = com.gesaracino.cithara.subsonic.profile.Capabilities(serverId = { server })
                if (retryIfNotSupported) caps.forget("getNewestPodcasts")
                if (!caps.shouldCall("getNewestPodcasts")) {
                    answer = emptyList()
                    failed = false
                    return@commitIfCurrentSuspending
                }
                val response = try {
                    kotlinx.coroutines.withTimeoutOrNull(110_000) {
                        LibraryGraph.remoteFactory.clientForServer(server)?.podcastClient?.getNewestPodcastsFresh(20)?.awaitResponse()
                    }
                } catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: return@commitIfCurrentSuspending
                val outcome = com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier.DEFAULT.classify(response)
                caps.record("getNewestPodcasts", outcome)
                if (outcome is com.gesaracino.cithara.subsonic.protocol.ApiOutcome.Ok &&
                    response.raw().networkResponse != null && response.raw().cacheResponse == null) {
                    answer = response.body()?.subsonicResponse?.newestPodcasts?.episodes ?: emptyList()
                    failed = false
                } else if (outcome is com.gesaracino.cithara.subsonic.protocol.ApiOutcome.NotSupported) {
                    answer = emptyList()
                    failed = false
                }
            }
            withContext(DefaultDispatcherProvider.main) {
                var delivered = false
                if (ActiveServer.current() == server) delivered = changes.deliverIfCurrent(server, epoch, Runnable {
                    delivered = true
                    answer?.let { result.value = it }
                })
                onOutcome?.accept(failed || !delivered)
            }
        }
        return result
    }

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
