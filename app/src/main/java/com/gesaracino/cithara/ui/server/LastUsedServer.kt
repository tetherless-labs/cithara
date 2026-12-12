package com.gesaracino.cithara.ui.server

import android.content.SharedPreferences
import androidx.core.content.edit
import com.gesaracino.cithara.App
import com.gesaracino.cithara.interfaces.SystemCallback
import com.gesaracino.cithara.subsonic.auth.PasswordConsentListener
import com.gesaracino.cithara.core.network.NetworkGraph
import java.util.function.BiConsumer
import java.util.function.Consumer

/**
 * The id of the server the user last signed in to, for the "LAST USED" chip of the server list.
 *
 * It is not [com.gesaracino.cithara.util.Preferences.getServerId], which is the signed-in server
 * and is cleared on logout. This one stays, so the list can still point at it after logging out.
 * It is no Settings key: nothing in the Settings screen or its backup reads it.
 */
class LastUsedServer(private val preferences: SharedPreferences) {
    fun get(): String? = preferences.getString(KEY, null)

    fun set(serverId: String) {
        preferences.edit { putString(KEY, serverId) }
    }

    /** Forgets [serverId], if it is the last used one: the server was deleted. */
    fun forget(serverId: String) {
        if (get() == serverId) preferences.edit { remove(KEY) }
    }

    companion object {
        const val KEY = "last_used_server_id"

        @JvmStatic
        fun inApp(): LastUsedServer = LastUsedServer(App.getInstance().preferences)
    }
}

/**
 * The answer to the sign-in ping of [serverId]: the last used server is recorded once it was
 * accepted, and only then. What else happens is up to [onAccepted] and [onRefused], which gets
 * the error and the status it makes for the server.
 *
 * It is a [PasswordConsentListener]: a plain-HTTP server that refuses the token method (error 41
 * or 42) is not signed in with the password until the user agrees, and [onPasswordConsent] is
 * told, with the refusal, so that it can ask. With no [onPasswordConsent] the refusal is an error,
 * as for any callback that cannot ask.
 */
class SignInCallback @JvmOverloads constructor(
    private val serverId: String,
    private val lastUsed: LastUsedServer,
    private val onAccepted: Runnable,
    private val onRefused: BiConsumer<Exception, ServerStatus>,
    private val isConnected: () -> Boolean = NetworkGraph::isDeviceConnected,
    private val onPasswordConsent: Consumer<Exception>? = null,
) : SystemCallback, PasswordConsentListener {
    override fun onSuccess(password: String?, token: String?, salt: String?) {
        lastUsed.set(serverId)
        onAccepted.run()
    }

    override fun onNetworkFailure(exception: Exception) {
        onRefused.accept(exception, ServerStatus.fromNetworkFailure(exception, isConnected()))
    }

    override fun onError(exception: Exception) {
        onRefused.accept(exception, ServerStatus.fromError(exception, isConnected()))
    }

    override fun onPasswordConsentNeeded(refusal: Exception) {
        val ask = onPasswordConsent
        if (ask != null) ask.accept(refusal) else onError(refusal)
    }
}
