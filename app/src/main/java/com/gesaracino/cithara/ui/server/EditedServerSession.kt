package com.gesaracino.cithara.ui.server

import android.content.Context
import androidx.core.content.edit
import com.gesaracino.cithara.App
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.service.QueueRemapSignals
import com.gesaracino.cithara.util.Preferences

/** What saving the form of a server does to the session, when that server is the one signed in. */
object EditedServerSession {
    /**
     * For an edit of the server [serverId] that does not keep its library: ends the session as signing out does, when
     * that server is the signed-in one, and has the playback service end too. To be called before the row is written,
     * so that nothing is recorded or sent for the changed entry. Returns false, touching nothing, for another server.
     */
    fun leaveIfSignedIn(context: Context, serverId: String): Boolean {
        if (Preferences.getServerId() != serverId) return false
        SignedInSession.end(context)
        QueueRemapSignals.credentialsChanged()
        return true
    }

    /**
     * Makes the preferences, which describe the server in use, say what the edited [server] now says. Returns false,
     * touching nothing, when [server] is not the signed-in one.
     *
     * The stored token and salt are dropped first: the client prefers a stored pair to the password, and media
     * addresses (stream, download, cover art) and the reachability ping use that pair, so after a new password they
     * would keep sending the old token until the next sign-in. Rebuilding the client with no pair makes a new one from
     * the saved password and stores it, as a sign-in does. The sign-in method is written too, as a sign-in does.
     */
    fun applyIfSignedIn(server: Server): Boolean {
        if (Preferences.getServerId() != server.serverId) return false

        App.getInstance().preferences.edit {
            putString("server_id", server.serverId)
            putString("server", server.address)
            putString("user", server.username)
            putString("password", server.password)
            putString("client_cert", server.clientCert ?: "")
            putString("custom_headers", server.customHeaders ?: "")
        }
        Preferences.setLowSecurity(server.isLowSecurity)
        Preferences.setToken(null)
        Preferences.setSalt(null)

        App.getSubsonicClientInstance(true)

        // A running playback service gives the queued songs the new credentials; with none running nobody listens.
        QueueRemapSignals.credentialsChanged()
        return true
    }
}
