package com.gesaracino.cithara.subsonic.models

import androidx.annotation.Keep
import com.google.gson.annotations.SerializedName

@Keep
class Shares {
    @SerializedName("share")
    var shares: List<Share>? = null
}