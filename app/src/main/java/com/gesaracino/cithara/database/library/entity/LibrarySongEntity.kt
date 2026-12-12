package com.gesaracino.cithara.database.library.entity

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Index

/**
 * Server-scoped cache of a song (`Child`). The primary key is `(server_id, id)`. There is no
 * foreign key to `library_album` or to the `server` table.
 */
@Entity(
    tableName = "library_song",
    primaryKeys = ["server_id", "id"],
    indices = [Index(value = ["server_id", "album_id"])]
)
data class LibrarySongEntity(   // mirrors the 36 persisted Child fields (same column names as Child.kt)
    @ColumnInfo(name = "server_id") val serverId: String,
    @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "parent_id") val parentId: String?,
    @ColumnInfo(name = "is_dir") val isDir: Boolean,
    @ColumnInfo(name = "title") val title: String?,
    @ColumnInfo(name = "album") val album: String?,
    @ColumnInfo(name = "artist") val artist: String?,
    @ColumnInfo(name = "track") val track: Int?,
    @ColumnInfo(name = "year") val year: Int?,
    @ColumnInfo(name = "genre") val genre: String?,
    @ColumnInfo(name = "cover_art_id") val coverArtId: String?,
    @ColumnInfo(name = "size") val size: Long?,
    @ColumnInfo(name = "content_type") val contentType: String?,
    @ColumnInfo(name = "suffix") val suffix: String?,
    @ColumnInfo(name = "transcoding_content_type") val transcodedContentType: String?,
    @ColumnInfo(name = "transcoded_suffix") val transcodedSuffix: String?,
    @ColumnInfo(name = "duration") val duration: Int?,
    @ColumnInfo(name = "bitrate") val bitrate: Int?,
    @ColumnInfo(name = "sampling_rate") val samplingRate: Int?,
    @ColumnInfo(name = "bit_depth") val bitDepth: Int?,
    @ColumnInfo(name = "path") val path: String?,
    @ColumnInfo(name = "is_video") val isVideo: Boolean,
    @ColumnInfo(name = "average_rating") val averageRating: Double?,
    @ColumnInfo(name = "play_count") val playCount: Long?,
    @ColumnInfo(name = "disc_number") val discNumber: Int?,
    @ColumnInfo(name = "created") val created: Long?,
    @ColumnInfo(name = "starred") val starred: Long?,
    @ColumnInfo(name = "album_id") val albumId: String?,
    @ColumnInfo(name = "artist_id") val artistId: String?,
    @ColumnInfo(name = "type") val type: String?,
    @ColumnInfo(name = "bookmark_position") val bookmarkPosition: Long?,
    @ColumnInfo(name = "original_width") val originalWidth: Int?,
    @ColumnInfo(name = "original_height") val originalHeight: Int?,
    @ColumnInfo(name = "album_artist") val albumArtist: String?,
    @Embedded(prefix = "rg_") val replayGain: LibraryReplayGain?,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)
