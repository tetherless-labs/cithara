package com.gesaracino.cithara.library

import android.app.Application
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.gesaracino.cithara.App
import com.gesaracino.cithara.core.coroutines.AppCoroutines
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.subsonic.profile.ServerProfileRefresher
import com.gesaracino.cithara.util.DownloadUtil
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException

/**
 * The one process-start hook of the offline library (D-6). `App.onCreate` calls [start] as its last
 * statement. It starts, in the main process only (F-5: `CrashActivity` runs in `:error_activity`,
 * where `App.onCreate` also runs):
 * - the Phase 5 collector on `ActiveServer`: for the first id and for every change of it, request a
 *   favorite flush and assign the playlist rows that have no server yet to the active one (P5-T2,
 *   P5-T3)
 * - the same collector also requests a play flush (SYNC-003), and a second collector requests one
 *   every time offline mode ends. It collects `NetworkGraph.reconnects` (the count of
 *   `OfflineMode.reconnects`, read without building offline mode, which must not be built at start)
 * - the resume of changes paused for sign-in (`OutboxAuthResume`): once for the active server, then
 *   whenever its sign-in flag clears
 * - a delivery when a gateway error clears (a request got a 2xx again), at most once per 5 minutes per server (COR-46)
 * - the server profile refresher, which fills the active server's profile (type, versions,
 *   OpenSubsonic extensions) from the network for the first id and for every change of it
 * - the background sync controller, which keeps the periodic refresh in line with the active server
 *   and the settings (P6-T2)
 *
 * `MainActivity.goFromLogin` still calls `LibraryGraph.requestFavoriteFlush()` on its own.
 */
object LibraryRuntime {
    private const val TAG = "LibraryRuntime"
    private const val CMDLINE = "/proc/self/cmdline"

    private val started = AtomicBoolean(false)

    /** Idempotent. Returns at once unless this is the main process. */
    @JvmStatic
    fun start(app: Application) {
        start(
            started = started,
            isMainProcess = { isMainProcess(app) },
            starters = listOf(
                ::startActiveServerHooks,
                ::startPlayFlushOnReconnect,
                ::startOutboxAuthResume,
                ::startDeliveryOnGatewayCleared,
                ::startServerProfileRefresher,
                ::startBackgroundSync,
            ),
        )
    }

