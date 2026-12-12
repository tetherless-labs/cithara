package com.gesaracino.cithara.library.sync

import androidx.work.NetworkType

/**
 * The network constraint of the background sync jobs for the current settings (D-2), or `null`
 * when background refresh is off.
 *
 * - [enabled] is the `library_background_refresh` switch
 * - [unmeteredOnly] is the "Only on Wi-Fi" switch
 * - [dataSaving] is `data_saving_mode` ("Limit mobile data usage"), which also limits the refresh
 *   to unmetered networks
 */
fun networkTypeFor(enabled: Boolean, unmeteredOnly: Boolean, dataSaving: Boolean): NetworkType? =
    if (!enabled) null else if (unmeteredOnly || dataSaving) NetworkType.UNMETERED else NetworkType.CONNECTED
