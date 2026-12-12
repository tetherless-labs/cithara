package com.gesaracino.cithara.database.library.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * Server-scoped cache of an artist (`ArtistID3`). The primary key is `(server_id, id)`, so the same
 * artist id on two servers never collides. There is no foreign key to the `server` table.
 *
 * Artist-detail freshness is not stored here: it lives in a `library_sync_state` row with
 * `resource = 'ARTIST_DETAIL'` and `scope = <artistId>`.
 */
@Entity(tableName = "library_artist", primaryKeys = ["server_id", "id"])
data class LibraryArtistEntity(
    @ColumnInfo(name = "server_id") val serverId: String,
    @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "name") val name: String?,
    @ColumnInfo(name = "cover_art_id") val coverArtId: String?,
    @ColumnInfo(name = "album_count", defaultValue = "0") val albumCount: Int,
    @ColumnInfo(name = "starred") val starred: Long?,          // epoch millis
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)
