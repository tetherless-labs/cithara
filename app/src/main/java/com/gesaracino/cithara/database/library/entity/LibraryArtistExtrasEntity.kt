package com.gesaracino.cithara.database.library.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * What the artist page shows besides the albums, saved so that an artist opened once online still
 * shows it offline: the top songs, and the answer of `getArtistInfo2` (biography, Last.fm link and
 * similar artists). The primary key is `(server_id, artist_id)`; there is no foreign key to the
 * `server` table, and the server's purge deletes the rows (`LibraryMaintenanceDao.purgeServer`).
 *
 * The two parts are independent: either may be saved without the other, so each is nullable and
 * `NULL` means "never answered". An answer with nothing is saved as such (`{}` for the info, `[]`
 * for the songs), so the page can tell "the server said nothing" from "never asked".
 *
 * Both parts are JSON written by `ArtistExtrasStore` (`LibraryJson`), which reads a value that
 * cannot be parsed as "nothing saved". The JSON holds the server's answer, never a request URL.
 * Each part has the epoch millis it was saved at.
 */
@Entity(tableName = "library_artist_extras", primaryKeys = ["server_id", "artist_id"])
data class LibraryArtistExtrasEntity(
    @ColumnInfo(name = "server_id") val serverId: String,
    @ColumnInfo(name = "artist_id") val artistId: String,
    @ColumnInfo(name = "info_json") val infoJson: String? = null,
    @ColumnInfo(name = "info_saved_at") val infoSavedAt: Long? = null,
    @ColumnInfo(name = "top_songs_json") val topSongsJson: String? = null,
    @ColumnInfo(name = "top_songs_saved_at") val topSongsSavedAt: Long? = null,
)
