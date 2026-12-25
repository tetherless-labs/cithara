package com.gesaracino.cithara.subsonic.models

import android.os.Parcelable
import androidx.annotation.Keep
import com.gesaracino.cithara.subsonic.utils.JsonMembers
import com.gesaracino.cithara.subsonic.utils.JsonMembersAware
import com.google.gson.annotations.SerializedName
import kotlinx.parcelize.IgnoredOnParcel
import kotlinx.parcelize.Parcelize

@Keep
@Parcelize
class AlbumWithSongsID3(
    @SerializedName("song")
    var songs: List<Child>? = null,
) : AlbumID3(), Parcelable, JsonMembersAware {
    @IgnoredOnParcel
    @Transient
    override var jsonMembers: JsonMembers? = null
}