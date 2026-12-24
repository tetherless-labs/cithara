package com.gesaracino.cithara.database.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Transaction;

import com.gesaracino.cithara.model.Queue;

import java.util.List;

/**
 * The saved queue, one per server. Every query takes the server id; the inserted rows carry
 * their own {@code serverId}.
 */
@Dao
public interface QueueDao {
    @Query("SELECT * FROM queue WHERE server_id = :serverId ORDER BY track_order ASC")
    LiveData<List<Queue>> getAll(String serverId);

    @Query("SELECT * FROM queue WHERE server_id = :serverId ORDER BY track_order ASC")
    List<Queue> getAllSimple(String serverId);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insert(Queue songQueueObject);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertAll(List<Queue> songQueueObjects);

    @Query("DELETE FROM queue WHERE server_id = :serverId AND queue.track_order=:position")
    void delete(String serverId, int position);

    @Query("DELETE FROM queue WHERE server_id = :serverId")
    void deleteAll(String serverId);

    @Query("SELECT COUNT(*) FROM queue WHERE server_id = :serverId")
    int count(String serverId);

    @Query("UPDATE queue SET last_play=:timestamp WHERE server_id = :serverId AND id=:id")
    void setLastPlay(String serverId, String id, long timestamp);

    @Query("UPDATE queue SET last_play=:timestamp, playing_changed=:positionMs WHERE server_id = :serverId AND id=:id")
    void setResumePoint(String serverId, String id, long timestamp, long positionMs);

    /** As {@link #setLastPlay}, for one occurrence of the song: 0 when that row does not hold it. */
    @Query("UPDATE queue SET last_play=:timestamp WHERE server_id = :serverId AND track_order=:row AND id=:id")
    int setLastPlayAt(String serverId, int row, String id, long timestamp);

    /** As {@link #setResumePoint}, for one occurrence of the song: 0 when that row does not hold it. */
    @Query("UPDATE queue SET last_play=:timestamp, playing_changed=:positionMs WHERE server_id = :serverId AND track_order=:row AND id=:id")
    int setResumePointAt(String serverId, int row, String id, long timestamp, long positionMs);

    @Query("SELECT * FROM queue WHERE server_id = :serverId ORDER BY last_play DESC LIMIT 1")
    Queue getLastPlayed(String serverId);

    /** Replaces only this server's rows; the rows of [newQueue] must carry the same server id. */
    @Transaction
    default void replaceQueue(String serverId, List<Queue> newQueue) {
        deleteAll(serverId);
        insertAll(newQueue);
    }
}
