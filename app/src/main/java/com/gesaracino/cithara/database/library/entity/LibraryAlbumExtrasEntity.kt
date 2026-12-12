package com.gesaracino.cithara.database.library.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * What the album page shows besides the tracks, saved so that an album opened once online still
 * shows it offline: the answer of `getAlbumInfo2` (the notes and the Last.fm link). The primary key
 * is `(server_id, album_id)`; there is no foreign key to the `server` table, and the server's purge
 * deletes the rows (`LibraryMaintenanceDao.purgeServer`), as does an album the server says is gone
 * (`LibraryAlbumDao.deleteAlbumCascade`).
 *
 * The info is nullable: `NULL` means "never answered". An answer with nothing is saved as such
 * (`{}`), so the page can tell "the server said nothing" from "never asked".
 *
 * It is JSON written by `AlbumExtrasStore` (`LibraryJson`), which reads a value that cannot be
 * parsed as "nothing saved". The JSON holds the server's answer, never a request URL: the image
 * URLs are not saved. [infoSavedAt] is the epoch millis it was saved at.
 */
@Entity(tableName = "library_album_extras", primaryKeys = ["server_id", "album_id"])
data class LibraryAlbumExtrasEntity(
    @ColumnInfo(name = "server_id") val serverId: String,
    @ColumnInfo(name = "album_id") val albumId: String,
    @ColumnInfo(name = "info_json") val infoJson: String? = null,
    @ColumnInfo(name = "info_saved_at") val infoSavedAt: Long? = null,
)
