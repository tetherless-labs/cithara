package com.gesaracino.cithara.util

import java.lang.ref.WeakReference

/**
 * Remembers that the lyrics of a song were asked of the server by one screen owner, so the observers
 * that fire again for the same song (the queued song, then the server's answer, then every
 * re-observe) do not ask again. The owner is held weakly: the view model outlives the activity.
 * A new owner (a rotated activity) asks again, and [forget] (the lyrics were cleared) makes the
 * next call ask again as well.
 */
class LyricsRequestMark {
    private var songId: String? = null
    private var owner: WeakReference<Any>? = null

    /** True when [songId] was requested by this very [owner] and nothing was cleared since. */
    fun isRequested(songId: String?, owner: Any?): Boolean =
        songId != null && owner != null && songId == this.songId && this.owner?.get() === owner

    fun mark(songId: String, owner: Any) {
        this.songId = songId
        this.owner = WeakReference(owner)
    }

    fun forget() {
        songId = null
        owner = null
    }
}
