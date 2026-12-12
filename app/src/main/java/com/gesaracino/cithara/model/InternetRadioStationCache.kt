package com.gesaracino.cithara.model

import androidx.annotation.Keep
import androidx.room.ColumnInfo
import androidx.room.Entity
import com.gesaracino.cithara.subsonic.models.InternetRadioStation

@Keep
@Entity(tableName = "internet_radio_station_cache", primaryKeys = ["server_id", "id"])
class InternetRadioStationCache(
    @ColumnInfo(name = "id")
    var id: String = "",
    @ColumnInfo(name = "name")
    var name: String? = null,
    @ColumnInfo(name = "stream_url")
    var streamUrl: String? = null,
    @ColumnInfo(name = "home_page_url")
    var homePageUrl: String? = null,
    @ColumnInfo(name = "source", defaultValue = "subsonic")
    var source: String = SOURCE_SUBSONIC,
    @ColumnInfo(name = "cover_art_url")
    var coverArtUrl: String? = null,
    /**
     * The server this row was cached from (part of the key, with [id]). `''` is the partition of the rows
     * written before v30 and of the callers that do not name a server yet; no real server has that id.
     */
    @ColumnInfo(name = "server_id", defaultValue = "")
    var serverId: String = "",
) {
    constructor(station: InternetRadioStation) : this(
        id = station.id ?: "",
        name = station.name,
        streamUrl = station.streamUrl,
        homePageUrl = station.homePageUrl,
        source = station.source ?: SOURCE_SUBSONIC,
        coverArtUrl = station.coverArt,
    )

    fun toInternetRadioStation(): InternetRadioStation {
        return InternetRadioStation(
            id = id,
            name = name,
            streamUrl = streamUrl,
            homePageUrl = homePageUrl,
            coverArt = coverArtUrl,
            source = source,
        )
    }

    companion object {
        const val SOURCE_SUBSONIC = "subsonic"
        const val SOURCE_LOCAL = "local"
    }
}
