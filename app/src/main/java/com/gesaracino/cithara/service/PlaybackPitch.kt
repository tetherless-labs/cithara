package com.gesaracino.cithara.service

/**
 * The pitch that goes with a playback speed. Media3 keeps the original pitch at 1.0, so the
 * switch ("Change pitch with speed") off means 1.0, and on means the manual pitch or the speed.
 */
object PlaybackPitch {
    fun forSpeed(speed: Float, followsSpeed: Boolean, manualEnabled: Boolean, manualPitch: Float): Float =
        when {
            !followsSpeed -> 1.0f
            manualEnabled -> manualPitch
            else -> speed
        }
}
