package com.gesaracino.cithara.database.dao;

import androidx.room.Dao;
import androidx.room.Delete;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import com.gesaracino.cithara.model.Favorite;

import java.util.List;

@Dao
public interface FavoriteDao {
    @Query("SELECT * FROM favorite")
    List<Favorite> getAll();

    /**
     * The queued changes of {@code serverId}, oldest first. Legacy rows without a server remain
     * unresolved: their origin is unknown, so no account may send or project them automatically.
     * Blocking: call it off the main thread.
     */
    @Query("SELECT * FROM favorite WHERE server_id = :serverId ORDER BY timestamp")
    List<Favorite> getForServer(String serverId);

    @Query("SELECT COALESCE(MAX(timestamp), 0) FROM favorite")
    long maxTimestamp();

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    void insert(Favorite favorite);

    @Delete
    void delete(Favorite favorite);

    @Query("DELETE FROM favorite")
    void deleteAll();
}