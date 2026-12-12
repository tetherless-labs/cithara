package com.gesaracino.cithara.library.plays

import android.util.Log
import com.gesaracino.cithara.library.LibraryFeatureFlags
import com.gesaracino.cithara.library.sync.SyncScheduler

/**
 * Requests the `play-outbox` work (SYNC-003): it sends the queued plays as soon as the network is
 * available, also after the process was killed. Does nothing while the kill switch
 * ([LibraryFeatureFlags.BACKGROUND_SYNC], [killSwitch]) is off, so no work is ever enqueued then.
 * Failures are logged: a play that was queued is never lost because WorkManager was not available.
 *
 * The scheduler is resolved when the request is made, never while this object is built (the graph
 * has lazy-init cycles).
 */
class PlayFlushWork(
    private val scheduler: () -> SyncScheduler,
    private val killSwitch: Boolean = LibraryFeatureFlags.BACKGROUND_SYNC,
) {
    fun request() {
        if (!killSwitch) return
        try {
            scheduler().requestPlayFlush()
            Log.i(TAG, "play flush work requested")
        } catch (e: Exception) {
            Log.e(TAG, "play flush work not enqueued: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "PlayFlushWork"
    }
}
