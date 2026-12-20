package com.gesaracino.cithara.database.outbox

import androidx.lifecycle.LiveData
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface OutboxDao {
    @Query("SELECT * FROM outbox_entry WHERE server_id = :serverId ORDER BY created_at, operation_id")
    suspend fun forServer(serverId: String): List<OutboxEntry>

    @Query("SELECT * FROM outbox_entry WHERE server_id = :serverId AND kind = :kind ORDER BY created_at, operation_id")
    fun forKindSync(serverId: String, kind: String): List<OutboxEntry>

    /** The ratings the server refused, for the one message per refused revision (OUX-3.09). */
    @Query("SELECT * FROM outbox_entry WHERE server_id = :serverId AND kind = 'rating' AND state = 'refused' ORDER BY created_at, operation_id")
    fun observeRefusedRatings(serverId: String): Flow<List<OutboxEntry>>

    /** Radio projections also observe delivery-state changes written by the processor. */
    @Query("SELECT * FROM outbox_entry WHERE kind = 'radio-write' ORDER BY server_id, created_at, operation_id")
    fun observeRadio(): LiveData<List<OutboxEntry>>

    @Query("SELECT EXISTS(SELECT 1 FROM outbox_entry WHERE server_id = :serverId AND kind IN ('bookmark-position', 'bookmark-delete', 'play-report', 'play-queue-snapshot') AND state IN ('pending', 'retry'))")
    fun observeQueuedPlayback(serverId: String): Flow<Boolean>

    /**
     * The ordering keys (`playlist:<id>`) of the playlists whose deletion is queued and not refused: they
     * are hidden from every list. A refused deletion is not in the answer, so the playlist shows again.
     */
    @Query("SELECT ordering_key FROM outbox_entry WHERE server_id = :serverId AND kind = 'playlist-delete' AND state NOT IN ('refused', 'review')")
    fun observePendingPlaylistDeleteKeys(serverId: String): Flow<List<String>>

    @Query("SELECT ordering_key FROM outbox_entry WHERE server_id = :serverId AND kind = 'playlist-delete' AND state NOT IN ('refused', 'review')")
    suspend fun pendingPlaylistDeleteKeys(serverId: String): List<String>

    /** [pendingPlaylistDeleteKeys] for a worker thread (the offline search). */
    @Query("SELECT ordering_key FROM outbox_entry WHERE server_id = :serverId AND kind = 'playlist-delete' AND state NOT IN ('refused', 'review')")
    fun pendingPlaylistDeleteKeysSync(serverId: String): List<String>

    @Query("SELECT * FROM outbox_entry WHERE server_id = :serverId AND operation_id = :operationId")
    suspend fun get(serverId: String, operationId: String): OutboxEntry?

    @Query("SELECT * FROM outbox_entry WHERE server_id = :serverId AND operation_id = :operationId")
    fun observe(serverId: String, operationId: String): Flow<OutboxEntry?>

    @Query("SELECT * FROM outbox_entry WHERE server_id = :serverId AND ordering_key = :orderingKey ORDER BY created_at, operation_id")
    fun observeOrderingKey(serverId: String, orderingKey: String): Flow<List<OutboxEntry>>

    @Query("SELECT EXISTS(SELECT 1 FROM outbox_entry WHERE server_id = :serverId AND ordering_key = :orderingKey AND kind IN ('playlist-tracks', 'playlist-tracks-awaiting-e03') AND state != 'review')")
    fun hasPlaylistTracksSync(serverId: String, orderingKey: String): Boolean

    /**
     * Metadata rows of a playlist in send order whose intent still stands as the person's effective one: not in
     * `review`, not `refused`, and not in a conflict or blocked state (see `PlaylistMetadataOutbox.NON_EFFECTIVE_STATES`).
     * Callers inside a transaction cannot use the suspend reads.
     */
    @Query("SELECT * FROM outbox_entry WHERE server_id = :serverId AND ordering_key = :orderingKey AND kind = 'playlist-metadata' " +
        "AND state NOT IN ('review', 'refused', 'conflict', 'conflict_visibility', 'conflict_empty', 'blocked') ORDER BY created_at, operation_id")
    fun pendingPlaylistMetadataSync(serverId: String, orderingKey: String): List<OutboxEntry>

    @Query("SELECT EXISTS(SELECT 1 FROM outbox_entry WHERE server_id = :serverId AND ordering_key = :orderingKey AND kind IN ('playlist-metadata', 'playlist-tracks', 'playlist-tracks-awaiting-e03'))")
    fun hasPlaylistEditsSync(serverId: String, orderingKey: String): Boolean

    @Query("UPDATE outbox_entry SET state = 'conflict' WHERE server_id = :serverId AND ordering_key = :orderingKey AND kind IN ('playlist-metadata', 'playlist-tracks', 'playlist-tracks-awaiting-e03') AND state IN ('pending', 'retry')")
    fun markMissingPlaylistConflictSync(serverId: String, orderingKey: String)

    @Query("SELECT COALESCE(MAX(created_at), 0) FROM outbox_entry WHERE server_id = :serverId AND ordering_key = :orderingKey")
    suspend fun maxCreatedAt(serverId: String, orderingKey: String): Long

    @Query("SELECT * FROM outbox_entry WHERE server_id = :serverId AND ordering_key = :orderingKey ORDER BY created_at, operation_id")
    suspend fun forKey(serverId: String, orderingKey: String): List<OutboxEntry>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entry: OutboxEntry)

    /** Updating retry state must not overwrite a newer revision. */
    @Query("UPDATE outbox_entry SET state = :state, attempts = :attempts, next_attempt_at = :nextAttemptAt WHERE server_id = :serverId AND operation_id = :operationId AND revision = :revision")
    suspend fun updateDelivery(serverId: String, operationId: String, revision: String,
        state: String, attempts: Int, nextAttemptAt: Long): Int

    /** Rewrites a row's payload without changing its revision; a replaced revision is not touched. */
    @Query("UPDATE outbox_entry SET payload = :payload WHERE server_id = :serverId AND operation_id = :operationId AND revision = :revision")
    suspend fun updatePayload(serverId: String, operationId: String, revision: String, payload: String): Int

    @Query("UPDATE outbox_entry SET state = 'pending', next_attempt_at = :now WHERE server_id = :serverId AND state = 'auth'")
    suspend fun resumeAuthentication(serverId: String, now: Long): Int

    /**
     * Rows backed off after a failure become due now (the server is reachable again). Other states and
     * servers are untouched, and so is the one deliberate hold: a row of [heldKind] waiting exactly
     * [heldDelay] after it was queued (the single retry of an uncertain play) keeps its time.
     */
    @Query("UPDATE outbox_entry SET next_attempt_at = :now WHERE server_id = :serverId AND state = 'retry' " +
        "AND NOT (kind = :heldKind AND next_attempt_at = created_at + :heldDelay)")
    suspend fun makeRetryDue(serverId: String, now: Long, heldKind: String, heldDelay: Long): Int

    /**
     * The backed-off rows of one [kind] of the server become due now; other kinds, states and servers are untouched.
     * Blocking: call it off the main thread.
     */
    @Query("UPDATE outbox_entry SET next_attempt_at = :now WHERE server_id = :serverId AND kind = :kind AND state = 'retry'")
    fun makeKindRetryDue(serverId: String, kind: String, now: Long): Int

    /**
     * The earliest time, after [now], of a deliberate hold of the server: a row of [heldKind] in `retry` waiting
     * exactly [heldDelay] after it was queued. Null when there is none. A hold already due is not counted: a pass
     * sends it (or leaves it for a reason that waiting does not change).
     */
    @Query("SELECT MIN(next_attempt_at) FROM outbox_entry WHERE server_id = :serverId AND state = 'retry' " +
        "AND kind = :heldKind AND next_attempt_at = created_at + :heldDelay AND next_attempt_at > :now")
    suspend fun earliestHeldRetry(serverId: String, heldKind: String, heldDelay: Long, now: Long): Long?

    /**
     * The earliest time, after [now], at which a backed-off row of the server is worth a wake-up (COR-34): a `retry` row
     * that has failed fewer than [maxAttempts] times, or the deliberate hold of an uncertain play (see
     * [earliestHeldRetry]), which is woken whatever its attempts. A row that reached the limit waits for a reconnect, an
     * app start or "Try again". Null when there is none; rows already due are not counted (a pass sends them, or
     * leaves them behind the row of their key that has a time of its own).
     */
    @Query("SELECT MIN(next_attempt_at) FROM outbox_entry WHERE server_id = :serverId AND state = 'retry' " +
        "AND next_attempt_at > :now AND (attempts < :maxAttempts " +
        "OR (kind = :heldKind AND next_attempt_at = created_at + :heldDelay))")
    suspend fun earliestRetryWakeUp(serverId: String, heldKind: String, heldDelay: Long, maxAttempts: Int, now: Long): Long?

    /**
     * The `retry` rows of the server whose time has come ([now] or earlier) and that failed fewer than [maxAttempts]
     * times, leaving out the deliberate hold of an uncertain play (see [earliestHeldRetry]). A wake-up that found the
     * server silent moves these on (COR-42).
     */
    @Query("SELECT * FROM outbox_entry WHERE server_id = :serverId AND state = 'retry' AND next_attempt_at <= :now " +
        "AND attempts < :maxAttempts AND NOT (kind = :heldKind AND next_attempt_at = created_at + :heldDelay)")
    suspend fun dueBackedOff(serverId: String, heldKind: String, heldDelay: Long, maxAttempts: Int, now: Long): List<OutboxEntry>

    /**
     * A person asked to send a stuck change again: a refused, `auth` or uncertain row of exactly this revision is
     * pending and due now, with its attempts counted afresh, under [newRevision] (a new attempt is a new revision, so
     * an answer to the old one cannot touch it and a refusal of the new one is announced again). Any other state or
     * revision is left alone.
     */
    @Query("UPDATE outbox_entry SET state = 'pending', attempts = 0, next_attempt_at = :now, revision = :newRevision WHERE server_id = :serverId " +
        "AND operation_id = :operationId AND revision = :revision AND state IN ('refused', 'auth', 'uncertain')")
    suspend fun requeue(serverId: String, operationId: String, revision: String, now: Long, newRevision: String): Int

    @Query("SELECT * FROM outbox_entry WHERE server_id = :serverId AND kind = :kind ORDER BY created_at, operation_id")
    fun observeKind(serverId: String, kind: String): Flow<List<OutboxEntry>>

    @Query("SELECT * FROM outbox_entry WHERE server_id = :serverId AND (kind = :first OR kind = :second) ORDER BY created_at, operation_id")
    fun observeKinds(serverId: String, first: String, second: String): Flow<List<OutboxEntry>>

    @Query("DELETE FROM outbox_entry WHERE server_id = :serverId AND ordering_key = :orderingKey AND kind = :kind")
    suspend fun deleteKindForKey(serverId: String, orderingKey: String, kind: String): Int

    /** The immutable revision prevents an old response from acknowledging a replacement. */
    @Query("DELETE FROM outbox_entry WHERE server_id = :serverId AND operation_id = :operationId AND revision = :revision")
    suspend fun acknowledge(serverId: String, operationId: String, revision: String): Int
}
