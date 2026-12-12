package com.gesaracino.cithara.service

/**
 * When the resume point (and the server bookmark) is saved during playback: about one second after
 * playback starts, unless a periodic save happened less than [INTERVAL_MS] ago (then the rest of
 * that interval), and every [INTERVAL_MS] while it keeps playing.
 */
object ResumeSaveSchedule {
    const val MIN_FIRST_DELAY_MS = 1_000L
    const val INTERVAL_MS = 15_000L

    /** [lastSaveAt] is 0 when nothing was saved yet, which saves after [MIN_FIRST_DELAY_MS]. */
    fun firstDelayMs(now: Long, lastSaveAt: Long): Long {
        if (lastSaveAt <= 0L) return MIN_FIRST_DELAY_MS
        return (INTERVAL_MS - (now - lastSaveAt)).coerceIn(MIN_FIRST_DELAY_MS, INTERVAL_MS)
    }
}
