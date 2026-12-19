package com.gesaracino.cithara.library.shares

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
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.profile.Capabilities
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import com.google.gson.Gson
import kotlin.coroutines.cancellation.CancellationException
import retrofit2.Response
import retrofit2.awaitResponse

@Keep
data class ShareMetadataIntent(val id: String, val description: String, val expires: Long?)

/** Latest assignment per share; the server fence also serializes edits with revocation. */
class ShareMetadataOutbox(
    private val dao: OutboxDao,
    private val store: OutboxStore,
    private val remote: LibraryRemoteDataSourceFactory,
    private val changes: ServerChangeCounter,
    private val writer: OutboxWriteClient,
    private val sendWrite: suspend (String, String, WriteOperation, List<Pair<String, String>>) -> WriteResult = writer::send,
    private val readFresh: suspend (String) -> Response<ApiResponse>? = { server ->
        OutboxDelivery.clientFor(server, remote::clientForServer)?.sharingClient?.getSharesFresh()
            ?.let { call -> OutboxDelivery.started(server) { call.awaitResponse() } }
    },
) : OutboxHandler {
    override val kind = ShareRevocation.EDIT_KIND
    private val gson = Gson()
    fun observe(server: String) = dao.observeKinds(server, kind, CONFIRMED_KIND)
    fun payload(row: OutboxEntry): ShareMetadataIntent? = try {
        gson.fromJson(row.payload, ShareMetadataIntent::class.java)?.takeIf { !it.id.isNullOrBlank() && it.description != null }
    } catch (_: RuntimeException) { null }

    suspend fun enqueue(server: String, epoch: Long, id: String, description: String, expires: Long?): Boolean {
        if (id.isBlank()) return false
        return try {
            val value = ShareMetadataIntent(id, description, expires)
            store.enqueue(server, epoch, operationId(id), kind, ShareRevocation.key(id),
                gson.toJson(value), System.currentTimeMillis(), preparePayload = { old ->
                    val previous = old?.takeIf { it.kind == kind }?.let { payload(it) }
                    gson.toJson(value.copy(expires = expires ?: previous?.expires))
                }) {
                if (dao.get(server, ShareRevocation.operationId(id)) != null ||
                    dao.get(server, ShareRevocation.confirmedId(id)) != null) throw Revoked()
            }
        } catch (_: Revoked) { false }
    }

    override suspend fun send(entry: OutboxEntry): WriteResult {
        val data = payload(entry) ?: return WriteResult.Refused(entry.revision, "INVALID_PAYLOAD")
        if (!Capabilities(serverId = { entry.serverId }).shouldCall("updateShare"))
            return WriteResult.Refused(entry.revision, "NOT_SUPPORTED")
        val params = mutableListOf("id" to data.id, "description" to data.description)
        data.expires?.let { params += "expires" to it.toString() }
        val result = sendWrite(entry.serverId, entry.revision, WriteOperation.UPDATE_SHARE, params)
        if (result is WriteResult.Refused && result.code == "NOT_SUPPORTED")
            OutboxDelivery.recordIfCurrent(entry.serverId) {
                Capabilities(serverId = { entry.serverId }).record("updateShare", ApiOutcome.NotSupported)
            }
        return result
    }

    override suspend fun confirmed(entry: OutboxEntry) {
        val data = payload(entry) ?: return
        dao.put(entry.copy(operationId = confirmedId(data.id), kind = CONFIRMED_KIND,
            orderingKey = confirmedId(data.id), state = "confirmed-partial"))
    }

    /** Preserve a fresh projection against an older HTTP cache, under the exact revision fence. */
    suspend fun refreshConfirmed(server: String, epoch: Long, revisions: List<Pair<String, String>>,
        shares: List<com.gesaracino.cithara.subsonic.models.Share>) {
        if (shares.any { it.id.isNullOrBlank() } || shares.map { it.id }.distinct().size != shares.size) return
        changes.commitIfCurrentSuspending(server, epoch) {
            for ((id, revision) in revisions) {
                val row = dao.get(server, confirmedId(id))?.takeIf { it.revision == revision } ?: continue
                val share = shares.firstOrNull { it.id == id }
                val payload = if (share == null) row.payload else gson.toJson(ShareMetadataIntent(id,
                    share.description ?: "", share.expires?.time))
                dao.put(row.copy(payload = payload, state = if (share == null) "absent" else "confirmed"))
            }
        }
    }

    override suspend fun reconcile(entry: OutboxEntry): WriteResult? {
        val data = payload(entry) ?: return WriteResult.Refused(entry.revision, "INVALID_PAYLOAD")
        val caps = Capabilities(serverId = { entry.serverId })
        if (!caps.shouldCall("getShares")) return null
        val response = try { readFresh(entry.serverId) } catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: return null
        val outcome = ApiOutcomeClassifier.DEFAULT.classify(response)
        OutboxDelivery.recordIfCurrent(entry.serverId) { caps.record("getShares", outcome) }
        if (outcome !is ApiOutcome.Ok || response.raw().networkResponse == null || response.raw().cacheResponse != null) return null
        val shares = response.body()?.subsonicResponse?.shares?.shares ?: return null
        if (shares.any { it.id.isNullOrBlank() }) return null
        val share = shares.firstOrNull { it.id == data.id } ?: return WriteResult.Refused(entry.revision, "SHARE_MISSING")
        return if (share.description == data.description && (data.expires == null || share.expires?.time == data.expires))
            WriteResult.Confirmed(entry.revision)
        else WriteResult.Refused(entry.revision, "CONFLICT")
    }

    /**
     * Drops a queued share edit on the person's request: the share shows the server's description and expiry
     * again (the row was the only projection). The exact revision, inside the epoch fence; never while it is being sent.
     */
    suspend fun discard(entry: OutboxEntry, epoch: Long): Boolean =
        store.discard(entry.serverId, epoch, entry.operationId, entry.revision, kind)

    private class Revoked : RuntimeException()
    companion object {
        const val CONFIRMED_KIND = "share-edit-confirmed"
        fun operationId(id: String) = "share-edit:$id"
        fun confirmedId(id: String) = "share-edit-confirmed:$id"
    }
}
