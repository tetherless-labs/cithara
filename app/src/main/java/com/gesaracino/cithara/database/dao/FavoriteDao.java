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

    /**
     * The queued changes of {@code serverId} that are still to be sent, oldest first: the rows the server has not
     * definitively refused ({@code refusal_code IS NULL}). Every overlay that re-applies queued likes reads this one,
     * so a refused like never shows as the item's state. Blocking: call it off the main thread.
     */
    default List<Favorite> getPendingForServer(String serverId) {
        List<Favorite> pending = new java.util.ArrayList<>();
        for (Favorite row : getForServer(serverId)) {
            if (row.getRefusalCode() == null) pending.add(row);
        }
        return pending;
    }

    /** Marks exactly the row with {@code timestamp} refused, if it is not already. Returns the rows changed (0 or 1). */
    @Query("UPDATE favorite SET refusal_code = :code WHERE timestamp = :timestamp AND server_id = :serverId AND refusal_code IS NULL")
    int markRefused(String serverId, long timestamp, String code);

    /** Hands exactly the refused row with {@code timestamp} back for sending. Returns the rows changed (0 or 1). */
    @Query("UPDATE favorite SET refusal_code = NULL WHERE timestamp = :timestamp AND server_id = :serverId AND refusal_code IS NOT NULL")
    int clearRefusal(String serverId, long timestamp);

    @Query("SELECT COALESCE(MAX(timestamp), 0) FROM favorite")
    long maxTimestamp();

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    void insert(Favorite favorite);

    @Delete
    void delete(Favorite favorite);

    @Query("DELETE FROM favorite")
    void deleteAll();
}