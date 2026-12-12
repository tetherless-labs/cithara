package com.gesaracino.cithara.ui.dialog

import androidx.annotation.StringRes
import com.gesaracino.cithara.R

/**
 * What the radio directory search says inside its popup when the search did not answer. The
 * directory is on the internet, not on the music server, so the question is whether the device has
 * a network ([com.gesaracino.cithara.core.network.OfflineMode.isDeviceConnected]), not whether the
 * app is offline from the server.
 */
object RadioDirectoryError {
    @JvmStatic
    @StringRes
    fun textFor(deviceConnected: Boolean): Int =
        if (deviceConnected) R.string.radio_directory_failed else R.string.radio_directory_offline
}
