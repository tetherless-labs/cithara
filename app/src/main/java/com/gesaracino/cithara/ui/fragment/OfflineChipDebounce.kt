package com.gesaracino.cithara.ui.fragment

import android.os.Handler
import android.os.Looper
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.ui.offline.OfflineStatusText
import java.util.function.Consumer

/**
 * When the toolbar chip shows. It shows only after the status has been something other than
 * online (and other than a sign-in needed) for [delayMillis] without a break, so a short outage
 * does not make it flicker. Going back to online hides it at once. While it shows, a change of
 * cause or of kind (offline to server problem) updates it at once.
 *
 * Main thread only. [onChange] gets the status to show, or null to hide the chip.
 */
class OfflineChipDebounce(
    private val onChange: Consumer<ConnectionStatus?>,
    private val delayMillis: Long = DELAY_MILLIS,
    private val handler: Handler = Handler(Looper.getMainLooper()),
) {
    private var shown: ConnectionStatus? = null
    private var waiting: ConnectionStatus? = null

    private val reveal = Runnable {
        val status = waiting ?: return@Runnable
        waiting = null
        shown = status
        onChange.accept(status)
    }

    /** The status now, from the status LiveData. */
    fun onStatus(status: ConnectionStatus) {
        if (OfflineStatusText.chip(status) == null) {
            handler.removeCallbacks(reveal)
            waiting = null
            if (shown != null) {
                shown = null
                onChange.accept(null)
            }
        } else if (shown != null) {
            if (shown != status) {
                shown = status
                onChange.accept(status)
            }
        } else {
            val pending = waiting != null
            waiting = status
            if (!pending) handler.postDelayed(reveal, delayMillis)
        }
    }

    /** Drops a pending reveal and forgets what was shown. */
    fun cancel() {
        handler.removeCallbacks(reveal)
        waiting = null
        shown = null
    }

    companion object {
        const val DELAY_MILLIS = 1500L
    }
}
