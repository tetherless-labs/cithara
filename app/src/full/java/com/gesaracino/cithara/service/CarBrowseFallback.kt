package com.gesaracino.cithara.service

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.SessionError
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.ProbeProfile
import com.gesaracino.cithara.core.network.Reachability
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.repository.ResponseClassifier
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.util.ConstantsAA
import com.gesaracino.cithara.util.Preferences
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlinx.coroutines.launch

/**
 * What the car screen needs to know about the phone to decide what to show. The defaults are the
 * real app; tests pass their own so they need no `App`, `Preferences` or `NetworkGraph`.
 */
@UnstableApi
class CarBrowseInputs(
    /** Whether credentials are stored: the rule of `MainActivity.isUserAuthenticated`. */
    val isSignedIn: () -> Boolean,
    /** Whether the device has a network. Not whether the server answers. */
    val isDeviceConnected: () -> Boolean,
    /** The active server's display name, or null. May read the database, so it runs on [executor]. */
    val serverName: () -> String?,
    /** A new immutable [PendingIntent] that opens the app. */
    val openAppIntent: () -> PendingIntent,
    /** Where [serverName] runs. */
    val executor: Executor,
    /** Where the session is told about an error: the session's application thread. */
    val mainExecutor: Executor = MoreExecutors.directExecutor(),
    /** Whether the active server is marked unreachable (the device may have a network). Reads a flag, no I/O. */
    val isServerUnreachable: () -> Boolean = { false },
    /** Asks for one background check of the server, so the mark is lifted once it answers. Returns at once. */
    val recheckServer: () -> Unit = {},
    /** The connection status, read when a server-failure text is built: it picks the words, never the verdict. */
    val connectionStatus: () -> ConnectionStatus = { ConnectionStatus.Online },
) {
    /** Whether the server cannot be asked now: no network, or the server marked unreachable. */
    fun isOffline(): Boolean = !isDeviceConnected() || isServerUnreachable()

    companion object {
        private val backgroundExecutor: Executor by lazy { Executors.newSingleThreadExecutor() }
        private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

        fun production(context: Context): CarBrowseInputs {
            val appContext = context.applicationContext ?: context
            return CarBrowseInputs(
                isSignedIn = {
                    Preferences.getPassword() != null ||
                        (Preferences.getToken() != null && Preferences.getSalt() != null)
                },
                isDeviceConnected = { NetworkGraph.offlineMode.isDeviceConnected() },
                serverName = {
                    CarServerName.active()
                },
                openAppIntent = { openAppPendingIntent(appContext) },
                executor = backgroundExecutor,
                mainExecutor = { command -> mainHandler.post(command) },
                connectionStatus = { NetworkGraph.offlineMode.currentStatus() },
                isServerUnreachable = { NetworkGraph.serverReachability.state.value == Reachability.UNREACHABLE },
                recheckServer = {
                    AppCoroutines.applicationScope.launch {
                        NetworkGraph.serverReachability.probeNow(ProbeProfile.BACKGROUND)
                    }
                },
            )
        }

        internal fun openAppPendingIntent(context: Context): PendingIntent {
            val launch = Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_MAIN
                addCategory(Intent.CATEGORY_LAUNCHER)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            return PendingIntent.getActivity(
                context,
                0,
                launch,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        }
    }
}

/**
 * What the car shows instead of a bare error. Pure: it only decides, [CarBrowseMessages] builds
 * what is shown.
 *
 * - Signed out, or the server refused the credentials: the sign-in screen, whatever was asked.
 * - No network, or the server marked unreachable (OUX-3.05): for what needs the server and has
 *   nothing saved on the phone, the message row at once, without calling the server. What is saved
 *   (see [servesSaved]) goes on to the repository, which answers from the saved library, and the
 *   folders go on to the phone's HTTP cache, which holds the levels opened before; the message row
 *   stands in only when nothing is saved or cached. An unreachable server is also checked once in
 *   the background, because the mark is lifted only when the server answers.
 * - A request that failed: the message row. For the Podcast node answered without a list, its heading says so.
 * - Anything else, an empty list included: unchanged.
 */
@UnstableApi
class CarBrowseFallback(
    private val inputs: CarBrowseInputs,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var lastRecheckAt: Long? = null

    /** One recheck probe per [RECHECK_FLOOR_MILLIS]: a driver browsing node after node must not poll the server. */
    @Synchronized
    private fun recheckServerOnce() {
        val now = clock()
        val last = lastRecheckAt
        if (last != null && now - last in 0 until RECHECK_FLOOR_MILLIS) return
        lastRecheckAt = now
        inputs.recheckServer()
    }

    enum class Verdict {
        /** Go on: ask the server, or use what the server answered. */
        PROCEED,

        /** Show the sign-in screen. */
        SIGN_IN,

        /** Show the message row: the phone has no network. */
        NO_NETWORK,

        /** Show the message row: the server did not answer. */
        SERVER_FAILED,

        /** Show the message row: the server answered without a podcast list. */
        NO_PODCAST_LIST,

        /** Go on to the repository without a request: it answers from what the phone saved. */
        SAVED_LIBRARY,
    }

    /**
     * Before asking. [needsServer] is [needsServer] of the id, or true for search. [savedServes] says
     * the repository can answer this request from the saved library.
     */
    fun beforeRequest(needsServer: Boolean, savedServes: Boolean = false): Verdict = when {
        !inputs.isSignedIn() -> Verdict.SIGN_IN
        needsServer && !inputs.isDeviceConnected() ->
            if (savedServes) Verdict.SAVED_LIBRARY else Verdict.NO_NETWORK
        needsServer && inputs.isServerUnreachable() -> {
            recheckServerOnce()
            if (savedServes) Verdict.SAVED_LIBRARY else Verdict.SERVER_FAILED
        }
        else -> Verdict.PROCEED
    }

    /** What to show when the saved library had nothing for a request it was asked for. */
    fun whenSavedIsEmpty(): Verdict = if (inputs.isDeviceConnected()) Verdict.SERVER_FAILED else Verdict.NO_NETWORK

    /** After the request answered with [result]. */
    fun afterResult(needsServer: Boolean, result: LibraryResult<ImmutableList<MediaItem>>): Verdict {
        if (!needsServer || result.resultCode == LibraryResult.RESULT_SUCCESS) return Verdict.PROCEED
        if (ResponseClassifier.isMissingPodcastList(result.sessionError)) return Verdict.NO_PODCAST_LIST
        return when (result.resultCode) {
            SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED -> Verdict.SIGN_IN
            // an id nobody knows is a mistake of the caller, not a server that is down
            SessionError.ERROR_BAD_VALUE -> Verdict.PROCEED
            else -> Verdict.SERVER_FAILED
        }
    }

    /** After the request failed with an exception (no network answer, a crash in the repository). */
    fun afterFailure(needsServer: Boolean): Verdict =
        if (needsServer) Verdict.SERVER_FAILED else Verdict.PROCEED

    companion object {
        /** The least time between two recheck probes the car starts, like the confirming probe's floor. */
        const val RECHECK_FLOOR_MILLIS = 30_000L

        // Built from the tree, the local history or the downloads: no server involved
        private val LOCAL_IDS = setOf(
            ConstantsAA.ROOT_ID,
            ConstantsAA.HOME_ID,
            ConstantsAA.MADE_FOR_YOU_ID,
            ConstantsAA.STARRED_BUNDLE_ID,
            ConstantsAA.TRACKS_ID,
            ConstantsAA.DOWNLOADED_ID,
            ConstantsAA.RECENT_TRACKS_ID,
        )

        /** Whether browsing [parentId] asks the server. */
        fun needsServer(parentId: String): Boolean = parentId !in LOCAL_IDS

        // Lists the phone saves: the catalogues, the playlists, the starred lists, the Home lists
        // (recently played, most played, recently added), the genres and the radio stations. Podcast is
        // answered from the episodes downloaded to the phone: the car cannot dim rows the way the phone
        // does, so the episodes that are not on the phone are not listed offline.
        private val SAVED_IDS = setOf(
            ConstantsAA.ALBUMS_ID,
            ConstantsAA.ARTISTS_BY_ALBUMS_ID,
            ConstantsAA.ARTISTS_ID,
            ConstantsAA.PLAYLIST_ID,
            ConstantsAA.STARRED_TRACKS_ID,
            ConstantsAA.STARRED_ALBUMS_ID,
            ConstantsAA.STARRED_ARTISTS_ID,
            ConstantsAA.LAST_PLAYED_ID,
            ConstantsAA.MOST_PLAYED_ID,
            ConstantsAA.RECENTLY_ADDED_ID,
            ConstantsAA.GENRES_ID,
            ConstantsAA.RADIO_ID,
            ConstantsAA.PODCAST_ID,
        )

        // The contents of one album, one artist, one playlist or one genre (a genre's id is the genres id and its name).
        // A genre's songs are its downloaded songs, the stand-in the phone's genre song list uses too.
        private val SAVED_PREFIXES = listOf(ConstantsAA.ALBUM_ID, ConstantsAA.ARTIST_ID, ConstantsAA.PLAYLIST_ID, ConstantsAA.GENRES_ID)

        // The folders: the list of music folders and the levels below it. Not in the saved library in
        // Room: the phone's HTTP cache answers them (what the phone or the car opened before, at most
        // 30 days old) and an answer it does not hold comes back as a failed request, with no request sent.
        private val CACHED_IDS = setOf(ConstantsAA.FOLDER_ID)
        private val CACHED_PREFIXES = listOf(ConstantsAA.FOLDER_ID, ConstantsAA.INDEX_ID, ConstantsAA.DIRECTORY_ID)

        // Not served without the server: random songs and the mixes. A random pick and a mix come from the
        // server, and nothing saved on the phone can stand in for them; the phone refuses its own shuffle of
        // everything and its instant mix offline for the same reason.

        /**
         * Whether the repository can answer [parentId] without the server when it cannot be asked: from the
         * saved library in Room, or, for the folders, from the phone's HTTP cache (what was opened before).
         */
        fun servesSaved(parentId: String): Boolean =
            parentId in SAVED_IDS || SAVED_PREFIXES.any { parentId.startsWith(it) } ||
                parentId in CACHED_IDS || CACHED_PREFIXES.any { parentId.startsWith(it) }
    }
}
