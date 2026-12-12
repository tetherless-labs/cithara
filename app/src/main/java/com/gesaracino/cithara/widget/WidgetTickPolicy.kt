package com.gesaracino.cithara.widget

/**
 * When the home screen widget's clock needs the service to wake up every second. Without a widget
 * nobody sees the time, and with the screen off nobody looks at it, so neither costs a tick.
 */
object WidgetTickPolicy {
    /** The per-second partial update: only while playing, with a widget placed and the screen on. */
    fun shouldTick(isPlaying: Boolean, hasWidgets: Boolean, screenInteractive: Boolean): Boolean =
        isPlaying && hasWidgets && screenInteractive

    /** The screen state only matters while a tick could run, so nothing listens for it otherwise. */
    fun shouldWatchScreen(isPlaying: Boolean, hasWidgets: Boolean): Boolean =
        isPlaying && hasWidgets
}
