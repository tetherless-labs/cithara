package com.gesaracino.cithara.model

import androidx.annotation.Keep
import androidx.room.ColumnInfo
import androidx.room.Entity
import kotlin.jvm.JvmOverloads

@Keep
@Entity(tableName = "lyrics_cache", primaryKeys = ["server_id", "song_id"])
data class LyricsCache @JvmOverloads constructor(
    @ColumnInfo(name = "server_id", defaultValue = "''")
    var serverId: String,
    @ColumnInfo(name = "song_id")
    var songId: String,
    @ColumnInfo(name = "artist")
    var artist: String? = null,
    @ColumnInfo(name = "title")
    var title: String? = null,
    @ColumnInfo(name = "lyrics")
    var lyrics: String? = null,
    @ColumnInfo(name = "structured_lyrics")
    var structuredLyrics: String? = null,
    @ColumnInfo(name = "updated_at")
    var updatedAt: Long = System.currentTimeMillis()
)