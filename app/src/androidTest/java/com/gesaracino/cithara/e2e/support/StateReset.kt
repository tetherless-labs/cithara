package com.gesaracino.cithara.e2e.support

import android.app.ActivityManager
import android.app.Instrumentation
import android.content.ComponentName
import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaBrowser
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import com.bumptech.glide.Glide
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.service.MediaService
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.ui.server.LastUsedServer
import com.gesaracino.cithara.util.DownloadDeletion
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.Preferences
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking

/**
 * What a [StateReset] removed, as numbers (never a value): for the log line and the self-test.
 *
 * @property playbackStopped true when the playback service was running and its queue was cleared
 * @property tablesCleared the tables emptied (every table of the database except `server`)
 * @property rowsDeleted rows deleted from those tables
 * @property downloadsRemoved true when the app's downloads were deleted (only when the table had rows)
 * @property streamingCacheEntries entries removed from the streaming cache
 * @property preferenceKeysRemoved keys removed from the app's preferences, apart from the sign-in
 */
data class StateResetResult(
    val playbackStopped: Boolean,
    val tablesCleared: Int,
    val rowsDeleted: Int,
    val downloadsRemoved: Boolean,
    val streamingCacheEntries: Int,
    val preferenceKeysRemoved: Int,
)

/**
 * Puts the app back to a clean state between two end-to-end tests, **keeping the provisioned
 * server**: the server row, the sign-in preferences, and what the app has learnt about the server.
 * The cheaper alternative to [Provisioner.restore] plus [Provisioner.signIn], which also drops the
 * server and asks it for a new sign-in.
 *
 * **Close the screen first** (`ActivityScenario.close()`) and release any controller of your own:
 * the reset empties what a running screen observes, and a screen that is open would show it or
 * write it back.
 *
 * What it clears, in this order:
 * 1. **Playback.** When the playback service is running, a controller of its own stops the player
 *    and clears the live queue (`stop`, `clearMediaItems`). A service that is not running is not
 *    started.
 * 2. **Library cache.** The cached catalogue of the server (albums, artists, songs, list entries,
 *    sync state), through the app's own cleaner (`LibraryGraph.cacheCleaner.purge`), which first
 *    cancels and joins the server's sync jobs. The next start syncs again from nothing.
 * 3. **Downloads.** The app's own downloads, through the app's "delete saved items"
 *    (`DownloadDeletion.deleteAll`), only when the `download` table has rows, so the download
 *    service is not started for nothing.
 * 4. **Database.** Every row of every table except `server` (and Room's own `room_master_table`):
 *    the saved queue, chronology (play history), favourites, session items, playlists and their
 *    songs, pinned and synced playlists, recent searches, lyrics and radio caches, download rows,
 *    and whatever else a later schema version adds, since the tables are read from the database.
 * 5. **Streaming cache.** Every entry of the player's streaming cache (`SimpleCache`).
 * 6. **Image cache.** Glide's memory and disk caches (covers).
 * 7. **Preferences.** Every key of the app's default preferences, then the sign-in is written back
 *    (server id, address, local and in-use address, user, password, token, salt, Legacy flag,
 *    client certificate, custom headers), the "last used server" key is kept, and the settings of
 *    the provisioner's [ProvisionOptions] are applied again. That removes every other setting
 *    (theme, streaming format, cache size, and so on, back to their defaults), the resume points,
 *    "continue listening" and every first-run flag.
 *
 * What it does **not** clear: the server row and the preferences of the sign-in; the server profile
 * (what the app learnt of the server: type, version, unsupported operations; pass
 * `forgetServerProfile = true` to drop it); OkHttp's HTTP cache in the app's cache folder (it is
 * open in the running client, and it only holds what the server allowed to cache); the server log
 * file; notifications; the permissions granted to the app.
 *
 * Ends by checking that the server row and the sign-in are still there, and fails with a reason
 * that names no value when they are not.
 */
