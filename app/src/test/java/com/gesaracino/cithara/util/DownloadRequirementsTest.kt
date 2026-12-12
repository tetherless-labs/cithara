package com.gesaracino.cithara.util

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Media3 has no network requirement of its own for a download (OTH-07: its `NETWORK` and
 * `NETWORK_UNMETERED` both need a validated network, which a LAN-only Wi-Fi never has); the app
 * decides what a download waits for.
 */
class DownloadRequirementsTest {
    @Test
    fun theManagerHasNoRequirementWhateverTheSetting() {
        assertEquals(0, DownloadRequirements.NONE.requirements)
    }

    @Test
    fun theHoldTable() {
        // Media3 normalises the flags (unmetered implies network), so compare built values.
        fun of(flags: Int) = androidx.media3.exoplayer.scheduler.Requirements(flags).requirements
        val network = of(androidx.media3.exoplayer.scheduler.Requirements.NETWORK)
        val unmetered = of(androidx.media3.exoplayer.scheduler.Requirements.NETWORK_UNMETERED)
        val w = object {
            val NONE = DownloadRequirements.Wait.NONE
            val WIFI = DownloadRequirements.Wait.WIFI
            val NETWORK = DownloadRequirements.Wait.NETWORK
        }
        fun hold(wait: DownloadRequirements.Wait, connected: Boolean, wifiOnly: Boolean) =
            DownloadRequirements.holdFor(wait, connected, wifiOnly).let { it.requirements.requirements to it.paused }

        // Nothing to wait for: no requirement, running (a LAN-only Wi-Fi works).
        assertEquals(0 to false, hold(w.NONE, connected = true, wifiOnly = false))
        assertEquals(0 to false, hold(w.NONE, connected = true, wifiOnly = true))
        // Wi-Fi only on a metered network: unmetered requirement, resumed (Media3 schedules the restart job).
        assertEquals(unmetered to false, hold(w.WIFI, connected = true, wifiOnly = true))
        // No device network: network requirement (unmetered with Wi-Fi only), resumed.
        assertEquals(network to false, hold(w.NETWORK, connected = false, wifiOnly = false))
        assertEquals(unmetered to false, hold(w.NETWORK, connected = false, wifiOnly = true))
        // A network, but the server is away or asks to sign in: the requirement would be met, so a pause.
        assertEquals(0 to true, hold(w.NETWORK, connected = true, wifiOnly = false))
        assertEquals(0 to true, hold(w.NETWORK, connected = true, wifiOnly = true))
    }

    @Test
    fun theTextFollowsWhatTheDownloadWaitsFor() {
        assertEquals(DownloadRequirements.Wait.NETWORK, DownloadRequirements.waitFor(offline = true, wifiOnly = false, metered = false))
        assertEquals(DownloadRequirements.Wait.NETWORK, DownloadRequirements.waitFor(offline = true, wifiOnly = true, metered = true))
        assertEquals(DownloadRequirements.Wait.WIFI, DownloadRequirements.waitFor(offline = false, wifiOnly = true, metered = true))
        assertEquals(DownloadRequirements.Wait.NONE, DownloadRequirements.waitFor(offline = false, wifiOnly = true, metered = false))
        assertEquals(DownloadRequirements.Wait.NONE, DownloadRequirements.waitFor(offline = false, wifiOnly = false, metered = true))
    }

    /**
     * The decision of the Wi-Fi-only enforcement (wifiOnly x metered x offline -> run / wait for the
     * network / wait for Wi-Fi), all eight cases. Online on a LAN-only Wi-Fi is "not offline" and
     * not metered: it runs, which is what OTH-07 asks.
     */
    @Test
    fun theWifiOnlyEnforcementDecidesForEveryCase() {
        val none = DownloadRequirements.Wait.NONE
        val network = DownloadRequirements.Wait.NETWORK
        val wifi = DownloadRequirements.Wait.WIFI
        val expected = listOf(
            // offline, wifiOnly, metered -> wait
            Triple(false, false, false) to none,
            Triple(false, false, true) to none,
            Triple(false, true, false) to none,
            Triple(false, true, true) to wifi,
            Triple(true, false, false) to network,
            Triple(true, false, true) to network,
            Triple(true, true, false) to network,
            Triple(true, true, true) to network,
        )
        for ((case, wait) in expected) {
            assertEquals("offline=${case.first} wifiOnly=${case.second} metered=${case.third}", wait,
                DownloadRequirements.waitFor(case.first, case.second, case.third))
        }
    }
}
