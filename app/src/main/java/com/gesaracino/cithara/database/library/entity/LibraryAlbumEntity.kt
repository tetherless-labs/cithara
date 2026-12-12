package com.gesaracino.cithara.database.library.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index

/**
 * Server-scoped cache of an album (`AlbumID3`). The primary key is `(server_id, id)`, so the same
 * album id on two servers never collides. There is no foreign key to the `server` table.
 *
 * Album-detail freshness is not stored here: it lives in a `library_sync_state` row with
 * `resource = 'ALBUM_DETAIL'` and `scope = <albumId>`.
 */
@Entity(
    tableName = "library_album",
    primaryKeys = ["server_id", "id"],
    indices = [Index(value = ["server_id", "artist_id"])]
)
data class LibraryAlbumEntity(
    @ColumnInfo(name = "server_id") val serverId: String,
    @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "name") val name: String?,
    @ColumnInfo(name = "sort_name") val sortName: String?,
    @ColumnInfo(name = "artist") val artist: String?,
    @ColumnInfo(name = "artist_id") val artistId: String?,
    @ColumnInfo(name = "display_artist") val displayArtist: String?,
    @ColumnInfo(name = "cover_art_id") val coverArtId: String?,
    @ColumnInfo(name = "song_count") val songCount: Int?,
    @ColumnInfo(name = "duration") val duration: Int?,
    @ColumnInfo(name = "play_count") val playCount: Long?,
    @ColumnInfo(name = "year", defaultValue = "0") val year: Int,
    @ColumnInfo(name = "genre") val genre: String?,
    @ColumnInfo(name = "created") val created: Long?,        // epoch millis
    @ColumnInfo(name = "starred") val starred: Long?,        // epoch millis
    @ColumnInfo(name = "played") val played: Long?,          // epoch millis
    @ColumnInfo(name = "music_brainz_id") val musicBrainzId: String?,
    @ColumnInfo(name = "is_compilation") val isCompilation: Boolean?,
    @ColumnInfo(name = "extras_json") val extrasJson: String?,  // nested AlbumID3 lists (Phase 3 mapper)
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)
