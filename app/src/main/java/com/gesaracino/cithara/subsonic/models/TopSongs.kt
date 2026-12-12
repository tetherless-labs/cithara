package com.gesaracino.cithara.subsonic.models

import androidx.annotation.Keep
import com.google.gson.annotations.SerializedName

@Keep
class TopSongs {
    @SerializedName("song")
    var songs: List<Child>? = null
}