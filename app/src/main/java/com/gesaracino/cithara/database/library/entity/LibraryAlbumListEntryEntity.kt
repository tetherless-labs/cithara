package com.gesaracino.cithara.database.library.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

/**
 * One position of an album in a named, server-scoped list (for example the catalogue). Rows are
 * stamped with the `sync_generation` that wrote them, so a finished sync pass can delete the
 * entries of older generations.
 */
@Entity(
    tableName = "library_album_list_entry",
    primaryKeys = ["server_id", "list_key", "album_id"],
    indices = [
        Index(value = ["server_id", "list_key", "position"]),
        Index(value = ["server_id", "album_id"])
    ]
)
data class LibraryAlbumListEntryEntity(
    @ColumnInfo(name = "server_id") val serverId: String,
    @ColumnInfo(name = "list_key") val listKey: String,          // e.g. "catalogue|all", "catalogue|<folderId>"
    @ColumnInfo(name = "album_id") val albumId: String,
    @ColumnInfo(name = "position") val position: Int,
    @ColumnInfo(name = "sync_generation") val syncGeneration: Long,
)
