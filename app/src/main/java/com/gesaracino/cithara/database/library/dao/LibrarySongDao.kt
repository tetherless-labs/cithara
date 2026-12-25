package com.gesaracino.cithara.database.library.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.gesaracino.cithara.database.library.entity.LibrarySongEntity
import kotlinx.coroutines.flow.Flow

data class SavedSongFavorite(val id: String, val starred: Long?)
data class PendingSongFavorite(val id: String, val starred: Boolean)

/** A cached song with the rating to show for it (`effective_rating`, so a queued rating counts); null when it has no rating row. */
data class LibrarySongWithRating(
    @Embedded val song: LibrarySongEntity,
    @ColumnInfo(name = "effective_rating") val rating: Int?,
)

/** Song cache queries. Every query takes `serverId` first: library rows are scoped per server. */
@Dao
interface LibrarySongDao {
    @Query("SELECT s.*, e.rating AS effective_rating FROM library_song s " +
        "LEFT JOIN effective_rating e ON e.server_id = s.server_id AND e.item_type = 'SONG' AND e.item_id = s.id " +
        "WHERE s.server_id = :serverId AND s.album_id = :albumId ORDER BY s.disc_number, s.track, s.title")
    fun observeAlbumTracks(serverId: String, albumId: String): Flow<List<LibrarySongWithRating>>

    /** The ids of the saved songs of one album, complete list or not. */
    @Query("SELECT id FROM library_song WHERE server_id = :serverId AND album_id = :albumId")
    suspend fun getAlbumTrackIds(serverId: String, albumId: String): List<String>

    @Query("SELECT * FROM library_song WHERE server_id = :serverId AND id = :id")
    fun observeSong(serverId: String, id: String): Flow<LibrarySongEntity?>

    @Query("SELECT * FROM library_song WHERE server_id = :serverId AND id = :id")
    suspend fun getSong(serverId: String, id: String): LibrarySongEntity?

    @Query("SELECT id, starred FROM library_song WHERE server_id = :serverId AND id IN (:ids)")
    fun observeFavorites(serverId: String, ids: List<String>): Flow<List<SavedSongFavorite>>

    @Query("SELECT songId AS id, toStar AS starred FROM favorite f WHERE f.server_id = :serverId AND f.refusal_code IS NULL AND songId IS NOT NULL AND timestamp = (SELECT MAX(timestamp) FROM favorite newer WHERE newer.server_id = f.server_id AND newer.songId = f.songId AND newer.refusal_code IS NULL)")
    fun observePendingFavorites(serverId: String): Flow<List<PendingSongFavorite>>

    @Upsert suspend fun upsertSongs(songs: List<LibrarySongEntity>)
    @Query("DELETE FROM library_song WHERE server_id = :serverId AND album_id = :albumId")
    suspend fun deleteSongsOfAlbum(serverId: String, albumId: String)
    @Transaction suspend fun replaceAlbumTracks(serverId: String, albumId: String, songs: List<LibrarySongEntity>) {
        deleteSongsOfAlbum(serverId, albumId); upsertSongs(songs)
    }

    /** Clears the starred state of every row of [serverId] (step 1 of the starred sync, D-2). */
    @Query("UPDATE library_song SET starred = NULL WHERE server_id = :serverId AND starred IS NOT NULL")
    suspend fun clearStarred(serverId: String)

    /** Sets (or, with null, clears) the starred state of an existing row. A missing row is not created. */
    @Query("UPDATE library_song SET starred = :starred WHERE server_id = :serverId AND id = :id")
    suspend fun setStarred(serverId: String, id: String, starred: Long?)

    /** The starred rows of [serverId], newest star first. */
    @Query("SELECT s.*, e.rating AS effective_rating FROM library_song s " +
        "LEFT JOIN effective_rating e ON e.server_id = s.server_id AND e.item_type = 'SONG' AND e.item_id = s.id " +
        "WHERE s.server_id = :serverId AND s.starred IS NOT NULL ORDER BY s.starred DESC, s.id")
    fun observeStarred(serverId: String): Flow<List<LibrarySongWithRating>>
}
