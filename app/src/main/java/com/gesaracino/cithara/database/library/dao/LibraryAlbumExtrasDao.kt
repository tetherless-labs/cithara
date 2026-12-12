package com.gesaracino.cithara.database.library.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.gesaracino.cithara.database.library.entity.LibraryAlbumExtrasEntity

/**
 * The saved extras of an album page (`library_album_extras`). Every query takes `serverId` first.
 *
 * The row holds one part, so a save replaces the whole row. The rows of an album the server says is
 * gone are deleted by `LibraryAlbumDao.deleteAlbumCascade`, the server's by
 * `LibraryMaintenanceDao.purgeServer`.
 */
@Dao
interface LibraryAlbumExtrasDao {
    @Query("SELECT * FROM library_album_extras WHERE server_id = :serverId AND album_id = :albumId")
    suspend fun get(serverId: String, albumId: String): LibraryAlbumExtrasEntity?

    /** Saves the row of an album (its info JSON may be an answer with nothing), replacing the saved one. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(row: LibraryAlbumExtrasEntity)
}
