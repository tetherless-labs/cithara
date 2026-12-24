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
import com.gesaracino.cithara.library.outbox.forUnrepeatableWrite
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.google.gson.Gson
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Keep
private data class PlayReport(
    val songId: String,
    val playedAt: Long,
    /**
     * Saved by older versions only, on a report whose outcome was unknown and that they allowed to repeat once, and on an
     * imported legacy play. Absent: false.
     */
    val retried: Boolean = false,
    /** False: the report was not sent. True: it was, or may have been. Absent in older rows, and then it counts as sent. */
    val sent: Boolean? = null,
)

/**
 * Each completed play is a separate event, and its report is not idempotent. The rule: a play report whose delivery
 * outcome is unknown is never repeated automatically. Its row stays `uncertain`, where the person can discard it. A
 * report that provably was not handled stays queued and is sent later.
 *
 * Before a report the server is asked with `ping` ([WriteOperation.PING]), so that a server that is down, also behind a
 * proxy, costs no play. The ping is a means, not a requirement of the design, and its `ok` does not say that the report
 * after it will arrive. The row notes whether the report was sent: saved before the request and taken back by an answer
 * that proves it was not handled, so that the end of the process during the ping loses nothing.
 *
 * Delivery is not exactly once. A report can be lost when its answer is unknown, and after an update of the app a play
 * that an older version left queued without saying why can reach the server a second time.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class PlayReportOutbox(
    private val db: AppDatabase,
    private val store: OutboxStore,
    private val changes: ServerChangeCounter,
    private val writer: suspend (String, String, WriteOperation, List<Pair<String, String>>) -> WriteResult,
    private val enabled: () -> Boolean,
    private val schedule: () -> Unit,
    private val pingTimeoutMillis: Long = PING_TIMEOUT_MILLIS,
) : OutboxHandler {
    constructor(db: AppDatabase, store: OutboxStore, changes: ServerChangeCounter, writer: OutboxWriteClient,
        enabled: () -> Boolean, schedule: () -> Unit) : this(db, store, changes, writer::send, enabled, schedule)

    override val kind = KIND
    override fun isReady() = enabled()
    private val gson = Gson()

    suspend fun enqueue(server: String, epoch: Long, songId: String, playedAt: Long): Boolean {
        require(songId.isNotBlank())
        val operation = "$OWN_PREFIX${UUID.randomUUID()}"
        return store.enqueue(server, epoch, operation, kind, operation,
            gson.toJson(PlayReport(songId, playedAt, sent = false)), playedAt, projection = {})
    }

    /** Legacy rows are imported as pending. The older version may have tried to send them. */
    suspend fun migrateLegacy(server: String, epoch: Long): Boolean {
        var inserted = false
        val current = changes.commitIfCurrentSuspending(server, epoch) {
            db.withTransaction {
                if (db.serverDao().getById(server) == null) return@withTransaction
                for (legacy in db.pendingPlayDao().getForServer(server)) {
                    val operation = "legacy-play:${legacy.id}"
                    if (db.outboxDao().get(server, operation) == null) {
                        db.outboxDao().put(OutboxEntry(server, operation, UUID.randomUUID().toString(), kind,
                            operation, gson.toJson(PlayReport(legacy.songId, legacy.playedAt, sent = false)), legacy.playedAt,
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
        val play = read(entry)
        // An older version's own play that waited for its one repeat: the outcome of its report is already unknown.
        val repeatOfAnUnknownReport = play.retried && entry.operationId.startsWith(OWN_PREFIX)
        if (play.sent == true || repeatOfAnUnknownReport) return WriteResult.Uncertain(entry.revision, "ALREADY_SENT")
        val replaced = WriteResult.Retryable(entry.revision, "REPLACED")
        // Saved before the ping: a row without the note counts as sent.
        if (play.sent == null && !save(entry, play.copy(sent = false))) return replaced

        // Its own limit: a slow answer must not use up the time of the delivery, whose end means "unknown".
        val ping = withTimeoutOrNull(pingTimeoutMillis) {
            writer(entry.serverId, entry.revision, WriteOperation.PING, emptyList())
        } ?: return WriteResult.Retryable(entry.revision, "PING_TIMEOUT")
        when (ping) {
            is WriteResult.Confirmed -> {}
            is WriteResult.AuthenticationRequired -> return ping
            // Nothing was reported: every other answer, a refusal included, only says to try later.
            else -> return WriteResult.Retryable(entry.revision, ping.code)
        }

        if (!save(entry, play.copy(sent = true))) return replaced
        val result = writer(entry.serverId, entry.revision, WriteOperation.SCROBBLE,
            listOf("id" to play.songId, "submission" to "true", "time" to play.playedAt.toString())
        ).forUnrepeatableWrite()
        if (result is WriteResult.Retryable || result is WriteResult.AuthenticationRequired) save(entry, play.copy(sent = false))
        return result
    }

    override fun neverDispatched(entry: OutboxEntry): Boolean =
        try { read(entry).sent == false } catch (_: Exception) { false }

    private fun read(entry: OutboxEntry) = gson.fromJson(entry.payload, PlayReport::class.java)

    /** False when the row was replaced or removed: nothing may then be sent for it. */
    private suspend fun save(entry: OutboxEntry, play: PlayReport): Boolean =
        db.outboxDao().updatePayload(entry.serverId, entry.operationId, entry.revision, gson.toJson(play)) == 1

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

        /** The prefix of the operation id of a play queued as it was listened to; an imported legacy play has its own. */
        private const val OWN_PREFIX = "play:"

        /** How long the ping before a report may take. */
        private const val PING_TIMEOUT_MILLIS = 30_000L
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
