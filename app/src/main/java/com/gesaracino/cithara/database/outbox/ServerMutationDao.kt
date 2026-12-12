package com.gesaracino.cithara.database.outbox

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.gesaracino.cithara.library.server.ServerIdentity
import com.gesaracino.cithara.model.Server

/** Server identity changes and invalidation of durable work commit together. */
@Dao
abstract class ServerMutationDao {
    @Query("SELECT * FROM server WHERE id = :id") abstract fun find(id: String): Server?
    @Update abstract fun updateRow(server: Server)
    @Delete abstract fun deleteRow(server: Server)
    @Query("DELETE FROM outbox_entry WHERE server_id = :id") abstract fun invalidateWork(id: String)

    @Query("DELETE FROM favorite WHERE server_id = :id") abstract fun invalidateFavorites(id: String)
    @Query("DELETE FROM pending_play WHERE server_id = :id") abstract fun invalidatePendingPlays(id: String)

    /**
     * Changes made on this phone that the server has not acknowledged: acknowledged rows are deleted, the
     * bookkeeping rows of the outbox are not changes ([USER_FACING_OUTBOX_KINDS]), and a liked item counts once.
     */
    @Query(UNSENT_COUNT_SQL)
    abstract fun countUnsent(id: String): Int

    @Transaction
    open fun updateAndInvalidate(server: Server): Boolean {
        val old = find(server.serverId) ?: return false
        val changed = !ServerIdentity.isSameLibrary(old, server)
        if (changed) {
            invalidateWork(server.serverId)
            invalidateFavorites(server.serverId)
            invalidatePendingPlays(server.serverId)
        }
        updateRow(server)
        return changed
    }

    @Transaction
    open fun deleteAndInvalidate(server: Server) {
        invalidateWork(server.serverId)
        invalidateFavorites(server.serverId)
        invalidatePendingPlays(server.serverId)
        deleteRow(server)
    }
}
