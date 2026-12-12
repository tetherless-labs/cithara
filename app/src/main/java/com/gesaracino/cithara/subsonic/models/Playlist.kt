package com.gesaracino.cithara.subsonic.models

import android.os.Parcelable
import androidx.annotation.Keep
import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Ignore
import com.google.gson.annotations.SerializedName
import kotlinx.parcelize.Parcelize
import java.util.Date

@Keep
@Parcelize
@Entity(tableName = "playlist", primaryKeys = ["server_id", "id"])
open class Playlist(
    @ColumnInfo(name = "id")
    open var id: String,
    @ColumnInfo(name = "name")
    var name: String? = null,
    @ColumnInfo(name = "duration")
    var duration: Long = 0,
    @SerializedName("coverArt")
    @ColumnInfo(name = "coverArt")
    var coverArtId: String? = null,
) : Parcelable {
    var comment: String? = null
    var owner: String? = null
    @SerializedName("public")
    var isUniversal: Boolean? = null

    /**
     * OpenSubsonic `readonly` (playlists extension): true when the playlist cannot be changed by the user,
     * for example a smart playlist. Null when the server does not send it (and for every row cached before
     * v30), which callers must treat as "not known", not as false.
     */
    @SerializedName("readonly")
    @ColumnInfo(name = "readonly")
    var readonly: Boolean? = null
    @ColumnInfo(name = "songCount", defaultValue = "0")
    var songCount: Int = 0
    @ColumnInfo(name = "created")
    var created: Date? = null
    @ColumnInfo(name = "changed")
    var changed: Date? = null
    @ColumnInfo(name = "lastPlayed", defaultValue = "0")
    var lastPlayed: Long = 0
    @ColumnInfo(name = "allowedUsers")
    var allowedUsers: List<String>? = null

    /**
     * Room-only: the server this cached row belongs to. Gson never sets it (it bypasses
     * constructors, so it stays null for every playlist parsed from a response), and it does not
     * travel in a `Parcelable` either. Writers must assign it, which is what the `*For` wrappers of
     * `PlaylistDao` do (D-9).
     */
    @ColumnInfo(name = "server_id", defaultValue = "")
    var serverId: String = ""
    @Ignore
    constructor(
        id: String,
        name: String?,
        comment: String?,
        owner: String?,
        isUniversal: Boolean?,
        songCount: Int,
        duration: Long,
        created: Date?,
        changed: Date?,
        coverArtId: String?,
        allowedUsers: List<String>?,
    ) : this(id, name, duration, coverArtId) {
        this.comment = comment
        this.owner = owner
        this.isUniversal = isUniversal
        this.songCount = songCount
        this.created = created
        this.changed = changed
        this.lastPlayed = 0
        this.allowedUsers = allowedUsers
    }
}