package com.gesaracino.cithara.subsonic.models

import androidx.annotation.Keep
import com.gesaracino.cithara.subsonic.utils.JsonMembers
import com.gesaracino.cithara.subsonic.utils.JsonMembersAware
import com.google.gson.annotations.SerializedName

@Keep
class Starred2 : JsonMembersAware {
    @SerializedName("artist")
    var artists: List<ArtistID3>? = null
    @SerializedName("album")
    var albums: List<AlbumID3>? = null
    @SerializedName("song")
    var songs: List<Child>? = null

    @Transient
    override var jsonMembers: JsonMembers? = null
}
