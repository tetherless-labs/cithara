package com.gesaracino.cithara.database.library.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.gesaracino.cithara.database.library.entity.LibraryAlbumEntity
import com.gesaracino.cithara.database.library.entity.LibraryAlbumListEntryEntity
import com.gesaracino.cithara.library.starred.StoredStar
import com.gesaracino.cithara.library.starred.keptStars
import com.gesaracino.cithara.model.Favorite
import kotlinx.coroutines.flow.Flow

/**
 * The oldest and the newest release year of a set of albums; both are null when no album has a year.
 * The column names of [LibraryAlbumDao.observeYearRange] are the property names.
 */
data class YearRange(val minYear: Int?, val maxYear: Int?) {
    /** True when there is at least one year. */
    val hasYears: Boolean get() = minYear != null && maxYear != null
}

/** Album cache queries. Every query takes `serverId` first: library rows are scoped per server. */
@Dao
interface LibraryAlbumDao {
    /**
     * The oldest and the newest year (inside [fromYear] to [toYear], so a mistagged year such as 1 or 9999
     * does not stretch the range; 0 means "no year" and is outside it) of the albums in the list [listKey]
     * of [serverId]. [listKey] is the catalogue list of the folder scope (`AlbumCatalogueSynchronizer.listKey`):
     * the rows of other lists (recently added, starred, ...) are not the catalogue and do not count.
     * Always one row; both columns are null when there is no such album.
     */
    @Query("SELECT MIN(a.year) AS minYear, MAX(a.year) AS maxYear FROM library_album a INNER JOIN library_album_list_entry e " +
           "ON e.server_id = a.server_id AND e.album_id = a.id " +
           "WHERE e.server_id = :serverId AND e.list_key = :listKey AND a.year BETWEEN :fromYear AND :toYear")
    fun observeYearRange(serverId: String, listKey: String, fromYear: Int, toYear: Int): Flow<YearRange>

    @Query("SELECT a.* FROM library_album a INNER JOIN library_album_list_entry e " +
           "ON e.server_id = a.server_id AND e.album_id = a.id " +
           "WHERE e.server_id = :serverId AND e.list_key = :listKey ORDER BY e.position")
    fun observeList(serverId: String, listKey: String): Flow<List<LibraryAlbumEntity>>

    @Query("SELECT * FROM library_album WHERE server_id = :serverId AND id = :albumId")
    fun observeAlbum(serverId: String, albumId: String): Flow<LibraryAlbumEntity?>

    @Query("SELECT * FROM library_album WHERE server_id = :serverId AND id = :albumId")
    suspend fun getAlbum(serverId: String, albumId: String): LibraryAlbumEntity?

    /**
     * Every saved album of [serverId] whose artist is [artistId], whichever list it came from: the
     * artist page's fallback while the artist itself could not be loaded (OUX-2.04). A part of the
     * artist's albums, never the artist's list (D-3).
     */
    @Query("SELECT * FROM library_album WHERE server_id = :serverId AND artist_id = :artistId ORDER BY year DESC, name")
    suspend fun getAlbumsOfArtist(serverId: String, artistId: String): List<LibraryAlbumEntity>

    /**
     * The saved albums of [serverId] whose name matches [pattern] (built by `SavedSearch.likePattern`,
     * escape character backslash), at most [limit], by name: the offline Search (OUX-3.01).
     */
    @Query("SELECT * FROM library_album WHERE server_id = :serverId AND name LIKE :pattern ESCAPE '\\' " +
           "ORDER BY name COLLATE NOCASE, id LIMIT :limit")
    suspend fun searchByName(serverId: String, pattern: String, limit: Int): List<LibraryAlbumEntity>

    @Query("SELECT COUNT(*) FROM library_album_list_entry WHERE server_id = :serverId AND list_key = :listKey")
    suspend fun countEntries(serverId: String, listKey: String): Int

    @Upsert suspend fun upsertAlbums(albums: List<LibraryAlbumEntity>)
    @Upsert suspend fun upsertEntries(entries: List<LibraryAlbumListEntryEntity>)

    @Transaction suspend fun upsertPage(albums: List<LibraryAlbumEntity>, entries: List<LibraryAlbumListEntryEntity>) {
        upsertAlbums(albums); upsertEntries(entries)
    }

