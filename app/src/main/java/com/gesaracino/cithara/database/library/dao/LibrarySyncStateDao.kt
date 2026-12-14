package com.gesaracino.cithara.database.library.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import kotlinx.coroutines.flow.Flow

/** Sync bookkeeping queries, keyed by `(serverId, resource, scope)`. */
@Dao
interface LibrarySyncStateDao {
    @Query("SELECT * FROM library_sync_state WHERE server_id = :serverId AND resource = :resource AND scope = :scope")
    suspend fun get(serverId: String, resource: String, scope: String): LibrarySyncStateEntity?
    @Query("SELECT * FROM library_sync_state WHERE server_id = :serverId AND resource = :resource AND scope = :scope")
    fun observe(serverId: String, resource: String, scope: String): Flow<LibrarySyncStateEntity?>
    /**
     * When the server's library was last updated: the newest success of any of its resources, or
     * null. The `BOOKMARKS` rows are ignored: they record the "Continue listening" read, not
     * library data.
     */
    @Query("SELECT MAX(last_success_at) FROM library_sync_state WHERE server_id = :serverId AND resource <> 'BOOKMARKS'")
    suspend fun newestSuccessAt(serverId: String): Long?
    @Upsert suspend fun upsert(state: LibrarySyncStateEntity)
}
