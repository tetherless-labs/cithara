package com.gesaracino.cithara.ui.server

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalNetworkPermissionTest {
    private val local = "http://192.168.1.10:4533"
    private val public = "https://music.example.com"

    private fun needs(
        sdk: Int = 37,
        granted: Boolean = false,
        vararg addresses: String?,
    ) = LocalNetworkPermission.needsRequest(sdk, granted, addresses.toList())

    @Test
    fun neededForAnAddressOnTheLocalNetworkOnAndroid17AndLater() {
        assertTrue(needs(37, false, local))
        assertTrue(needs(38, false, local))
        assertTrue(needs(37, false, "http://navidrome.local"))
        assertTrue(needs(37, false, "http://nas"))
    }

    @Test
    fun neverBeforeAndroid17() {
        assertFalse(needs(36, false, local))
        assertFalse(needs(24, false, local))
    }

    @Test
    fun neverWhenGranted() {
        assertFalse(needs(37, true, local))
        assertFalse(needs(38, true, local))
    }

    @Test
    fun neverForPublicAndLoopbackAddresses() {
        assertFalse(needs(37, false, public))
        assertFalse(needs(37, false, "http://localhost:4533"))
        assertFalse(needs(37, false, "http://127.0.0.1:4533"))
        assertFalse(needs(37, false, "http://100.64.0.1"))
    }

    @Test
    fun nullEmptyAndInvalidAddressesAreIgnored() {
        assertFalse(needs(37, false, null))
        assertFalse(needs(37, false, null, null))
        assertFalse(needs(37, false, ""))
        assertFalse(needs(37, false, "not an address"))
        assertTrue(needs(37, false, null, local))
        assertFalse(needs(37, false, public, null))
        assertFalse(LocalNetworkPermission.needsRequest(37, false, emptyList()))
    }
}