    @Query("SELECT id, starred FROM library_album WHERE server_id = :serverId AND id IN (:ids)")
    suspend fun storedStars(serverId: String, ids: List<String>): List<StoredStar>

    /** The queued likes of albums, oldest first (a row of another kind of item has a null album id). */
    @Query("SELECT * FROM favorite WHERE server_id = :serverId AND refusal_code IS NULL AND albumId IN (:ids) ORDER BY timestamp")
    suspend fun queuedAlbumLikes(serverId: String, ids: List<String>): List<Favorite>

    /**
     * [upsertPage] for the album-list and catalogue passes: the stored `starred` is kept (REM-005, see [keptStars]).
     * Reads and writes happen in this one transaction, so a like committed meanwhile is never overwritten.
     */
    @Transaction suspend fun upsertPageKeepingStars(serverId: String, albums: List<LibraryAlbumEntity>, entries: List<LibraryAlbumListEntryEntity>) {
        val kept = keptStars(albums.map { it.id }, { storedStars(serverId, it) }, { queuedAlbumLikes(serverId, it) }, { it.albumId })
        upsertPage(albums.map { if (it.id in kept) it.copy(starred = kept[it.id]) else it }, entries)
    }

    /** Clears the starred state of every row of [serverId] (step 1 of the starred sync, D-2). */
    @Query("UPDATE library_album SET starred = NULL WHERE server_id = :serverId AND starred IS NOT NULL")
    suspend fun clearStarred(serverId: String)

    /** Sets (or, with null, clears) the starred state of an existing row. A missing row is not created. */
    @Query("UPDATE library_album SET starred = :starred WHERE server_id = :serverId AND id = :id")
    suspend fun setStarred(serverId: String, id: String, starred: Long?)

    /** The starred rows of [serverId], newest star first. */
    @Query("SELECT * FROM library_album WHERE server_id = :serverId AND starred IS NOT NULL ORDER BY starred DESC, id")
    fun observeStarred(serverId: String): Flow<List<LibraryAlbumEntity>>

    @Query("DELETE FROM library_album_list_entry WHERE server_id = :serverId AND list_key = :listKey AND sync_generation < :generation")
    suspend fun deleteEntriesOlderThan(serverId: String, listKey: String, generation: Long): Int

    @Query("DELETE FROM library_album WHERE server_id = :serverId " +
           "AND NOT EXISTS (SELECT 1 FROM library_album_list_entry e WHERE e.server_id = library_album.server_id AND e.album_id = library_album.id) " +
           "AND NOT EXISTS (SELECT 1 FROM library_sync_state s WHERE s.server_id = library_album.server_id AND s.resource = 'ALBUM_DETAIL' " +
           "AND s.scope = library_album.id AND s.last_success_at IS NOT NULL) " +
           "AND starred IS NULL")
    suspend fun deleteOrphanAlbums(serverId: String): Int

    @Query("DELETE FROM library_album_list_entry WHERE server_id = :serverId AND album_id = :albumId")
    suspend fun deleteEntriesForAlbum(serverId: String, albumId: String)
    @Query("DELETE FROM library_song WHERE server_id = :serverId AND album_id = :albumId")
    suspend fun deleteSongsOfAlbum(serverId: String, albumId: String)
    @Query("DELETE FROM library_sync_state WHERE server_id = :serverId AND resource = 'ALBUM_DETAIL' AND scope = :albumId")
    suspend fun deleteAlbumDetailState(serverId: String, albumId: String)
    @Query("DELETE FROM library_album WHERE server_id = :serverId AND id = :albumId")
    suspend fun deleteAlbum(serverId: String, albumId: String)

    /** The saved notes of the album page (`library_album_extras`). */
    @Query("DELETE FROM library_album_extras WHERE server_id = :serverId AND album_id = :albumId")
    suspend fun deleteAlbumExtras(serverId: String, albumId: String)

    @Transaction suspend fun deleteAlbumCascade(serverId: String, albumId: String) {
        deleteEntriesForAlbum(serverId, albumId); deleteSongsOfAlbum(serverId, albumId)
        deleteAlbumDetailState(serverId, albumId); deleteAlbumExtras(serverId, albumId); deleteAlbum(serverId, albumId)
    }
}
