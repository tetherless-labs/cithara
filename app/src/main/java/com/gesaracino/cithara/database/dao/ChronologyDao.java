package com.gesaracino.cithara.database.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;
import androidx.room.Transaction;

import com.gesaracino.cithara.model.Chronology;
import com.gesaracino.cithara.model.ChronologyPlay;

import java.util.List;

@Dao
public interface ChronologyDao {
    @Query("SELECT * FROM chronology WHERE server == :server GROUP BY id ORDER BY timestamp DESC LIMIT :count")
    LiveData<List<Chronology>> getLastPlayed(String server, int count);

    /** One-shot read of {@link #getLastPlayed}; call it off the main thread. */
    @Query("SELECT * FROM chronology WHERE server == :server GROUP BY id ORDER BY timestamp DESC LIMIT :count")
    List<Chronology> getLastPlayedSync(String server, int count);

    /**
     * The songs played on a server since a time, most played first, at most 20: the songs of
     * {@code chronology} joined with the number of their plays in {@code chronology_play} (the same
     * server, {@code timestamp >= since}). Ties go to the latest play in the window, then to the id,
     * so the order never depends on SQLite. A song with no play in the window is not listed.
     *
     * <p>There is no upper bound: a play saved after the query was made is inside it. Room observes
     * both tables, so a new play runs the query again.
     */
    @Query("SELECT c.* FROM chronology AS c INNER JOIN (" +
            "SELECT song_id, COUNT(*) AS plays, MAX(timestamp) AS last_play FROM chronology_play " +
            "WHERE server == :server AND timestamp >= :since GROUP BY song_id) AS p " +
            "ON p.song_id == c.id WHERE c.server == :server " +
            "ORDER BY p.plays DESC, p.last_play DESC, c.id ASC LIMIT 20")
    LiveData<List<Chronology>> getTopSince(String server, long since);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insert(Chronology chronologyObject);

    @Insert
    void insertPlay(ChronologyPlay play);

    /** Moves a song's row to a later play, keeping its details. Returns 0 when the song has no row. */
    @Query("UPDATE chronology SET timestamp = :timestamp WHERE server == :server AND id == :id")
    int touch(String server, String id, long timestamp);

    /** The plays of a server older than a time. */
    @Query("DELETE FROM chronology_play WHERE server == :server AND timestamp < :before")
    void deletePlaysBefore(String server, long before);

    /**
     * Saves one play: the {@code chronology} row (one per song and server: replaced, or only moved to this time when the
     * item has no album id, as one given back by a Cast receiver, so that it does not erase what the row knows), one
     * {@code chronology_play} row, and the deletion of the server's plays older than
     * {@link ChronologyPlay#KEEP_DAYS} days before this one, all in one transaction. Call it off the main thread.
     */
    @Transaction
    default void savePlay(Chronology item) {
        if (item.getAlbumId() != null || touch(item.getServer(), item.getId(), item.getTimestamp()) == 0) insert(item);
        insertPlay(new ChronologyPlay(0, item.getServer(), item.getId(), item.getTimestamp()));
        deletePlaysBefore(item.getServer(), item.getTimestamp() - ChronologyPlay.KEEP_DAYS * 24L * 60L * 60L * 1000L);
    }
}
