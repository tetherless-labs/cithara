package com.gesaracino.cithara.database.library.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.gesaracino.cithara.database.library.entity.LibraryGenreEntity
import kotlinx.coroutines.flow.Flow

/**
 * The saved genres (`library_genre`). Every query takes `serverId` first. A server's genres are
 * replaced as a whole by [replaceAll]; the server's purge is `LibraryMaintenanceDao.purgeServer`.
 */
@Dao
interface LibraryGenreDao {
    /** The genres of [serverId] in the server's order; emits again whenever they change. */
    @Query("SELECT * FROM library_genre WHERE server_id = :serverId ORDER BY position")
    fun observe(serverId: String): Flow<List<LibraryGenreEntity>>

    @Query("SELECT * FROM library_genre WHERE server_id = :serverId ORDER BY position")
    suspend fun getAll(serverId: String): List<LibraryGenreEntity>

    @Query("DELETE FROM library_genre WHERE server_id = :serverId")
    suspend fun deleteAll(serverId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(rows: List<LibraryGenreEntity>)

    /** Replaces the genres of [serverId] with [rows] in one transaction (delete, then insert). Other servers are not touched. */
    @Transaction
    suspend fun replaceAll(serverId: String, rows: List<LibraryGenreEntity>) {
        deleteAll(serverId)
        insertAll(rows)
    }
}
