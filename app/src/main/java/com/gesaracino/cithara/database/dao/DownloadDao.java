package com.gesaracino.cithara.database.dao;

import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.OnConflictStrategy;
import androidx.room.Query;

import com.gesaracino.cithara.model.Download;

import java.util.List;

/**
 * Downloads are per server: the key is (server_id, id) and every read, update and delete names the
 * server. Only {@link #deleteAll()} and {@link #getAllServersSync()} ("Delete saved items") and
 * {@link #getFailedSync()} (the cleanup of rows that no download backs any more, whichever server
 * they are for) span servers.
 */
@Dao
public interface DownloadDao {
    @Query("SELECT * FROM download WHERE server_id = :serverId AND download_state = 1 ORDER BY IFNULL(NULLIF(album_artist, ''), album), album, album_id, disc_number, track ASC")
    LiveData<List<Download>> getAll(String serverId);

    @Query("SELECT * FROM download WHERE server_id = :serverId AND download_state = 1 ORDER BY IFNULL(NULLIF(album_artist, ''), album), album, album_id, disc_number, track ASC")
    List<Download> getAllSync(String serverId);

    /**
     * The rows of this server that are queued and not downloaded yet (a download that waits for the
     * network is one), in album order. They follow the rows: a download that completes leaves the list.
     */
    @Query("SELECT * FROM download WHERE server_id = :serverId AND download_state = 0 ORDER BY IFNULL(NULLIF(album_artist, ''), album), album, album_id, disc_number, track, title")
    LiveData<List<Download>> observeWaiting(String serverId);

    /** Completed rows of every server, for "Delete saved items". */
    @Query("SELECT * FROM download WHERE download_state = 1")
    List<Download> getAllServersSync();

    @Query("SELECT * FROM download WHERE server_id = :serverId AND id = :id")
    Download getOne(String serverId, String id);

    /** Every row of this server, in any state, for deleting the server. */
    @Query("SELECT * FROM download WHERE server_id = :serverId")
    List<Download> getEveryRowSync(String serverId);

    /** Failed rows of every server. */
    @Query("SELECT * FROM download WHERE download_state = 0")
    List<Download> getFailedSync();

    @Query("SELECT COUNT(*) FROM download WHERE server_id = :serverId AND download_state = 1")
    int countDownloaded(String serverId);

    // The saved-songs fallbacks of the album, artist, genre and year pages (OUX-2.04): completed
    // rows of one server only, in album order.

    /** The completed songs of one album, in disc and track order. */
    @Query("SELECT * FROM download WHERE server_id = :serverId AND album_id = :albumId AND download_state = 1 AND (type IS NULL OR type NOT IN ('podcast', 'podcastepisode')) ORDER BY disc_number, track, title")
    List<Download> getCompletedByAlbumSync(String serverId, String albumId);

    /** The completed songs of one genre (exact name, ignoring case). */
    @Query("SELECT * FROM download WHERE server_id = :serverId AND genre = :genre COLLATE NOCASE AND download_state = 1 AND (type IS NULL OR type NOT IN ('podcast', 'podcastepisode')) ORDER BY album, album_id, disc_number, track, title")
    List<Download> getCompletedByGenreSync(String serverId, String genre);

    /**
     * The completed podcast episode downloads of one server, newest first by publish date (the created
     * date when the server sends none). An episode download is the episode's stream id saved with the
     * episode's own type and date: an episode without a date comes last,
     * and ties are by title then id so the order never changes between reads.
     */
    @Query("SELECT * FROM download WHERE server_id = :serverId AND download_state = 1 AND type IN ('podcast', 'podcastepisode') ORDER BY created DESC, title, id")
    List<Download> getCompletedEpisodesSync(String serverId);

    /** The completed songs whose year is in [fromYear, toYear], either bound inclusive. */
    @Query("SELECT * FROM download WHERE server_id = :serverId AND year BETWEEN :fromYear AND :toYear AND download_state = 1 AND (type IS NULL OR type NOT IN ('podcast', 'podcastepisode')) ORDER BY year, album, album_id, disc_number, track, title")
    List<Download> getCompletedByYearRangeSync(String serverId, int fromYear, int toYear);

    /**
     * The completed songs whose title, album or artist matches [pattern] (a LIKE pattern built by
     * {@code SavedSearch.likePattern}, escape character backslash), for the offline Search (OUX-3.01).
     * One server only, at most [limit] rows, by title.
     */
    @Query("SELECT * FROM download WHERE server_id = :serverId AND download_state = 1 AND " +
           "(title LIKE :pattern ESCAPE '\\' OR album LIKE :pattern ESCAPE '\\' OR artist LIKE :pattern ESCAPE '\\') " +
           "AND (type IS NULL OR type NOT IN ('podcast', 'podcastepisode')) " +
           "ORDER BY title COLLATE NOCASE, album, disc_number, track LIMIT :limit")
    List<Download> searchCompletedSync(String serverId, String pattern, int limit);

    /** Rows in any state. Keep the list within SQLite's bound-argument limit. */
    @Query("SELECT * FROM download WHERE server_id = :serverId AND id IN (:ids)")
    List<Download> getByIds(String serverId, List<String> ids);

    @Query("SELECT DISTINCT album_id FROM download WHERE server_id = :serverId AND NULLIF(album_artist, '') IS NULL AND NULLIF(album_id, '') IS NOT NULL AND download_state = 1")
    List<String> getAlbumIdsWithoutAlbumArtist(String serverId);

    @Query("SELECT COUNT(*) FROM download WHERE server_id = :serverId AND album_id = :albumId AND NULLIF(album_artist, '') IS NULL AND NULLIF(album, '') <> :albumTitle AND download_state = 1")
    int countUnfilledUnderAnotherTitle(String serverId, String albumId, String albumTitle);

    // No download_state here on purpose. A song still downloading has no album artist yet, and
    // skipping it would leave it to finish later and sort away from its own album.
    @Query("UPDATE download SET album_artist = :albumArtist WHERE server_id = :serverId AND album_id = :albumId AND album = :albumTitle AND NULLIF(album_artist, '') IS NULL")
    int setAlbumArtist(String serverId, String albumId, String albumTitle, String albumArtist);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insert(Download download);

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    void insertAll(List<Download> downloads);

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    void insertAllKeepingExisting(List<Download> downloads);

    @Query("UPDATE download SET download_state = 1 WHERE server_id = :serverId AND id = :id")
    void update(String serverId, String id);

    @Query("DELETE FROM download WHERE server_id = :serverId AND id = :id")
    void delete(String serverId, String id);

    @Query("DELETE FROM download WHERE server_id = :serverId AND id = :id AND download_state = 0")
    void deleteFailed(String serverId, String id);

    @Query("DELETE FROM download WHERE server_id = :serverId AND id IN (:ids)")
    void deleteByIds(String serverId, List<String> ids);

    /** Every server's rows: "Delete saved items" is device-wide. */
    @Query("DELETE FROM download")
    void deleteAll();
}
