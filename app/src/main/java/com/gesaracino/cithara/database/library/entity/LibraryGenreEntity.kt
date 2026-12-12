package com.gesaracino.cithara.database.library.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * One genre of a server's `getGenres` answer, saved so that the Genres section of the Library tab,
 * the Genres screen and the genre filter show the genres offline. The primary key is
 * `(server_id, value)`, where [value] is the genre name as the server sends it; there is no foreign
 * key to the `server` table, and the server's purge deletes the rows (`LibraryMaintenanceDao.purgeServer`).
 *
 * A server's genres are always replaced as a whole by the next valid answer (`GenreStore`), so a
 * genre the server stopped listing goes. [position] is the place in the server's own order, which
 * the saved list is read back in.
 */
@Entity(tableName = "library_genre", primaryKeys = ["server_id", "value"])
data class LibraryGenreEntity(
    @ColumnInfo(name = "server_id") val serverId: String,
    @ColumnInfo(name = "value") val value: String,
    @ColumnInfo(name = "song_count") val songCount: Int,
    @ColumnInfo(name = "album_count") val albumCount: Int,
    @ColumnInfo(name = "position") val position: Int,
)
