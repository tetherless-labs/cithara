package com.gesaracino.cithara.util

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import com.gesaracino.cithara.R

/**
 * What a download the user started says, for what it waits for (NEW-06, OTH-07): the text must be
 * true of the connection status. "When you're back online" is only right while the phone has no
 * network; with a network and a server that does not answer it is the server that is awaited, and
 * with a server that refuses the sign-in it is the sign-in. Pure.
 */
object DownloadWaitText {
    /**
     * The text for songs handed to a back-end, from [DownloadGate.waitFor]'s answer and the facts
     * behind it: [offline] (no device network or the server unreachable), [deviceConnected] (the
     * phone has a network: with [offline] it is the server that is away) and [signInNeeded].
     */
    @JvmStatic
    @PluralsRes
    fun queued(wait: DownloadRequirements.Wait, offline: Boolean, deviceConnected: Boolean, signInNeeded: Boolean): Int = when (wait) {
        DownloadRequirements.Wait.WIFI -> R.plurals.songs_download_queued_wifi
        DownloadRequirements.Wait.NETWORK -> when {
            offline && deviceConnected -> R.plurals.songs_download_queued_server
            offline -> R.plurals.songs_download_queued_offline
            signInNeeded -> R.plurals.songs_download_queued_sign_in
            else -> R.plurals.songs_download_queued_offline
        }
        DownloadRequirements.Wait.NONE -> R.plurals.songs_download_started
    }

    /**
     * What a starred sync that could not load its songs says (OUX-2.10): the connection status it
     * failed under, not always "back online"; the generic failure text when the connection is fine.
     */
    @JvmStatic
    @StringRes
    fun syncFailed(offline: Boolean, deviceConnected: Boolean, signInNeeded: Boolean): Int = when {
        offline && deviceConnected -> R.string.starred_sync_server_away
        offline -> R.string.starred_sync_offline
        signInNeeded -> R.string.starred_sync_sign_in
        else -> R.string.starred_sync_failed
    }
}
