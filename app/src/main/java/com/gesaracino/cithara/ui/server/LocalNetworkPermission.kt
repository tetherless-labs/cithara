package com.gesaracino.cithara.ui.server

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/**
 * When Cithara asks for "Nearby devices" (`ACCESS_LOCAL_NETWORK`, Android 17 and later): not at
 * launch, but when a server on the local network is about to be contacted. The decision is
 * [needsRequest]; the rest reads the device.
 */
object LocalNetworkPermission {
    const val PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"

    /**
     * True when the device asks for the permission ([sdkInt] is [LocalNetworkHint.FIRST_SDK] or
     * later), it is not [granted], and any of the non-null [addresses] is on the local network.
     */
    @JvmStatic
    fun needsRequest(sdkInt: Int, granted: Boolean, addresses: List<String?>): Boolean =
        sdkInt >= LocalNetworkHint.FIRST_SDK &&
            !granted &&
            addresses.any { it != null && ServerAddress.isLocalNetwork(it) }

    /** True when the permission is granted, or the device does not ask for it. */
    @JvmStatic
    fun isGranted(context: Context): Boolean =
        Build.VERSION.SDK_INT < LocalNetworkHint.FIRST_SDK ||
            ContextCompat.checkSelfPermission(context, PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** [needsRequest] for this device and its current state. */
    @JvmStatic
    fun needsRequest(context: Context, addresses: List<String?>): Boolean =
        needsRequest(Build.VERSION.SDK_INT, isGranted(context), addresses)
}
