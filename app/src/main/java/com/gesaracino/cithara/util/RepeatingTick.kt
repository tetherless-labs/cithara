package com.gesaracino.cithara.util

import android.os.Handler
import android.os.Looper

/**
 * Calls [action] every [periodMs] milliseconds until [stop]. Starting it twice keeps one loop, and
 * [stop] removes the pending message, so nothing posted by it can outlive the screen that owns it
 * (the leak of #777). The [handler] is injectable so a test can drive it with a looper.
 */
class RepeatingTick(
    private val handler: Handler,
    private val periodMs: Long,
    private val action: Runnable,
) {
    constructor(periodMs: Long, action: Runnable) : this(Handler(Looper.getMainLooper()), periodMs, action)

    var isRunning: Boolean = false
        private set

    private val tick = object : Runnable {
        override fun run() {
            if (!isRunning) return
            action.run()
            // The action may have stopped the loop.
            if (isRunning) handler.postDelayed(this, periodMs)
        }
    }

    /** Starts the loop; the first call of the action comes after one period. Does nothing when it already runs. */
    fun start() {
        if (isRunning) return
        isRunning = true
        handler.postDelayed(tick, periodMs)
    }

    fun stop() {
        isRunning = false
        handler.removeCallbacks(tick)
    }
}
