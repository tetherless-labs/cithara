package com.gesaracino.cithara.library.podcast

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.repository.ListAnswer
import com.gesaracino.cithara.repository.ListOutcome
import com.gesaracino.cithara.repository.NoListReason
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.capability.AnswerEvidence
import com.gesaracino.cithara.subsonic.capability.AnswerEvidenceClassifier
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
import com.gesaracino.cithara.subsonic.capability.ServerOperations
import com.gesaracino.cithara.subsonic.models.PodcastChannel
import com.gesaracino.cithara.subsonic.models.PodcastEpisode
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.function.Consumer
import retrofit2.Call
import kotlin.coroutines.cancellation.CancellationException
import retrofit2.awaitResponse

/**
 * The podcast list reads of the screens. A request is sent with no lock held (T2: a read never delays a local save); the
 * epoch is captured first, and the delivery is a short section that runs only while it holds. A list is one only when a
 * live ok answer holds it (see [ListAnswer]). The collaborators are given with the production defaults, so a test can use
 * its own counter, client and capabilities.
 */
class PodcastRefresher(
    private val changes: ServerChangeCounter = LibraryGraph.serverChangeCounter,
    private val activeServer: () -> String? = ActiveServer::current,
    private val clientFor: suspend (String) -> Subsonic? = LibraryGraph.remoteFactory::clientForServer,
    private val capabilities: (String) -> OperationCapabilities = { ServerOperations.forServer(it) },
) {
    /** Capture the server-scoped client and discard answers from a replaced server or selection. */
    fun refreshChannels(
        includeEpisodes: Boolean = false,
        channelId: String? = null,
        onOutcome: Consumer<Boolean>? = null,
    ): LiveData<List<PodcastChannel>> = load(ServerOperations.GET_PODCASTS, onOutcome, { client ->
        client.podcastClient.getPodcastsForRefresh(includeEpisodes, channelId)
    }) { response ->
        val nullIsEmpty = ServerPolicies.sendsEmptyPodcastListsAsNull(response.type)
        val container = response.podcasts?.takeUnless { it.sentAsNull("channel") && !nullIsEmpty }
        val channels = container?.let { it.channels.orEmpty() }
        channels?.takeUnless { includeEpisodes && it.any { channel -> channel.sentAsNull("episode") } }
    }

    /**
     * A fresh newest-episodes answer is delivered only to the same server and epoch. [onOutcome] gets, once, on the
     * main thread, whether there was no list ([ListOutcome]).
     */
    fun refreshNewest(onOutcome: Consumer<Boolean>? = null): LiveData<List<PodcastEpisode>> =
        load(ServerOperations.GET_NEWEST_PODCASTS, onOutcome, { client -> client.podcastClient.getNewestPodcastsForRefresh(20) }) { response ->
            val nullIsEmpty = ServerPolicies.sendsEmptyPodcastListsAsNull(response.type)
            response.newestPodcasts?.takeUnless { it.sentAsNull("episode") && !nullIsEmpty }?.let { it.episodes.orEmpty() }
        }

    /** One list read. [list] is the list of a live ok answer, or null when the answer holds no usable one. */
    private fun <T> load(
        operation: String,
        onOutcome: Consumer<Boolean>?,
        request: (Subsonic) -> Call<ApiResponse>,
        list: (SubsonicResponse) -> List<T>?,
    ): LiveData<List<T>> {
        val result = MutableLiveData<List<T>>()
        val server = activeServer() ?: run {
            ListOutcome.report(onOutcome, ListAnswer.NONE, NoListReason.Void)
            return result
        }
        val epoch = changes.current(server)
        AppCoroutines.applicationScope.launch(DefaultDispatcherProvider.io) {
            var delivery: List<T>? = null
            var ended = ListAnswer.NONE
            var reason: NoListReason? = null
            run read@{
                if (!capabilities(server).allows(operation)) {
                    delivery = emptyList()
                    ended = ListAnswer.LIST
                    return@read
                }
                val response = try {
                    // The call timeout: no answer came in the time a list may take.
                    reason = NoListReason.NoAnswer(FailureCause.MID_EXCHANGE)
                    kotlinx.coroutines.withTimeoutOrNull(110_000) {
                        val client = clientFor(server)
                        if (client == null) reason = NoListReason.Void
                        client?.let { request(it).awaitResponse() }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    reason = NoListReason.of(e)
                    null
                } catch (_: Exception) {
                    reason = NoListReason.Unreadable
                    null
                } ?: return@read
                val usable = if (ApiOutcomeClassifier.DEFAULT.classify(response) is ApiOutcome.Ok &&
                    response.raw().networkResponse != null && response.raw().cacheResponse == null)
                    response.body()?.subsonicResponse?.let(list) else null
                delivery = usable
                reason = NoListReason.CacheOnly
                ended = when {
                    usable != null -> ListAnswer.LIST
                    AnswerEvidenceClassifier.classify(response) is AnswerEvidence.CacheOnly -> ListAnswer.NONE
                    else -> ListAnswer.NO_LIST
                }
            }
            withContext(DefaultDispatcherProvider.main) {
                var delivered = false
                if (activeServer() == server) delivered = changes.deliverIfCurrent(server, epoch, Runnable {
                    delivered = true
                    delivery?.let { result.value = it }
                })
                // An answer for a server or an epoch that is no longer current is not an answer for the screen.
                ListOutcome.report(
                    onOutcome,
                    if (delivered) ended else ListAnswer.NONE,
                    if (delivered) reason else NoListReason.Void,
                )
            }
        }
        return result
    }
}
