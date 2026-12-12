package com.gesaracino.cithara.ui.server

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalNetworkHintTest {
    private val local = "http://192.168.1.10:4533"

    private fun show(
        status: ServerStatus = ServerStatus.Unreachable(),
        sdk: Int = 37,
        granted: Boolean = false,
        address: String = local,
    ) = LocalNetworkHint.shouldShow(status, sdk, granted, address)

    @Test
    fun shownWhenALocalServerIsUnreachableAndThePermissionIsMissing() {
        assertTrue(show())
        assertTrue(show(sdk = 38))
        assertTrue(show(address = "http://10.0.2.2:4533"))
        assertTrue(show(address = "http://navidrome.local"))
    }

    @Test
    fun notShownWithThePermissionGranted() {
        assertFalse(show(granted = true))
    }

    @Test
    fun notShownBeforeAndroid17() {
        assertFalse(show(sdk = 36))
        assertFalse(show(sdk = 24))
    }

    @Test
    fun notShownForAnAddressOutsideTheLocalNetwork() {
        assertFalse(show(address = "https://music.example.com"))
        assertFalse(show(address = "http://127.0.0.1:4533"))
        assertFalse(show(address = "http://100.64.0.1"))
        assertFalse(show(address = "not an address"))
    }

    @Test
    fun notShownForAnyOtherStatus() {
        assertFalse(show(status = ServerStatus.Online(null)))
        assertFalse(show(status = ServerStatus.WrongCredentials()))
        assertFalse(show(status = ServerStatus.Failed("boom")))
        assertFalse(show(status = ServerStatus.Checking))
    }
}
