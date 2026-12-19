package com.gesaracino.cithara.util

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.scheduler.Requirements

/**
 * What the network must be for a download to run. Media3's own network requirements are not used:
 * `NETWORK` and `NETWORK_UNMETERED` both need a validated network (`NET_CAPABILITY_VALIDATED`,
 * checked in `Requirements.getNotMetNetworkRequirements` of Media3 1.11.1), and a LAN-only Wi-Fi
 * (the server on the LAN, no internet) is never validated, so a download would wait there while
 * streaming works. WorkManager's `NetworkType.CONNECTED` and `UNMETERED` have the same condition
 * (OTH-07).
 *
 * So while downloads may run the manager has no requirement ([NONE]), and the app decides in
 * [waitFor], event-driven: see [DownloadGate] for the downloads of the app's own storage (held by the
 * network requirement alone when it can express the wait, so Media3's scheduler restarts the
 * service after a process death, else paused; see [holdFor]) and
 * [FolderDownloads] for the chosen folder (the worker checks and retries). A download that is
 * queued while it must wait waits (and says so); it starts by itself when the wait ends.
 */
@OptIn(UnstableApi::class)
object DownloadRequirements {
    /** What a download that cannot run yet waits for. */
    enum class Wait { NONE, NETWORK, WIFI }

    /** No requirement at all: the manager runs whatever the network, the app holds it back. */
    @JvmField
    val NONE: Requirements = Requirements(0)

    /** What to set on the manager: its [requirements] and whether it is [paused]. */
    data class Hold(val requirements: Requirements, val paused: Boolean)

    /**
     * How the manager holds a download for [wait], given whether the phone has a network
     * ([deviceConnected]) and "Download only on Wi-Fi" ([wifiOnly]). Pure.
     *
     * Media3 schedules the job that restarts the download service after a process death only while
     * it is waiting for a requirement, which it does only when not paused. So a wait the requirement
     * can express is held by the requirement alone, resumed:
     * - none: no requirement, running (a LAN-only Wi-Fi works);
     * - Wi-Fi only on a metered network: `NETWORK_UNMETERED`, resumed;
     * - no device network: `NETWORK` (`NETWORK_UNMETERED` with [wifiOnly]), resumed.
     * A wait it cannot express (the phone has a network but the server is unreachable or asks to
     * sign in: the requirement would be met) is a pause with no requirement; the reconnect or the
     * next app start resumes it.
     */
    @JvmStatic
    fun holdFor(wait: Wait, deviceConnected: Boolean, wifiOnly: Boolean): Hold = when {
        wait == Wait.NONE -> Hold(NONE, paused = false)
        wait == Wait.WIFI -> Hold(Requirements(Requirements.NETWORK_UNMETERED), paused = false)
        !deviceConnected -> Hold(Requirements(if (wifiOnly) Requirements.NETWORK_UNMETERED else Requirements.NETWORK), paused = false)
        else -> Hold(NONE, paused = true)
    }

    /**
     * What a download started now waits for: the network when [offline] (no device network, or the
     * server unreachable), Wi-Fi when [wifiOnly] is on and the network in use is [metered], nothing
     * otherwise. A network that is not validated is not a reason to wait. Pure.
     */
    @JvmStatic
    fun waitFor(offline: Boolean, wifiOnly: Boolean, metered: Boolean): Wait = when {
        offline -> Wait.NETWORK
        wifiOnly && metered -> Wait.WIFI
        else -> Wait.NONE
    }
}
