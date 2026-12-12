package com.gesaracino.cithara.database.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Delete;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import com.gesaracino.cithara.subsonic.models.Playlist;

import java.util.List;

/**
 * The cached playlists, one partition per server: every query takes the {@code serverId}.
 *
 * <p>{@link Playlist} is also the Gson response model, which bypasses constructors, so a parsed
 * playlist has a null {@code serverId}. A raw insert of it violates the NOT NULL column: with
 * IGNORE nothing is written, but with REPLACE SQLite substitutes the column default, so the row
 * lands in the {@code ''} partition that no server reads (F-2). Writers therefore go through
 * {@link #insertFor}, {@link #insertIfAbsentFor} and {@link #insertAllFor}, which assign the server
 * first (D-9). The raw {@code @Insert} methods are only called from those wrappers.
 */
@Dao
public interface PlaylistDao {

    @Query("SELECT * FROM playlist WHERE server_id = :serverId")
    LiveData<List<Playlist>> getAll(String serverId);

    @Query("SELECT * FROM playlist WHERE server_id = :serverId")
    List<Playlist> getAllSync(String serverId);

    /** Raw write. Call {@link #insertFor} instead, the entity needs its server id (D-9). */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insert(Playlist playlist);

    /** Raw write. Call {@link #insertIfAbsentFor} instead, the entity needs its server id (D-9). */
    // Insert only if the row is absent. REPLACE would delete-then-reinsert an existing
    // playlist, which fails the playlist_song foreign key when its songs already exist
    // (and can race when several callers cache the same playlist at once). Used to make
    // sure a deep-linked playlist's row exists before caching its songs. See issue #729.
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    void insertIfAbsent(Playlist playlist);

    /** Raw write. Call {@link #insertAllFor} instead, the entities need their server id (D-9). */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertAll(List<Playlist> playlists);

    /** Assigns {@code serverId} to the playlist, then replaces its row (D-9). */
    default void insertFor(String serverId, Playlist playlist) {
        playlist.setServerId(serverId);
        insert(playlist);
    }

    /** Assigns {@code serverId} to the playlist, then inserts it unless the row exists (D-9). */
    default void insertIfAbsentFor(String serverId, Playlist playlist) {
        playlist.setServerId(serverId);
        insertIfAbsent(playlist);
    }

    /** Assigns {@code serverId} to every playlist, then replaces their rows (D-9). */
    default void insertAllFor(String serverId, List<Playlist> playlists) {
        for (Playlist playlist : playlists) {
            playlist.setServerId(serverId);
        }
        insertAll(playlists);
    }

    @Delete
    void delete(Playlist playlist);

    @Query("DELETE FROM playlist WHERE server_id = :serverId AND id = :playlistId")
    void deleteById(String serverId, String playlistId);

    @Query("DELETE FROM playlist WHERE server_id = :serverId")
    void deleteAll(String serverId);

    @Query("SELECT name FROM playlist WHERE server_id = :serverId AND id = :playlistId")
    String getPlaylistName(String serverId, String playlistId);

    @Query("SELECT coverArt FROM playlist WHERE server_id = :serverId AND id = :playlistId")
    String getPlaylistCoverArtId(String serverId, String playlistId);

    /**
     * The visibility the server last reported for this playlist, or null when there is no cached
     * value for it. The
     * full playlist list refreshes this row on every load, so it is the newest value the app has
     * without asking the server again.
     */
    @Query("SELECT isUniversal FROM playlist WHERE server_id = :serverId AND id = :playlistId")
    Boolean isPlaylistPublic(String serverId, String playlistId);

    @Query("UPDATE playlist SET name = :newName WHERE server_id = :serverId AND id = :playlistId")
    void updateName(String serverId, String playlistId, String newName);

    @Query("UPDATE playlist SET lastPlayed = :timestamp WHERE server_id = :serverId AND id = :playlistId")
    void updateLastPlayed(String serverId, String playlistId, long timestamp);

    /** Updates only server-reported detail fields, retaining the local and catalogue metadata. */
    @Query("UPDATE playlist SET songCount = :songCount, duration = :duration, isUniversal = :isUniversal WHERE server_id = :serverId AND id = :playlistId")
    void updateDetailSummary(String serverId, String playlistId, int songCount, long duration, Boolean isUniversal);

    @Query("UPDATE playlist SET isUniversal = :isUniversal WHERE server_id = :serverId AND id = :playlistId")
    void updateVisibility(String serverId, String playlistId, Boolean isUniversal);

    /**
     * Full list query used by PlaylistCatalogueFragment.
     */
    @Query("SELECT p.*, (pp.playlistId IS NOT NULL) AS isPinned " +
       "FROM playlist p " +
       "LEFT JOIN pinned_playlist pp ON pp.server_id = p.server_id AND pp.playlistId = p.id " +
       "WHERE p.server_id = :serverId " +
       "ORDER BY " +
       "CASE WHEN :sortMethod = 'ORDER_BY_RANDOM' THEN RANDOM() END ASC, " +
       "CASE WHEN :sortMethod = 'ORDER_BY_PINNED' THEN pp.playlistId IS NOT NULL END DESC, " +
       "CASE WHEN :sortMethod = 'ORDER_BY_NAME' THEN p.name END ASC, " +
       "CASE WHEN :sortMethod = 'ORDER_BY_DATE' THEN p.created END DESC, " +
       "CASE WHEN :sortMethod = 'ORDER_BY_SONGS' THEN p.songCount END DESC, " +
       "CASE WHEN :sortMethod = 'ORDER_BY_LAST_PLAYED' THEN p.lastPlayed END DESC, " +
       "CASE WHEN :sortMethod = 'ORDER_BY_LAST_UPDATED' THEN p.changed END DESC, " +
       "CASE WHEN :sortMethod = 'ORDER_BY_BOTH' THEN MAX(p.lastPlayed, IFNULL(p.changed, 0)) END DESC")
    LiveData<List<Playlist>> getSortedPlaylists(String serverId, String sortMethod);

    /**
     * Preview query used by HomeViewModel.
     * Includes a LIMIT clause to only return a subset (e.g., 5 items).
     */
    @Query("SELECT p.*, (pp.playlistId IS NOT NULL) AS isPinned " +
       "FROM playlist p " +
       "LEFT JOIN pinned_playlist pp ON pp.server_id = p.server_id AND pp.playlistId = p.id " +
       "WHERE p.server_id = :serverId " +
       "ORDER BY " +
       "CASE WHEN :sortMethod = 'ORDER_BY_RANDOM' THEN RANDOM() END ASC, " +
       "CASE WHEN :sortMethod = 'ORDER_BY_PINNED' THEN pp.playlistId IS NOT NULL END DESC, " +
       "CASE WHEN :sortMethod = 'ORDER_BY_NAME' THEN p.name END ASC, " +
       "CASE WHEN :sortMethod = 'ORDER_BY_DATE' THEN p.created END DESC, " +
       "CASE WHEN :sortMethod = 'ORDER_BY_SONGS' THEN p.songCount END DESC, " +
       "CASE WHEN :sortMethod = 'ORDER_BY_LAST_PLAYED' THEN p.lastPlayed END DESC, " +
       "CASE WHEN :sortMethod = 'ORDER_BY_LAST_UPDATED' THEN p.changed END DESC, " +
       "CASE WHEN :sortMethod = 'ORDER_BY_BOTH' THEN MAX(p.lastPlayed, IFNULL(p.changed, 0)) END DESC " +
       "LIMIT :limit")
    LiveData<List<Playlist>> getSortedPlaylistsPreview(String serverId, String sortMethod, int limit);

}
