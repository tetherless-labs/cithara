package com.gesaracino.cithara.subsonic.models

import androidx.annotation.Keep
import com.google.gson.annotations.SerializedName

@Keep
class Indexes {
    // The specification's keys are singular: "shortcut", "index" and "child".
    @SerializedName("shortcut")
    var shortcuts: List<Artist>? = null
    @SerializedName("index")
    var indices: List<Index>? = null
    // The songs stored directly in the folder (LMS, Nextcloud Music in folder mode).
    @SerializedName("child")
    var children: List<Child>? = null
    var lastModified: Long = 0
    var ignoredArticles: String? = null
}