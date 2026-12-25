package com.gesaracino.cithara.subsonic.models

import androidx.annotation.Keep
import com.gesaracino.cithara.subsonic.utils.JsonMembers
import com.gesaracino.cithara.subsonic.utils.JsonMembersAware
import com.google.gson.annotations.SerializedName

@Keep
class TopSongs : JsonMembersAware {
    @SerializedName("song")
    var songs: List<Child>? = null

    @Transient
    override var jsonMembers: JsonMembers? = null
}
