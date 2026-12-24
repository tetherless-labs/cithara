package com.gesaracino.cithara.library.server

import androidx.lifecycle.LiveData
import androidx.preference.PreferenceManager
import com.gesaracino.cithara.App
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.flow.StateFlow

/**
 * Process-wide access to the active server id, backed by the default `SharedPreferences`.
 *
 * The underlying [ServerIdObserver] is created lazily, on first access. That first access must
 * come after `App.onCreate`, because it uses `App.getContext()`. Do not touch this object from
 * static initializers or from `Application` construction.
 *
 * [current] is always exact. [serverId] and [serverIdLiveData] are eventually consistent, see
 * [ServerIdObserver].
 */
object ActiveServer {
    private val observer: ServerIdObserver by lazy {
        ServerIdObserver(PreferenceManager.getDefaultSharedPreferences(App.getContext()))
    }

    /** The active server id as a [StateFlow], for Kotlin callers. */
    @JvmStatic
    val serverId: StateFlow<String?>
        get() = observer.serverId

    /** The stored server id, read directly from the preferences. */
    @JvmStatic
    fun current(): String? = observer.current()

    /** The active server id as a [LiveData], for Java callers. */
    @JvmStatic
    fun serverIdLiveData(): LiveData<String?> = observer.asLiveData()
}

/** The account in use. An edit of a server entry keeps its id: the address and the user name tell accounts apart. */
data class SignedInAccount(val server: String, val address: String, val user: String) {
    override fun toString() = "SignedInAccount($server)" // the address and the user name stay out of logs

    companion object {
        /** Whether [asked] is still the account in use (nobody then and nobody now counts too): what was asked for under another one is dropped. */
        @JvmStatic
        fun isInUse(asked: SignedInAccount?): Boolean = asked == current()

        /** Null when there is no active server, address or user name. */
        fun current(): SignedInAccount? {
            val server = ActiveServer.current()?.takeIf { it.isNotEmpty() } ?: return null
            return SignedInAccount(server, Preferences.getServer() ?: return null, Preferences.getUser() ?: return null)
        }
    }
}
