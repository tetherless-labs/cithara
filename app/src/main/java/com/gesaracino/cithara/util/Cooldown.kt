package com.gesaracino.cithara.util

import android.os.SystemClock

/**
 * A minimum time between two runs of something that asks the server (a refresh that nothing
 * changed). [isDue] is true until the first [mark] and again once [periodMs] have passed since the
 * last one. The [clock] is injectable so a test needs no real time.
 */
class Cooldown @JvmOverloads constructor(
    private val periodMs: Long,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) {
    private var lastMark: Long = 0L
    private var marked = false

    fun isDue(): Boolean = !marked || clock() - lastMark >= periodMs

    /** Starts a new period now. */
    fun mark() {
        lastMark = clock()
        marked = true
    }

    /** Forgets the last mark, so the next [isDue] is true. */
    fun reset() {
        marked = false
    }

    /** True, and starts a new period, when it is due; false otherwise. */
    fun tryAcquire(): Boolean {
        if (!isDue()) return false
        mark()
        return true
    }
}
