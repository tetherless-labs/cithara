package com.gesaracino.cithara.subsonic.models

import androidx.annotation.Keep
import com.google.gson.annotations.JsonAdapter
import com.google.gson.annotations.SerializedName
import java.util.*

// Lenient read: [] and {} are "no queue", position may be a string (see PlayQueueDeserializer).
@Keep
@JsonAdapter(PlayQueueDeserializer::class)
class PlayQueue {
    @SerializedName("entry")
    var entries: List<Child>? = null
    var current: String? = null
    var position: Long? = null
    var username: String? = null
    var changed: Date? = null
    var changedBy: String? = null
}