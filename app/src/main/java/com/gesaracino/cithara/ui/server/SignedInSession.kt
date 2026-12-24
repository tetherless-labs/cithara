package com.gesaracino.cithara.ui.server

import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.diagnostics.ServerLog
import com.gesaracino.cithara.lan.LanReceiverService
import com.gesaracino.cithara.lan.LanRemoteSession
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.util.FavoriteRegistry
import com.gesaracino.cithara.util.Preferences
import java.util.concurrent.atomic.AtomicLong

/** The end of the session of the server in use: signing out, and an edit that leaves the account it was for. */
@OptIn(UnstableApi::class)
object SignedInSession {
    private val ended = AtomicLong()

    /** How many sessions have ended, so that an answer asked for before an end can tell that it is not wanted. */
    @JvmStatic
    fun endedCount(): Long = ended.get()

    /**
     * Ends remote control, both ways, and forgets what the app holds of the account. The playback and the screens are
     * the caller's to end.
     */
    @JvmStatic
    fun end(context: Context) {
        ended.incrementAndGet()
        LanRemoteSession.disconnect()
        context.stopService(Intent(context, LanReceiverService::class.java))
        FavoriteRegistry.clear()

        PlaylistRepository.resetKeptSync()
        Preferences.setSessionUnverified(false)
        Preferences.setServerId(null)
        Preferences.setSalt(null)
        Preferences.setToken(null)
        Preferences.setPassword(null)
        Preferences.setServer(null)
        Preferences.setUser(null)
        Preferences.setClientCert(null)
        Preferences.setCustomHeaders(null)
        // The server log belongs to the account: signing out deletes it.
        ServerLog.clear()
        // Global preferences (playback speed, skip silence, data saving, starred sync) belong to the
        // device, not to the account: signing out or switching server leaves them as the user set them.
    }
}
