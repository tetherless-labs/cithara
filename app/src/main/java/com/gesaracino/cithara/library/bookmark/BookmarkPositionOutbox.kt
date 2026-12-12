package com.gesaracino.cithara.library.bookmark

import androidx.room.withTransaction
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.OutboxHandler
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.server.ServerIdentity
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.util.Preferences
import com.google.gson.Gson
import java.util.UUID

/** Replays pending positions only after their legacy preference projection is durable in Room. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class BookmarkPositionOutbox(
    private val db: AppDatabase,
    private val changes: ServerChangeCounter,
    private val deletion: BookmarkDeletionOutbox,
    private val writer: suspend (String, String, WriteOperation, List<Pair<String, String>>) -> WriteResult,
    private val schedule: () -> Unit,
    private val recover: (String, String) -> List<Preferences.ResumePoint> = Preferences::recoverResumeServerChange,
    private val acknowledge: (String, Preferences.ResumePoint) -> Unit = Preferences::acknowledgeResumePoint,
) : OutboxHandler {
    constructor(db: AppDatabase, changes: ServerChangeCounter, deletion: BookmarkDeletionOutbox,
        writer: OutboxWriteClient, schedule: () -> Unit) : this(db, changes, deletion, writer::send, schedule)

    override val kind = KIND
    private val gson = Gson()
    private fun parse(entry: OutboxEntry) = gson.fromJson(entry.payload, Preferences.ResumePoint::class.java)

    /** Repeated recovery never replaces an identical row or resurrects a completed position. */
    suspend fun migrate(server: String, epoch: Long): Boolean {
        var inserted = false
        val current = changes.commitIfCurrentSuspending(server, epoch) {
            db.withTransaction {
                val serverRow = db.serverDao().getById(server) ?: return@withTransaction
                val fingerprint = ServerIdentity.fingerprint(serverRow)
                for (point in recover(server, fingerprint)) {
                    if (!point.pending || point.uploadToken == null || point.libraryFingerprint != fingerprint) continue
                    val operation = deletion.key(point.bookmarkId ?: point.id)
                    val existing = db.outboxDao().get(server, operation)
                    if (existing?.kind == kind && parse(existing).uploadToken == point.uploadToken) continue
                    if (existing?.kind == deletion.kind && !deletion.mayReplace(existing, point)) continue
                    if (existing != null && existing.kind != kind && existing.kind != deletion.kind) continue
                    db.outboxDao().put(OutboxEntry(server, operation, UUID.randomUUID().toString(), kind,
                        operation, gson.toJson(point), point.timestamp, point.timestamp, 0, "pending"))
                    inserted = true
                }
            }
        }
        if (inserted) schedule()
        return current
    }

    override suspend fun send(entry: OutboxEntry): WriteResult {
        val point = parse(entry)
        val result = writer(entry.serverId, entry.revision, WriteOperation.CREATE_BOOKMARK,
            listOf("id" to (point.bookmarkId ?: point.id), "position" to point.position.toString()))
        return if (result is WriteResult.Uncertain) WriteResult.Retryable(entry.revision, result.code) else result
    }
    override suspend fun reconcile(entry: OutboxEntry): WriteResult = send(entry)
    override suspend fun confirmed(entry: OutboxEntry) { acknowledge(entry.serverId, parse(entry)) }

    /**
     * Drops a queued position on the person's request: the row goes and the saved position stops being
     * pending (as a delivered one does), so [migrate] does not queue it again. The exact revision, inside the
     * epoch fence; never while it is being sent.
     */
    suspend fun discard(entry: OutboxEntry, epoch: Long): Boolean {
        val point = try { parse(entry) } catch (_: RuntimeException) { null } ?: return false
        return OutboxStore(db, changes).discard(entry.serverId, epoch, entry.operationId, entry.revision, KIND) {
            acknowledge(entry.serverId, point)
        }
    }

    companion object { const val KIND = "bookmark-position" }
}
