package com.gesaracino.cithara.util

import androidx.annotation.StringRes
import com.gesaracino.cithara.R

/**
 * What a starred sync the user started says and does with its Home row, for how it ended:
 * [FAILED] when the songs could not be loaded, else the number of songs queued.
 */
object StarredSyncOutcome {
    /** The songs could not be loaded: nothing was queued. */
    const val FAILED = -1

    /** The one message when the songs could not be loaded, or null when they were (nothing more to say here). */
    @JvmStatic
    @StringRes
    fun failureText(queued: Int, offline: Boolean): Int? = when {
        queued != FAILED -> null
        offline -> R.string.starred_sync_offline
        else -> R.string.starred_sync_failed
    }

    /**
     * [failureText] under the connection status the sync failed in: no network says "back online",
     * a network with the server away says the server, a refused sign-in says that ([DownloadWaitText.syncFailed]).
     */
    @JvmStatic
    @StringRes
    fun failureText(queued: Int, offline: Boolean, deviceConnected: Boolean, signInNeeded: Boolean): Int? =
        if (queued != FAILED) null else DownloadWaitText.syncFailed(offline, deviceConnected, signInNeeded)

    /** The Home row is put away only when songs were queued; when nothing could be loaded it stays. */
    @JvmStatic
    fun putRowAway(queued: Int): Boolean = queued > 0
}
