package com.gesaracino.cithara.database.library.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.gesaracino.cithara.database.library.entity.LibraryArtistExtrasEntity

/**
 * The saved extras of an artist page (`library_artist_extras`). Every query takes `serverId` first.
 *
 * A part is saved with [saveInfo] or [saveTopSongs], which touch only their own columns: the row is
 * created empty if it is missing and then updated. An `INSERT … ON CONFLICT DO UPDATE` is not used,
 * because it needs SQLite 3.24 and Android 7 has 3.9. The rows of an artist the server says is gone
 * are deleted by `LibraryArtistDao.deleteArtistCascade`, the server's by `LibraryMaintenanceDao.purgeServer`.
 */
@Dao
interface LibraryArtistExtrasDao {
    @Query("SELECT * FROM library_artist_extras WHERE server_id = :serverId AND artist_id = :artistId")
    suspend fun get(serverId: String, artistId: String): LibraryArtistExtrasEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(row: LibraryArtistExtrasEntity)

    @Query("UPDATE library_artist_extras SET info_json = :json, info_saved_at = :savedAt WHERE server_id = :serverId AND artist_id = :artistId")
    suspend fun updateInfo(serverId: String, artistId: String, json: String, savedAt: Long)

    @Query("UPDATE library_artist_extras SET top_songs_json = :json, top_songs_saved_at = :savedAt WHERE server_id = :serverId AND artist_id = :artistId")
    suspend fun updateTopSongs(serverId: String, artistId: String, json: String, savedAt: Long)

    /** Saves the info part ([json] may be an answer with nothing) and leaves the top songs as they are. */
    @Transaction
    suspend fun saveInfo(serverId: String, artistId: String, json: String, savedAt: Long) {
        insertIfAbsent(LibraryArtistExtrasEntity(serverId, artistId))
        updateInfo(serverId, artistId, json, savedAt)
    }

    /** Saves the top songs part and leaves the info as it is. */
    @Transaction
    suspend fun saveTopSongs(serverId: String, artistId: String, json: String, savedAt: Long) {
        insertIfAbsent(LibraryArtistExtrasEntity(serverId, artistId))
        updateTopSongs(serverId, artistId, json, savedAt)
    }
}
