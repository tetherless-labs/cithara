package com.gesaracino.cithara.database.library.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

/**
 * One position of an artist in a named, server-scoped list (the artist index). Rows are stamped
 * with the `sync_generation` that wrote them, so a finished sync pass can delete the entries of
 * older generations.
 */
@Entity(
    tableName = "library_artist_list_entry",
    primaryKeys = ["server_id", "list_key", "artist_id"],
    indices = [
        Index(value = ["server_id", "list_key", "position"]),
        Index(value = ["server_id", "artist_id"])
    ]
)
data class LibraryArtistListEntryEntity(
    @ColumnInfo(name = "server_id") val serverId: String,
    @ColumnInfo(name = "list_key") val listKey: String,         // "artist_index|<scope>"
    @ColumnInfo(name = "artist_id") val artistId: String,
    @ColumnInfo(name = "position") val position: Int,
    @ColumnInfo(name = "sync_generation") val syncGeneration: Long,
)
