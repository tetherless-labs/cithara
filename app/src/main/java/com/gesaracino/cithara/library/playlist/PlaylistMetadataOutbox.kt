package com.gesaracino.cithara.library.playlist

import androidx.annotation.Keep
import androidx.room.withTransaction
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.outbox.forUnrepeatableWrite
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import retrofit2.awaitResponse
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** A track replacement is recorded but not delivered until E03's conflict policy is implemented. */
@Keep
data class PlaylistMetadataIntent(val playlistId: String, val name: String?, val visibility: Boolean?, val tracks: List<String>?,
    val preservePublic: Boolean = false, val baseName: String? = null, val baseVisibility: Boolean? = null)

@Keep
data class PlaylistCreateIntent(val playlistId: String, val name: String, val tracks: List<String>)

@Keep
data class PlaylistDeleteIntent(val playlistId: String)

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class PlaylistMetadataOutbox(
    private val db: AppDatabase,
    private val changes: ServerChangeCounter,
    private val revisions: PlaylistRevision,
    private val writer: OutboxWriteClient,
    private val onEnqueued: () -> Unit,
    private val onConfirmed: (String, Long) -> Unit,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    /** Called with the server id when a write is classified as needing authentication (the sign-in flag). */
    private val onAuthenticationRequired: (String) -> Unit = {},
    /** Asked with a delay when a never-sent playlist is deleted, and again when its Undo bar's window changes: a pass must run when the window ends. */
    private val wakeAfterUndoWindow: (Long) -> Unit = {},
    // Last: callers pass the clock as a trailing lambda.
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val gson = Gson()
    private val passMutex = Mutex()
    private val playlistLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
    private fun playlistLock(server: String, id: String) = playlistLocks.computeIfAbsent(server + "\u0000" + id) { Mutex() }

    /**
     * The rows (operation id and revision) whose request, or reconciliation read, is out right now in this process.
     * A row in `sending` is one too, durably; this adds the `uncertain` row being reconciled, which is not marked in
     * the database. Retry and Discard answer "being sent" at once for these.
     */
    private val inFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private fun flightKey(row: OutboxEntry) = row.operationId + ":" + row.revision

    /** Serialize the existing online track write against queued metadata without blocking enqueue. */
    suspend fun withTrackLock(server: String, id: String, work: suspend () -> Unit) =
        playlistLock(server, id).withLock { work() }

    suspend fun hasQueued(server: String, id: String): Boolean = db.outboxDao().forKey(server, key(id)).isNotEmpty()
    fun parse(row: OutboxEntry): PlaylistMetadataIntent? = try {
        gson.fromJson(row.payload, PlaylistMetadataIntent::class.java)?.takeIf { !it.playlistId.isNullOrBlank() }
    } catch (_: RuntimeException) { null }
    fun observe(serverId: String, playlistId: String) = db.outboxDao().observeOrderingKey(serverId, key(playlistId))
    fun observeAlias(serverId: String, playlistId: String) = db.librarySavedSongListDao().observe(serverId, aliasKey(playlistId))
    fun aliasFromJson(json: String?): String? = try {
        json?.let { gson.fromJson(it, String::class.java) }?.takeIf { it.isNotBlank() && !it.startsWith("local-playlist:") }
    } catch (_: RuntimeException) { null }
    suspend fun resolvedId(serverId: String, playlistId: String): String = withContext(dispatchers.io) {
        aliasFromJson(db.librarySavedSongListDao().get(serverId, aliasKey(playlistId))?.songsJson) ?: playlistId
    }
    fun parseTracks(row: OutboxEntry): PlaylistTracksIntent? = try {
        com.gesaracino.cithara.library.album.LibraryJson.gson.fromJson(row.payload, PlaylistTracksIntent::class.java)
            ?.takeIf { !it.playlistId.isNullOrBlank() }
    } catch (_: RuntimeException) { null }
    private fun ids(songs: List<com.gesaracino.cithara.subsonic.models.Child>?) = songs?.map { it.id }

    suspend fun enqueueCreate(server: String, epoch: Long, name: String, tracks: List<String>): String? {
        if (name.isBlank() || tracks.any { it.isBlank() }) return null
        val id = "local-playlist:" + UUID.randomUUID()
        var saved = false
        changes.commitIfCurrentSuspending(server, epoch) {
            revisions.mutate(server) {
                withContext(dispatchers.io) {
                    db.withTransaction {
                        if (db.serverDao().getById(server) != null) {
                            val now = clock()
                            db.outboxDao().put(OutboxEntry(server, UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                                CREATE, key(id), gson.toJson(PlaylistCreateIntent(id, name, tracks.toList())), now, now, 0, OutboxProcessor.PENDING))
                            db.playlistDao().insertIfAbsentFor(server, com.gesaracino.cithara.subsonic.models.Playlist(id, name).apply { songCount = tracks.size })
                            val songs = tracks.map { com.gesaracino.cithara.subsonic.models.Child(it) }
                            db.librarySavedSongListDao().saveSync(com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity(
                                server, PlaylistDetailStore.projectionKey(id), com.gesaracino.cithara.library.album.LibraryJson.gson.toJson(songs), now))
                            saved = true
                        }
                    }
                }
            }
        }
        if (saved) onEnqueued()
        return id.takeIf { saved }
    }

    suspend fun enqueueDelete(server: String, epoch: Long, id: String): Boolean {
        if (id.isBlank()) return false
        var saved = false
        var held = false
        changes.commitIfCurrentSuspending(server, epoch) {
            revisions.mutate(server) {
                withContext(dispatchers.io) {
                    db.withTransaction {
                        val id = aliasFromJson(db.librarySavedSongListDao().getSync(server, aliasKey(id))?.songsJson) ?: id
                        if (db.serverDao().getById(server) == null) return@withTransaction
                        val dao = db.outboxDao()
                        val rows = dao.forKey(server, key(id))
                        val create = rows.firstOrNull { it.kind == CREATE }
                        val cancelCreate = create != null && create.state in setOf(OutboxProcessor.PENDING, OutboxProcessor.RETRY)
                        held = cancelCreate
                        // A playlist that was never sent keeps its creation and edits: the deletion row hides it like any
                        // pending deletion, so Undo gives it back whole; the next pass drops them all instead of sending
                        // them (see [cancelUnsentCreation]).
                        if (!cancelCreate) {
                            for (existing in rows) {
                                if (existing.kind != CREATE) dao.acknowledge(server, existing.operationId, existing.revision)
                            }
                        }
                        val previous = dao.maxCreatedAt(server, key(id))
                        check(previous < Long.MAX_VALUE)
                        val now = maxOf(clock(), previous + 1)
                        dao.put(OutboxEntry(server, UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                            DELETE, key(id), gson.toJson(PlaylistDeleteIntent(id)), now, now, 0, OutboxProcessor.PENDING))
                        saved = true
                    }
                }
            }
        }
        if (saved) {
            onEnqueued()
            if (held) wakeAfterUndoWindow(UNDO_HOLD_MILLIS + 250L)
        }
        return saved
    }

    /**
     * What keeps a deleted, never-sent playlist restorable beyond [UNDO_HOLD_MILLIS]: the Undo bar that is queued or
     * on screen. In memory on purpose: the hold only matters while that bar exists, which cannot outlive the process,
     * so nothing is stored and a restart falls back to the 6 s floor. Key: server, then the playlist's ordering key;
     * value: when the hold ends, or [Long.MAX_VALUE] until [releaseUndoHold].
     */
    private val undoBarHolds = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private fun holdKey(server: String, id: String) = server + "\u0000" + key(id)

    /**
     * The Undo bar for [id] is queued or shown: hold until it is gone. [barMillis] is the duration Material gave it
     * (null while it is not known, or when it is indefinite under touch exploration); a known one ends the hold at
     * [undoHoldMillis] from now and asks for the pass that follows, the same value for both.
     */
    fun holdUndo(server: String, id: String, barMillis: Long?) {
        val now = clock()
        undoBarHolds.entries.removeIf { it.value < now }
        if (barMillis == null) { undoBarHolds[holdKey(server, id)] = Long.MAX_VALUE; return }
        val hold = undoHoldMillis(barMillis)
        undoBarHolds[holdKey(server, id)] = now + hold
        wakeAfterUndoWindow(hold + 250L)
    }

    /** The Undo bar is gone (tapped, timed out, replaced or closed): the hold ends and the pass that was waiting runs. */
    fun releaseUndoHold(server: String, id: String) {
        if (undoBarHolds.remove(holdKey(server, id)) != null) wakeAfterUndoWindow(250L)
    }

    /**
     * The list a new track change is compared with: what the latest pending track change leaves, else the saved server
     * snapshot, else the saved projection. Null when the phone holds none of them. [rows] are the playlist's outbox rows.
     */
    private fun authoritativeList(server: String, id: String, rows: List<OutboxEntry>): List<com.gesaracino.cithara.subsonic.models.Child>? {
        val preceding = rows.lastOrNull { it.state != "review" && (it.kind == TRACKS || it.kind == TRACKS_BLOCKED) }
        val prior = when (preceding?.kind) {
            TRACKS -> parseTracks(preceding)?.desired
            TRACKS_BLOCKED -> parse(preceding)?.tracks?.map { com.gesaracino.cithara.subsonic.models.Child(it) }
            else -> null
        }
        return if (preceding != null) prior else
            PlaylistDetailStore.readSnapshot(db, server, id) ?: PlaylistDetailStore.readProjection(db, server, id)
    }

    /**
     * Whether [enqueueTracks] has a list to drop duplicates against for [id] (the same rule, including the alias of a
     * playlist created on this phone). Used to decide if the server must be asked before an add.
     */
    suspend fun hasBase(server: String, id: String): Boolean = withContext(dispatchers.io) {
        val actual = aliasFromJson(db.librarySavedSongListDao().getSync(server, aliasKey(id))?.songsJson) ?: id
        authoritativeList(server, actual, db.outboxDao().forKey(server, key(actual))) != null
    }

    /** The observed base is trusted only if it matches a durable complete server snapshot or the preceding intent. */
    suspend fun enqueueTracks(server: String, epoch: Long, id: String, action: String,
        observed: List<com.gesaracino.cithara.subsonic.models.Child>?, desired: List<com.gesaracino.cithara.subsonic.models.Child>?,
        additions: List<com.gesaracino.cithara.subsonic.models.Child>, removeIndex: Int?,
        requestedIndices: List<Int> = emptyList(), makePublic: Boolean = false, allowDuplicates: Boolean = true,
        onQueuedCount: (Int) -> Unit = {}): Boolean {
        if (id.isBlank() || action !in setOf("append", "remove", "replace", "undo")) return false
        var saved = false
        // How many of the added songs were really queued: fewer than asked when duplicates were dropped.
        var queuedCount = additions.size
        var nothingToSend = false
        changes.commitIfCurrentSuspending(server, epoch) {
            revisions.mutate(server) {
                withContext(dispatchers.io) {
                    db.withTransaction {
                        val id = aliasFromJson(db.librarySavedSongListDao().getSync(server, aliasKey(id))?.songsJson) ?: id
                        if (db.serverDao().getById(server) != null) {
                            val key = key(id)
                            val rows = db.outboxDao().forKey(server, key)
                            if (rows.any { it.kind == DELETE }) return@withTransaction
                            val authoritative = authoritativeList(server, id, rows)
                            val base = when {
                                observed == null -> authoritative
                                authoritative != null && ids(observed) == ids(authoritative) -> observed
                                else -> null
                            }
                            val indices = (if (requestedIndices.isNotEmpty()) requestedIndices else listOfNotNull(removeIndex)).distinct()
                            val additionsToSave = if (action == "append" && !allowDuplicates && base != null) {
                                val existing = base.mapTo(HashSet()) { it.id }
                                additions.filter { existing.add(it.id) }
                            } else additions
                            queuedCount = additionsToSave.size
                            if (action == "append" && additions.isNotEmpty() && additionsToSave.isEmpty()) {
                                // Every song is already in the playlist: there is nothing to send, so no entry is saved.
                                nothingToSend = true
                                saved = true
                                return@withTransaction
                            }
                            val wanted = when {
                                action == "append" -> base?.plus(additionsToSave)
                                action == "remove" && desired == null && base != null && indices.isNotEmpty() && indices.all { it in base.indices } ->
                                    base.filterIndexed { index, _ -> index !in indices }
                                else -> desired
                            }
                            val previous = db.outboxDao().maxCreatedAt(server, key)
                            check(previous < Long.MAX_VALUE)
                            val seq = maxOf(clock(), previous + 1)
                            val intent = PlaylistTracksIntent(id, action, base, wanted, additionsToSave.toList(), removeIndex, indices, makePublic, allowDuplicates)
                            db.outboxDao().put(OutboxEntry(server, UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                                TRACKS, key, com.gesaracino.cithara.library.album.LibraryJson.gson.toJson(intent), seq, seq, 0,
                                if (base == null && action != "append") "conflict" else OutboxProcessor.PENDING))
                            if (wanted != null) db.librarySavedSongListDao().saveSync(
                                com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity(server,
                                    PlaylistDetailStore.projectionKey(id), com.gesaracino.cithara.library.album.LibraryJson.gson.toJson(wanted), clock()))
                            saved = true
                        }
                    }
                }
            }
        }
        if (saved) {
            onQueuedCount(queuedCount)
            if (!nothingToSend) onEnqueued()
        }
        return saved
    }

    /** Each operation gets a database-allocated per-playlist sequence, independent of clock ties. */
    suspend fun enqueue(server: String, epoch: Long, id: String, name: String?, visibility: Boolean?, tracks: List<String>?): Boolean {
        if (id.isBlank() || (name == null && visibility == null && tracks == null)) return false
        var saved = false
        changes.commitIfCurrentSuspending(server, epoch) {
            revisions.mutate(server) {
                withContext(dispatchers.io) {
                    db.withTransaction {
                        val id = aliasFromJson(db.librarySavedSongListDao().getSync(server, aliasKey(id))?.songsJson) ?: id
                        if (db.serverDao().getById(server) != null) {
                            val key = key(id)
                            val queued = db.outboxDao().forKey(server, key)
                            if (queued.any { it.kind == DELETE }) return@withTransaction
                            val previous = db.outboxDao().maxCreatedAt(server, key)
                            check(previous < Long.MAX_VALUE - 1)
                            val seq = maxOf(clock(), previous + 1)
                            val base = db.playlistDao().getAllSync(server).firstOrNull { it.id == id }
                            // The visibility the playlist has for this change: the confirmed one, or the last queued change that
                            // still stands. A refused change is neither, so a rename never carries it.
                            val effective = effectiveVisibility(queued, base?.isUniversal)
                            val preservePublic = visibility == null && effective == true
                            val intent = PlaylistMetadataIntent(id, name, visibility, null, preservePublic, effectiveName(queued, base?.name), effective)
                            if (name != null || visibility != null) {
                                db.outboxDao().put(OutboxEntry(server, UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                                    KIND, key, gson.toJson(intent), seq, seq, 0, OutboxProcessor.PENDING))
                                if (name != null) db.playlistDao().updateName(server, id, name)
                                if (visibility != null) db.playlistDao().updateVisibility(server, id, visibility)
                            }
                            if (tracks != null) {
                                val markerSeq = if (name != null || visibility != null) seq + 1 else seq
                                val preceding = db.outboxDao().forKey(server, key).lastOrNull {
                                    it.state != "review" && (it.kind == TRACKS || it.kind == TRACKS_BLOCKED)
                                }
                                val snapshot = if (preceding != null) when (preceding.kind) {
                                    TRACKS -> parseTracks(preceding)?.desired
                                    TRACKS_BLOCKED -> parse(preceding)?.tracks?.map { com.gesaracino.cithara.subsonic.models.Child(it) }
                                    else -> null
                                } else PlaylistDetailStore.readSnapshot(db, server, id)
                                    ?: PlaylistDetailStore.readProjection(db, server, id)
                                val desired = tracks.map { com.gesaracino.cithara.subsonic.models.Child(it) }
                                val trackIntent = PlaylistTracksIntent(id, "replace", snapshot, desired)
                                db.outboxDao().put(OutboxEntry(server, UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                                    TRACKS, key, com.gesaracino.cithara.library.album.LibraryJson.gson.toJson(trackIntent),
                                    markerSeq, markerSeq, 0, if (snapshot == null) "conflict" else OutboxProcessor.PENDING))
                                db.librarySavedSongListDao().saveSync(com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity(
                                    server, PlaylistDetailStore.projectionKey(id), com.gesaracino.cithara.library.album.LibraryJson.gson.toJson(desired), clock()))
                            }
                            saved = true
                        }
                    }
                }
            }
        }
        if (saved) onEnqueued()
        return saved
    }

    suspend fun hasWork(server: String): Boolean = db.outboxDao().forServer(server).any {
        it.kind in setOf(KIND, TRACKS, CREATE, DELETE) && it.state in setOf(OutboxProcessor.PENDING, OutboxProcessor.RETRY, OutboxProcessor.SENDING, OutboxProcessor.UNCERTAIN)
    }

    /**
     * A single in-process pass. Claim, send, commit: the row is claimed (`sending`, durably) in a short local section,
     * the request runs with no lock held (neither [passMutex]'s peers nor the playlist's lock: a person's Discard, Retry,
     * Drop-missing and Undo never wait for it), and its outcome is committed in a short local section against the claimed
     * revision. [passMutex] serializes whole passes and is held for the pass, requests included; no user action takes it.
     */
    suspend fun run(server: String): Boolean = passMutex.withLock {
        var retry = false
        val rows = db.outboxDao().forServer(server)
        val blocked = HashSet<String>()
        for (row in rows) {
            if (!row.orderingKey.startsWith(KEY_PREFIX) || row.orderingKey in blocked) continue
            if (row.state == "review") { blocked.add(row.orderingKey); continue }
            if (row.kind == TRACKS_BLOCKED) {
                db.outboxDao().updateDelivery(server, row.operationId, row.revision, "conflict", row.attempts, row.nextAttemptAt)
                blocked.add(row.orderingKey)
                continue
            }
            if (row.kind != KIND && row.kind != TRACKS && row.kind != CREATE && row.kind != DELETE) { blocked.add(row.orderingKey); continue }
            if (row.kind == CREATE && row.state in setOf(OutboxProcessor.PENDING, OutboxProcessor.RETRY) &&
                rows.any { it.orderingKey == row.orderingKey && it.kind == DELETE && it.state in UNDOABLE_STATES }) {
                val deletedAt = rows.filter { it.orderingKey == row.orderingKey && it.kind == DELETE }.maxOf { it.createdAt }
                val heldUntil = maxOf(deletedAt + UNDO_HOLD_MILLIS, undoBarHolds[holdKey(server, row.orderingKey.removePrefix(KEY_PREFIX))] ?: 0L)
                if (clock() < heldUntil) {
                    // The Undo window is still open (6 s, or as long as the Undo bar is on screen): whatever the
                    // connection, no pass drops or sends this playlist yet, so Undo always gives it back whole.
                    // A wake-up is scheduled for the end of the window.
                    blocked.add(row.orderingKey)
                    retry = true
                    continue
                }
                // A playlist that was never sent and whose deletion is waiting: nothing is sent, all of it goes.
                cancelUnsentCreation(server, row)
                blocked.add(row.orderingKey)
                continue
            }
            val metadata = if (row.kind == KIND) parse(row) else null
            val tracks = if (row.kind == TRACKS) parseTracks(row) else null
            val create = if (row.kind == CREATE) try { gson.fromJson(row.payload, PlaylistCreateIntent::class.java) } catch (_: RuntimeException) { null } else null
            val deletion = if (row.kind == DELETE) try { gson.fromJson(row.payload, PlaylistDeleteIntent::class.java) } catch (_: RuntimeException) { null } else null
            val playlistId = metadata?.playlistId ?: tracks?.playlistId ?: create?.playlistId ?: deletion?.playlistId
            if (playlistId == null) { blocked.add(row.orderingKey); continue }
            val epoch = changes.current(server)
            var client: Subsonic? = null
            var state = row.state
            val captured = changes.commitIfCurrentSuspending(server, epoch) {
                val current = db.outboxDao().get(server, row.operationId)
                if (current?.revision == row.revision && db.serverDao().getById(server) != null) {
                    state = if (current.state == OutboxProcessor.SENDING) OutboxProcessor.UNCERTAIN else current.state
                    if (state == OutboxProcessor.PENDING || state == OutboxProcessor.UNCERTAIN ||
                        (state == OutboxProcessor.RETRY && current.nextAttemptAt <= clock())) {
                        client = try { writer.prepare(server) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                        if (client != null && state != OutboxProcessor.UNCERTAIN) {
                            db.outboxDao().updateDelivery(server, row.operationId, row.revision, OutboxProcessor.SENDING, row.attempts, row.nextAttemptAt)
                        }
                    } else if (state == OutboxProcessor.RETRY) retry = true
                }
            }
            val prepared = client
            if (!captured || prepared == null) {
                if (captured && state in setOf(OutboxProcessor.PENDING, OutboxProcessor.RETRY, OutboxProcessor.UNCERTAIN)) {
                    retry = true
                }
                blocked.add(row.orderingKey)
                continue
            }
            var createdId: String? = null
            var confirmed = false
            val flight = flightKey(row)
            try {
            // The lock covers only this short local check; the request below runs outside it (claim, send, commit).
            val claimed = playlistLock(server, playlistId).withLock {
                var stillCurrent = false
                changes.commitIfCurrentSuspending(server, epoch) {
                    val latest = db.outboxDao().get(server, row.operationId)
                    stillCurrent = latest?.revision == row.revision &&
                        (latest.state == OutboxProcessor.SENDING || latest.state == OutboxProcessor.UNCERTAIN)
                }
                if (stillCurrent) inFlight.add(flight)
                stillCurrent
            }
            val outcome = if (!claimed) WriteResult.Uncertain(row.revision, "STALE_REVISION") else {
                withTimeoutOrNull(110_000) {
                    if (metadata != null) dispatch(server, epoch, row, metadata, prepared, state == OutboxProcessor.UNCERTAIN)
                    else if (tracks != null) dispatchTracks(server, epoch, row, tracks, prepared, state == OutboxProcessor.UNCERTAIN)
                    else if (create != null) {
                        val answer = dispatchCreate(server, epoch, row, checkNotNull(create), prepared, state == OutboxProcessor.UNCERTAIN)
                        createdId = answer.second
                        answer.first
                    } else dispatchDelete(server, epoch, row, checkNotNull(deletion), prepared, state == OutboxProcessor.UNCERTAIN)
                }
                    ?: WriteResult.Uncertain(row.revision, "TIMEOUT")
            }
            changes.commitIfCurrentSuspending(server, epoch) {
                revisions.mutate(server) {
                    when (outcome) {
                        is WriteResult.Confirmed -> {
                            db.withTransaction {
                                if (row.kind == CREATE && createdId != null) {
                                    // The mapping and dependent rows move together with the exact acknowledgement.
                                    confirmed = mapCreatedPlaylist(server, row, checkNotNull(create), checkNotNull(createdId))
                                } else if (db.outboxDao().acknowledge(server, row.operationId, row.revision) == 1) {
                                    if (row.kind == TRACKS) {
                                        // A write acknowledgement does not describe the resulting order. Keep the
                                        // projection, invalidate the old server snapshot, and refresh after commit.
                                        db.librarySavedSongListDao().deleteSync(server, PlaylistDetailStore.snapshotKey(playlistId))
                                    }
                                    if (row.kind == DELETE) removePlaylistLocally(server, playlistId)
                                    confirmed = true
                                }
                            }
                        }
                        is WriteResult.Retryable -> {
                            val attempts = row.attempts + 1
                            val delay = (30_000L shl (attempts - 1).coerceIn(0, 5)).coerceAtMost(900_000L)
                            db.outboxDao().updateDelivery(server, row.operationId, row.revision, OutboxProcessor.RETRY, attempts, clock() + delay)
                            retry = true
                        }
                        is WriteResult.AuthenticationRequired -> {
                            db.outboxDao().updateDelivery(server, row.operationId, row.revision, OutboxProcessor.AUTH, row.attempts, row.nextAttemptAt)
                            onAuthenticationRequired(server)
                        }
                        is WriteResult.Refused -> db.withTransaction {
                            db.outboxDao().updateDelivery(server, row.operationId, row.revision, OutboxProcessor.REFUSED, row.attempts, row.nextAttemptAt)
                            // Error 70 on a change to a playlist: the server no longer has it.
                            if (outcome.code == "SUBSONIC_70" && (row.kind == KIND || row.kind == TRACKS)) markMissing(server, playlistId)
                            // A refused visibility is not the server's: the playlist shows the effective one again, the row stays listed.
                            if (metadata != null) { revertRefusedVisibility(server, row, metadata); revertRefusedName(server, row, metadata) }
                        }
                        is WriteResult.Uncertain -> db.outboxDao().updateDelivery(server, row.operationId, row.revision,
                            if (row.kind == TRACKS || row.kind == CREATE) when (outcome.code) {
                                "UNSAFE_VISIBILITY" -> "conflict_visibility"
                                "EMPTY_REPLACE_UNVERIFIED" -> "conflict_empty"
                                else -> "conflict"
                            } else OutboxProcessor.UNCERTAIN,
                            row.attempts, row.nextAttemptAt)
                    }
                }
            }
            } finally { inFlight.remove(flight) }
            if (confirmed) {
                onConfirmed(server, epoch)
                // This pass captured the old key and payloads before the atomic ID mapping.
                if (row.kind == CREATE) { retry = true; break }
            } else blocked.add(row.orderingKey)
        }
        retry
    }

    /**
     * A visibility change the server refused is no longer shown as the playlist's visibility: the local
     * projection goes back to the effective value (the last queued change that still stands, else the value the
     * playlist had when the refused change was queued), and the changes queued behind it are re-based on it. The row
     * stays listed (Retry, Discard). Only for the exact refused revision.
     */
    private suspend fun revertRefusedVisibility(server: String, row: OutboxEntry, intent: PlaylistMetadataIntent) {
        if (intent.visibility == null) return
        val current = db.outboxDao().get(server, row.operationId)
        if (current == null || current.revision != row.revision || isEffective(current.state)) return
        val rows = db.outboxDao().forKey(server, row.orderingKey)
        (queuedVisibility(rows) ?: intent.baseVisibility)?.let { db.playlistDao().updateVisibility(server, intent.playlistId, it) }
        repairFollowers(server, rows.dropWhile { it.operationId != row.operationId }.drop(1), intent.baseVisibility)
    }

    /**
     * A rename the server refused is no longer shown as the playlist's name: the playlist goes back to the effective
     * name (the last queued rename that still stands, else the confirmed one). The row stays listed (Retry, Discard).
     * Only for the exact refused revision.
     */
    private suspend fun revertRefusedName(server: String, row: OutboxEntry, intent: PlaylistMetadataIntent) {
        if (intent.name == null) return
        val current = db.outboxDao().get(server, row.operationId)
        if (current == null || current.revision != row.revision || isEffective(current.state)) return
        effectiveName(db.outboxDao().forKey(server, row.orderingKey), intent.baseName)?.let { db.playlistDao().updateName(server, intent.playlistId, it) }
    }

    /**
     * Re-bases the name and visibility rows queued after a visibility row that was refused, dropped or sent again: a
     * rename carries `preservePublic` and a base visibility computed from what precedes it, so when what precedes it
     * changes they are computed again, and a later rename can never send a visibility that was refused or discarded.
     * [start] is the visibility in force just after the changed row. Rows already `sending` are left as they are.
     */
    private suspend fun repairFollowers(server: String, followers: List<OutboxEntry>, start: Boolean?) {
        var visibility = start ?: return
        for (follower in followers) {
            if (follower.kind != KIND || follower.state == "review") continue
            if (follower.state == OutboxProcessor.SENDING) break
            val intent = parse(follower) ?: continue
            val next = if (intent.visibility == null) intent.copy(preservePublic = visibility, baseVisibility = visibility)
                else intent.copy(baseVisibility = visibility)
            if (next != intent) db.outboxDao().put(follower.copy(payload = gson.toJson(next)))
            if (intent.visibility != null && isEffective(follower.state)) visibility = intent.visibility
        }
    }

    /**
     * The Undo window of a deleted, never-sent playlist is over (a pass is about to send its creation): the creation,
     * its edits and the deletion are dropped together with the local playlist, and nothing reaches the server.
     * Only if the creation was not sent and a deletion is still waiting; otherwise nothing changes.
     */
    private suspend fun cancelUnsentCreation(server: String, create: OutboxEntry) {
        val id = playlistIdOf(create)
        playlistLock(server, id).withLock {
            val epoch = changes.current(server)
            changes.commitIfCurrentSuspending(server, epoch) {
                revisions.mutate(server) {
                    withContext(dispatchers.io) {
                        db.withTransaction {
                            val rows = db.outboxDao().forKey(server, create.orderingKey)
                            val current = rows.firstOrNull { it.operationId == create.operationId } ?: return@withTransaction
                            if (current.revision != create.revision ||
                                current.state !in setOf(OutboxProcessor.PENDING, OutboxProcessor.RETRY)) return@withTransaction
                            if (rows.none { it.kind == DELETE && it.state in UNDOABLE_STATES }) return@withTransaction
                            for (row in rows) db.outboxDao().acknowledge(server, row.operationId, row.revision)
                            removePlaylistLocally(server, id)
                        }
                    }
                }
            }
        }
    }

    /** The playlist is gone from this phone: its saved lists, tracks, pin, keep-synced flag and catalogue row. */
    private suspend fun removePlaylistLocally(server: String, playlistId: String) {
        val saved = db.librarySavedSongListDao()
        saved.deleteSync(server, PlaylistDetailStore.snapshotKey(playlistId))
        saved.deleteSync(server, PlaylistDetailStore.projectionKey(playlistId))
        saved.deleteSync(server, PlaylistDetailStore.missingKey(playlistId))
        db.playlistSongDao().deleteForPlaylist(server, playlistId)
        db.pinnedPlaylistDao().unpin(server, playlistId)
        db.syncedPlaylistDao().remove(playlistId, server)
        db.playlistDao().deleteById(server, playlistId)
    }

    /** Remembers that the server answered "not found" for a playlist that has queued changes (the card says so). */
    private fun markMissing(server: String, playlistId: String) {
        db.librarySavedSongListDao().saveSync(com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity(
            server, PlaylistDetailStore.missingKey(playlistId), "true", clock()))
    }

    fun observeMissing(serverId: String, playlistId: String) =
        db.librarySavedSongListDao().observe(serverId, PlaylistDetailStore.missingKey(playlistId))

    /**
     * Takes back a queued deletion while it has not been dispatched: the row is removed and the playlist shows
     * again. False when the row is sending, uncertain, gone or refused, or when a delivery of this playlist
     * is running (a try-lock: this never waits for the network), and then nothing changes. Earlier unsent edits
     * were replaced by the deletion and are not restored.
     */
    suspend fun undoDelete(server: String, epoch: Long, id: String): Boolean {
        val actual = resolvedId(server, id)
        val lock = playlistLock(server, actual)
        if (!lock.tryLock()) return false
        try {
            var undone = false
            changes.commitIfCurrentSuspending(server, epoch) {
                revisions.mutate(server) {
                    withContext(dispatchers.io) {
                        db.withTransaction {
                            val rows = db.outboxDao().forKey(server, key(actual))
                            val delete = rows.singleOrNull { it.kind == DELETE } ?: return@withTransaction
                            if (delete.state !in setOf(OutboxProcessor.PENDING, OutboxProcessor.RETRY, OutboxProcessor.AUTH)) return@withTransaction
                            if (db.outboxDao().acknowledge(server, delete.operationId, delete.revision) != 1) return@withTransaction
                            // The edits the deletion replaced are gone; do not keep showing their projected tracks.
                            if (rows.size == 1) db.librarySavedSongListDao().deleteSync(server, PlaylistDetailStore.projectionKey(actual))
                            undone = true
                        }
                    }
                }
            }
            return undone
        } finally {
            lock.unlock()
        }
    }

    /**
     * Drops every queued change of a playlist the server deleted (the card's "Discard changes") and the local
     * playlist. It needs no connection. Only a playlist marked as missing, with no change in flight.
     */
    suspend fun discardMissing(server: String, epoch: Long, id: String): Boolean = playlistLock(server, id).withLock {
        var done = false
        changes.commitIfCurrentSuspending(server, epoch) {
            revisions.mutate(server) {
                withContext(dispatchers.io) {
                    db.withTransaction {
                        if (db.librarySavedSongListDao().getSync(server, PlaylistDetailStore.missingKey(id)) == null) return@withTransaction
                        val rows = db.outboxDao().forKey(server, key(id))
                        if (rows.any { it.state == OutboxProcessor.SENDING || flightKey(it) in inFlight }) return@withTransaction
                        for (row in rows) db.outboxDao().acknowledge(server, row.operationId, row.revision)
                        removePlaylistLocally(server, id)
                        done = true
                    }
                }
            }
        }
        if (done) onConfirmed(server, epoch)
        done
    }

    /**
     * A person asked to send a stuck playlist change again (the list of waiting changes): a refused, `auth` or
     * uncertain row of exactly this revision becomes pending and due now. False when it is gone, was replaced or
     * is in another state. Whether a new attempt is safe is the caller's decision.
     */
    suspend fun retry(entry: OutboxEntry, epoch: Long): Boolean = playlistLock(entry.serverId, playlistIdOf(entry)).withLock {
        // A row whose request or reconciliation is out right now is being sent: it answers at once, it is not requeued.
        if (flightKey(entry) in inFlight) return@withLock false
        var requeued = false
        changes.commitIfCurrentSuspending(entry.serverId, epoch) {
            revisions.mutate(entry.serverId) {
                withContext(dispatchers.io) {
                    db.withTransaction {
                        requeued = db.outboxDao().requeue(entry.serverId, entry.operationId, entry.revision, clock(), UUID.randomUUID().toString()) == 1
                        if (requeued && entry.kind == KIND) { reapplyRetriedVisibility(entry); reapplyRetriedName(entry) }
                    }
                }
            }
        }
        if (requeued) onEnqueued()
        requeued
    }

    /** An explicit Retry of a refused visibility change makes it the effective one again (the person asked to send it). */
    private suspend fun reapplyRetriedVisibility(entry: OutboxEntry) {
        val intent = parse(entry)?.takeIf { it.visibility != null } ?: return
        val rows = db.outboxDao().forKey(entry.serverId, entry.orderingKey)
        queuedVisibility(rows)?.let { db.playlistDao().updateVisibility(entry.serverId, intent.playlistId, it) }
        repairFollowers(entry.serverId, rows.dropWhile { it.operationId != entry.operationId }.drop(1), intent.visibility)
    }

    /** An explicit Retry of a refused rename makes it the effective name again (the person asked to send it). */
    private suspend fun reapplyRetriedName(entry: OutboxEntry) {
        val intent = parse(entry)?.takeIf { it.name != null } ?: return
        val rows = db.outboxDao().forKey(entry.serverId, entry.orderingKey)
        effectiveName(rows, null)?.let { db.playlistDao().updateName(entry.serverId, intent.playlistId, it) }
    }

    /**
     * Drops a queued playlist change on the person's request (the list of waiting changes) and reverts what it
     * showed, in the epoch fence, never while it is being sent:
     * - a creation: the playlist does not exist on the server, so it and everything queued for it go;
     * - a deletion: the playlist shows again (the edits the deletion replaced stay lost, as with Undo);
     * - a name or visibility change: the value the playlist had when it was queued comes back, unless another
     *   queued change sets it;
     * - a track change: it and the later track changes (built on its result) go, and the tracks shown are those
     *   of the last remaining track change, or the server's.
     * The exact revision only.
     */
    suspend fun discard(entry: OutboxEntry, epoch: Long): Boolean {
        val server = entry.serverId
        val id = playlistIdOf(entry)
        return playlistLock(server, id).withLock {
            var done = false
            changes.commitIfCurrentSuspending(server, epoch) {
                revisions.mutate(server) {
                    withContext(dispatchers.io) {
                        db.withTransaction {
                            val rows = db.outboxDao().forKey(server, entry.orderingKey)
                            val row = rows.firstOrNull { it.operationId == entry.operationId } ?: return@withTransaction
                            if (row.revision != entry.revision) return@withTransaction
                            val doomed = when (row.kind) {
                                CREATE -> rows
                                TRACKS, TRACKS_BLOCKED -> rows.dropWhile { it.operationId != row.operationId }
                                    .filter { it.kind == TRACKS || it.kind == TRACKS_BLOCKED }
                                KIND, DELETE -> listOf(row)
                                else -> return@withTransaction
                            }
                            // Being sent (or reconciled) right now: it answers at once, nothing is cancelled that may be applied.
                            if (doomed.any { it.state == OutboxProcessor.SENDING || flightKey(it) in inFlight }) return@withTransaction
                            for (gone in doomed) db.outboxDao().acknowledge(server, gone.operationId, gone.revision)
                            if (row.kind == CREATE) {
                                removePlaylistLocally(server, id)
                            } else {
                                val remaining = db.outboxDao().forKey(server, entry.orderingKey).filter { it.state != "review" }
                                if (row.kind == KIND) {
                                    restoreMetadata(server, id, doomed, remaining)
                                    // What was queued after a dropped visibility change is re-based on what is in force without it.
                                    parse(row)?.takeIf { it.visibility != null }?.let { gone ->
                                        repairFollowers(server, rows.dropWhile { it.operationId != row.operationId }.drop(1), gone.baseVisibility)
                                    }
                                }
                                if (row.kind == TRACKS || row.kind == TRACKS_BLOCKED) restoreTracks(server, id, remaining)
                            }
                            done = true
                        }
                    }
                }
            }
            if (done) onConfirmed(server, epoch)
            done
        }
    }

    /** The playlist an outbox row belongs to: its ordering key without the prefix (a temporary id for a new playlist). */
    private fun playlistIdOf(entry: OutboxEntry): String = entry.orderingKey.removePrefix(KEY_PREFIX)

    /** Name and visibility after dropped changes: the last remaining change that sets each, else the value saved when the dropped one was queued. */
    private suspend fun restoreMetadata(server: String, id: String, dropped: List<OutboxEntry>, remaining: List<OutboxEntry>) {
        val before = dropped.filter { it.kind == KIND }.mapNotNull(::parse)
        val name = remaining.filter { it.kind == KIND && isEffective(it.state) }.mapNotNull(::parse).lastOrNull { it.name != null }?.name
            ?: confirmedName(dropped + remaining)
        val visibility = queuedVisibility(remaining) ?: before.firstNotNullOfOrNull { it.baseVisibility }
        if (name != null) db.playlistDao().updateName(server, id, name)
        if (visibility != null) db.playlistDao().updateVisibility(server, id, visibility)
    }

    /** The tracks shown after dropped track changes: those of the last remaining one, else the server's (the saved projection is removed). */
    private suspend fun restoreTracks(server: String, id: String, remaining: List<OutboxEntry>) {
        val trackRow = remaining.lastOrNull { it.kind == TRACKS || it.kind == TRACKS_BLOCKED }
        val projection = when (trackRow?.kind) {
            TRACKS -> parseTracks(trackRow)?.desired
            TRACKS_BLOCKED -> parse(trackRow)?.tracks?.map { com.gesaracino.cithara.subsonic.models.Child(it) }
            else -> null
        }
        if (projection != null) db.librarySavedSongListDao().saveSync(
            com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity(server,
                PlaylistDetailStore.projectionKey(id), com.gesaracino.cithara.library.album.LibraryJson.gson.toJson(projection), clock()))
        else db.librarySavedSongListDao().deleteSync(server, PlaylistDetailStore.projectionKey(id))
    }

    private suspend fun dispatchDelete(server: String, epoch: Long, row: OutboxEntry, intent: PlaylistDeleteIntent,
        client: Subsonic, uncertain: Boolean): WriteResult = coroutineScope {
        if (intent.playlistId.startsWith("local-playlist:")) return@coroutineScope WriteResult.Uncertain(row.revision, "UNMAPPED_ID")
        suspend fun reconcile(): WriteResult {
            val response = try { client.playlistClient.getPlaylistFresh(intent.playlistId).awaitResponse() }
                catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (response == null || response.raw().networkResponse == null || response.raw().cacheResponse != null)
                return WriteResult.Uncertain(row.revision, "READ_FAILED")
            return if (ApiOutcomeClassifier.DEFAULT.classify(response) is ApiOutcome.NotFound)
                WriteResult.Confirmed(row.revision) else WriteResult.Uncertain(row.revision, "DELETE_UNRESOLVED")
        }
        if (uncertain) return@coroutineScope reconcile()
        var current = false
        changes.commitIfCurrentSuspending(server, epoch) {
            val latest = db.outboxDao().get(server, row.operationId)
            current = latest?.revision == row.revision && latest.state == OutboxProcessor.SENDING
        }
        if (!current) return@coroutineScope WriteResult.Uncertain(row.revision, "STALE_EPOCH")
        var job: kotlinx.coroutines.Deferred<WriteResult>? = null
        if (!changes.deliverIfCurrent(server, epoch, Runnable {
            job = async(start = CoroutineStart.UNDISPATCHED) {
                writer.sendPrepared(server, row.revision, WriteOperation.DELETE_PLAYLIST, listOf("id" to intent.playlistId), client)
            }
        })) return@coroutineScope WriteResult.Uncertain(row.revision, "STALE_EPOCH")
        val result = checkNotNull(job).await()
        if (result is WriteResult.Refused && result.code == "SUBSONIC_70") reconcile() else result
    }

    /**
     * Sends a new playlist once. The list read before it may be tried again, as nothing was written yet. The answer to the
     * creation itself is final when it does not prove that nothing happened: the person then decides ([createCandidates],
     * [adoptCreateCandidate]); a playlist of the same name is never linked by itself.
     */
    private suspend fun dispatchCreate(server: String, epoch: Long, row: OutboxEntry, intent: PlaylistCreateIntent,
        client: Subsonic, uncertain: Boolean): Pair<WriteResult, String?> = coroutineScope {
        if (uncertain) return@coroutineScope WriteResult.Uncertain(row.revision, "AMBIGUOUS_CREATE") to null
        val response = try { client.playlistClient.playlistsFresh.awaitResponse() }
            catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        if (response == null || response.raw().networkResponse == null || response.raw().cacheResponse != null)
            return@coroutineScope WriteResult.Retryable(row.revision, "READ_FAILED") to null
        // Nothing was written yet: the read's failure is classified by what the server said, not always retried.
        val readOutcome = ApiOutcomeClassifier.DEFAULT.classify(response)
        if (readOutcome !is ApiOutcome.Ok) return@coroutineScope OutboxWriteClient.classifyPreRead(row.revision, readOutcome) to null
        val envelope = response.body()?.subsonicResponse?.playlists
            ?: return@coroutineScope WriteResult.Retryable(row.revision, "READ_FAILED") to null
        val playlists = envelope.playlists.orEmpty()
        val profile = com.gesaracino.cithara.subsonic.profile.ServerProfileStore().get(server)
        if (!com.gesaracino.cithara.subsonic.profile.ServerPolicies.createsSeparatePlaylistForSameName(profile) &&
            playlists.any { com.gesaracino.cithara.repository.PlaylistServerRules.sameName(it.name, intent.name) })
            return@coroutineScope WriteResult.Uncertain(row.revision, "CANDIDATE_EXISTS") to null
        var current = false
        changes.commitIfCurrentSuspending(server, epoch) {
            val latest = db.outboxDao().get(server, row.operationId)
            current = latest?.revision == row.revision && latest.state == OutboxProcessor.SENDING
        }
        if (!current) return@coroutineScope WriteResult.Uncertain(row.revision, "STALE_EPOCH") to null
        var job: kotlinx.coroutines.Deferred<com.gesaracino.cithara.library.outbox.PreparedWriteAnswer>? = null
        if (!changes.deliverIfCurrent(server, epoch, Runnable {
            job = async(start = CoroutineStart.UNDISPATCHED) {
                writer.sendPreparedAnswer(server, row.revision, WriteOperation.CREATE_PLAYLIST,
                    listOf("name" to intent.name) + intent.tracks.map { "songId" to it }, client)
            }
        })) return@coroutineScope WriteResult.Uncertain(row.revision, "STALE_EPOCH") to null
        val answer = checkNotNull(job).await()
        val id = answer.createdPlaylistId?.takeUnless { it.startsWith("local-playlist:") }
        if (answer.result is WriteResult.Confirmed && id == null)
            return@coroutineScope WriteResult.Uncertain(row.revision, "CREATE_ID_UNKNOWN") to null
        if (id != null && playlists.any { it.id == id })
            return@coroutineScope WriteResult.Uncertain(row.revision, "EXISTING_ID") to null
        answer.result.forUnrepeatableWrite() to id
    }

    private suspend fun mapCreatedPlaylist(server: String, row: OutboxEntry, intent: PlaylistCreateIntent, id: String): Boolean {
        val dao = db.outboxDao()
        if (dao.acknowledge(server, row.operationId, row.revision) != 1) return false
        val remaining = dao.forKey(server, row.orderingKey)
        var sequence = dao.maxCreatedAt(server, key(id))
        for (dependent in remaining) {
            check(sequence < Long.MAX_VALUE)
            sequence = maxOf(sequence + 1, dependent.createdAt)
            val payload = when (dependent.kind) {
                KIND, TRACKS_BLOCKED -> parse(dependent)?.copy(playlistId = id)?.let(gson::toJson)
                TRACKS -> parseTracks(dependent)?.copy(playlistId = id)?.let(com.gesaracino.cithara.library.album.LibraryJson.gson::toJson)
                DELETE -> gson.toJson(PlaylistDeleteIntent(id))
                else -> null
            } ?: error("Invalid dependent playlist operation")
            dao.put(dependent.copy(orderingKey = key(id), payload = payload, createdAt = sequence))
        }
        val saved = db.librarySavedSongListDao()
        saved.getSync(server, PlaylistDetailStore.projectionKey(intent.playlistId))?.let {
            saved.saveSync(it.copy(listKey = PlaylistDetailStore.projectionKey(id)))
        }
        saved.saveSync(com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity(
            server, aliasKey(intent.playlistId), gson.toJson(id), clock()))
        saved.deleteSync(server, PlaylistDetailStore.projectionKey(intent.playlistId))
        db.playlistDao().insertIfAbsentFor(server, com.gesaracino.cithara.subsonic.models.Playlist(id, intent.name).apply { songCount = intent.tracks.size })
        db.playlistDao().deleteById(server, intent.playlistId)
        return true
    }

    /** User explicitly identifies a fresh server candidate for exactly the displayed create revision. */
    suspend fun createCandidates(server: String, epoch: Long, temporaryId: String, operationId: String,
        revision: String): List<com.gesaracino.cithara.subsonic.models.Playlist>? {
        var client: Subsonic? = null
        var selected: OutboxEntry? = null
        changes.commitIfCurrentSuspending(server, epoch) {
            val row = db.outboxDao().forKey(server, key(temporaryId)).firstOrNull()
            if (row?.kind == CREATE && row.operationId == operationId && row.revision == revision && row.state == "conflict") {
                selected = row; client = writer.prepare(server)
            }
        }
        val row = selected ?: return null
        val intent = try { gson.fromJson(row.payload, PlaylistCreateIntent::class.java) } catch (_: RuntimeException) { null } ?: return null
        val response = try { withTimeoutOrNull(110_000) { client?.playlistClient?.playlistsFresh?.awaitResponse() } }
            catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: return null
        if (response.raw().networkResponse == null || response.raw().cacheResponse != null ||
            ApiOutcomeClassifier.DEFAULT.classify(response) !is ApiOutcome.Ok) return null
        val envelope = response.body()?.subsonicResponse?.playlists ?: return null
        var result: List<com.gesaracino.cithara.subsonic.models.Playlist>? = null
        changes.commitIfCurrentSuspending(server, epoch) {
            val head = db.outboxDao().forKey(server, key(temporaryId)).firstOrNull()
            if (head?.operationId == operationId && head.revision == revision && head.state == "conflict")
                result = envelope.playlists.orEmpty().filter { !it.id.isNullOrBlank() &&
                    com.gesaracino.cithara.repository.PlaylistServerRules.sameName(it.name, intent.name) }
        }
        return result
    }

    suspend fun adoptCreateCandidate(server: String, epoch: Long, temporaryId: String, operationId: String,
        revision: String, candidateId: String, expectedDelete: Boolean): Boolean = kotlin.run adopt@ {
        // No lock across the candidate read: the commit checks the exact head, revision and state, and takes the lock only for itself.
        if (candidateId.isBlank() || candidateId.startsWith("local-playlist:")) return@adopt false
        var client: Subsonic? = null
        var selected: OutboxEntry? = null
        changes.commitIfCurrentSuspending(server, epoch) {
            val row = db.outboxDao().forKey(server, key(temporaryId)).firstOrNull()
            if (row?.kind == CREATE && row.operationId == operationId && row.revision == revision && row.state == "conflict") {
                selected = row
                client = writer.prepare(server)
            }
        }
        val row = selected ?: return@adopt false
        val intent = try { gson.fromJson(row.payload, PlaylistCreateIntent::class.java) } catch (_: RuntimeException) { null } ?: return@adopt false
        val response = try { withTimeoutOrNull(110_000) { client?.playlistClient?.getPlaylistFresh(candidateId)?.awaitResponse() } }
            catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: return@adopt false
        if (response.raw().networkResponse == null || response.raw().cacheResponse != null ||
            ApiOutcomeClassifier.DEFAULT.classify(response) !is ApiOutcome.Ok) return@adopt false
        val candidate = response.body()?.subsonicResponse?.playlist ?: return@adopt false
        if (candidate.id != candidateId || !com.gesaracino.cithara.repository.PlaylistServerRules.sameName(candidate.name, intent.name)) return@adopt false
        var changed = false
        playlistLock(server, temporaryId).withLock { changes.commitIfCurrentSuspending(server, epoch) {
            revisions.mutate(server) {
                db.withTransaction {
                    val rows = db.outboxDao().forKey(server, key(temporaryId))
                    val head = rows.firstOrNull()
                    if (head?.operationId == operationId && head.revision == revision && head.state == "conflict" &&
                        rows.any { it.kind == DELETE } == expectedDelete)
                        changed = mapCreatedPlaylist(server, head, intent, candidateId)
                }
            }
        } }
        if (changed) { onConfirmed(server, epoch); onEnqueued() }
        changed
    }

    /** A first attempt follows a fresh complete comparison; a lost response is never replayed. */
    private suspend fun dispatchTracks(server: String, epoch: Long, row: OutboxEntry, intent: PlaylistTracksIntent,
        client: Subsonic, uncertain: Boolean): WriteResult = coroutineScope {
        if (intent.playlistId.startsWith("local-playlist:")) return@coroutineScope WriteResult.Uncertain(row.revision, "UNMAPPED_ID")
        if (uncertain) return@coroutineScope WriteResult.Uncertain(row.revision, "AMBIGUOUS_TRACK_WRITE")
        var job: kotlinx.coroutines.Deferred<WriteResult>? = null
        if (!changes.deliverIfCurrent(server, epoch, Runnable {
            job = async(start = CoroutineStart.UNDISPATCHED) {
                val response = try { client.playlistClient.getPlaylistFresh(intent.playlistId).awaitResponse() }
                catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                if (response == null || response.raw().networkResponse == null || response.raw().cacheResponse != null)
                    return@async WriteResult.Retryable(row.revision, "READ_FAILED")
                val readOutcome = ApiOutcomeClassifier.DEFAULT.classify(response)
                // Error 70: the server no longer has the playlist. Refused (and marked missing), not retried for ever.
                if (readOutcome is ApiOutcome.NotFound) return@async WriteResult.Refused(row.revision, "SUBSONIC_70")
                // Nothing was written yet: classified by what the server said. 50 and the like are refusals, 40 and
                // 44 (and HTTP 401) need a sign-in; only a failure that may pass is retried.
                if (readOutcome !is ApiOutcome.Ok) return@async OutboxWriteClient.classifyPreRead(row.revision, readOutcome)
                val fresh = response.body()?.subsonicResponse?.playlist ?: return@async WriteResult.Retryable(row.revision, "READ_FAILED")
                val current = fresh.entries.orEmpty()
                if (fresh.id != intent.playlistId || fresh.songCount != current.size || current.any { it.id.isBlank() } ||
                    fresh.leavesEmptinessUnsaid()) {
                    return@async WriteResult.Uncertain(row.revision, "INCOMPLETE_BASE")
                }
                var effective = intent
                if (intent.base == null && intent.action == "append") {
                    val existing = current.mapTo(HashSet()) { it.id }
                    val additions = if (intent.allowDuplicates) intent.additions else intent.additions.filter { existing.add(it.id) }
                    effective = intent.copy(base = current.toList(), desired = current + additions, additions = additions)
                    var recorded = false
                    changes.commitIfCurrentSuspending(server, epoch) {
                        db.withTransaction {
                            val latest = db.outboxDao().get(server, row.operationId)
                            if (latest?.revision == row.revision && latest.state == OutboxProcessor.SENDING) {
                                db.outboxDao().put(latest.copy(payload = com.gesaracino.cithara.library.album.LibraryJson.gson.toJson(effective)))
                                db.librarySavedSongListDao().saveSync(com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity(
                                    server, PlaylistDetailStore.snapshotKey(intent.playlistId),
                                    com.gesaracino.cithara.library.album.LibraryJson.gson.toJson(current), clock()))
                                val later = db.outboxDao().forKey(server, row.orderingKey).any {
                                    it.kind == TRACKS && it.state != "review" && it.createdAt > row.createdAt
                                }
                                if (!later) db.librarySavedSongListDao().saveSync(com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity(
                                    server, PlaylistDetailStore.projectionKey(intent.playlistId),
                                    com.gesaracino.cithara.library.album.LibraryJson.gson.toJson(effective.desired), clock()))
                                recorded = true
                            }
                        }
                    }
                    if (!recorded) return@async WriteResult.Uncertain(row.revision, "STALE_EPOCH")
                }
                if (effective.base != null && ids(current) != ids(effective.base)) {
                    effective = effective.rebaseRemoval(current) ?: return@async WriteResult.Uncertain(row.revision, "CONFLICT")
                }
                val base = effective.base ?: return@async WriteResult.Uncertain(row.revision, "UNKNOWN_BASE")
                val wanted = effective.desired ?: return@async WriteResult.Uncertain(row.revision, "UNKNOWN_BASE")
                val dropsZero = com.gesaracino.cithara.subsonic.profile.ServerPolicies.isActive(
                    com.gesaracino.cithara.subsonic.profile.ServerPolicies.AMPACHE_ZERO_VALUED_PARAMETERS_DROPPED,
                    com.gesaracino.cithara.subsonic.profile.ServerProfileStore().get(server), false)
                val indices = if (effective.requestedIndices.isNotEmpty()) effective.requestedIndices else listOfNotNull(effective.removeIndex)
                if (effective.action == "remove" && (indices.isEmpty() || indices.any { it !in base.indices } ||
                        ids(wanted) != ids(base.filterIndexed { i, _ -> i !in indices }))) {
                    return@async WriteResult.Uncertain(row.revision, "INVALID_INTENT")
                }
                val replace = effective.action == "replace" || effective.action == "undo" || (effective.action == "remove" && 0 in indices && dropsZero)
                if (dropsZero && ((replace && fresh.isUniversal != true) ||
                        (!replace && fresh.isUniversal == null && !effective.makePublic))) {
                    return@async WriteResult.Uncertain(row.revision, "UNSAFE_VISIBILITY")
                }
                if (replace && wanted.isEmpty() && !dropsZero) return@async WriteResult.Uncertain(row.revision, "EMPTY_REPLACE_UNVERIFIED")
                val params = mutableListOf("playlistId" to effective.playlistId)
                val op = when {
                    replace -> {
                        wanted.forEach { params += "songId" to it.id }
                        WriteOperation.CREATE_PLAYLIST
                    }
                    effective.action == "append" -> {
                        if (ids(wanted) != ids(base + effective.additions)) return@async WriteResult.Uncertain(row.revision, "INVALID_INTENT")
                        if (effective.additions.isEmpty() && !effective.makePublic) return@async WriteResult.Confirmed(row.revision)
                        effective.additions.forEach { params += "songIdToAdd" to it.id }
                        if (fresh.isUniversal == true || effective.makePublic) params += "public" to "true"
                        WriteOperation.UPDATE_PLAYLIST
                    }
                    effective.action == "remove" -> {
                        indices.forEach { params += "songIndexToRemove" to it.toString() }
                        if (fresh.isUniversal == true) params += "public" to "true"
                        WriteOperation.UPDATE_PLAYLIST
                    }
                    else -> return@async WriteResult.Uncertain(row.revision, "INVALID_INTENT")
                }
                var stillCurrent = false
                changes.commitIfCurrentSuspending(server, epoch) {
                    db.withTransaction {
                        val latest = db.outboxDao().get(server, row.operationId)
                        stillCurrent = latest?.revision == row.revision && latest.state == OutboxProcessor.SENDING
                        if (stillCurrent && effective != intent) {
                            // Songs carry dates: only the library Gson writes them the way parseTracks and readProjection read them.
                            db.outboxDao().put(checkNotNull(latest).copy(payload = com.gesaracino.cithara.library.album.LibraryJson.gson.toJson(effective)))
                            val later = db.outboxDao().forKey(server, row.orderingKey)
                                .dropWhile { it.operationId != row.operationId }.drop(1)
                                .any { it.state != "review" && (it.kind == TRACKS || it.kind == TRACKS_BLOCKED) }
                            if (!later) db.librarySavedSongListDao().saveSync(
                                com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity(
                                    server, PlaylistDetailStore.projectionKey(intent.playlistId),
                                    com.gesaracino.cithara.library.album.LibraryJson.gson.toJson(wanted), clock()))
                        }
                    }
                }
                if (!stillCurrent) return@async WriteResult.Uncertain(row.revision, "STALE_EPOCH")
                var write: kotlinx.coroutines.Deferred<WriteResult>? = null
                if (!changes.deliverIfCurrent(server, epoch, Runnable {
                    write = async(start = CoroutineStart.UNDISPATCHED) {
                        val written = writer.sendPrepared(server, row.revision, op, params, client)
                        // The fresh read just said the playlist exists, so a 70 here can be about a song (Navidrome answers
                        // it for a missing one): the playlist counts as deleted only if a new read also says not found.
                        if (written is WriteResult.Refused && written.code == "SUBSONIC_70" &&
                            !playlistIsGone(client, intent.playlistId)) WriteResult.Refused(row.revision, "TRACK_NOT_FOUND")
                        else written
                    }
                })) return@async WriteResult.Uncertain(row.revision, "STALE_EPOCH")
                checkNotNull(write).await()
            }
        })) return@coroutineScope WriteResult.Uncertain(row.revision, "STALE_EPOCH")
        checkNotNull(job).await()
    }

    /** True only when a fresh read of the playlist is answered "not found" by the server itself. */
    private suspend fun playlistIsGone(client: Subsonic, playlistId: String): Boolean {
        val response = try { client.playlistClient.getPlaylistFresh(playlistId).awaitResponse() }
        catch (e: CancellationException) { throw e } catch (_: Exception) { return false }
        if (response.raw().networkResponse == null || response.raw().cacheResponse != null) return false
        return ApiOutcomeClassifier.DEFAULT.classify(response) is ApiOutcome.NotFound
    }

    /** Resolve the displayed group only after validating it again against the fresh snapshot. */
    suspend fun resolve(server: String, epoch: Long, id: String, operationId: String, revision: String, applyMine: Boolean, displayedGroup: List<String>? = null,
        /** Called when the fresh read said the playlist no longer exists and "Use server version" removed it. */
        onGone: () -> Unit = {}): Boolean =
        // No lock across the fresh read: the commits below check the exact group and revisions, and take the lock only for themselves.
        kotlin.run resolution@ {
            var selected: OutboxEntry? = null
            var client: Subsonic? = null
            var group: List<OutboxEntry> = emptyList()
            val captured = changes.commitIfCurrentSuspending(server, epoch) {
                val first = db.outboxDao().forKey(server, key(id)).firstOrNull()
                if (first?.operationId == operationId && first.revision == revision &&
                    first.state in setOf("conflict", "conflict_visibility", "conflict_empty", "uncertain", "auth", "refused", "blocked", "review")) {
                    val candidates = db.outboxDao().forKey(server, key(id)).takeWhile { it.kind in setOf(KIND, TRACKS, TRACKS_BLOCKED) }
                    val token = candidates.map { "${it.operationId}:${it.revision}" }
                    if (candidates.isEmpty() || (displayedGroup != null && displayedGroup != token)) return@commitIfCurrentSuspending
                    group = candidates
                    selected = first
                    client = try { writer.prepare(server) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                }
            }
            val row = selected ?: return@resolution false
            val prepared = client ?: return@resolution false
            if (!captured) return@resolution false
            val response = try { withTimeoutOrNull(110_000) { prepared.playlistClient.getPlaylistFresh(id).awaitResponse() } }
                catch (e: CancellationException) { throw e } catch (_: Exception) { null } ?: return@resolution false
            if (response.raw().networkResponse == null || response.raw().cacheResponse != null) return@resolution false
            val readOutcome = ApiOutcomeClassifier.DEFAULT.classify(response)
            if (readOutcome is ApiOutcome.NotFound) {
                // The server no longer has the playlist (error 70). "Use server version" means "no playlist":
                // the queued changes are dropped with it. "Apply my edit" cannot apply; the card says why.
                var gone = false
                playlistLock(server, id).withLock { changes.commitIfCurrentSuspending(server, epoch) {
                    revisions.mutate(server) {
                        db.withTransaction {
                            val rows = db.outboxDao().forKey(server, key(id))
                            val currentGroup = rows.takeWhile { it.kind in setOf(KIND, TRACKS, TRACKS_BLOCKED) }
                            if (currentGroup.map { it.operationId to it.revision } != group.map { it.operationId to it.revision }) return@withTransaction
                            if (applyMine) {
                                markMissing(server, id)
                            } else {
                                for (entry in rows) db.outboxDao().acknowledge(server, entry.operationId, entry.revision)
                                removePlaylistLocally(server, id)
                                gone = true
                            }
                        }
                    }
                } }
                if (gone) { onConfirmed(server, epoch); onGone() }
                return@resolution gone
            }
            if (readOutcome !is ApiOutcome.Ok) return@resolution false
            val fresh = response.body()?.subsonicResponse?.playlist ?: return@resolution false
            if (fresh.id != id) return@resolution false
            val remoteTracks = fresh.entries.orEmpty()
            val complete = fresh.songCount == remoteTracks.size && remoteTracks.none { it.id.isBlank() } &&
                !fresh.leavesEmptinessUnsaid()
            if (!complete) return@resolution false
            var changed = false
            playlistLock(server, id).withLock { changes.commitIfCurrentSuspending(server, epoch) {
                revisions.mutate(server) {
                    db.withTransaction {
                        val head = db.outboxDao().forKey(server, key(id)).firstOrNull()
                        val currentGroup = db.outboxDao().forKey(server, key(id)).takeWhile { it.kind in setOf(KIND, TRACKS, TRACKS_BLOCKED) }
                        if (currentGroup.map { it.operationId to it.revision } != group.map { it.operationId to it.revision }) return@withTransaction
                        if (head?.operationId != row.operationId || head.revision != row.revision ||
                            head.state !in setOf("conflict", "conflict_visibility", "conflict_empty", "uncertain", "auth", "refused", "blocked", "review")) return@withTransaction
                        if (applyMine) {
                            val metadataRows = group.filter { it.kind == KIND }
                            val metadata = metadataRows.map { parse(it) ?: return@withTransaction }
                            val trackRows = group.filter { it.kind == TRACKS || it.kind == TRACKS_BLOCKED }
                            val tracks = trackRows.map { row ->
                                if (row.kind == TRACKS) parseTracks(row) ?: return@withTransaction
                                else {
                                    val marker = parse(row) ?: return@withTransaction
                                    PlaylistTracksIntent(id, "replace", null,
                                        marker.tracks?.map { com.gesaracino.cithara.subsonic.models.Child(it) } ?: return@withTransaction)
                                }
                            }
                            var desired = remoteTracks.toList()
                            var unknownAppend = false
                            for (intent in tracks) {
                                if (intent.action == "append") {
                                    val existing = desired.mapTo(HashSet()) { it.id }
                                    desired = desired + if (intent.allowDuplicates) intent.additions else intent.additions.filter { existing.add(it.id) }
                                    if (intent.base == null) unknownAppend = true
                                } else {
                                    if (unknownAppend) return@withTransaction
                                    desired = if (tracks.size == 1) intent.rebaseRemoval(remoteTracks)?.desired ?: intent.desired ?: return@withTransaction
                                        else intent.desired ?: return@withTransaction
                                }
                            }
                            val name = metadata.lastOrNull { it.name != null }?.name
                            var visibility: Boolean? = null
                            for (entry in group) {
                                if (entry.kind == KIND) parse(entry)?.visibility?.let { visibility = it }
                                else if (entry.kind == TRACKS && parseTracks(entry)?.makePublic == true) visibility = true
                            }
                            val nativeMakePublic = metadataRows.isEmpty() && tracks.size == 1 && tracks.single().makePublic &&
                                tracks.single().action in setOf("append", "remove")
                            val newMetadata = if (metadataRows.isNotEmpty() || (visibility != null && !nativeMakePublic)) {
                                val template = metadataRows.firstOrNull() ?: trackRows.first()
                                template.copy(operationId = "0-" + UUID.randomUUID().toString(), revision = UUID.randomUUID().toString(), kind = KIND, createdAt = group.first().createdAt,
                                    payload = gson.toJson(PlaylistMetadataIntent(id, name, visibility, null,
                                        visibility == null && fresh.isUniversal == true, fresh.name, fresh.isUniversal)),
                                    state = OutboxProcessor.PENDING, attempts = 0, nextAttemptAt = clock())
                            } else null
                            val newTracks = if (trackRows.isNotEmpty()) {
                                val single = tracks.singleOrNull()
                                val rebased = single?.rebaseRemoval(remoteTracks)
                                val action = when { tracks.all { it.action == "append" } -> "append"; rebased != null -> "remove"; else -> "replace" }
                                val dropsZero = com.gesaracino.cithara.subsonic.profile.ServerPolicies.isActive(
                                    com.gesaracino.cithara.subsonic.profile.ServerPolicies.AMPACHE_ZERO_VALUED_PARAMETERS_DROPPED,
                                    com.gesaracino.cithara.subsonic.profile.ServerProfileStore().get(server), false)
                                val replace = action == "replace" || (action == "remove" && 0 in rebased?.requestedIndices.orEmpty() && dropsZero)
                                if ((replace && desired.isEmpty() && !dropsZero) ||
                                    (dropsZero && ((replace && fresh.isUniversal != true) || (!replace && fresh.isUniversal == null && !nativeMakePublic)))) return@withTransaction
                                val intent = PlaylistTracksIntent(id, action, remoteTracks, desired,
                                    if (action == "append") desired.drop(remoteTracks.size) else emptyList(),
                                    requestedIndices = rebased?.requestedIndices.orEmpty(),
                                    makePublic = nativeMakePublic, allowDuplicates = single?.allowDuplicates != false)
                                trackRows.first().copy(operationId = "1-" + UUID.randomUUID().toString(), revision = UUID.randomUUID().toString(), kind = TRACKS, createdAt = group.last().createdAt,
                                    payload = com.gesaracino.cithara.library.album.LibraryJson.gson.toJson(intent),
                                    state = OutboxProcessor.PENDING, attempts = 0, nextAttemptAt = clock())
                            } else null
                            for (entry in group) check(db.outboxDao().acknowledge(server, entry.operationId, entry.revision) == 1)
                            newMetadata?.let { db.outboxDao().put(it) }
                            newTracks?.let { db.outboxDao().put(it) }
                        } else {
                            for (entry in group) check(db.outboxDao().acknowledge(server, entry.operationId, entry.revision) == 1)
                        }
                        if (complete) {
                            db.playlistDao().updateDetailSummary(server, id, fresh.songCount, fresh.duration, fresh.isUniversal)
                            db.librarySavedSongListDao().saveSync(
                                com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity(server,
                                    PlaylistDetailStore.snapshotKey(id), com.gesaracino.cithara.library.album.LibraryJson.gson.toJson(remoteTracks), clock()))
                        }
                        val remaining = db.outboxDao().forKey(server, key(id)).filter { it.state != "review" }
                        val metadata = remaining.filter { it.kind == KIND && isEffective(it.state) }.mapNotNull(::parse)
                        val name = metadata.lastOrNull { it.name != null }?.name ?: fresh.name
                        if (name != null) db.playlistDao().updateName(server, id, name)
                        val visibility = queuedVisibility(remaining) ?: fresh.isUniversal
                        if (visibility != null) db.playlistDao().updateVisibility(server, id, visibility)
                        val trackRow = remaining.lastOrNull { it.kind == TRACKS || it.kind == TRACKS_BLOCKED }
                        val projection = when (trackRow?.kind) {
                            TRACKS -> parseTracks(trackRow)?.desired
                            TRACKS_BLOCKED -> parse(trackRow)?.tracks?.map { com.gesaracino.cithara.subsonic.models.Child(it) }
                            else -> null
                        }
                        if (projection != null) db.librarySavedSongListDao().saveSync(
                            com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity(server,
                                PlaylistDetailStore.projectionKey(id), com.gesaracino.cithara.library.album.LibraryJson.gson.toJson(projection), clock()))
                        else db.librarySavedSongListDao().deleteSync(server, PlaylistDetailStore.projectionKey(id))
                        changed = true
                    }
                }
            } }
            if (changed) { if (applyMine) onEnqueued() else onConfirmed(server, epoch) }
            changed
        }

    private suspend fun dispatch(server: String, epoch: Long, row: OutboxEntry, intent: PlaylistMetadataIntent,
        client: Subsonic, reconcile: Boolean): WriteResult = coroutineScope {
        if (intent.playlistId.startsWith("local-playlist:")) return@coroutineScope WriteResult.Uncertain(row.revision, "UNMAPPED_ID")
        var job: kotlinx.coroutines.Deferred<WriteResult>? = null
        if (!changes.deliverIfCurrent(server, epoch, Runnable {
            job = async(start = CoroutineStart.UNDISPATCHED) {
                if (reconcile) readAndReconcile(row, intent, client) else {
                    val params = mutableListOf("playlistId" to intent.playlistId)
                    intent.name?.let { params += "name" to it }
                    val dropsZero = com.gesaracino.cithara.subsonic.profile.ServerPolicies.isActive(
                        com.gesaracino.cithara.subsonic.profile.ServerPolicies.AMPACHE_ZERO_VALUED_PARAMETERS_DROPPED,
                        com.gesaracino.cithara.subsonic.profile.ServerProfileStore().get(server), false)
                    when {
                        intent.visibility == true || (intent.visibility == null && intent.preservePublic) -> params += "public" to "true"
                        intent.visibility == false && !dropsZero -> params += "public" to "false"
                    }
                    val answer = writer.sendPrepared(server, row.revision, WriteOperation.UPDATE_PLAYLIST, params, client)
                    if (answer is WriteResult.Confirmed && intent.visibility == false && dropsZero) {
                        readAndReconcile(row, intent, client)
                    } else answer
                }
            }
        })) return@coroutineScope WriteResult.Uncertain(row.revision, "STALE_EPOCH")
        checkNotNull(job).await()
    }

    private suspend fun readAndReconcile(row: OutboxEntry, intent: PlaylistMetadataIntent, client: Subsonic): WriteResult {
        val response = try { client.playlistClient.getPlaylistFresh(intent.playlistId).awaitResponse() }
        catch (e: CancellationException) { throw e } catch (_: Exception) { return WriteResult.Uncertain(row.revision, "READ_FAILED") }
        if (response.raw().networkResponse == null || response.raw().cacheResponse != null) return WriteResult.Uncertain(row.revision, "NOT_FRESH")
        val readOutcome = ApiOutcomeClassifier.DEFAULT.classify(response)
        // A fresh error 70 is the server saying the playlist is gone: refused (and marked missing), not "not confirmed" for ever.
        // Only that answer: a gateway error, a malformed answer or a failed read stays uncertain.
        if (readOutcome is ApiOutcome.NotFound) return WriteResult.Refused(row.revision, "SUBSONIC_70")
        if (readOutcome !is ApiOutcome.Ok) return WriteResult.Uncertain(row.revision, "NOT_FRESH")
        val playlist = response.body()?.subsonicResponse?.playlist ?: return WriteResult.Uncertain(row.revision, "MISSING_PLAYLIST")
        if (playlist.id != intent.playlistId) return WriteResult.Uncertain(row.revision, "MISMATCH")
        return if ((intent.name == null || playlist.name == intent.name) &&
            (intent.visibility == null || playlist.isUniversal == intent.visibility) &&
            (!intent.preservePublic || playlist.isUniversal == true)) WriteResult.Confirmed(row.revision)
        else WriteResult.Uncertain(row.revision, "CONFLICT")
    }

    companion object {
        /**
         * The states of a metadata row whose intent is not the playlist's effective one: `review` (held for
         * the person), `refused` (the server said no: the row waits for Retry or Discard), and the conflict and
         * blocked states (the playlist is missing on the server or the change cannot be judged). Their name and
         * visibility never overlay what the server says, never become the local projection and are never carried by a
         * later rename. `pending`, `retry`, `sending`, `uncertain` (the server may have applied it) and `auth` (it
         * resumes after sign-in) are effective.
         */
        val NON_EFFECTIVE_STATES = setOf("review", OutboxProcessor.REFUSED, "conflict", "conflict_visibility", "conflict_empty", "blocked")
        fun isEffective(state: String) = state !in NON_EFFECTIVE_STATES

        private val intentGson = Gson()
        private fun intentOf(row: OutboxEntry): PlaylistMetadataIntent? = try {
            intentGson.fromJson(row.payload, PlaylistMetadataIntent::class.java)?.takeIf { !it.playlistId.isNullOrBlank() }
        } catch (_: RuntimeException) { null }

        /**
         * The name the playlist has once the queued changes are applied: the last queued rename that still stands, else
         * the confirmed name (what the playlist was called when the first rename was queued, whatever the local
         * projection shows), else [local]. A refused or conflicting rename is neither. [rows] are in send order.
         */
        fun effectiveName(rows: List<OutboxEntry>, local: String?): String? =
            rows.filter { it.kind == KIND && isEffective(it.state) }.mapNotNull { intentOf(it)?.name }.lastOrNull()
                ?: confirmedName(rows) ?: local

        /** The name the playlist had before the first queued rename (null when no rename was queued or it did not record one). */
        fun confirmedName(rows: List<OutboxEntry>): String? =
            rows.filter { it.kind == KIND && it.state != "review" }.sortedWith(compareBy({ it.createdAt }, { it.operationId }))
                .mapNotNull { intentOf(it) }.firstOrNull { it.name != null }?.baseName

        /** The visibility of the last queued metadata change that still stands, or null when none does. [rows] are in send order. */
        fun queuedVisibility(rows: List<OutboxEntry>): Boolean? =
            rows.filter { it.kind == KIND && isEffective(it.state) }.mapNotNull { intentOf(it)?.visibility }.lastOrNull()

        /**
         * The visibility a change queued now builds on: the last queued change that still stands; else, when only
         * refused or conflicting visibility changes are queued, the value the playlist had before the first of them
         * (the confirmed one, whatever the local projection shows); else [local].
         */
        fun effectiveVisibility(rows: List<OutboxEntry>, local: Boolean?): Boolean? {
            queuedVisibility(rows)?.let { return it }
            return rows.filter { it.kind == KIND && it.state != "review" }.firstNotNullOfOrNull { row ->
                intentOf(row)?.takeIf { it.visibility != null }?.baseVisibility
            } ?: local
        }

        /** The states of a deletion that Undo can still take back (it is not being sent and was not refused). */
        private val UNDOABLE_STATES = setOf(OutboxProcessor.PENDING, OutboxProcessor.RETRY, OutboxProcessor.AUTH)

        /**
         * How long no pass touches a deleted, never-sent playlist: the Undo bar's duration (5 s,
         * `ActionFeedback.UNDO_DURATION_MS`) plus a margin. Inside it Undo succeeds whatever the connection.
         */
        const val UNDO_HOLD_MILLIS = 6_000L

        /** Added to the bar's duration when it is longer than the floor: the time to tap right at its end. */
        const val UNDO_BAR_MARGIN_MILLIS = 1_000L

        /** How long a deleted never-sent playlist stays restorable once its bar shows for [barMillis]: never under 6 s. Pure. */
        fun undoHoldMillis(barMillis: Long): Long = maxOf(UNDO_HOLD_MILLIS, barMillis + UNDO_BAR_MARGIN_MILLIS)
        const val CREATE = "playlist-create"
        const val DELETE = "playlist-delete"
        const val KIND = "playlist-metadata"
        const val TRACKS = "playlist-tracks"
        const val TRACKS_BLOCKED = "playlist-tracks-awaiting-e03"
        const val KEY_PREFIX = "playlist:"
        fun key(id: String) = KEY_PREFIX + id
        fun aliasKey(id: String) = "playlist-alias|$id"
    }
}
