package com.gesaracino.cithara.database.library.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction

/**
 * Cache-wide maintenance: atomic purge of one server across the library tables (with the saved artist and album page extras, the saved genres and the saved song lists), the playlist
 * tables, the favorite outbox, the play outbox (`pending_play`) and the play history and its plays (OD-2). Downloads belong to no server and stay.
 */
@Dao
interface LibraryMaintenanceDao {
    @Query("DELETE FROM library_album_list_entry WHERE server_id = :serverId") suspend fun deleteEntries(serverId: String)
    @Query("DELETE FROM library_artist_list_entry WHERE server_id = :serverId") suspend fun deleteArtistEntries(serverId: String)
    @Query("DELETE FROM library_song WHERE server_id = :serverId") suspend fun deleteSongs(serverId: String)
    @Query("DELETE FROM library_album WHERE server_id = :serverId") suspend fun deleteAlbums(serverId: String)
    @Query("DELETE FROM library_artist WHERE server_id = :serverId") suspend fun deleteArtists(serverId: String)
    @Query("DELETE FROM library_artist_extras WHERE server_id = :serverId") suspend fun deleteArtistExtras(serverId: String)
    @Query("DELETE FROM library_album_extras WHERE server_id = :serverId") suspend fun deleteAlbumExtras(serverId: String)
    @Query("DELETE FROM library_genre WHERE server_id = :serverId") suspend fun deleteGenres(serverId: String)
    @Query("DELETE FROM library_saved_song_list WHERE server_id = :serverId") suspend fun deleteSavedSongLists(serverId: String)
    @Query("DELETE FROM library_sync_state WHERE server_id = :serverId") suspend fun deleteSyncState(serverId: String)
    @Query("DELETE FROM playlist_song WHERE server_id = :serverId") suspend fun deletePlaylistSongs(serverId: String)
    @Query("DELETE FROM pinned_playlist WHERE server_id = :serverId") suspend fun deletePinnedPlaylists(serverId: String)
    @Query("DELETE FROM playlist WHERE server_id = :serverId") suspend fun deletePlaylists(serverId: String)
    @Query("DELETE FROM synced_playlist WHERE serverId = :serverId") suspend fun deleteSyncedPlaylists(serverId: String)

    /** A deleted server can never receive its queued stars. Rows without a server (`NULL`) are not touched. */
    @Query("DELETE FROM favorite WHERE server_id = :serverId") suspend fun deleteFavorites(serverId: String)

    /** The play history goes with the server's other data (decision of 2026-11-21). Rows of `''` belong to none. */
    @Query("DELETE FROM chronology WHERE server = :serverId") suspend fun deleteChronology(serverId: String)

    /** The server's individual plays (v33), which the top songs count; they go with the play history. Rows of `''` belong to none. */
    @Query("DELETE FROM chronology_play WHERE server = :serverId") suspend fun deleteChronologyPlays(serverId: String)

    /**
     * The radio stations cached from this server (v30). Stations of the `''` partition (cached before v30 or
     * created on the device) belong to no server and are not touched.
     */
    @Query("DELETE FROM internet_radio_station_cache WHERE server_id = :serverId") suspend fun deleteRadioStations(serverId: String)

    /** A deleted server can never receive its queued plays (SYNC-003). Sign-out keeps them, as it keeps the queued favorites. */
    @Query("DELETE FROM pending_play WHERE server_id = :serverId") suspend fun deletePendingPlays(serverId: String)

    @Query("DELETE FROM outbox_entry WHERE server_id = :serverId") suspend fun deleteOutbox(serverId: String)

    /** The server's rating rows (confirmed and queued values); they go with the server's other data. */
    @Query("DELETE FROM user_item_state WHERE server_id = :serverId") suspend fun deleteUserItemState(serverId: String)

    /** The server's cached lyrics (v35). Rows of `''` belong to none. */
    @Query("DELETE FROM lyrics_cache WHERE server_id = :serverId") suspend fun deleteLyrics(serverId: String)

    /** The server's saved queue (v35). Rows of `''` belong to none. */
    @Query("DELETE FROM queue WHERE server_id = :serverId") suspend fun deleteQueue(serverId: String)

    @Transaction suspend fun purgeServer(serverId: String) {
        deleteEntries(serverId); deleteArtistEntries(serverId)
        deleteSongs(serverId); deleteAlbums(serverId); deleteArtists(serverId); deleteArtistExtras(serverId); deleteAlbumExtras(serverId); deleteGenres(serverId); deleteSavedSongLists(serverId); deleteSyncState(serverId)
        // The songs reference their playlist (foreign key), so they go first.
        deletePlaylistSongs(serverId); deletePinnedPlaylists(serverId); deletePlaylists(serverId)
        deleteSyncedPlaylists(serverId); deleteFavorites(serverId); deleteChronology(serverId); deleteChronologyPlays(serverId)
        deleteRadioStations(serverId); deletePendingPlays(serverId); deleteOutbox(serverId); deleteUserItemState(serverId)
        deleteLyrics(serverId); deleteQueue(serverId)
    }

    /**
     * The server ids that own cached rows. Never `''` (playlist rows not assigned yet, D-8) and never
     * `NULL` (queued favorites from before v27): those belong to no server, so nothing may purge them.
     */
    @Query("SELECT server_id FROM (SELECT server_id FROM library_sync_state UNION SELECT server_id FROM library_album " +
           "UNION SELECT server_id FROM library_song UNION SELECT server_id FROM library_artist " +
           "UNION SELECT server_id FROM playlist UNION SELECT server_id FROM pinned_playlist " +
           "UNION SELECT serverId AS server_id FROM synced_playlist UNION SELECT server_id FROM favorite " +
           "UNION SELECT server_id FROM outbox_entry UNION SELECT server_id FROM pending_play UNION SELECT server_id FROM library_artist_extras " +
           "UNION SELECT server_id FROM library_album_extras UNION SELECT server_id FROM library_genre " +
           "UNION SELECT server_id FROM library_saved_song_list UNION SELECT server_id FROM user_item_state " +
           "UNION SELECT server_id FROM lyrics_cache UNION SELECT server_id FROM queue) " +
           "WHERE server_id IS NOT NULL AND server_id <> ''")
    suspend fun cachedServerIds(): List<String>
}
