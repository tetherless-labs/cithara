package com.gesaracino.cithara.database.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import com.gesaracino.cithara.model.LyricsCache;

@Dao
public interface LyricsDao {
    @Query("SELECT * FROM lyrics_cache WHERE server_id = :serverId AND song_id = :songId")
    LyricsCache getOne(String serverId, String songId);

    @Query("SELECT * FROM lyrics_cache WHERE server_id = :serverId AND song_id = :songId")
    LiveData<LyricsCache> observeOne(String serverId, String songId);

    /** The row carries its own server id. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insert(LyricsCache lyricsCache);

    @Query("DELETE FROM lyrics_cache WHERE server_id = :serverId AND song_id = :songId")
    void delete(String serverId, String songId);
}
