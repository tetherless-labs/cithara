package com.gesaracino.cithara.library.podcast

import androidx.annotation.Keep
import com.gesaracino.cithara.database.outbox.OutboxDao
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.OutboxDelivery
import com.gesaracino.cithara.library.outbox.OutboxHandler
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.PodcastChannel
import com.gesaracino.cithara.subsonic.capability.ServerOperations
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import com.google.gson.Gson
import java.security.MessageDigest
import kotlin.coroutines.cancellation.CancellationException
import retrofit2.Response
import retrofit2.awaitResponse

@Keep
data class PodcastIntent(val action: String, val id: String?, val channelId: String?, val feedUrl: String?,
    /** Why the server refused the change (the classified code, e.g. `SUBSONIC_50`); null while it is not refused. */
    val reason: String? = null)

/** A channel removal supersedes unsent episode removals under the same server fence. */
class PodcastOutbox(
    private val dao: OutboxDao,
    private val store: OutboxStore,
    private val remote: LibraryRemoteDataSourceFactory,
    private val writer: OutboxWriteClient,
    private val canCall: (String, String) -> Boolean = { server, operation -> ServerOperations.forServer(server).allows(operation) },
    private val sendWrite: suspend (String, String, WriteOperation, List<Pair<String, String>>) -> WriteResult = writer::send,
    private val readFresh: suspend (String) -> Response<ApiResponse>? = { server ->
        OutboxDelivery.clientFor(server, remote::clientForServer)?.podcastClient?.getPodcastsFresh(true, null)
            ?.let { call -> OutboxDelivery.started(server) { call.awaitResponse() } }
    },
) : OutboxHandler {
    override val kind = KIND
    private val gson = Gson()
    fun observe(server: String) = dao.observeKinds(server, kind, CONFIRMED_KIND)
    fun payload(row: OutboxEntry): PodcastIntent? = try { gson.fromJson(row.payload, PodcastIntent::class.java) } catch (_: RuntimeException) { null }
    private fun channelKey(id: String) = "podcast-channel:$id"
    private fun channelDelete(id: String) = "podcast-remove-channel:$id"
    private fun removedChannel(id: String) = "podcast-removed-channel:$id"

    suspend fun add(server: String, epoch: Long, url: String): Boolean {
        if (url.isBlank()) return false
        val hash = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        val operation = "podcast-add:$hash"
        return enqueue(server, epoch, operation, operation, PodcastIntent(ADD, null, null, url)) {
            checkExisting(dao.get(server, operation))
        }
    }

    suspend fun removeChannel(server: String, epoch: Long, channelId: String): Boolean {
        if (channelId.isBlank()) return false
        val operation = channelDelete(channelId)
        return enqueue(server, epoch, operation, channelKey(channelId), PodcastIntent(CHANNEL, channelId, channelId, null)) {
            if (dao.get(server, removedChannel(channelId)) != null) throw CannotQueue()
            checkExisting(dao.get(server, operation))
            for (row in dao.forKey(server, channelKey(channelId))) {
                if (row.kind == kind && payload(row)?.action == EPISODE)
                    dao.acknowledge(server, row.operationId, row.revision)
            }
        }
    }

    suspend fun removeEpisode(server: String, epoch: Long, channelId: String, episodeId: String): Boolean {
        if (channelId.isBlank() || episodeId.isBlank()) return false
        val operation = "podcast-remove-episode:$episodeId"
        return try {
            store.enqueue(server, epoch, operation, kind, channelKey(channelId),
                gson.toJson(PodcastIntent(EPISODE, episodeId, channelId, null)), System.currentTimeMillis()) {
                if (dao.get(server, channelDelete(channelId)) != null || dao.get(server, removedChannel(channelId)) != null) throw ChannelRemoved()
                checkExisting(dao.get(server, operation))
            }
        } catch (_: ChannelRemoved) { false } catch (_: CannotQueue) { false } catch (_: AlreadyQueued) { true }
    }

    private suspend fun enqueue(server: String, epoch: Long, operation: String, key: String, value: PodcastIntent,
        projection: suspend () -> Unit): Boolean = try {
        store.enqueue(server, epoch, operation, kind, key, gson.toJson(value), System.currentTimeMillis(), projection = projection)
    } catch (_: CannotQueue) { false } catch (_: AlreadyQueued) { true }

    private fun checkExisting(row: OutboxEntry?) {
        if (row == null) return
        // A refused row, or one waiting for sign-in, is replaced by the new tap with a new pending revision.
        if (row.state == "refused" || row.state == "auth") return
        throw AlreadyQueued()
    }

    override suspend fun send(entry: OutboxEntry): WriteResult {
        val value = payload(entry) ?: return WriteResult.Refused(entry.revision, "INVALID_PAYLOAD")
        val result = attempt(entry, value)
        // The classified refusal stays on the exact revision that was sent (a replaced one is not touched); a later answer clears it.
        val reason = (result as? WriteResult.Refused)?.code
        if (reason != value.reason) dao.updatePayload(entry.serverId, entry.operationId, entry.revision, gson.toJson(value.copy(reason = reason)))
        return result
    }

    private suspend fun attempt(entry: OutboxEntry, value: PodcastIntent): WriteResult {
        val operation = when (value.action) {
            ADD -> WriteOperation.CREATE_PODCAST_CHANNEL
            CHANNEL -> WriteOperation.DELETE_PODCAST_CHANNEL
            EPISODE -> WriteOperation.DELETE_PODCAST_EPISODE
            else -> return WriteResult.Refused(entry.revision, "INVALID_PAYLOAD")
        }
        val parameter = if (value.action == ADD) value.feedUrl?.let { "url" to it } else value.id?.let { "id" to it }
        if (parameter == null) return WriteResult.Refused(entry.revision, "INVALID_PAYLOAD")
        if (!canCall(entry.serverId, operation.path)) return WriteResult.Refused(entry.revision, "NOT_SUPPORTED")
        val result = sendWrite(entry.serverId, entry.revision, operation, listOf(parameter))
        // A channel add is not idempotent and has no pre-read. After dispatch a 502 or 504 without a Subsonic answer is ambiguous
        // (RFC 9110 15.6.3, 15.6.5): the gateway may have forwarded the request and the server applied it. It is reconciled against
        // a fresh channel list, never sent again blindly. The removals set a state, so they keep the retry.
        if (value.action == ADD && result is WriteResult.Retryable && result.code in AMBIGUOUS_GATEWAY_CODES)
            return WriteResult.Uncertain(result.revision, result.code)
        // Error 70 (not found) on a removal proves nothing by itself: a server can answer it for an operation it lacks. Only
        // a complete, fresh list without the channel or episode shows that the removal is done.
        if (result is WriteResult.Refused && result.code == "SUBSONIC_70" && value.action != ADD) {
            val channels = freshChannels(entry.serverId)
            return when (channels?.let { isListed(it, value) }) {
                false -> WriteResult.Confirmed(entry.revision)
                true -> result
                null -> WriteResult.Uncertain(entry.revision, result.code)
            }
        }
        return result
    }

    override suspend fun confirmed(entry: OutboxEntry) {
        val value = payload(entry) ?: return
        dao.put(entry.copy(operationId = REFRESH_ID, kind = CONFIRMED_KIND,
            orderingKey = REFRESH_ID, payload = "{}", state = "confirmed"))
        if (value.action == CHANNEL && !value.id.isNullOrBlank()) {
            val key = removedChannel(value.id)
            dao.put(entry.copy(operationId = key, kind = REMOVED_KIND, orderingKey = key, state = "confirmed"))
        }
    }

    override suspend fun reconcile(entry: OutboxEntry): WriteResult? {
        val value = payload(entry) ?: return WriteResult.Refused(entry.revision, "INVALID_PAYLOAD")
        val channels = freshChannels(entry.serverId) ?: return null
        return when (value.action) {
            // The complete fresh channel list proves the requested subscription exists; it need
            // not prove which caller created it. Missing URLs or duplicate matches stay ambiguous.
            ADD -> if (!value.feedUrl.isNullOrBlank() && channels.none { it.url.isNullOrBlank() } && channels.count { it.url == value.feedUrl } == 1) WriteResult.Confirmed(entry.revision) else null
            CHANNEL, EPISODE -> when (isListed(channels, value)) {
                false -> WriteResult.Confirmed(entry.revision)
                true -> WriteResult.Retryable(entry.revision, "STILL_PRESENT")
                null -> null
            }
            else -> WriteResult.Refused(entry.revision, "INVALID_PAYLOAD")
        }
    }

    /** The server's complete, fresh channel list with its episodes; null when no usable list was read. */
    private suspend fun freshChannels(server: String): List<PodcastChannel>? {
        if (!canCall(server, "getPodcasts")) return null
        val response = try { readFresh(server) } catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: return null
        if (ApiOutcomeClassifier.DEFAULT.classify(response) !is ApiOutcome.Ok || response.raw().networkResponse == null || response.raw().cacheResponse != null) return null
        val answer = response.body()?.subsonicResponse ?: return null
        val podcasts = answer.podcasts ?: return null
        // A list sent as null is not an empty list, except where the server that answered sends its empty list so.
        if (podcasts.sentAsNull("channel") && !ServerPolicies.sendsEmptyPodcastListsAsNull(answer.type)) return null
        val channels = podcasts.channels.orEmpty()
        return channels.takeUnless { list -> list.any { it.id.isNullOrBlank() } }
    }

    /**
     * Whether [channels] still holds what the removal [value] is about; null when the list cannot tell. An episode the
     * server lists with the status `deleted` is gone: some servers keep such rows.
     */
    private fun isListed(channels: List<PodcastChannel>, value: PodcastIntent): Boolean? {
        if (value.action == CHANNEL) return channels.any { it.id == value.id }
        val channel = channels.firstOrNull { it.id == value.channelId } ?: return false
        val episodes = channel.episodes ?: return null
        if (episodes.any { it.id.isNullOrBlank() }) return null
        return episodes.any { it.id == value.id && it.status != DELETED_STATUS }
    }
    /**
     * Drops a queued podcast addition or removal on the person's request: the row was its only projection, so
     * the channel list is the server's again. The exact revision, inside the epoch fence; never while it is being sent.
     */
    suspend fun discard(entry: OutboxEntry, epoch: Long): Boolean =
        store.discard(entry.serverId, epoch, entry.operationId, entry.revision, kind)

    private class CannotQueue : RuntimeException()
    private class AlreadyQueued : RuntimeException()
    private class ChannelRemoved : RuntimeException()
    companion object {
        const val KIND = "podcast-action"
        const val REMOVED_KIND = "podcast-channel-removed"
        const val CONFIRMED_KIND = "podcast-refresh"
        const val REFRESH_ID = "podcast-refresh"
        const val ADD = "add"
        private val AMBIGUOUS_GATEWAY_CODES = setOf("HTTP_502", "HTTP_504")
        const val CHANNEL = "channel"
        const val EPISODE = "episode"
        private const val DELETED_STATUS = "deleted"
    }
}
