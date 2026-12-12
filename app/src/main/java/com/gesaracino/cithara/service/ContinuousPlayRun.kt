package com.gesaracino.cithara.service

import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer

/**
 * OUX-3.03: the "running" flag of continuous play (the songs added when the queue ends), with the two rules that keep it
 * from getting stuck or pointless.
 *
 * - It does not start offline (no server to ask), or while another run is going, or when the feature is not usable.
 *   A refused start leaves the flag as it was.
 * - Every end resets the flag: the run that added songs, the run that found none, and a request that failed (the
 *   reporting overloads post nothing then, so only their outcome says it ended). Before, a failed random fallback left
 *   the flag set until the process restarted, and continuous play never ran again.
 */
class ContinuousPlayRun(
    private val running: AtomicBoolean,
    private val isOffline: () -> Boolean,
    private val isUsable: () -> Boolean,
) {
    /** True when the run may start; the flag is then set. */
    fun tryStart(): Boolean {
        if (isOffline() || !isUsable()) return false
        return running.compareAndSet(false, true)
    }

    /** The run ended, whatever the way. */
    fun finish() {
        running.set(false)
    }

    /** An outcome callback of a reporting request: a failure ends the run. */
    fun onOutcome(): Consumer<Boolean> = Consumer { failed -> if (failed) finish() }
}
