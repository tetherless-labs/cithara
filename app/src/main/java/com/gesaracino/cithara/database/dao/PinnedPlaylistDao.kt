package com.gesaracino.cithara.database.dao

import androidx.lifecycle.LiveData
import androidx.room.Dao
import androidx.room.Query
import com.gesaracino.cithara.model.PinnedPlaylist

/** The pinned playlists, one partition per server: every query takes the `serverId`. */
@Dao
interface PinnedPlaylistDao {
    @Query("INSERT OR IGNORE INTO pinned_playlist (server_id, playlistId) VALUES (:serverId, :id)")
    fun pin(serverId: String, id: String)

    @Query("DELETE FROM pinned_playlist WHERE server_id = :serverId AND playlistId = :id")
    fun unpin(serverId: String, id: String)

    @Query("SELECT EXISTS(SELECT 1 FROM pinned_playlist WHERE server_id = :serverId AND playlistId = :id)")
    fun isPinned(serverId: String, id: String): Boolean

    @Query("SELECT * FROM pinned_playlist WHERE server_id = :serverId")
    fun getAllPinnedIds(serverId: String): LiveData<List<PinnedPlaylist>>
}
