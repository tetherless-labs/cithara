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
) : Parcelable {
    override fun toString(): String = (songId ?: "null") + (albumId ?: "null") + (artistId ?: "null")
}