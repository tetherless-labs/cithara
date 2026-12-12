package com.gesaracino.cithara.service

import android.os.SystemClock

/**
 * Decides when the "now playing" notice of a song goes to the server: the first time, and again
 * for the same song only after [REPEAT_AFTER_MS], so a pause of some time and a resume announce
 * it anew but a rebuffer (which reports "not playing" for a moment) does not repeat it.
 */
class NowPlayingGate(private val clock: () -> Long = SystemClock::elapsedRealtime) {

    private var lastMediaId: String? = null
    private var lastSentAt = 0L

    /** True when the notice for [mediaId] should be sent now; records the send. */
    fun shouldSend(mediaId: String): Boolean {
        val now = clock()
        if (mediaId == lastMediaId && now - lastSentAt < REPEAT_AFTER_MS) return false
        lastMediaId = mediaId
        lastSentAt = now
        return true
    }

    /** Forgets the last song, so the next one is sent. */
    fun reset() {
        lastMediaId = null
        lastSentAt = 0L
    }

    companion object {
        const val REPEAT_AFTER_MS = 30_000L
    }
}
