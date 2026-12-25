package com.gesaracino.cithara.subsonic.models

import androidx.annotation.Keep
import com.gesaracino.cithara.subsonic.utils.JsonMembers
import com.gesaracino.cithara.subsonic.utils.JsonMembersAware
import com.google.gson.annotations.SerializedName

@Keep
class AlbumList2 : JsonMembersAware {
    @SerializedName("album")
    var albums: List<AlbumID3>? = null

    @Transient
    override var jsonMembers: JsonMembers? = null

    /**
     * The albums of this answer; empty for `{}` or `[]`, the server's way of saying there are none.
     * Null when the answer cannot be used to replace anything: the list sent as `null`, or albums
     * of which none has an id.
     */
    fun usableAlbums(): List<AlbumID3>? {
        if (sentAsNull("album")) return null
        val list = albums ?: return mutableListOf()
        // Gson can put a null into the list, whatever its Kotlin type says.
        return list.takeIf { it.isEmpty() || it.any { album: AlbumID3? -> album?.id != null } }
    }
}
