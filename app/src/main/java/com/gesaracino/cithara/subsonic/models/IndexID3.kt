package com.gesaracino.cithara.subsonic.models

import androidx.annotation.Keep
import com.gesaracino.cithara.subsonic.utils.JsonMembers
import com.gesaracino.cithara.subsonic.utils.JsonMembersAware
import com.google.gson.annotations.SerializedName

@Keep
class IndexID3 : JsonMembersAware {
    @SerializedName("artist")
    var artists: List<ArtistID3>? = null
    var name: String? = null

    @Transient
    override var jsonMembers: JsonMembers? = null
}
