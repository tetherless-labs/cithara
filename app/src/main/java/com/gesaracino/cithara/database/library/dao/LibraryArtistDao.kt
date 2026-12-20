package com.gesaracino.cithara.database.library.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.gesaracino.cithara.database.library.entity.LibraryAlbumListEntryEntity
import com.gesaracino.cithara.database.library.entity.LibraryArtistEntity
import com.gesaracino.cithara.database.library.entity.LibraryArtistListEntryEntity
import com.gesaracino.cithara.library.starred.StoredStar
import com.gesaracino.cithara.library.starred.keptStars
import com.gesaracino.cithara.model.Favorite
import kotlinx.coroutines.flow.Flow

/** Artist cache queries. Every query takes `serverId` first: library rows are scoped per server. */
@Dao
interface LibraryArtistDao {
    @Query("SELECT a.* FROM library_artist a INNER JOIN library_artist_list_entry e " +
           "ON e.server_id = a.server_id AND e.artist_id = a.id " +
           "WHERE e.server_id = :serverId AND e.list_key = :listKey ORDER BY e.position")
    fun observeList(serverId: String, listKey: String): Flow<List<LibraryArtistEntity>>

    @Query("SELECT * FROM library_artist WHERE server_id = :serverId AND id = :artistId")
    fun observeArtist(serverId: String, artistId: String): Flow<LibraryArtistEntity?>

    @Query("SELECT * FROM library_artist WHERE server_id = :serverId AND id = :artistId")
    suspend fun getArtist(serverId: String, artistId: String): LibraryArtistEntity?

    /**
     * The saved artists of [serverId] whose name matches [pattern] (built by `SavedSearch.likePattern`,
     * escape character backslash), at most [limit], by name: the offline Search (OUX-3.01).
     */
    @Query("SELECT * FROM library_artist WHERE server_id = :serverId AND name LIKE :pattern ESCAPE '\\' " +
           "ORDER BY name COLLATE NOCASE, id LIMIT :limit")
    suspend fun searchByName(serverId: String, pattern: String, limit: Int): List<LibraryArtistEntity>

    @Query("SELECT COUNT(*) FROM library_artist_list_entry WHERE server_id = :serverId AND list_key = :listKey")
    suspend fun countEntries(serverId: String, listKey: String): Int

    @Upsert suspend fun upsertArtists(artists: List<LibraryArtistEntity>)
    @Upsert suspend fun upsertEntries(entries: List<LibraryArtistListEntryEntity>)

    @Transaction suspend fun upsertPage(artists: List<LibraryArtistEntity>, entries: List<LibraryArtistListEntryEntity>) {
        upsertArtists(artists); upsertEntries(entries)
    }

    @Query("SELECT id, starred FROM library_artist WHERE server_id = :serverId AND id IN (:ids)")
    suspend fun storedStars(serverId: String, ids: List<String>): List<StoredStar>

    /** The queued likes of artists, oldest first (a row of another kind of item has a null artist id). */
    @Query("SELECT * FROM favorite WHERE server_id = :serverId AND refusal_code IS NULL AND artistId IN (:ids) ORDER BY timestamp")
    suspend fun queuedArtistLikes(serverId: String, ids: List<String>): List<Favorite>

    /** [upsertPage] for the artist-index pass: the stored `starred` is kept (REM-005, see [keptStars]). */
    @Transaction suspend fun upsertPageKeepingStars(serverId: String, artists: List<LibraryArtistEntity>, entries: List<LibraryArtistListEntryEntity>) {
        val kept = keptStars(artists.map { it.id }, { storedStars(serverId, it) }, { queuedArtistLikes(serverId, it) }, { it.artistId })
        upsertPage(artists.map { if (it.id in kept) it.copy(starred = kept[it.id]) else it }, entries)
    }

    /** Clears the starred state of every row of [serverId] (step 1 of the starred sync, D-2). */
    @Query("UPDATE library_artist SET starred = NULL WHERE server_id = :serverId AND starred IS NOT NULL")
    suspend fun clearStarred(serverId: String)

    /** Sets (or, with null, clears) the starred state of an existing row. A missing row is not created. */
    @Query("UPDATE library_artist SET starred = :starred WHERE server_id = :serverId AND id = :id")
    suspend fun setStarred(serverId: String, id: String, starred: Long?)

    /** The starred rows of [serverId], newest star first. */
    @Query("SELECT * FROM library_artist WHERE server_id = :serverId AND starred IS NOT NULL ORDER BY starred DESC, id")
    fun observeStarred(serverId: String): Flow<List<LibraryArtistEntity>>

    @Query("DELETE FROM library_artist_list_entry WHERE server_id = :serverId AND list_key = :listKey AND sync_generation < :generation")
    suspend fun deleteEntriesOlderThan(serverId: String, listKey: String, generation: Long): Int

    @Query("DELETE FROM library_artist WHERE server_id = :serverId " +
           "AND NOT EXISTS (SELECT 1 FROM library_artist_list_entry e WHERE e.server_id = library_artist.server_id AND e.artist_id = library_artist.id) " +
           "AND NOT EXISTS (SELECT 1 FROM library_sync_state s WHERE s.server_id = library_artist.server_id AND s.resource = 'ARTIST_DETAIL' " +
           "AND s.scope = library_artist.id AND s.last_success_at IS NOT NULL) " +
           "AND starred IS NULL")
    suspend fun deleteOrphanArtists(serverId: String): Int

    // Artist -> album membership lives in library_album_list_entry with list_key "artist|<artistId>" (D-2)
    @Query("DELETE FROM library_album_list_entry WHERE server_id = :serverId AND list_key = :listKey")
    suspend fun deleteAlbumListEntries(serverId: String, listKey: String)

    @Upsert suspend fun upsertAlbumListEntries(entries: List<LibraryAlbumListEntryEntity>)

    @Transaction suspend fun replaceArtistAlbums(serverId: String, listKey: String, entries: List<LibraryAlbumListEntryEntity>) {
        deleteAlbumListEntries(serverId, listKey); upsertAlbumListEntries(entries)
    }

    @Query("DELETE FROM library_artist_list_entry WHERE server_id = :serverId AND artist_id = :artistId")
    suspend fun deleteIndexEntriesForArtist(serverId: String, artistId: String)

    @Query("DELETE FROM library_sync_state WHERE server_id = :serverId AND resource = 'ARTIST_DETAIL' AND scope = :artistId")
    suspend fun deleteArtistDetailState(serverId: String, artistId: String)

    @Query("DELETE FROM library_artist WHERE server_id = :serverId AND id = :artistId")
    suspend fun deleteArtist(serverId: String, artistId: String)

    /** The saved top songs, similar artists and biography of the artist page (`library_artist_extras`). */
    @Query("DELETE FROM library_artist_extras WHERE server_id = :serverId AND artist_id = :artistId")
    suspend fun deleteArtistExtras(serverId: String, artistId: String)

    @Transaction suspend fun deleteArtistCascade(serverId: String, artistId: String, albumListKey: String) {
        deleteIndexEntriesForArtist(serverId, artistId); deleteAlbumListEntries(serverId, albumListKey)
        deleteArtistDetailState(serverId, artistId); deleteArtistExtras(serverId, artistId); deleteArtist(serverId, artistId)
    }
}
