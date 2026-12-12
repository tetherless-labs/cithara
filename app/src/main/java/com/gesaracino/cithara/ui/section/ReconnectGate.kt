package com.gesaracino.cithara.ui.section

/**
 * Detects the moment the app leaves offline mode, so a screen can reload the sections that failed
 * while it was offline. It watches the reconnect count of `OfflineMode` (`reconnects`), never the
 * offline value: a value keeps only the latest state, so an offline period that ends before the
 * view observes it would be lost (P7-D3); a rise of the count cannot be. Main thread only; keep
 * one per view model, not per view, with the count read when the view model is created, so a
 * reconnect is also seen by a view created after it happened, and once.
 *
 * @param seen the count when the view model was created (`OfflineMode.currentReconnects()`)
 */
class ReconnectGate(private var seen: Long) {
    /** Feed every count; true once for each rise of it (rises that arrive together count once). */
    fun backOnline(reconnects: Long): Boolean {
        val reconnected = reconnects > seen
        seen = reconnects
        return reconnected
    }
}
