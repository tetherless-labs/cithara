package com.gesaracino.cithara.service

import android.os.Handler
import android.os.Looper

/**
 * One pending "save the play queue to the server", debounced: every [schedule] replaces the one
 * before it, so a burst of triggers (a stream that rebuffers, a quick pause and play, several skips)
 * sends one save, once the triggers have been quiet for the delay of the last one. Ampache replaces
 * the list of a save that comes within 2 s of the previous one but keeps no `current` song, so a
 * burst used to leave the saved queue without its current song (FU-84).
 *
 * The position is read by [save] when the save is sent, not when it was scheduled. [flush] sends a
 * pending save at once and is what a stopping service calls, so a pause followed by closing the app
 * still saves the queue.
 *
 * All calls are made on the thread of [handler] (the main thread in the service).
 *
 * @param canSave the gates (syncing on, something played since the restore, the service alive),
 *   asked when a save is scheduled and again when it is about to be sent.
 * @param save sends the save of the current state.
 * @param afterTimerSave runs after a save sent by the timer (not by [flush]); the service uses it to
 *   schedule the periodic save while playing.
 */
class QueueSaveScheduler(
    private val handler: Handler = Handler(Looper.getMainLooper()),
    private val canSave: () -> Boolean,
    private val save: () -> Unit,
    private val afterTimerSave: () -> Unit = {},
) {
    /** True while a save is waiting for its delay. */
    var isPending: Boolean = false
        private set

    private val timer = Runnable {
        isPending = false
        if (!canSave()) return@Runnable
        save()
        afterTimerSave()
    }

    /** Sends a save [delayMs] from now, replacing the pending one. Nothing is scheduled when [canSave] says no. */
    fun schedule(delayMs: Long) {
        cancel()
        if (!canSave()) return
        isPending = true
        handler.postDelayed(timer, delayMs)
    }

    /** Sends the pending save now, if there is one and it is still allowed. */
    fun flush() {
        if (!isPending) return
        cancel()
        if (canSave()) save()
    }

    /** Drops the pending save. */
    fun cancel() {
        isPending = false
        handler.removeCallbacks(timer)
    }
}
