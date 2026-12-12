package com.gesaracino.cithara.database.outbox

import androidx.room.Dao
import androidx.room.Query
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.model.PendingPlay
import kotlinx.coroutines.flow.Flow

/**
 * The outbox kinds a person made on purpose, as an SQL list: what "Changes waiting to sync" counts and lists.
 * Bookkeeping rows of the same table (the saved queue's baseline, the confirmed share and podcast markers, the
 * radio station mapping) are not changes and are not in it. Keep it in step with `PendingChangeKind`.
 */
internal const val USER_FACING_OUTBOX_KINDS =
    "('rating', 'bookmark-position', 'bookmark-delete', 'play-report', 'play-queue-snapshot', 'radio-write', " +
        "'share-revoke', 'share-edit', 'podcast-action', 'playlist-create', 'playlist-delete', " +
        "'playlist-metadata', 'playlist-tracks', 'playlist-tracks-awaiting-e03')"

/** Changes that have not reached a server: an item liked several times before a send counts once. */
internal const val UNSENT_COUNT_SQL =
    "SELECT (SELECT COUNT(*) FROM outbox_entry WHERE server_id = :id AND kind IN " + USER_FACING_OUTBOX_KINDS + ") + " +
        "(SELECT COUNT(*) FROM (SELECT DISTINCT songId, albumId, artistId FROM favorite WHERE server_id = :id)) + " +
        "(SELECT COUNT(*) FROM pending_play WHERE server_id = :id)"

/** The three places a change can wait, read for one server (the list of waiting changes and its count). */
@Dao
interface PendingChangesDao {
    @Query("SELECT * FROM outbox_entry WHERE server_id = :serverId AND kind IN " + USER_FACING_OUTBOX_KINDS + " ORDER BY created_at, operation_id")
    fun observeOutbox(serverId: String): Flow<List<OutboxEntry>>

    @Query("SELECT * FROM favorite WHERE server_id = :serverId ORDER BY timestamp")
    fun observeFavorites(serverId: String): Flow<List<Favorite>>

    @Query("SELECT * FROM pending_play WHERE server_id = :serverId ORDER BY played_at, id")
    fun observePlays(serverId: String): Flow<List<PendingPlay>>

    @Query(UNSENT_COUNT_SQL)
    fun observeCount(id: String): Flow<Int>
}
