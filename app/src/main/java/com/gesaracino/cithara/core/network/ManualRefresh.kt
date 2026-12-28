package com.gesaracino.cithara.core.network

/**
 * The step before every user-forced refresh (a pull): says whether it may ask the server. It asks
 * one thing, whether the device has a network (ADR-006 006-2, ADR-005 005-1). A LAN or a VPN without internet
 * counts as a network. There is no probe and no wait, and a server marked unreachable does not
 * hold a pull back: the pull's own requests are the attempt. What the refresh then asks says who
 * it is for (`RefreshOrigin.USER`), so no later gate stops it either.
 *
 * The check before a play request is another thing: [PlayServerCheck].
 */
class ManualRefresh(private val offlineMode: OfflineMode) {
    /** True when the device has a network. */
    fun prepare(): Boolean = offlineMode.isDeviceConnected()
}
