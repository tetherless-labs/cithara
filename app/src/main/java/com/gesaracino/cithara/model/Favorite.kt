package com.gesaracino.cithara.model

import android.os.Parcelable
import androidx.annotation.Keep
import androidx.annotation.Nullable
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import kotlinx.parcelize.Parcelize

@Keep
@Parcelize
@Entity(tableName = "favorite")
data class Favorite @JvmOverloads constructor(
    @PrimaryKey
    @ColumnInfo(name = "timestamp")
    var timestamp: Long,

    @ColumnInfo(name = "songId")
    val songId: String?,

    @ColumnInfo(name = "albumId")
    val albumId: String?,

    @ColumnInfo(name = "artistId")
    val artistId: String?,

    @ColumnInfo(name = "toStar")
    val toStar: Boolean,

    /**
     * The server this queued change was made on. Rows written before v27 have no server; their
     * origin is unknown, so they remain unresolved and are not sent or projected automatically.
     */
    @ColumnInfo(name = "server_id")
    val serverId: String? = null,

    /**
     * Why the server definitively refused this like or unlike (the classified answer, e.g. `SUBSONIC_50`), or null while it
     * is still to be sent (v37). A refused row is kept, never resent by itself, shown as "Not accepted" and
     * skipped by every overlay that re-applies queued likes. Rows that existed before v37 migrate with null.
     */
    @ColumnInfo(name = "refusal_code")
    val refusalCode: String? = null,
) : Parcelable {
    override fun toString(): String = (songId ?: "null") + (albumId ?: "null") + (artistId ?: "null")
}