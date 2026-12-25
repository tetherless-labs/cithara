package com.gesaracino.cithara.library.bookmark

import androidx.annotation.Keep
import com.gesaracino.cithara.library.remote.BookmarkList
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.remote.SubsonicLibraryApi
import com.gesaracino.cithara.library.remote.RemoteResult
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.OutboxDelivery
import com.gesaracino.cithara.library.outbox.OutboxHandler
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.util.Preferences
import com.google.gson.Gson

@Keep
private data class Deletion(val mediaId: String, val bookmarkId: String, val completedToken: String?)

/** A durable tombstone; a later pending upload supersedes the completed session. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class BookmarkDeletionOutbox(
    private val db: AppDatabase,
    private val store: OutboxStore,
    private val changes: ServerChangeCounter,
    private val writer: suspend (String, String, WriteOperation, List<Pair<String, String>>) -> WriteResult,
    private val clearCompleted: (String, String, String, String?) -> Boolean = Preferences::clearCompletedResumePoint,
    private val readBookmarks: suspend (String) -> RemoteResult<BookmarkList>? = { null },
    /** Called when the deletion is acknowledged: older bookmark reads must not merge. */
    private val invalidateReads: (String) -> Unit = Preferences::invalidateResumeReads,
) : OutboxHandler {
    constructor(db: AppDatabase, store: OutboxStore, changes: ServerChangeCounter, writer: OutboxWriteClient,
        factory: LibraryRemoteDataSourceFactory) : this(db, store, changes, writer::send,
        Preferences::clearCompletedResumePoint, { server ->
            // Inside a claimed delivery: the captured client, and the request starts only while the claim's epoch holds.
            val source = OutboxDelivery.clientFor(server, factory::clientForServer)?.let { LibraryRemoteDataSource(SubsonicLibraryApi(it)) }
            source?.let { OutboxDelivery.started(server) { it.getBookmarks() } }
        })

    override val kind = KIND
    private val gson = Gson()
    internal fun key(bookmarkId: String) = "bookmark-delete:${gson.toJson(bookmarkId)}"
    private fun parse(entry: OutboxEntry) = gson.fromJson(entry.payload, Deletion::class.java)

    suspend fun complete(server: String, epoch: Long, mediaId: String, bookmarkId: String, token: String?): Boolean {
        val operation = key(bookmarkId)
        val saved = store.enqueue(server, epoch, operation, kind, operation,
            gson.toJson(Deletion(mediaId, bookmarkId, token)), System.currentTimeMillis(), projection = {})
        return saved
    }

    internal fun mayReplace(entry: OutboxEntry, point: Preferences.ResumePoint): Boolean =
        entry.kind == kind && point.uploadToken != null && point.uploadToken != parse(entry).completedToken &&
            !(parse(entry).completedToken == null && point.recoveredLegacyToken)

    /** Called under the server fence, before a later position is uploaded. */
    suspend fun supersede(server: String, point: Preferences.ResumePoint): Boolean {
        val entry = db.outboxDao().get(server, key(point.bookmarkId ?: point.id)) ?: return true
        if (entry.kind != kind) return false
        if (mayReplace(entry, point)) {
            return db.outboxDao().acknowledge(server, entry.operationId, entry.revision) == 1
        }
        return false
    }

    /** A refused deletion is not the person's wish being carried out: its bookmark shows again (the refusal is listed). */
    private fun hides(entry: OutboxEntry) = entry.kind == kind && entry.state != OutboxProcessor.REFUSED

    suspend fun hiddenBookmarkIds(server: String): Set<String> = db.outboxDao().forServer(server)
        .asSequence().filter(::hides).map { parse(it).bookmarkId }.toSet()

    suspend fun visiblePoints(server: String, points: List<Preferences.ResumePoint>): List<Preferences.ResumePoint> {
        val tombstones = db.outboxDao().forServer(server).filter(::hides).associateBy { parse(it).bookmarkId }
        return points.filter { point ->
            val row = tombstones[point.bookmarkId ?: point.id]
            row == null || mayReplace(row, point)
        }
    }

    override suspend fun send(entry: OutboxEntry): WriteResult {
        val value = parse(entry)
        // A local write made outside the commit fence: only while the claim's epoch holds.
        var send = false
        if (!OutboxDelivery.recordIfCurrent(entry.serverId) { send = clearCompleted(entry.serverId, value.mediaId, value.bookmarkId, value.completedToken) }) {
            return WriteResult.Retryable(entry.revision, "SERVER_UNAVAILABLE")
        }
        if (!send) return WriteResult.Confirmed(entry.revision)
        val result = writer(entry.serverId, entry.revision, WriteOperation.DELETE_BOOKMARK, listOf("id" to value.bookmarkId))
        // Some servers reject a repeat deletion; only an authoritative absence, in a whole list, confirms it.
        if (result is WriteResult.Refused && result.code == "SUBSONIC_70") {
            val fresh = readBookmarks(entry.serverId)
            if (fresh is RemoteResult.Success && fresh.value.whole &&
                fresh.value.entries.none { it.entry?.id == value.bookmarkId }) {
                return WriteResult.Confirmed(entry.revision)
            }
        }
        // Deleting an already absent bookmark is an idempotent desired-state assignment.
        return if (result is WriteResult.Uncertain) WriteResult.Retryable(entry.revision, result.code) else result
    }
    override suspend fun reconcile(entry: OutboxEntry): WriteResult = send(entry)

    /**
     * The row is about to go: a bookmark read that started while the tombstone hid the bookmark may still list it, and
     * once the row is gone nothing would hide it. Reads that started before this point are made outdated.
     */
    override suspend fun confirmed(entry: OutboxEntry) = invalidateReads(entry.serverId)

    /**
     * Drops a queued deletion on the person's request. Its tombstone is the row, so the bookmark shows again
     * ([hiddenBookmarkIds], [visiblePoints]). The exact revision, inside the epoch fence; never while it is being sent.
     */
    suspend fun discard(entry: OutboxEntry, epoch: Long): Boolean =
        store.discard(entry.serverId, epoch, entry.operationId, entry.revision, KIND)

    companion object { const val KIND = "bookmark-delete" }
}
