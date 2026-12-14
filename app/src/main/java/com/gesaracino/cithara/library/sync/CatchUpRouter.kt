package com.gesaracino.cithara.library.sync

import android.util.Log
import androidx.work.NetworkType
import com.gesaracino.cithara.library.LibraryFeatureFlags
import com.gesaracino.cithara.library.remote.RemoteError

/**
 * Decides which job a retryable sync failure queues (D-3). It is the `onRetryableFailure` callback
 * of `SyncCoordinator`, which calls it once per completed job.
 *
 * - kill switch off: nothing
 * - a failed favorite flush (`FAVORITE_OUTBOX`): the favorite job, whatever the background refresh
 *   switch says, because the queued stars belong to the user and are sent on any connected network
 * - a failed play flush (`PLAY_OUTBOX`, SYNC-003): the play job, for the same reason
 * - a failed bookmark read (`BOOKMARKS`): nothing, because the catch-up job does not read bookmarks
 * - any other resource: a library catch-up, only for the active server and only while background
 *   refresh is on ([networkType] is not null)
 *
 * Everything is a function, resolved at call time, so building the router touches nothing (the
 * graph has lazy-init cycles).
 */
class CatchUpRouter(
    private val activeServerId: () -> String?,
    private val networkType: () -> NetworkType?,
    private val requestCatchUp: (serverId: String, networkType: NetworkType) -> Unit,
    private val requestFavoriteFlush: () -> Unit,
    private val requestPlayFlush: () -> Unit,
    private val killSwitch: Boolean = LibraryFeatureFlags.BACKGROUND_SYNC,
) {
    fun onRetryableFailure(key: SyncKey, @Suppress("UNUSED_PARAMETER") error: RemoteError) {
        if (!killSwitch) return
        if (key.resource == SyncResource.FAVORITE_OUTBOX) {
            Log.i(TAG, "favorite flush requested")
            requestFavoriteFlush()
            return
        }
        if (key.resource == SyncResource.PLAY_OUTBOX) {
            Log.i(TAG, "play flush requested")
            requestPlayFlush()
            return
        }
        // The catch-up job does not read bookmarks; they are read again on reconnect and when Home opens.
        if (key.resource == SyncResource.BOOKMARKS) return
        if (key.serverId != activeServerId()) return
        val type = networkType() ?: return
        Log.i(TAG, "catch-up requested: ${key.resource}")
        requestCatchUp(key.serverId, type)
    }

    private companion object {
        const val TAG = "CatchUpRouter"
    }
}
