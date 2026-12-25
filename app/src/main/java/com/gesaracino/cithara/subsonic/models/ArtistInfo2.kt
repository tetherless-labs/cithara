package com.gesaracino.cithara.subsonic.models

import androidx.annotation.Keep
import com.gesaracino.cithara.subsonic.utils.JsonMembers
import com.gesaracino.cithara.subsonic.utils.JsonMembersAware
import com.google.gson.annotations.SerializedName
import java.util.*

@Keep
class ArtistInfo2 : ArtistInfoBase(), JsonMembersAware {
    @SerializedName("similarArtist")
    var similarArtists: List<SimilarArtistID3>? = emptyList()

    @Transient
    override var jsonMembers: JsonMembers? = null
}