package com.gesaracino.cithara.database.userstate

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

/** Every statement works on SQLite 3.9 (Android 7): no `ON CONFLICT DO UPDATE`. */
@Dao
interface UserItemStateDao {
    @Query("INSERT OR IGNORE INTO user_item_state (server_id, item_type, item_id, rating_confirmed_at) VALUES (:serverId, :itemType, :itemId, 0)")
    suspend fun createIfAbsent(serverId: String, itemType: String, itemId: String)

    @Query("UPDATE user_item_state SET pending_rating = :pending WHERE server_id = :serverId AND item_type = :itemType AND item_id = :itemId")
    suspend fun updatePending(serverId: String, itemType: String, itemId: String, pending: Int?)

    @Query("UPDATE user_item_state SET rating = :rating, pending_rating = NULL, rating_confirmed_at = :now WHERE server_id = :serverId AND item_type = :itemType AND item_id = :itemId")
    suspend fun updateConfirmed(serverId: String, itemType: String, itemId: String, rating: Int, now: Long)

    /** Queues [pending], creating the row when it is absent. The confirmed value is not touched. */
    @Transaction
    suspend fun setPending(serverId: String, itemType: String, itemId: String, pending: Int) {
        createIfAbsent(serverId, itemType, itemId)
        updatePending(serverId, itemType, itemId, pending)
    }

    /** The server acknowledged [rating]: it becomes the confirmed value and nothing stays queued. */
    @Transaction
    suspend fun confirm(serverId: String, itemType: String, itemId: String, rating: Int, now: Long) {
        RatingConfirmationVersion.changed(serverId) // before the write: a read that began earlier cannot apply after it
        createIfAbsent(serverId, itemType, itemId)
        updateConfirmed(serverId, itemType, itemId, rating, now)
    }

    @Query("UPDATE user_item_state SET rating = :rating WHERE server_id = :serverId AND item_type = :itemType AND item_id = :itemId")
    suspend fun updateServerRating(serverId: String, itemType: String, itemId: String, rating: Int?)

    /** A write that changes nothing: it takes SQLite's writer lock, so the version check that follows is made under it. */
    @Query("UPDATE user_item_state SET rating = rating WHERE 0")
    suspend fun takeWriterLock()

    /**
     * Records the ratings a server reported for [itemType] items, in the caller's transaction.
     * [readVersion] is [RatingConfirmationVersion.current] taken before the request: if a rating was confirmed
     * since, the answer may be older than it and is not applied (a later read refreshes it). A null or 0 rating
     * creates no row (catalogue pages would add one per album); it only updates an existing row, with the same
     * guard. `pending_rating` is never touched.
     */
    @Transaction
    suspend fun recordServerRatings(serverId: String, itemType: String, ratings: List<Pair<String, Int?>>, readVersion: Long) {
        takeWriterLock()
        if (RatingConfirmationVersion.current(serverId) != readVersion) return
        for ((itemId, rating) in ratings) {
            if (rating != null && rating > 0) createIfAbsent(serverId, itemType, itemId)
            updateServerRating(serverId, itemType, itemId, rating)
        }
    }

    @Query("SELECT * FROM effective_rating WHERE server_id = :serverId AND item_type = :itemType AND item_id = :itemId")
    fun observe(serverId: String, itemType: String, itemId: String): Flow<EffectiveRating?>

    @Query("SELECT * FROM effective_rating WHERE server_id = :serverId AND item_type = :itemType AND item_id = :itemId")
    suspend fun get(serverId: String, itemType: String, itemId: String): EffectiveRating?

    /**
     * The queued song ids of [serverId]'s saved queue that have a rating row on it; the others keep the
     * queue row's own rating.
     */
    @Query("SELECT q.id AS id, e.rating AS rating FROM (SELECT DISTINCT id FROM queue WHERE server_id = :serverId) q " +
        "JOIN effective_rating e ON e.server_id = :serverId AND e.item_type = 'SONG' AND e.item_id = q.id")
    fun observeQueueRatings(serverId: String): Flow<List<QueueRating>>

    /**
     * The effective rating of every song of [serverId] that has a rating row (rated above 0 by a server, or
     * edited here); a song without a row has no entry.
     */
    @Query("SELECT item_id AS id, rating FROM effective_rating WHERE server_id = :serverId AND item_type = 'SONG'")
    fun observeSongRatings(serverId: String): Flow<List<QueueRating>>
}
