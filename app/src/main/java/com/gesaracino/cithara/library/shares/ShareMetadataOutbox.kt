package com.gesaracino.cithara.library.shares

import android.os.Parcelable
import androidx.annotation.Keep
import com.gesaracino.cithara.database.outbox.OutboxDao
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.OutboxDelivery
import com.gesaracino.cithara.library.outbox.OutboxHandler
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.outbox.forUnrepeatableWrite
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.capability.ServerOperations
import com.gesaracino.cithara.subsonic.models.Share
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.google.gson.Gson
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlinx.parcelize.Parcelize
import retrofit2.Response
import retrofit2.awaitResponse

/** A share's description and expiry (epoch millis, null: none), as the server showed them or as an edit wanted them. */
@Keep
@Parcelize
data class ShareValue(val description: String?, val expires: Long?) : Parcelable

/**
 * A queued edit: the wanted [description] and [expires] (null: the edit leaves the expiry as it is), and what decides
 * whether it may be sent again. The other fields are missing in a row saved by an older version of the app.
 */
@Keep
data class ShareMetadataIntent(
    val id: String, val description: String, val expires: Long?,
    /** The server's value when the first of these edits was saved; null when it is not known. */
    val before: ShareValue? = null,
    /** What replaced edits wanted, and what the person chose to write over: the server may hold any of these. */
    val earlier: List<ShareValue>? = null,
    /** False: no request of this change has reached the server. True, or null (an older row): one may have. */
    val sent: Boolean? = null,
    /** What the last read showed when it was none of the values above. */
    val seen: ShareValue? = null,
    /** A [ShareEditReason], or null. */
    val reason: String? = null,
)

/** Why a queued edit waits for the person: the server holds a value that is neither the edit nor what preceded it. */
object ShareEditReason {
    /** The value before the edit is known, so the server's value is somebody else's change. */
    const val CONFLICT = "conflict"
    /** The value before the edit is not known. */
    const val UNRESOLVED = "unresolved"
}

