package com.gesaracino.cithara.ui.login

/**
 * The entry the server form added while the app was signed in and was asked to sign in to, or the signed-in entry whose
 * account it changed: the main screen signs out of the server in use and the server list signs in. Held in memory and
 * not sent in an Intent, so no other app can ask.
 */
object PendingServerSignIn {
    private var serverId: String? = null

    fun request(id: String) {
        serverId = id
    }

    /** The requested entry, once. */
    @JvmStatic
    fun take(): String? = serverId.also { serverId = null }
}