    /**
     * Seam for tests: runs every starter once per [started] flag, and none when [isMainProcess]
     * answers false. A starter that throws is logged and does not stop the others or the app.
     */
    internal fun start(started: AtomicBoolean, isMainProcess: () -> Boolean, starters: List<() -> Unit>) {
        if (!isMainProcess()) {
            Log.i(TAG, "not the main process: nothing started")
            return
        }
        if (!started.compareAndSet(false, true)) return
        Log.i(TAG, "started")
        for (starter in starters) {
            try {
                starter()
            } catch (e: Exception) {
                Log.e(TAG, "start hook failed: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * True in the main process. If the process name cannot be determined the answer is true, so the
     * main app never loses its hooks.
     */
    internal fun isMainProcess(context: Context): Boolean {
        val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Application.getProcessName()
        } else {
            readCmdline()
        }
        return isMainProcess(name, context.packageName)
    }

    internal fun isMainProcess(processName: String?, packageName: String): Boolean {
        if (processName.isNullOrEmpty()) {
            Log.w(TAG, "process name unknown, assuming the main process")
            return true
        }
        return processName == packageName
    }

    /** The process name in the bytes of `/proc/self/cmdline`: the text without trailing NULs and whitespace. */
    internal fun parseCmdline(bytes: ByteArray): String =
        String(bytes, Charsets.UTF_8).trimEnd { it == '\u0000' || it.isWhitespace() }

    private fun readCmdline(): String? =
        try {
            parseCmdline(File(CMDLINE).inputStream().use { it.readBytes() })
        } catch (e: Exception) {
            Log.w(TAG, "cannot read the process name: ${e.javaClass.simpleName}")
            null
        }

    private fun startActiveServerHooks() {
        AppCoroutines.applicationScope.launch {
            ActiveServer.serverId.collect { serverId ->
                if (serverId != null) {
                    try {
                        val epoch = LibraryGraph.serverChangeCounter.current(serverId)
                        LibraryGraph.bookmarkPosition.migrate(serverId, epoch)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "resume position recovery failed: ${e.javaClass.simpleName}")
                    }
                    LibraryGraph.requestOutboxWork()
                    LibraryGraph.requestFavoriteFlush()
                    LibraryGraph.requestPlayFlush()
                    assignLegacyPlaylists(serverId)
                }
            }
        }
    }

    // Plays queued while the server was out of reach go out whenever offline mode ends (SYNC-003),
    // and so do the downloads that waited or failed (OTH-09).
    @OptIn(UnstableApi::class)
    private fun startPlayFlushOnReconnect() {
        AppCoroutines.applicationScope.launch {
            // NetworkGraph.reconnects, not offlineMode.reconnects: it is the same count but builds nothing.
            // Offline mode must not be built at app start: NetworkGraph is one object per JVM, and building
            // the connectivity monitor on the first Application (in a Robolectric run: whichever test starts
            // first) would leave offline mode on for every later test.
            flushOnReconnect(NetworkGraph.reconnects) {
                deliverProduction(retryDownloads = { DownloadUtil.onReconnect(App.getContext()) })
            }
        }
    }

    private suspend fun deliverProduction(
        retryDownloads: () -> Unit = {},
        requestFavoriteFlush: () -> Unit = { LibraryGraph.favoriteOutboxProcessor.onReconnect() },
    ) = deliverOnReconnect(
        activeServer = ActiveServer::current,
        makeRetryDue = { serverId, now -> LibraryGraph.outboxStore.makeRetryDue(serverId, now) },
        requestFavoriteFlush = requestFavoriteFlush,
        requestOutboxWork = LibraryGraph::requestOutboxWork,
        requestPlayFlush = LibraryGraph::requestPlayFlush,
        retryDownloads = retryDownloads,
    )

    /**
     * The same delivery as a counted reconnect (rows backed off become due, likes start their budget again, the outbox
     * and play work is requested) for the moments the server is known to answer but no reconnect is counted: "Try
     * again" in the problem sheet, a pull-to-refresh that got an answer, a fixed server address (COR-34, P3-B-01). A
     * 502, 503, 504, 429 or a redirect never takes the app offline, so nothing else would send the rows after the
     * worker's passes. Returns at once; it retries no downloads.
     */
    @JvmStatic
    fun deliverNow() {
        AppCoroutines.applicationScope.launch {
            try {
                deliverProduction()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "delivery on request failed: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * What one counted reconnect does (OUX-3.06): the active server's backed-off rows become due now
     * (except an uncertain play's one-hour retry, which keeps its time), likes are flushed in-process (their failure budget starts again), then the outbox work and the
     * play flush are requested. The order matters: work requested before the rows are due would skip
     * them. A failure of the first step is logged and does not stop the requests.
     */
    internal suspend fun deliverOnReconnect(
        activeServer: () -> String?,
        makeRetryDue: suspend (String, Long) -> Int,
        requestFavoriteFlush: () -> Unit,
        requestOutboxWork: () -> Unit,
        requestPlayFlush: () -> Unit,
        retryDownloads: () -> Unit = {},
        now: () -> Long = System::currentTimeMillis,
    ) {
        val serverId = activeServer()
        if (serverId != null) {
            try {
                makeRetryDue(serverId, now())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "retry rows not made due: ${e.javaClass.simpleName}")
            }
        }
        requestFavoriteFlush()
        requestOutboxWork()
        requestPlayFlush()
        // The downloads that waited may run, and the ones that failed are sent again (OTH-09). Last: a
        // failure here must not keep the outboxes from their requests above.
        try {
            retryDownloads()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "downloads not retried: ${e.javaClass.simpleName}")
        }
    }

    // A request that gets an answer again after a gateway error delivers what waits (COR-46): the automatic window of
    // the wake-up may be over by then, and a 502, 503 or 504 never takes the app offline, so no reconnect is counted.
    private fun startDeliveryOnGatewayCleared() {
        AppCoroutines.applicationScope.launch {
            deliverOnGatewayCleared(NetworkGraph.serverReachability.gatewayCleared, ActiveServer::current) {
                // Not the reconnect's reset: the likes keep their attempt counts (COR-47, G-01).
                deliverProduction(requestFavoriteFlush = { LibraryGraph.favoriteOutboxProcessor.onGatewayCleared() })
            }
        }
    }

    /** The least time between two deliveries started by a cleared gateway error, for one server. */
    internal const val GATEWAY_CLEARED_FLOOR_MILLIS = 5 * 60_000L

    /**
     * True when a cleared gateway error may deliver now: no delivery of this kind ran for the server in the last
     * [GATEWAY_CLEARED_FLOOR_MILLIS] ([lastAt] null: none yet, so the first clear after an outage delivers at once).
     * The floor only suppresses repeats, so a proxy that answers 502 to writes alone does not restart the likes' budget
     * at every 2xx read. A clock that went back counts as due.
     */
    internal fun gatewayDeliveryDue(lastAt: Long?, now: Long): Boolean =
        lastAt == null || now - lastAt !in 0 until GATEWAY_CLEARED_FLOOR_MILLIS

    /**
     * Calls [deliver] for each id of [cleared] that is the active server's, at most once per
     * [GATEWAY_CLEARED_FLOOR_MILLIS] per server (the floor is kept in memory). Never returns. The production [deliver]
     * makes the rows due and flushes once without the counted reconnect's reset of the likes' attempts
     * (`FavoriteOutboxProcessor.onGatewayCleared`; outbox rows keep theirs through `makeRetryDue`), so the wake-up's own
     * ping that clears a write-only gateway error cannot start the likes' 8 attempts again.
     */
    internal suspend fun deliverOnGatewayCleared(
        cleared: Flow<String>,
        activeServer: () -> String?,
        now: () -> Long = System::currentTimeMillis,
        deliver: suspend () -> Unit,
    ) {
        val lastAt = HashMap<String, Long>()
        cleared.collect { serverId ->
            if (serverId != activeServer()) return@collect
            val t = now()
            if (!gatewayDeliveryDue(lastAt[serverId], t)) return@collect
            lastAt[serverId] = t
            try {
                deliver()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "delivery after a gateway error failed: ${e.javaClass.simpleName}")
            }
        }
    }

    // Changes paused for sign-in go back to pending once at start and whenever the sign-in flag clears.
    // `ServerReachability` alone is built here: it needs no connectivity monitor and no offline mode.
    private fun startOutboxAuthResume() {
        AppCoroutines.applicationScope.launch {
            LibraryGraph.outboxAuthResume.run()
        }
    }

    /**
     * Calls [flush] for every rise of [reconnects] after the value it starts with (the count of
     * leaves of offline mode, see `OfflineMode.reconnects` and `NetworkGraph.reconnects`). The first value is the baseline: it
     * says nothing about a reconnect that happened before. Never returns.
     */
    internal suspend fun flushOnReconnect(reconnects: StateFlow<Long>, flush: suspend () -> Unit) {
        reconnects.drop(1).collect {
            try {
                flush()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "flush on reconnect failed: ${e.javaClass.simpleName}")
            }
        }
    }

    // Fills the server profile for the first active server and for every change of it (ARCH-004).
    private fun startServerProfileRefresher() {
        ServerProfileRefresher().start()
    }

    private suspend fun assignLegacyPlaylists(serverId: String) {
        try {
            LibraryGraph.legacyPlaylistAssigner.assign(serverId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "legacy playlist assignment failed: ${e.javaClass.simpleName}")
        }
    }

    private fun startBackgroundSync() {
        LibraryGraph.backgroundSyncController.start()
    }

}
