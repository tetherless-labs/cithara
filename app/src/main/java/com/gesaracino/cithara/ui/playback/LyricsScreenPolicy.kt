package com.gesaracino.cithara.ui.playback

/**
 * What the lyrics screen costs while it is open: it keeps the display on and follows the song with
 * a 250 ms tick only while there is something to follow.
 */
object LyricsScreenPolicy {

    /** The display stays on while the lyrics are on screen and the song plays, or when the user chose "display always on". */
    @JvmStatic
    fun keepScreenOn(resumed: Boolean, playing: Boolean, displayAlwaysOn: Boolean): Boolean =
        displayAlwaysOn || (resumed && playing)

    /** The line is followed only while the lyrics are on screen, synced, and the song plays. */
    @JvmStatic
    fun shouldTick(resumed: Boolean, playing: Boolean, synced: Boolean): Boolean =
        resumed && playing && synced
}