@OptIn(UnstableApi::class)
class StateReset(
    private val provisioner: Provisioner,
    private val instrumentation: Instrumentation = InstrumentationRegistry.getInstrumentation(),
) {
    private val context: Context = instrumentation.targetContext

    /** Call it on the test thread, not on the main thread. */
    fun reset(forgetServerProfile: Boolean = false): StateResetResult {
        val server = checkNotNull(provisioner.server) { "no server is provisioned: call Provisioner.signIn first" }

        val playbackStopped = stopPlayback()
        runBlocking { LibraryGraph.cacheCleaner.purge(server.serverId) }
        val downloadsRemoved = removeDownloads()
        val (tables, rows) = clearDatabase()
        val streamingEntries = clearStreamingCache()
        clearImageCache()
        val preferenceKeys = resetPreferences(server)
        if (forgetServerProfile) ServerProfileStore().remove(server.serverId)
        App.getSubsonicClientInstance(true)

        check(AppDatabase.getInstance().serverDao().getById(server.serverId) != null) {
            "the server row of the provisioned server is gone after the reset"
        }
        check(Preferences.getServerId() == server.serverId && Preferences.getPassword() == server.password) {
            "the sign-in of the provisioned server is gone after the reset"
        }
        val result = StateResetResult(playbackStopped, tables, rows, downloadsRemoved, streamingEntries, preferenceKeys)
        Log.i(E2E_TAG, "state reset: $result")
        return result
    }

    private fun stopPlayback(): Boolean {
        if (!isServiceRunning()) return false
        val token = SessionToken(context, ComponentName(context, MediaService::class.java))
        val future = MediaBrowser.Builder(context, token).buildAsync()
        try {
            val browser = future.get(CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
            onMain {
                browser.stop()
                browser.clearMediaItems()
            }
            val deadline = SystemClock.elapsedRealtime() + CLEAR_TIMEOUT_MS
            while (onMain { browser.mediaItemCount } != 0) {
                check(SystemClock.elapsedRealtime() < deadline) { "the playback queue was not cleared in $CLEAR_TIMEOUT_MS ms" }
                Thread.sleep(POLL_MS)
            }
        } finally {
            // A controller is released on the thread of its looper (the main thread), like every call on it.
            onMain { MediaBrowser.releaseFuture(future) }
        }
        return true
    }

    @Suppress("DEPRECATION") // getRunningServices still lists the app's own services.
    private fun isServiceRunning(): Boolean {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return manager.getRunningServices(Int.MAX_VALUE).any { it.service.className == MediaService::class.java.name }
    }

    private fun removeDownloads(): Boolean {
        val database = AppDatabase.getInstance().openHelper.writableDatabase
        val rows = database.query("SELECT COUNT(*) FROM download").use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
        if (rows == 0) return false
        DownloadDeletion.deleteAll(context)
        return true
    }

    /** Empties every table but `server`; returns the number of tables and of rows. */
    private fun clearDatabase(): Pair<Int, Int> {
        val room = AppDatabase.getInstance()
        val database = room.openHelper.writableDatabase
        val tables = database.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' " +
                "AND name NOT IN ('android_metadata', 'room_master_table', 'server')",
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(0)) } }
        var rows = 0
        database.beginTransaction()
        try {
            database.execSQL("PRAGMA defer_foreign_keys = ON")
            for (table in tables) {
                rows += database.query("SELECT COUNT(*) FROM `$table`").use { cursor -> if (cursor.moveToFirst()) cursor.getInt(0) else 0 }
                database.execSQL("DELETE FROM `$table`")
            }
            database.setTransactionSuccessful()
        } finally {
            database.endTransaction()
        }
        // The writes went around Room's DAOs: tell the observers (LiveData, Flow) that the tables changed.
        room.invalidationTracker.refreshVersionsAsync()
        return tables.size to rows
    }

    private fun clearStreamingCache(): Int {
        val cache = DownloadUtil.getStreamingCacheForPreload(context)
        val keys = cache.keys.toList()
        for (key in keys) cache.removeResource(key)
        return keys.size
    }

    private fun clearImageCache() {
        val glide = Glide.get(context)
        glide.clearDiskCache() // off the main thread
        instrumentation.runOnMainSync { glide.clearMemory() }
    }

    /** Clears the preferences, writes the sign-in back, applies the provisioner's options; returns the keys removed. */
    private fun resetPreferences(server: com.gesaracino.cithara.model.Server): Int {
        val preferences = App.getInstance().preferences
        val before = preferences.all.size

        val serverId = Preferences.getServerId()
        val address = Preferences.getServer()
        val user = Preferences.getUser()
        val password = Preferences.getPassword()
        val token = Preferences.getToken()
        val salt = Preferences.getSalt()
        val lowSecurity = Preferences.isLowScurity()
        val clientCert = Preferences.getClientCert()
        val customHeaders = Preferences.getCustomHeaders()
        val lastUsed = LastUsedServer.inApp().get()

        preferences.edit().clear().commit()

        // The order and the keys of LoginFragment.saveServerPreference (and of Provisioner.signIn).
        Preferences.setServerId(serverId)
        Preferences.setServer(address)
        Preferences.setUser(user)
        Preferences.setPassword(password)
        Preferences.setToken(token)
        Preferences.setSalt(salt)
        Preferences.setLowSecurity(lowSecurity)
        Preferences.setClientCert(clientCert)
        Preferences.setCustomHeaders(customHeaders)
        if (lastUsed != null) LastUsedServer.inApp().set(lastUsed)
        provisioner.applyOptions()

        check(serverId == server.serverId) { "the preferences do not hold the provisioned server" }
        return (before - preferences.all.size).coerceAtLeast(0)
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private companion object {
        const val CONNECT_TIMEOUT_S = 20L
        const val CLEAR_TIMEOUT_MS = 5_000L
        const val POLL_MS = 50L
    }
}
