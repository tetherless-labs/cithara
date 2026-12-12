package com.gesaracino.cithara.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import com.gesaracino.cithara.model.PendingPlay

/**
 * The plays waiting to be sent (SYNC-003). Every method is `suspend`: call them off the main thread
 * (Room refuses a query there). Rows are read and written by server, so one server's plays never
 * touch another's.
 */
@Dao
interface PendingPlayDao {
    @Insert
    suspend fun insert(play: PendingPlay): Long

    /**
     * Queues [play] and keeps at most [PendingPlay.MAX_PER_SERVER] rows for its server: when the
     * server has more, its oldest rows (by `played_at`, then by `id`) are dropped, in the same
     * transaction. Returns the row id.
     */
    @Transaction
    suspend fun enqueue(play: PendingPlay): Long {
        val id = insert(play)
        trim(play.serverId, PendingPlay.MAX_PER_SERVER)
        return id
    }

    /** Keeps the newest [keep] rows of [serverId] and deletes the older ones. */
    @Query(
        "DELETE FROM pending_play WHERE server_id = :serverId AND id NOT IN " +
            "(SELECT id FROM pending_play WHERE server_id = :serverId ORDER BY played_at DESC, id DESC LIMIT :keep)",
    )
    suspend fun trim(serverId: String, keep: Int)

    /** The plays of [serverId], the oldest first: the order they are sent in. */
    @Query("SELECT * FROM pending_play WHERE server_id = :serverId ORDER BY played_at, id")
    suspend fun getForServer(serverId: String): List<PendingPlay>

    /** How many plays of [serverId] wait. */
    @Query("SELECT COUNT(*) FROM pending_play WHERE server_id = :serverId")
    suspend fun count(serverId: String): Int

    /** Stores a counted failure: the new [attempts] and the moment ([nextAttemptAt], milliseconds since 1970) before which the row is not sent again. */
    @Query("UPDATE pending_play SET attempts = :attempts, next_attempt_at = :nextAttemptAt WHERE id = :id")
    suspend fun setAttempts(id: Long, attempts: Int, nextAttemptAt: Long)

    @Query("DELETE FROM pending_play WHERE id = :id")
    suspend fun delete(id: Long)
}
