package com.gesaracino.cithara.database.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import com.gesaracino.cithara.model.PlaylistSong;

import java.util.List;

/**
 * The cached songs of the playlists, one partition per server. Writers go through
 * {@link #insertAllFor}, which assigns the server to every row (D-9); the raw {@link #insertAll}
 * is only called from it.
 */
@Dao
public interface PlaylistSongDao {
    @Query("SELECT * FROM playlist_song WHERE server_id = :serverId AND playlist_id = :playlistId")
    LiveData<List<PlaylistSong>> getSongsForPlaylist(String serverId, String playlistId);

    /** In the order the songs were saved (the server's order), which the page shows and the cache compares. */
    @Query("SELECT * FROM playlist_song WHERE server_id = :serverId AND playlist_id = :playlistId ORDER BY rowid")
    List<PlaylistSong> getSongsForPlaylistSync(String serverId, String playlistId);

    /** Raw write. Call {@link #insertAllFor} instead, the rows need their server id (D-9). */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertAll(List<PlaylistSong> playlistSongs);

    /** Assigns {@code serverId} to every song, then replaces their rows (D-9). */
    default void insertAllFor(String serverId, List<PlaylistSong> playlistSongs) {
        for (PlaylistSong song : playlistSongs) {
            song.setServerId(serverId);
        }
        insertAll(playlistSongs);
    }

    @Query("DELETE FROM playlist_song WHERE server_id = :serverId AND playlist_id = :playlistId")
    void deleteForPlaylist(String serverId, String playlistId);

    @Query("DELETE FROM playlist_song WHERE server_id = :serverId")
    void deleteAll(String serverId);
}
