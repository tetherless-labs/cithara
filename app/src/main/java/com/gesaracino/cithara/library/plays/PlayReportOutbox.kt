package com.gesaracino.cithara.library.plays

import androidx.annotation.Keep
import androidx.room.withTransaction
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.OutboxHandler
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.google.gson.Gson
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@Keep
private data class PlayReport(
    val songId: String,
    val playedAt: Long,
    /** The one retry after an uncertain answer was used (or does not apply: an imported legacy play). Absent in older rows: false. */
    val retried: Boolean = false,
)

/**
 * Each completed play is a separate event. An uncertain answer (the server may or may not have
 * counted the play) is retried once, [RETRY_DELAY_MILLIS] after the play was queued, with its
 * original time (`time` makes a repeat close to idempotent on common servers; a small risk of a
 * duplicate play remains and is accepted). A second uncertain answer is never replayed.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class PlayReportOutbox(
    private val db: AppDatabase,
    private val store: OutboxStore,
    private val changes: ServerChangeCounter,
    private val writer: suspend (String, String, WriteOperation, List<Pair<String, String>>) -> WriteResult,
    private val enabled: () -> Boolean,
    private val schedule: () -> Unit,
) : OutboxHandler {
    constructor(db: AppDatabase, store: OutboxStore, changes: ServerChangeCounter, writer: OutboxWriteClient,
        enabled: () -> Boolean, schedule: () -> Unit) : this(db, store, changes, writer::send, enabled, schedule)

    override val kind = KIND
    override fun isReady() = enabled()
    private val gson = Gson()

    suspend fun enqueue(server: String, epoch: Long, songId: String, playedAt: Long): Boolean {
        require(songId.isNotBlank())
        val operation = "play:${UUID.randomUUID()}"
        return store.enqueue(server, epoch, operation, kind, operation,
            gson.toJson(PlayReport(songId, playedAt)), playedAt, projection = {})
    }

    /**
     * Legacy rows are imported as pending and sent once: they have already been tried, so they
     * carry no further retry after an uncertain answer.
     */
    suspend fun migrateLegacy(server: String, epoch: Long): Boolean {
        var inserted = false
        val current = changes.commitIfCurrentSuspending(server, epoch) {
            db.withTransaction {
                if (db.serverDao().getById(server) == null) return@withTransaction
                for (legacy in db.pendingPlayDao().getForServer(server)) {
                    val operation = "legacy-play:${legacy.id}"
                    if (db.outboxDao().get(server, operation) == null) {
                        db.outboxDao().put(OutboxEntry(server, operation, UUID.randomUUID().toString(), kind,
                            operation, gson.toJson(PlayReport(legacy.songId, legacy.playedAt, retried = true)), legacy.playedAt,
                            legacy.nextAttemptAt, legacy.attempts, OutboxProcessor.PENDING))
                    }
                    db.pendingPlayDao().delete(legacy.id)
                    inserted = true
                }
            }
        }
        if (inserted) schedule()
        return current
    }

    override suspend fun send(entry: OutboxEntry): WriteResult {
        val play = gson.fromJson(entry.payload, PlayReport::class.java)
        val result = writer(entry.serverId, entry.revision, WriteOperation.SCROBBLE,
            listOf("id" to play.songId, "submission" to "true", "time" to play.playedAt.toString()))
        return if (result is WriteResult.Uncertain) spendRetry(entry, play, result.code) ?: result else result
    }

    /**
     * Rows left uncertain without an answer (a timeout, a process that died after dispatch) get the
     * same one retry. No reliable server-side deduplication is assumed: once it is spent, an
     * uncertain play stays uncertain.
     */
    override suspend fun reconcile(entry: OutboxEntry): WriteResult? =
        spendRetry(entry, gson.fromJson(entry.payload, PlayReport::class.java), "UNCERTAIN")

    /**
     * The one retry: a row that waits until [RETRY_DELAY_MILLIS] after it was queued. The flag is stored
     * before the row waits, so a restart cannot grant a second one; a replaced row (new revision) is
     * left alone. Null when the retry was already used.
     */
    private suspend fun spendRetry(entry: OutboxEntry, play: PlayReport, code: String): WriteResult? {
        if (play.retried) return null
        val updated = db.outboxDao().updatePayload(entry.serverId, entry.operationId, entry.revision,
            gson.toJson(play.copy(retried = true)))
        return if (updated == 1) WriteResult.Retryable(entry.revision, code, notBefore = entry.createdAt + RETRY_DELAY_MILLIS) else null
    }

    /**
     * Drops a queued play on the person's request: it is never sent (a play has no projection). The exact
     * revision, inside the epoch fence; never while it is being sent.
     */
    suspend fun discard(entry: OutboxEntry, epoch: Long): Boolean =
        store.discard(entry.serverId, epoch, entry.operationId, entry.revision, KIND)

    /** The same for a play of the older saved list (`pending_play`) that has not been imported yet. */
    suspend fun discardLegacy(server: String, epoch: Long, id: Long): Boolean {
        var dropped = false
        changes.commitIfCurrentSuspending(server, epoch) {
            db.withTransaction {
                if (db.pendingPlayDao().getForServer(server).any { it.id == id }) {
                    db.pendingPlayDao().delete(id)
                    dropped = true
                }
            }
        }
        return dropped
    }

    companion object {
        const val KIND = "play-report"

        /** The bounded delay of the one retry of an uncertain play, counted from when the play was queued. */
        const val RETRY_DELAY_MILLIS = 60L * 60L * 1000L
    }
}

/** Captures the server, epoch and original time before scheduling any I/O. */
class DurablePlaySubmitter(
    private val outbox: PlayReportOutbox,
    private val changes: ServerChangeCounter,
    private val enabled: () -> Boolean,
    private val activeServer: () -> String?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val scope: CoroutineScope = AppCoroutines.applicationScope,
) {
    fun submit(songId: String?): kotlinx.coroutines.Job? {
        if (songId.isNullOrBlank() || !enabled()) return null
        val server = activeServer() ?: return null
        val epoch = changes.current(server)
        val playedAt = clock()
        return scope.launch { outbox.enqueue(server, epoch, songId, playedAt) }
    }
}
