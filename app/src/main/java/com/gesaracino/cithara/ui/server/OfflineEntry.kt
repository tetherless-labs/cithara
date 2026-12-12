package com.gesaracino.cithara.ui.server

import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.function.Consumer

/**
 * Whether a failed sign-in from the server list may offer "Open offline": the failure is that the
 * phone has no network or the server did not answer, the server has a stored secret to sign in
 * with later, and a library was saved from it. Any other failure (wrong credentials, a refused
 * method, a certificate) says something about the credentials or the address, which an offline
 * entry would hide.
 */
object OfflineEntryRule {
    @JvmStatic
    fun allowed(status: ServerStatus?, hasSecret: Boolean, hasSavedLibrary: Boolean): Boolean =
        hasSecret && hasSavedLibrary &&
            (status is ServerStatus.DeviceOffline || status is ServerStatus.Unreachable)
}

/**
 * "Open offline": enters a saved server whose sign-in could not reach the server. The session is
 * saved as a normal sign-in saves it, marked unverified, and the app opens on what is saved. The next
 * authenticated answer clears the mark (see `ServerReachability.recordSignedIn`); a refusal sets
 * "Sign in needed" as for any session.
 *
 * Nothing is sent: the entry writes only preferences.
 */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class OfflineEntry(
    private val hasSavedLibrary: suspend (serverId: String) -> Boolean = { savedLibraryInApp(it) },
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
) {
    /** True when the entry is offered for [server] after a sign-in that ended with [status]. */
    suspend fun offered(server: Server, status: ServerStatus): Boolean {
        val hasSecret = !ServerSignIn.needsPassword(server)
        // The library is looked up only when the status could allow the entry.
        if (!OfflineEntryRule.allowed(status, hasSecret, hasSavedLibrary = true)) return false
        return OfflineEntryRule.allowed(status, hasSecret, withContext(dispatchers.io) { hasSavedLibrary(server.serverId) })
    }

    /**
     * True when the active server could be opened offline again after a sign-out while offline:
     * it has a stored password and a saved library (the same two conditions as [OfflineEntryRule]).
     */
    suspend fun reopenable(serverId: String?, hasSecret: Boolean): Boolean {
        if (serverId == null || !hasSecret) return false
        return withContext(dispatchers.io) { hasSavedLibrary(serverId) }
    }

    /** For Java screens: [reopenable] on the main thread. A failed lookup reads as false. */
    fun reopenableAsync(serverId: String?, hasSecret: Boolean, callback: Consumer<Boolean>) {
        AppCoroutines.applicationScope.launch {
            val result = try {
                reopenable(serverId, hasSecret)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                false
            }
            withContext(dispatchers.main) { callback.accept(result) }
        }
    }

    /**
     * For Java screens: delivers on the main thread whether the entry is offered. A failed lookup
     * reads as not offered. The caller checks that its screen is still there.
     */
    fun offeredAsync(server: Server, status: ServerStatus, callback: Consumer<Boolean>) {
        AppCoroutines.applicationScope.launch {
            val offered = try {
                offered(server, status)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                false
            }
            withContext(dispatchers.main) { callback.accept(offered) }
        }
    }

    companion object {
        /** A library was saved for the server when one of its resources was ever fetched with success. */
        private suspend fun savedLibraryInApp(serverId: String): Boolean =
            LibraryGraph.database.librarySyncStateDao().newestSuccessAt(serverId) != null

        @JvmField
        val shared = OfflineEntry()
    }
}

/** What the entry writes, split from the screen so that a test can run it with fakes. */
class OfflineSession(
    private val saveServer: (Server) -> Unit,
    private val markUnverified: () -> Unit,
    private val lastUsed: LastUsedServer,
) {
    /**
     * Enters [server]: saves the server as a sign-in does and marks the session unverified. It
     * never resets the server preferences.
     */
    fun enter(server: Server) {
        saveServer(server)
        markUnverified()
        lastUsed.set(server.serverId)
    }

    companion object {
        /** The session of the app: [saveServer] is the screen's own `saveServerPreference`. */
        @JvmStatic
        fun inApp(saveServer: Consumer<Server>): OfflineSession = OfflineSession(
            saveServer = { saveServer.accept(it) },
            markUnverified = { Preferences.setSessionUnverified(true) },
            lastUsed = LastUsedServer.inApp(),
        )
    }
}