/**
 * Latest assignment per share; the server fence also serializes edits with revocation.
 *
 * An edit that may have reached the server is sent again only in the same handler call as a fresh, complete read
 * of the share list that shows the value of before the edit, or the value of a replaced edit.
 */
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
    private val wholeDayExpiry: (String) -> Boolean = { server ->
        ServerPolicies.keepsShareExpiryInWholeDays(ServerProfileStore().get(server))
    },
) : OutboxHandler {
    override val kind = ShareRevocation.EDIT_KIND
    private val gson = Gson()
    fun observe(server: String) = dao.observeKinds(server, kind, CONFIRMED_KIND)
    fun payload(row: OutboxEntry): ShareMetadataIntent? = try {
        gson.fromJson(row.payload, ShareMetadataIntent::class.java)?.takeIf { !it.id.isNullOrBlank() && it.description != null }
    } catch (_: RuntimeException) { null }

    /** [listed] is the share's value in the server's list, never one a waiting edit shows over it; null when not known. */
    suspend fun enqueue(server: String, epoch: Long, id: String, description: String, expires: Long?,
        listed: ShareValue? = null): Boolean {
        if (id.isBlank()) return false
        return try {
            val value = ShareMetadataIntent(id, description, expires)
            store.enqueue(server, epoch, operationId(id), kind, ShareRevocation.key(id),
                gson.toJson(value), System.currentTimeMillis(), preparePayload = { old ->
                    val previous = old?.takeIf { it.kind == kind }?.let { payload(it) }
                    gson.toJson(if (previous != null) value.replacing(previous)
                        // A row that cannot be read says nothing about what was sent.
                        else value.copy(before = known(server, id, listed), sent = if (old == null) false else null))
                }) {
                if (dao.get(server, ShareRevocation.operationId(id)) != null ||
                    dao.get(server, ShareRevocation.confirmedId(id)) != null) throw Revoked()
            }
        } catch (_: Revoked) { false }
    }

    private fun ShareMetadataIntent.replacing(old: ShareMetadataIntent) = copy(
        expires = expires ?: old.expires,
        before = old.before,
        earlier = (old.earlier.orEmpty() + ShareValue(old.description, old.expires ?: old.before?.expires)).distinct(),
        sent = old.sent,
    )

    /** The server's value of a share with no waiting edit: what an accepted edit left, else the list's. */
    private suspend fun known(server: String, id: String, listed: ShareValue?): ShareValue? {
        val row = dao.get(server, confirmedId(id))?.takeIf { it.state != "absent" } ?: return listed
        val value = payload(row) ?: return listed
        // An accepted edit that sent no expiry does not say which one the server holds.
        val expires = value.expires ?: if (row.state == "confirmed") null else (listed ?: return null).expires
        return ShareValue(value.description, expires)
    }

    override suspend fun send(entry: OutboxEntry): WriteResult = deliver(entry)

    override suspend fun reconcile(entry: OutboxEntry): WriteResult = deliver(entry)

    /** At most one write; after a request that may have arrived, only behind the read made here. */
    private suspend fun deliver(entry: OutboxEntry): WriteResult {
        val data = payload(entry) ?: return WriteResult.Refused(entry.revision, "INVALID_PAYLOAD")
        if (!ServerOperations.forServer(entry.serverId).allows(ServerOperations.UPDATE_SHARE))
            return WriteResult.Refused(entry.revision, "NOT_SUPPORTED")
        // The epoch of the claim: nothing is marked, so nothing is sent, for a library the app has left meanwhile.
        val epoch = OutboxDelivery.current(entry.serverId)?.epoch ?: changes.current(entry.serverId)
        if (data.sent == false) return write(entry, epoch, data)
        val shares = readList(entry.serverId) ?: return WriteResult.Uncertain(entry.revision, "NO_LIST")
        val share = shares.firstOrNull { it.id == data.id } ?: return WriteResult.Refused(entry.revision, "SHARE_MISSING")
        val current = ShareValue(share.description.orEmpty(), share.expires?.time)
        val wholeDays = wholeDayExpiry(entry.serverId)
        // Exactly the value of before the edit is not the wanted one, however close the two expiries are.
        val unchanged = data.before != null && same(current, data.before, false)
        return when {
            holds(current, data, false) || !unchanged && holds(current, data, wholeDays) -> WriteResult.Confirmed(entry.revision)
            unchanged || (listOfNotNull(data.before) + data.earlier.orEmpty()).any { same(current, it, wholeDays) } ->
                write(entry, epoch, data)
            data.before != null -> {
                save(entry, epoch, data.copy(seen = current, reason = ShareEditReason.CONFLICT))
                WriteResult.Refused(entry.revision, "CONFLICT")
            }
            else -> {
                save(entry, epoch, data.copy(seen = current, reason = ShareEditReason.UNRESOLVED))
                WriteResult.Uncertain(entry.revision, "UNRESOLVED")
            }
        }
    }

    private suspend fun write(entry: OutboxEntry, epoch: Long, data: ShareMetadataIntent): WriteResult {
        val waiting = data.copy(seen = null, reason = null)
        // Stored for exactly this revision before anything is sent: if it cannot be, nothing is sent.
        if (!save(entry, epoch, waiting.copy(sent = true))) return WriteResult.Retryable(entry.revision, "NOT_MARKED")
        val params = mutableListOf("id" to data.id, "description" to data.description)
        data.expires?.let { params += "expires" to it.toString() }
        val result = sendWrite(entry.serverId, entry.revision, WriteOperation.UPDATE_SHARE, params).forUnrepeatableWrite()
        // What is still retryable, or asks for sign-in, proves that nothing was handled. That takes back the mark of
        // this attempt, never the mark of an earlier one.
        if (data.sent == false && (result is WriteResult.Retryable || result is WriteResult.AuthenticationRequired))
            save(entry, epoch, waiting)
        return result
    }

    private suspend fun save(entry: OutboxEntry, epoch: Long, data: ShareMetadataIntent): Boolean {
        var saved = false
        changes.commitIfCurrentSuspending(entry.serverId, epoch) {
            saved = dao.updatePayload(entry.serverId, entry.operationId, entry.revision, gson.toJson(data)) == 1
        }
        return saved
    }

    private suspend fun readList(server: String): List<Share>? {
        if (!ServerOperations.forServer(server).allows(ServerOperations.GET_SHARES)) return null
        val response = try { readFresh(server) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        return response?.let(::completeShares)
    }

    /** No expiry and 0, the value that removes it, are the same. [wholeDays]: see [ServerPolicies]. */
    private fun sameExpiry(server: Long?, value: Long?, wholeDays: Boolean): Boolean {
        val a = server?.takeIf { it != 0L }
        val b = value?.takeIf { it != 0L }
        return if (wholeDays && a != null && b != null) abs(a - b) < DAY_MILLIS else a == b
    }

    /** A description that was not sent is an empty one. */
    private fun same(server: ShareValue, value: ShareValue, wholeDays: Boolean) =
        server.description.orEmpty() == value.description.orEmpty() && sameExpiry(server.expires, value.expires, wholeDays)

    /** The server holds what the edit wants; an edit without an expiry says nothing about it. */
    private fun holds(server: ShareValue, data: ShareMetadataIntent, wholeDays: Boolean) =
        server.description.orEmpty() == data.description &&
            (data.expires == null || sameExpiry(server.expires, data.expires, wholeDays))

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

    /**
     * The person's Retry, which means "apply my edit": what the last read showed may be written over, after one more
     * read. It does not say that nothing arrived: an edit that may have reached the server is read before it is written,
     * and only a provably unsent one is written directly. A new revision of exactly this stuck one, due now.
     */
    suspend fun retry(entry: OutboxEntry, epoch: Long): Boolean = try {
        store.enqueue(entry.serverId, epoch, entry.operationId, kind, entry.orderingKey, entry.payload, entry.createdAt,
            preparePayload = { old ->
                val data = old?.takeIf { it.revision == entry.revision && it.state in STUCK }?.let { payload(it) }
                    ?: throw Stale()
                val seen = data.seen
                gson.toJson(if (seen == null) data.copy(reason = null)
                    else data.copy(earlier = data.earlier.orEmpty() + seen, sent = true, seen = null, reason = null))
            }) {}
    } catch (_: Stale) { false }

    /**
     * Drops a queued share edit on the person's request: the share shows the server's description and expiry
     * again (the row was the only projection). The exact revision, inside the epoch fence; never while it is being sent.
     */
    suspend fun discard(entry: OutboxEntry, epoch: Long): Boolean =
        store.discard(entry.serverId, epoch, entry.operationId, entry.revision, kind)

    private class Revoked : RuntimeException()
    private class Stale : RuntimeException()
    companion object {
        const val CONFIRMED_KIND = "share-edit-confirmed"
        private const val DAY_MILLIS = 86_400_000L
        private val STUCK = setOf(OutboxProcessor.REFUSED, OutboxProcessor.AUTH, OutboxProcessor.UNCERTAIN)
        fun operationId(id: String) = "share-edit:$id"
        fun confirmedId(id: String) = "share-edit-confirmed:$id"
    }
}
