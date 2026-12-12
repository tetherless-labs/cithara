package com.gesaracino.cithara.util

import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The download texts say what is true of the connection status (NEW-06): "back online" only while the
 * phone has no network; the server when the phone has one and the server does not answer; the sign-in
 * when the server refuses it.
 */
class DownloadWaitTextTest {
    private val none = DownloadRequirements.Wait.NONE
    private val network = DownloadRequirements.Wait.NETWORK
    private val wifi = DownloadRequirements.Wait.WIFI

    @Test
    fun noNetworkWaitsForBeingBackOnline() {
        assertEquals(R.plurals.songs_download_queued_offline, DownloadWaitText.queued(network, offline = true, deviceConnected = false, signInNeeded = false))
    }

    @Test
    fun aNetworkWithTheServerAwayWaitsForTheServer() {
        assertEquals(R.plurals.songs_download_queued_server, DownloadWaitText.queued(network, offline = true, deviceConnected = true, signInNeeded = false))
    }

    @Test
    fun aRefusedSignInWaitsForTheSignIn() {
        assertEquals(R.plurals.songs_download_queued_sign_in, DownloadWaitText.queued(network, offline = false, deviceConnected = true, signInNeeded = true))
    }

    @Test
    fun noNetworkBeatsASignInThatWasNeededBefore() {
        assertEquals(R.plurals.songs_download_queued_offline, DownloadWaitText.queued(network, offline = true, deviceConnected = false, signInNeeded = true))
    }

    @Test
    fun wifiOnlyOnAMeteredNetworkWaitsForWifiAndARunnableDownloadIsStarted() {
        assertEquals(R.plurals.songs_download_queued_wifi, DownloadWaitText.queued(wifi, offline = false, deviceConnected = true, signInNeeded = false))
        assertEquals(R.plurals.songs_download_started, DownloadWaitText.queued(none, offline = false, deviceConnected = true, signInNeeded = false))
    }

    @Test
    fun aSyncThatCouldNotLoadItsSongsSaysWhyUnderTheSameStatus() {
        assertEquals(R.string.starred_sync_offline, DownloadWaitText.syncFailed(offline = true, deviceConnected = false, signInNeeded = false))
        assertEquals(R.string.starred_sync_server_away, DownloadWaitText.syncFailed(offline = true, deviceConnected = true, signInNeeded = false))
        assertEquals(R.string.starred_sync_sign_in, DownloadWaitText.syncFailed(offline = false, deviceConnected = true, signInNeeded = true))
        assertEquals(R.string.starred_sync_failed, DownloadWaitText.syncFailed(offline = false, deviceConnected = true, signInNeeded = false))
        assertEquals(R.string.starred_sync_server_away, StarredSyncOutcome.failureText(StarredSyncOutcome.FAILED, true, true, false))
        assertNull(StarredSyncOutcome.failureText(3, true, true, false))
    }

    /** The gate holds downloads back for the sign-in too, so the text above is true. */
    @Test
    fun theGateWaitsForTheNetworkWhileTheServerAsksForASignIn() {
        assertEquals(network, DownloadGate.waitFor(offline = false, signInNeeded = true, wifiOnly = false, metered = false))
        assertEquals(none, DownloadGate.waitFor(offline = false, signInNeeded = false, wifiOnly = false, metered = false))
        assertEquals(wifi, DownloadGate.waitFor(offline = false, signInNeeded = false, wifiOnly = true, metered = true))
        assertEquals(network, DownloadGate.waitFor(offline = true, signInNeeded = false, wifiOnly = true, metered = true))
    }
}
