package com.gesaracino.cithara.model

import androidx.room.ColumnInfo
import androidx.room.Entity

/** A pinned playlist, kept per server: playlist ids repeat across servers. */
@Entity(tableName = "pinned_playlist", primaryKeys = ["server_id", "playlistId"])
data class PinnedPlaylist(
    @ColumnInfo(name = "server_id", defaultValue = "") val serverId: String,
    val playlistId: String,
)
