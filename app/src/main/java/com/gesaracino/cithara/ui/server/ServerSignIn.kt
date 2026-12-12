package com.gesaracino.cithara.ui.server

import com.gesaracino.cithara.model.Server

/** What a tap on a saved server does before it signs in. */
object ServerSignIn {
    /**
     * True when [server] has no password, as one added from a settings backup (which never holds
     * passwords): the sign-in cannot work, so the server form opens instead, on the password.
     * The server form does not save a server without one.
     */
    @JvmStatic
    fun needsPassword(server: Server): Boolean = server.password.isEmpty()
}
