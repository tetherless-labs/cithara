package com.gesaracino.cithara.database.library.entity

import androidx.room.ColumnInfo
import androidx.room.Entity

/**
 * Freshness and failure bookkeeping of one synchronised resource of one server. `last_error`
 * stores a classified error code only, never a raw message or a URL.
 */
@Entity(tableName = "library_sync_state", primaryKeys = ["server_id", "resource", "scope"])
data class LibrarySyncStateEntity(
    @ColumnInfo(name = "server_id") val serverId: String,
    @ColumnInfo(name = "resource") val resource: String,           // SyncResource.name
    @ColumnInfo(name = "scope") val scope: String,                 // folder scope, albumId for ALBUM_DETAIL, artistId for ARTIST_DETAIL
    @ColumnInfo(name = "last_attempt_at") val lastAttemptAt: Long?,
    @ColumnInfo(name = "last_success_at") val lastSuccessAt: Long?,
    @ColumnInfo(name = "last_full_pass_at") val lastFullPassAt: Long?,
    @ColumnInfo(name = "last_error") val lastError: String?,       // RemoteError.code only
    @ColumnInfo(name = "generation", defaultValue = "0") val generation: Long,
    @ColumnInfo(name = "change_token") val changeToken: String?,   // e.g. getScanStatus.lastScan
)
