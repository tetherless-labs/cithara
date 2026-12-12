package com.gesaracino.cithara.database.library.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity

/**
 * The saved song lists (`library_saved_song_list`). Every query takes `serverId` first. A list is
 * one row, so a save replaces the whole row. The server's rows are deleted by
 * `LibraryMaintenanceDao.purgeServer`.
 */
@Dao
interface LibrarySavedSongListDao {
    @Query("SELECT * FROM library_saved_song_list WHERE server_id = :serverId AND list_key LIKE 'playlist-projection|%'")
    fun playlistProjections(serverId: String): kotlinx.coroutines.flow.Flow<List<LibrarySavedSongListEntity>>

    @Query("SELECT * FROM library_saved_song_list WHERE server_id = :serverId AND list_key LIKE 'playlist-projection|%'")
    suspend fun getPlaylistProjections(serverId: String): List<LibrarySavedSongListEntity>


    @Query("SELECT * FROM library_saved_song_list WHERE server_id = :serverId AND list_key = :listKey")
    fun observe(serverId: String, listKey: String): kotlinx.coroutines.flow.Flow<LibrarySavedSongListEntity?>
    @Query("SELECT * FROM library_saved_song_list WHERE server_id = :serverId AND list_key = :listKey")
    suspend fun get(serverId: String, listKey: String): LibrarySavedSongListEntity?

    @Query("SELECT * FROM library_saved_song_list WHERE server_id = :serverId AND list_key = :listKey")
    fun getSync(serverId: String, listKey: String): LibrarySavedSongListEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun saveSync(row: LibrarySavedSongListEntity)

    @Query("DELETE FROM library_saved_song_list WHERE server_id = :serverId AND list_key = :listKey")
    fun deleteSync(serverId: String, listKey: String)

    /** Saves the list of a key (its JSON may be an answer with no songs), replacing the saved one. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(row: LibrarySavedSongListEntity)
}
