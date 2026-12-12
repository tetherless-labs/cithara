package com.gesaracino.cithara.ui.playback

/**
 * Decides when the mini player asks the server again for the song, album and artist of what plays.
 * A track change reports its metadata twice and every browser attach reports it again; asking
 * again for the same song is a waste, but a heart or rating changed from the notification or the
 * car (same id, new extras) must still arrive, and so must anything after a few minutes.
 */
object MetadataReload {

    /** The song, its album and artist, and the two values that change without a new id. */
    @JvmStatic
    fun signature(type: String?, id: String?, albumId: String?, artistId: String?, starred: Long, userRating: Int): String =
        "$type:$id:$albumId:$artistId:$starred:$userRating"

    /**
     * True when the three loads must run: [force], a different [signature] from the last load, or
     * the [cooldownDue] refresh. [previous] is null until something was loaded.
     */
    @JvmStatic
    fun shouldLoad(force: Boolean, previous: String?, signature: String, cooldownDue: Boolean): Boolean =
        force || previous != signature || cooldownDue
}
