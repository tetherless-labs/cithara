package com.gesaracino.cithara.ui.dialog

import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * OUX-2.03: the text the radio directory popup shows when a search did not answer. The dialog
 * itself needs the application's view binding, theme and fragment manager, so this tests the
 * decision it makes (device network, not the music server's state) and the texts, not a hosted dialog.
 */
class RadioDirectoryErrorTest {
    @Test
    fun noNetworkSaysTheDirectoryNeedsTheInternet() {
        assertEquals(R.string.radio_directory_offline, RadioDirectoryError.textFor(deviceConnected = false))
    }

    @Test
    fun aConnectedDeviceWhoseSearchFailedSaysItCouldNotSearch() {
        assertEquals(R.string.radio_directory_failed, RadioDirectoryError.textFor(deviceConnected = true))
    }
}
