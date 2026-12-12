package com.gesaracino.cithara.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.gesaracino.cithara.subsonic.models.Playlist
import kotlinx.coroutines.flow.Flow

/** Suspending operations for a catalogue transaction; every operation is server scoped. */
@Dao
interface PlaylistCatalogueDao {
    @Query("SELECT * FROM playlist WHERE server_id = :serverId")
    fun observe(serverId: String): Flow<List<Playlist>>

    @Query("SELECT * FROM playlist WHERE server_id = :serverId")
    suspend fun getAll(serverId: String): List<Playlist>

    @Query("DELETE FROM playlist_song WHERE server_id = :serverId AND playlist_id = :id")
    suspend fun deleteSongs(serverId: String, id: String)

    @Query("DELETE FROM pinned_playlist WHERE server_id = :serverId AND playlistId = :id")
    suspend fun deletePin(serverId: String, id: String)

    @Query("DELETE FROM synced_playlist WHERE serverId = :serverId AND playlistId = :id")
    suspend fun deleteSynced(serverId: String, id: String)

    @Query("DELETE FROM playlist WHERE server_id = :serverId AND id = :id")
    suspend fun deletePlaylist(serverId: String, id: String)

    @Upsert
    suspend fun upsertAll(playlists: List<Playlist>)

    suspend fun upsertAllFor(serverId: String, playlists: List<Playlist>) {
        playlists.forEach { it.serverId = serverId }
        upsertAll(playlists)
    }
}
