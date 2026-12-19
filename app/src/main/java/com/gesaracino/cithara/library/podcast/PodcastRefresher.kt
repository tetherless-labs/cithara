package com.gesaracino.cithara.library.podcast

import androidx.lifecycle.LiveData
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.profile.Capabilities
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.function.Consumer
import kotlin.coroutines.cancellation.CancellationException
import retrofit2.awaitResponse

/**
 * The podcast list reads of the screens. A request is sent with no lock held (T2: a read never delays a local save); the
 * epoch is captured first, and the capability record and the delivery are short sections that run only while it holds.
 * The collaborators are given with the production defaults, so a test can use its own counter, client and capabilities.
 */
class PodcastRefresher(
    private val changes: ServerChangeCounter = LibraryGraph.serverChangeCounter,
    private val activeServer: () -> String? = ActiveServer::current,
    private val clientFor: suspend (String) -> Subsonic? = LibraryGraph.remoteFactory::clientForServer,
    private val capabilities: (String) -> Capabilities = { server -> Capabilities(serverId = { server }) },
) {
    /** Capture the server-scoped client and discard answers from a replaced server or selection. */
    fun refreshChannels(
        retryIfNotSupported: Boolean,
        includeEpisodes: Boolean = false,
        channelId: String? = null,
        onOutcome: Consumer<Boolean>? = null,
    ): LiveData<List<com.gesaracino.cithara.subsonic.models.PodcastChannel>> {
        val result = androidx.lifecycle.MutableLiveData<List<com.gesaracino.cithara.subsonic.models.PodcastChannel>>()
        val server = activeServer() ?: run { onOutcome?.accept(true); return result }
        val epoch = changes.current(server)
        AppCoroutines.applicationScope.launch(DefaultDispatcherProvider.io) {
            var answer: List<com.gesaracino.cithara.subsonic.models.PodcastChannel>? = null
            // The outcome for [onOutcome]: true unless the server answered (a server that does not have the operation answered with nothing).
            var failed = true
            // The request is sent with no lock held (T2); only the short capability steps and the delivery are fenced by the epoch.
            run read@{
                val caps = capabilities(server)
                var call = false
                if (!changes.deliverIfCurrent(server, epoch, Runnable {
                        if (retryIfNotSupported) caps.forget("getPodcasts")
                        call = caps.shouldCall("getPodcasts")
                    })) return@read
                if (!call) {
                    answer = emptyList()
                    failed = false
                    return@read
                }
                val response = try {
                    kotlinx.coroutines.withTimeoutOrNull(110_000) {
                        clientFor(server)?.podcastClient?.getPodcastsFresh(includeEpisodes, channelId)?.awaitResponse()
                    }
                } catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: return@read
                val outcome = com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier.DEFAULT.classify(response)
                // An answer of a replaced library records no capability and is not delivered.
                if (!changes.deliverIfCurrent(server, epoch, Runnable { caps.record("getPodcasts", outcome) })) return@read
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
                if (activeServer() == server) delivered = changes.deliverIfCurrent(server, epoch, Runnable {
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
    fun refreshNewest(
        retryIfNotSupported: Boolean = false,
        onOutcome: Consumer<Boolean>? = null,
    ): LiveData<List<com.gesaracino.cithara.subsonic.models.PodcastEpisode>> {
        val result = androidx.lifecycle.MutableLiveData<List<com.gesaracino.cithara.subsonic.models.PodcastEpisode>>()
        val server = activeServer() ?: run { onOutcome?.accept(true); return result }
        val epoch = changes.current(server)
        AppCoroutines.applicationScope.launch(DefaultDispatcherProvider.io) {
            var answer: List<com.gesaracino.cithara.subsonic.models.PodcastEpisode>? = null
            var failed = true
            // The request is sent with no lock held (T2); only the short capability steps and the delivery are fenced by the epoch.
            run read@{
                val caps = capabilities(server)
                var call = false
                if (!changes.deliverIfCurrent(server, epoch, Runnable {
                        if (retryIfNotSupported) caps.forget("getNewestPodcasts")
                        call = caps.shouldCall("getNewestPodcasts")
                    })) return@read
                if (!call) {
                    answer = emptyList()
                    failed = false
                    return@read
                }
                val response = try {
                    kotlinx.coroutines.withTimeoutOrNull(110_000) {
                        clientFor(server)?.podcastClient?.getNewestPodcastsFresh(20)?.awaitResponse()
                    }
                } catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: return@read
                val outcome = com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier.DEFAULT.classify(response)
                // An answer of a replaced library records no capability and is not delivered.
                if (!changes.deliverIfCurrent(server, epoch, Runnable { caps.record("getNewestPodcasts", outcome) })) return@read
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
                if (activeServer() == server) delivered = changes.deliverIfCurrent(server, epoch, Runnable {
                    delivered = true
                    answer?.let { result.value = it }
                })
                onOutcome?.accept(failed || !delivered)
            }
        }
        return result
    }
}
