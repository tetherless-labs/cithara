package com.gesaracino.cithara.ui.server

/**
 * When the server form explains that Cithara needs "Nearby devices" to reach a server, instead of
 * saying only that it couldn't be reached.
 */
object LocalNetworkHint {
    /** The first Android version that asks an app for `ACCESS_LOCAL_NETWORK` (Android 17). */
    const val FIRST_SDK = 37

    /**
     * True when [status] is a failed connection, the device asks for the permission and it is not
     * [granted], and [address] is on the local network. Only the main address is passed: it is
     * the only one the test contacts.
     */
    @JvmStatic
    fun shouldShow(status: ServerStatus, sdkInt: Int, granted: Boolean, address: String): Boolean =
        status is ServerStatus.Unreachable &&
            sdkInt >= FIRST_SDK &&
            !granted &&
            ServerAddress.isLocalNetwork(address)
}
