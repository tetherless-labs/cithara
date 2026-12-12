package com.gesaracino.cithara.service

/**
 * Whether the player should skip silence. The toggle only exists for podcasts, so music keeps its
 * intentional pauses even when the stored setting is on.
 */
object SkipSilenceGate {
    fun shouldSkip(settingOn: Boolean, currentItemIsPodcast: Boolean): Boolean =
        settingOn && currentItemIsPodcast
}
