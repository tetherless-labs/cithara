package com.gesaracino.cithara.subsonic.models

import androidx.annotation.Keep
import com.google.gson.annotations.SerializedName

@Keep
class NewestPodcasts {
    @SerializedName("episode")
    var episodes: List<PodcastEpisode>? = null
}