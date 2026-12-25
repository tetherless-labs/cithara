package com.gesaracino.cithara.library.shares

import com.gesaracino.cithara.database.outbox.OutboxDao
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.OutboxDelivery
import com.gesaracino.cithara.library.outbox.OutboxHandler
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.subsonic.models.Share
import com.gesaracino.cithara.subsonic.capability.ServerOperations
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import com.google.gson.Gson
import androidx.annotation.Keep
import kotlin.coroutines.cancellation.CancellationException
import retrofit2.awaitResponse
import retrofit2.Response
import com.gesaracino.cithara.subsonic.base.ApiResponse

/**
 * The share list of an answer that can prove something about a share: ok, from the network, with the container and
 * with an id on every share. Null otherwise. A list sent as `null` is not an empty list.
 */
internal fun completeShares(response: Response<ApiResponse>): List<Share>? {
    if (ApiOutcomeClassifier.DEFAULT.classify(response) !is ApiOutcome.Ok || response.raw().networkResponse == null || response.raw().cacheResponse != null) return null
    val container = response.body()?.subsonicResponse?.shares ?: return null
    if (container.sentAsNull("share")) return null
    return container.shares.orEmpty().takeIf { list -> list.none { it.id.isNullOrBlank() } }
}

/** Payload deliberately contains no URL or access token. */
@Keep
data class RevocationPayload(val id: String)

class ShareRevocation(
    private val dao: OutboxDao,
    private val store: OutboxStore,
    private val changes: ServerChangeCounter,
    private val remote: LibraryRemoteDataSourceFactory,
    private val writeClient: OutboxWriteClient,
    private val sendWrite: suspend (String, String, WriteOperation, List<Pair<String, String>>) -> WriteResult = writeClient::send,
    private val readFresh: suspend (String) -> Response<ApiResponse>? = { server ->
        OutboxDelivery.clientFor(server, remote::clientForServer)?.sharingClient?.getSharesFresh()
            ?.let { call -> OutboxDelivery.started(server) { call.awaitResponse() } }
    },
) : OutboxHandler {
    override val kind = KIND
    private val gson = Gson()

    fun observe(serverId: String) = dao.observeKinds(serverId, KIND, CONFIRMED_KIND)
    fun payload(row: OutboxEntry): RevocationPayload? = try {
        gson.fromJson(row.payload, RevocationPayload::class.java)?.takeIf { !it.id.isNullOrBlank() }
    } catch (_: RuntimeException) { null }

    suspend fun enqueue(serverId: String, epoch: Long, id: String): Boolean {
        if (id.isBlank()) return false
        return try {
            store.enqueue(serverId, epoch, operationId(id), KIND, key(id),
                gson.toJson(RevocationPayload(id)), System.currentTimeMillis()) {
                // Do not replace an uncertain or already dispatched revoke with a new revision.
                // A refused revoke, or one waiting for sign-in, is replaced by this tap with a new pending revision.
                val existing = dao.get(serverId, operationId(id))
                if (existing != null && existing.state != "refused" && existing.state != "auth") throw AlreadyPending()
                dao.deleteKindForKey(serverId, key(id), EDIT_KIND)
                dao.get(serverId, ShareMetadataOutbox.confirmedId(id))?.let {
                    dao.acknowledge(serverId, it.operationId, it.revision)
                }
            }
        } catch (_: AlreadyPending) { true }
    }

    override suspend fun send(entry: OutboxEntry): WriteResult {
        val data = payload(entry) ?: return WriteResult.Refused(entry.revision, "INVALID_PAYLOAD")
        if (!ServerOperations.forServer(entry.serverId).allows(ServerOperations.DELETE_SHARE))
            return WriteResult.Refused(entry.revision, "NOT_SUPPORTED")
        val result = sendWrite(entry.serverId, entry.revision, WriteOperation.DELETE_SHARE, listOf("id" to data.id))
        // Error 70 (not found) alone proves nothing: a server can answer it for an operation it lacks. Only a complete,
        // fresh list without the share shows that the revoke is done.
        if (result is WriteResult.Refused && result.code == "SUBSONIC_70") return when (isListed(entry, data.id)) {
            false -> WriteResult.Confirmed(entry.revision)
            true -> result
            null -> WriteResult.Uncertain(entry.revision, result.code)
        }
        return result
    }

    override suspend fun confirmed(entry: OutboxEntry) {
        // This tombstone is committed in the same Room transaction as the acknowledgement. It
        // prevents an older cached getShares answer from restoring the revoked link after restart.
        val id = payload(entry)?.id ?: return
        dao.put(entry.copy(operationId = confirmedId(id), kind = CONFIRMED_KIND,
            orderingKey = confirmedId(id), state = "confirmed"))
    }

    override suspend fun reconcile(entry: OutboxEntry): WriteResult? {
        val data = payload(entry) ?: return WriteResult.Refused(entry.revision, "INVALID_PAYLOAD")
        return when (isListed(entry, data.id)) {
            false -> WriteResult.Confirmed(entry.revision)
            true -> WriteResult.Retryable(entry.revision, "STILL_PRESENT")
            null -> null
        }
    }

    /** Whether the server's complete, fresh share list holds [id]; null when no usable list was read. */
    private suspend fun isListed(entry: OutboxEntry, id: String): Boolean? {
        if (!ServerOperations.forServer(entry.serverId).allows(ServerOperations.GET_SHARES)) return null
        val response = try { readFresh(entry.serverId) } catch (e: CancellationException) { throw e } catch (_: Exception) { return null } ?: return null
        return completeShares(response)?.any { it.id == id }
    }

    /**
     * Drops a queued revoke on the person's request: the share is not revoked from this phone (its row was its
     * only projection) and shows as before. The exact revision, inside the epoch fence; never while it is being sent.
     */
    suspend fun discard(entry: OutboxEntry, epoch: Long): Boolean =
        store.discard(entry.serverId, epoch, entry.operationId, entry.revision, KIND)

    private class AlreadyPending : RuntimeException()
    companion object {
        const val KIND = "share-revoke"
        const val EDIT_KIND = "share-edit"
        const val CONFIRMED_KIND = "share-revoked"
        fun operationId(id: String) = "share-revoke:$id"
        fun confirmedId(id: String) = "share-revoked:$id"
        fun key(id: String) = "share:$id"
    }
}
