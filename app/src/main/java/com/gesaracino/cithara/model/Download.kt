package com.gesaracino.cithara.model

import androidx.annotation.Keep
import androidx.room.ColumnInfo
import androidx.room.Entity
import com.gesaracino.cithara.subsonic.models.Child
import kotlinx.parcelize.Parcelize

@Keep
@Parcelize
@Entity(tableName = "download", primaryKeys = ["server_id", "id"])
class Download(
    override val id: String,
    @ColumnInfo(name = "playlist_id")
    var playlistId: String? = null,
    @ColumnInfo(name = "playlist_name")
    var playlistName: String? = null,
    @ColumnInfo(name = "download_state", defaultValue = "1")
    var downloadState: Int = 0,
    @ColumnInfo(name = "download_uri", defaultValue = "")
    var downloadUri: String? = null,
    /** The server whose download this is; `''` for rows saved before the key had a server. */
    @ColumnInfo(name = "server_id", defaultValue = "''")
    var serverId: String = "",
) : Child(id) {
    constructor(child: Child, serverId: String) : this(child.id, serverId = serverId) {
        parentId = child.parentId
        isDir = child.isDir
        title = child.title
        album = child.album
        artist = child.artist
        track = child.track
        year = child.year
        genre = child.genre
        coverArtId = child.coverArtId
        size = child.size
        contentType = child.contentType
        suffix = child.suffix
        transcodedContentType = child.transcodedContentType
        transcodedSuffix = child.transcodedSuffix
        duration = child.duration
        bitrate = child.bitrate
        samplingRate = child.samplingRate
        bitDepth = child.bitDepth
        path = child.path
        isVideo = child.isVideo
        userRating = child.userRating
        averageRating = child.averageRating
        playCount = child.playCount
        discNumber = child.discNumber
        created = child.created
        starred = child.starred
        albumId = child.albumId
        artistId = child.artistId
        type = child.type
        bookmarkPosition = child.bookmarkPosition
        originalWidth = child.originalWidth
        originalHeight = child.originalHeight
        replayGain = child.replayGain
        albumArtist = child.albumArtist
    }
}

@Keep
data class DownloadStack(
    var id: String,
    var view: String?,
)