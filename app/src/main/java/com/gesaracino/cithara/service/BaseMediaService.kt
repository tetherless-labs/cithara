package com.gesaracino.cithara.service

import android.app.PendingIntent
import android.app.PendingIntent.FLAG_IMMUTABLE
import android.app.PendingIntent.FLAG_UPDATE_CURRENT
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Resources
import android.net.NetworkCapabilities
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.media3.common.*
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import androidx.media3.session.*
import androidx.media3.session.MediaSession.ControllerInfo
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.core.network.NetworkSnapshot
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.SignedInAccount
import com.gesaracino.cithara.equalizer.BuiltinBackend
import com.gesaracino.cithara.equalizer.EqualizerBackend
import com.gesaracino.cithara.equalizer.EqualizerManager
import com.gesaracino.cithara.equalizer.ExternalBackend
import com.gesaracino.cithara.equalizer.DefaultBackend
import com.gesaracino.cithara.equalizer.ParametricBackend
import com.gesaracino.cithara.equalizer.ParametricEqAudioProcessor
import androidx.mediarouter.media.MediaRouter
import com.gesaracino.cithara.repository.QueueRepository
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.utils.CacheUtil
import com.gesaracino.cithara.upnp.UpnpControlPoint
import com.gesaracino.cithara.upnp.UpnpDevice
import com.gesaracino.cithara.upnp.UpnpPlayer
import com.gesaracino.cithara.upnp.UpnpRouteProvider
import com.gesaracino.cithara.upnp.UpnpRoutesGate
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.ui.feedback.PlaybackFailureText
import com.gesaracino.cithara.util.*
import com.gesaracino.cithara.util.SleepTimerManager
import com.gesaracino.cithara.widget.ScreenWatcher
import com.gesaracino.cithara.widget.WidgetTickPolicy
import com.gesaracino.cithara.widget.WidgetUpdateManager
import com.google.common.util.concurrent.FutureCallback
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

private const val TAG = "BaseMediaService"

@UnstableApi
open class BaseMediaService : MediaLibraryService(), MediaManager.QueueTarget {
    companion object {
        const val ACTION_BIND_EQUALIZER = "com.gesaracino.cithara.service.BIND_EQUALIZER"
        const val ACTION_EQUALIZER_UPDATED = "com.gesaracino.cithara.service.EQUALIZER_UPDATED"
        const val ACTION_RELOAD_EQUALIZER = "com.gesaracino.cithara.service.ACTION_RELOAD_EQUALIZER"
        private const val PREWARM_WINDOW_SIZE = 5
        private const val REMAP_DEBOUNCE_MS = 500L
        var activeBrowserCount = 0

        // The running service's rule, for the "Undo" of the app's screens, which only have the items. Main thread.
        private var foreignItem: ((MediaItem) -> Boolean)? = null

        @JvmStatic
        fun isOfAnotherAccount(item: MediaItem): Boolean = foreignItem?.invoke(item) == true
    }

    /** The notices sent as session errors: texts and codes live in [SessionNotices]. */
    private val notices by lazy { SessionNotices(this) }

    protected lateinit var exoplayer: ExoPlayer
    protected lateinit var mediaLibrarySession: MediaLibrarySession

    /** The player the service drives: ExoPlayer, Cast or UPnP. The session holds [wrap] of it, never this one. */
    private lateinit var currentPlayer: Player

    /**
     * The session's current player, unwrapped. Every identity or type check of the service (`=== exoplayer`,
     * `is UpnpPlayer`) and every call that is the service's own reads this, never the session's own player,
     * which is the [CarErrorTextPlayer] around it.
     */
    protected val sessionPlayer: Player get() = currentPlayer

    // One wrapper per player, so a listener added and removed through the session's player meets the same object.
    private val sessionWrappers = java.util.IdentityHashMap<Player, CarErrorTextPlayer>()

    /** The player the session is given for [player]: its error carries the sentence the phone shows. */
    private fun wrap(player: Player): CarErrorTextPlayer =
        sessionWrappers.getOrPut(player) { CarErrorTextPlayer(player, ::genericFailureText, ::failureText) }.also {
            it.named = ::named
            // Only a Cast receiver gives back a queue the app did not keep, which can be another account's.
            if (player !== exoplayer && player !is UpnpPlayer) it.shown = ::withoutForeignData
        }

    /**
     * Releases a UPnP player and drops its wrapper, whose listener on it the release removed. The ExoPlayer's and the
     * Cast player's wrappers are kept for the service's life: both players live as long.
     */
    private fun releaseUpnpPlayer(player: UpnpPlayer) {
        player.release()
        sessionWrappers.remove(player)
    }

    /** The sentence for a failure whose own sentence could not be built: the phone's one for an unclassified failure. */
    private fun genericFailureText(): String = PlaybackFailureText.text(this, PlaybackFailureReason.OTHER, null)

    private fun failureText(error: PlaybackException): String =
        PlaybackFailureText.text(
            this,
            PlaybackFailure.reasonOf(error, deviceOnline()),
            PlaybackFailure.subsonicCodeOf(error)
        )
    protected var sessionCallback: MediaLibrarySession.Callback? = null
    private var upnpRouteProvider: UpnpRouteProvider? = null
    private var upnpPlayer: UpnpPlayer? = null
    private lateinit var bitmapLoader: SyncBitmapLoader
    private lateinit var networkWatcher: NetworkWatcher

    // Collects the app's connectivity snapshot for this service only; cancelled in releaseNetworkCallback.
    private var networkScope: CoroutineScope? = null
    private lateinit var equalizerManager: EqualizerManager
    private val parametricEqProcessor = ParametricEqAudioProcessor()
    private val widgetUpdateHandler = Handler(Looper.getMainLooper())
    private var widgetTickScheduled = false
    private var resumeSaveScheduled = false
    // The screen state the tick follows; only kept up to date while the screen watcher runs.
    private var screenInteractive = true
    // Lazy: a service has no context until it is attached.
    private val screenWatcher by lazy { ScreenWatcher(this) { interactive -> onScreenChanged(interactive) } }
    // Set in onDestroy. restorePlayerFromQueue maps the saved queue on a background thread and
    // posts the player calls back to this handler; if the service is destroyed mid map (the app
    // swiped away during launch), that post must not touch the now released player.
    @Volatile private var serviceDestroyed = false
    private var lastResumeSaveAt = 0L
    private var finishedMediaId: String? = null
    // A player and the (window uid, media id) of every item it still showed when a hand-over loaded a queue into it,
    // until it reports one of them removed or the next hand-over. They are from before, so nothing it reports about
    // them is recorded or sent.
    private var held: Pair<Player, Set<Pair<Any, String>>>? = null
    // The name of the last hand-over, and whether it loaded a queue: only then is an item under another name from an
    // earlier queue. A Cast receiver is sent this name with an item added after the hand-over.
    protected var handOverName = HandOverName.random()
        private set
    private var handOverLoadedAQueue = false

    // The reader of the phone's saved queue for [restoreSavedQueueAround]; a test holds it back.
    @VisibleForTesting
    internal var savedQueueSource: () -> SavedQueueSource = SavedQueueSource::production
    // One "now playing" notice per song, not one per rebuffer or pause (see NowPlayingGate).
    private val nowPlayingGate = NowPlayingGate()
    private val resumeSaveRunnable = object : Runnable {
        override fun run() {
            val player = sessionPlayer
            if (!player.isPlaying) {
                resumeSaveScheduled = false
                return
            }
            // Keep the resume point (and server bookmark) live during playback so it
            // never sits stale if a track is let to play without pausing or switching.
            lastResumeSaveAt = SystemClock.elapsedRealtime()
            saveResumePoint(player, player.currentMediaItem, currentWindowUid(player), player.currentPosition)
            widgetUpdateHandler.postDelayed(this, ResumeSaveSchedule.INTERVAL_MS)
        }
    }

    // The widget's clock: only the times and the progress, and only while it can be seen.
    private val widgetTickRunnable = object : Runnable {
        override fun run() {
            val player = sessionPlayer
            if (!WidgetTickPolicy.shouldTick(player.isPlaying, WidgetUpdateManager.hasWidgets(this@BaseMediaService), screenInteractive)) {
                widgetTickScheduled = false
                return
            }
            val position = player.currentPosition.takeIf { it != C.TIME_UNSET } ?: 0L
            val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
            WidgetUpdateManager.tick(this@BaseMediaService, position, duration)
            widgetUpdateHandler.postDelayed(this, WIDGET_TICK_INTERVAL_MS)
        }
    }

    private val radioHeaderCheckExecutor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
    private var radioHeaderCheckScheduled = false
    private var radioHeaderCheckFuture: ScheduledFuture<*>? = null
    private val radioHeaderCheckRunnable = Runnable {
        checkRadioHttpHeaders()
    }

    private val queueSyncHandler = Handler(Looper.getMainLooper())
    private var hasPlayedSinceRestore = false
    // The changes of the saved queue asked for when the player's entries last changed.
    private var queueChangesSeen = QueueRepository.changeRequests()
    // Every save of the play queue to the server goes through this one debounce (changes of the
    // queue, seeks, skips and the pause): a burst of triggers sends one save, once it has been quiet
    // (Ampache keeps no current song for a save within 2 s of the previous one, FU-84). A pending
    // save is flushed in onDestroy.
    private val queueSaves: QueueSaveScheduler = QueueSaveScheduler(
        handler = queueSyncHandler,
        canSave = { !serviceDestroyed && Preferences.isSyncronizationEnabled() && hasPlayedSinceRestore },
        save = { saveQueueNow() },
        afterTimerSave = {
            if (sessionPlayer.isPlaying) queueSaves.schedule(Constants.QUEUE_SYNC_INTERVAL_MS)
        },
    )
    private val binder = LocalBinder()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RELOAD_EQUALIZER -> reloadEqualizer()
        }
        return super.onStartCommand(intent, flags, startId)
    }

    open fun playerInitHook() {
        initializeExoPlayer()
        initializeMediaLibrarySession(exoplayer)
        initializePlayerListener(exoplayer)
        initializeSleepTimer()
        setPlayer(null, exoplayer)
    }

    open fun getMediaLibrarySessionCallback(): MediaLibrarySession.Callback {
        // The service itself, not its base context, so the labels follow a language chosen while it runs.
        return BaseSessionCallback(this, this)
    }

    /**
     * The upcoming items after the signed-in server's password or token pair was replaced (an edit of its form): their
     * stream addresses carry the old pair, which the server now refuses. Same rules as [updateMediaItems], so the
     * current song is not touched. A downloaded song is left alone: the download cache finds it by the very address it
     * was stored under, so giving it new credentials would hide the file.
     */
    private fun refreshQueueCredentials(player: Player) {
        updateMediaItems(player) { old ->
            val songId = old.requestMetadata.extras?.getString("id")
            if (songId != null && MappingUtil.getCachedDownloads().containsKey(songId)) return@updateMediaItems old
            val client = App.getSubsonicClientInstance(false)
            val fresh = QueueCredentials.refreshed(old.requestMetadata.mediaUri?.toString(), client.url, client.params)
                ?: return@updateMediaItems old
            val uri = android.net.Uri.parse(fresh)
            old.buildUpon()
                .setUri(uri)
                .setRequestMetadata(old.requestMetadata.buildUpon().setMediaUri(uri).build())
                .build()
        }
    }

    // Registered while the service lives (see QueueRemapSignals); the edit runs in another activity of the same process.
    private val credentialsChangedSignal = Runnable {
        // Read on the caller's thread, when it happens: with no session left, the queue is not given to another one.
        val signedOut = ActiveServer.current() == null
        widgetUpdateHandler.post {
            if (serviceDestroyed) return@post
            if (signedOut) endPlayback(sessionPlayer) else refreshQueueCredentials(sessionPlayer)
        }
    }

    // As signing out from the screens does.
    private fun endPlayback(player: Player) {
        player.pause()
        player.stop()
        player.clearMediaItems()
    }

    fun updateMediaItems(player: Player, map: (MediaItem) -> MediaItem = { MappingUtil.mapMediaItem(it) }) {
        Log.d(TAG, "update items")
        // Re-resolve per-network stream URLs (maxBitRate/format) for the queue WITHOUT
        // interrupting the currently-playing track. The previous implementation called
        // clearMediaItems() + setMediaItems() over the live player, which discards the
        // active item's forward buffer and forces a re-prepare on every WiFi<->cellular
        // switch — an audible ~0.5s gap (and, on some devices, the failed re-prepare that
        // #682 recovers from). Instead, replace only items after the current one, from the
        // first to the last whose resolved URI changed, so the active item is never touched while
        // upcoming tracks still pick up the new network's transcoding settings.

        // Threading: the heavy computation (MappingUtil + isDownloaded) runs on a background
        // thread to avoid blocking the main thread. Only items from current+1 onward are
        // processed — already-played items are skipped. replaceMediaItems() is dispatched back
        // to the main thread via widgetUpdateHandler. The guard i < player.mediaItemCount protects
        // against queue changes during the background computation.

        val current = player.currentMediaItemIndex
        if (current == C.INDEX_UNSET) return
        val askedBy = SignedInAccount.current()

        // read all items
        val itemsToProcess = (current + 1 until player.mediaItemCount).map { i ->
            Pair(i, player.getMediaItemAt(i))
        }
        if (itemsToProcess.isEmpty()) return

        val delegate = Executors.newSingleThreadExecutor()
        val executor = MoreExecutors.listeningDecorator(delegate)
        val future: ListenableFuture<List<Pair<Int, MediaItem>>> = executor.submit(Callable {
            itemsToProcess.mapNotNull { (i, old) ->
                val mapped = map(old)
                if (mapped.requestMetadata.mediaUri != old.requestMetadata.mediaUri) {
                    Pair(i, mapped)
                } else null
            }
        })
        delegate.shutdown()

        Futures.addCallback(future, object : FutureCallback<List<Pair<Int, MediaItem>>> {
            override fun onSuccess(updates: List<Pair<Int, MediaItem>>) {
                widgetUpdateHandler.post {
                    if (serviceDestroyed) return@post
                    // An answer that arrives after a change of account is for the account that asked, and is dropped.
                    if (!SignedInAccount.isInUse(askedBy)) return@post
                    val valid = updates.filter { (i, mapped) ->
                        i > player.currentMediaItemIndex
                            && i < player.mediaItemCount
                            && player.getMediaItemAt(i).mediaId == mapped.mediaId
                            && !isHeld(player, windowUid(player, i), player.getMediaItemAt(i))
                    }
                    if (valid.isEmpty()) return@post
                    val byIndex = valid.associate { (i, mapped) -> i to named(mapped) }
                    val from = valid.first().first
                    val to = valid.last().first + 1
                    val items = (from until to).map { byIndex[it] ?: withoutForeignData(player.getMediaItemAt(it)) }
                    if (items.all { it.localConfiguration != null }) {
                        player.replaceMediaItems(from, to, items)
                    } else {
                        byIndex.forEach { (i, mapped) -> player.replaceMediaItem(i, mapped) }
                    }
                }
            }
            override fun onFailure(t: Throwable) {
                Log.e(TAG, "updateMediaItems failed", t)
            }
        }, MoreExecutors.directExecutor())
    }

    // --- Songs that became playable from the phone after they were queued (OUX-3.02) ---

    // One re-map for a burst of events (an album's downloads complete one after the other).
    private val remapStoredRunnable = Runnable {
        if (!serviceDestroyed) remapStoredItems(sessionPlayer)
    }
    // Its thread starts with the first task.
    private val remapExecutor = Executors.newSingleThreadExecutor()
    private val downloadCompletedSignal = QueueRemapSignals.Listener { serverId ->
        if (serverId == ActiveServer.current()) requestStoredRemap()
    }
    private val offlineObserver = Observer<Boolean> { offline -> if (offline) requestStoredRemap() }
    private var offlineSource: LiveData<Boolean>? = null

    /** Schedules [remapStoredItems]; callable from any thread. */
    private fun requestStoredRemap() {
        widgetUpdateHandler.removeCallbacks(remapStoredRunnable)
        widgetUpdateHandler.postDelayed(remapStoredRunnable, REMAP_DEBOUNCE_MS)
    }

    /**
     * Gives the queued songs that are on the phone (a completed download or a folder file) the address of that copy.
     * A song downloaded after it was queued keeps the stream address it was queued with, whose cache key never
     * matches the download, so it would fail offline while the queue shows its download badge. Only items whose
     * address changes are replaced, and the current item only when [QueueRemapPlan] allows it (never while it plays).
     * Main thread; the lookups run on [remapExecutor].
     */
    private fun remapStoredItems(player: Player) {
        if (serviceDestroyed || player.mediaItemCount == 0) return
        val serverId = ActiveServer.current() ?: return
        val items = (0 until player.mediaItemCount).map { i -> Pair(i, player.getMediaItemAt(i)) }
        remapExecutor.execute {
            val mapped = HashMap<Int, MediaItem>()
            val proposals = try {
                storedProposals(serverId, items, mapped)
            } catch (e: RuntimeException) {
                Log.e(TAG, "remapStoredItems failed", e)
                return@execute
            }
            if (proposals.isEmpty()) return@execute
            widgetUpdateHandler.post { applyStoredRemap(player, proposals, mapped) }
        }
    }

    private fun storedProposals(serverId: String, items: List<Pair<Int, MediaItem>>, mapped: MutableMap<Int, MediaItem>): List<RemapProposal> {
        val entries = items.mapNotNull { (i, item) ->
            val uri = item.requestMetadata.mediaUri
            val type = item.mediaMetadata.extras?.getString("type", "")
            val isRadio = type == Constants.MEDIA_TYPE_RADIO || item.mediaId.startsWith("ir-")
            if (isRadio || uri == null || uri.scheme == "file" || uri.scheme == "content") null
            else MappingUtil.mapToStoredChild(item)?.let { Triple(i, item, it) }
        }
        if (entries.isEmpty()) return emptyList()
        // The table memo may predate the completion that triggered this.
        MappingUtil.invalidateDownloadCache()
        val stored = OfflinePlayability.create(this).storedOnPhone(serverId, entries.map { it.third })
        return entries.filter { it.third.id in stored }.mapNotNull { (i, old, child) ->
            // An episode keeps its media id and extras (it is not turned into a song item); only its address changes.
            val new = if (isMediaType(old, Constants.MEDIA_TYPE_PODCAST, "podcastepisode")) {
                val copy = MappingUtil.storedCopyUri(child) ?: return@mapNotNull null
                EpisodeStorage.readdress(old, copy)
            } else {
                MappingUtil.mapMediaItem(child)
            }
            mapped[i] = new
            RemapProposal(i, old.mediaId, old.requestMetadata.mediaUri?.toString(), new.requestMetadata.mediaUri?.toString(), true)
        }
    }

    private fun applyStoredRemap(player: Player, proposals: List<RemapProposal>, mapped: Map<Int, MediaItem>) {
        // The queue may have changed during the lookups.
        if (serviceDestroyed || player !== sessionPlayer) return
        val live = proposals.filter { p ->
            p.index < player.mediaItemCount && player.getMediaItemAt(p.index).let {
                it.mediaId == p.mediaId && it.requestMetadata.mediaUri?.toString() == p.oldUri
                    && !isHeld(player, windowUid(player, p.index), it)
            }
        }
        val current = player.currentMediaItemIndex
        val mayChange = QueueRemapPlan.currentMayChange(player.isPlaying, player.playbackState, player.playerError != null)
        val chosen = QueueRemapPlan.select(live, current, mayChange)
        if (chosen.isEmpty()) return
        val position = player.currentPosition

        // Runs of neighbouring items in one call each; an item in between that is not changed is never touched.
        var run = ArrayList<RemapProposal>()
        fun flush() {
            if (run.isEmpty()) return
            val items = run.map { named(mapped.getValue(it.index)) }
            if (items.all { it.localConfiguration != null }) {
                player.replaceMediaItems(run.first().index, run.last().index + 1, items)
            } else {
                run.forEachIndexed { i, p -> player.replaceMediaItem(p.index, items[i]) }
            }
            run = ArrayList()
        }
        for (p in chosen) {
            if (run.isNotEmpty() && p.index != run.last().index + 1) flush()
            run.add(p)
        }
        flush()

        if (chosen.any { it.index == current }) {
            // Replacing the current item starts it over: back to where it was, and a failed player tries again now.
            player.seekTo(current, position)
            if (player === exoplayer) recovery.onNetworkChanged(player)
        }
    }

    // MediaManager.QueueTarget: null once the service is destroyed, so a queue edit that
    // arrives after that is dropped instead of reaching a released player.
    override fun livePlayer(): Player? = if (serviceDestroyed) null else sessionPlayer

    override fun named(items: List<MediaItem>): List<MediaItem> = items.map(::named)

    // "Play next" under shuffle: items are inserted at current+1 on the timeline, and the
    // service splices them into shuffle position current+1. Inserts land asynchronously,
    // so requests are queued and applied from onTimelineChanged once each target count is visible.
    private data class PlayNextRequest(val insertPos: Int, val count: Int, val target: Int)
    private val playNextQueue = ArrayDeque<PlayNextRequest>()

    override fun requestPlayNextFixup(insertPos: Int, count: Int, target: Int) {
        if (insertPos < 0 || count <= 0 || target < 0) return
        playNextQueue.addLast(PlayNextRequest(insertPos, count, target))
        tryApplyPlayNextFixup()
    }

    private fun tryApplyPlayNextFixup() {
        val player = exoplayer
        while (playNextQueue.isNotEmpty()) {
            val req = playNextQueue.first()
            if (player.mediaItemCount < req.target) return  // insert not visible yet — wait for onTimelineChanged
            if (player.mediaItemCount != req.target) {       // count drifted — drop the stale request
                playNextQueue.removeFirst()
                continue
            }
            if (!player.shuffleModeEnabled) {                // timeline == play order; nothing to fix
                playNextQueue.removeFirst()
                continue
            }
            val current = player.currentMediaItemIndex
            if (current == C.INDEX_UNSET || req.insertPos + req.count > req.target) {
                playNextQueue.removeFirst()
                continue
            }

            // Build the current shuffle order minus the new items, then splice them in after current.
            val timeline = player.currentTimeline
            val base = ArrayList<Int>(req.target)
            var w = timeline.getFirstWindowIndex(true)
            while (w != C.INDEX_UNSET) {
                if (w < req.insertPos || w >= req.insertPos + req.count) base.add(w)
                w = timeline.getNextWindowIndex(w, Player.REPEAT_MODE_OFF, true)
            }
            val curPos = base.indexOf(current)
            if (curPos < 0) {
                playNextQueue.removeFirst()
                continue
            }

            val newOrder = ArrayList<Int>(req.target)
            newOrder.addAll(base)
            for (j in 0 until req.count) {
                newOrder.add(curPos + 1 + j, req.insertPos + j)
            }
            player.shuffleOrder = DefaultShuffleOrder(newOrder.toIntArray(), Random.nextLong())
            Log.d(TAG, "playNextFixup: ${req.count} item(s) moved to shuffle position ${curPos + 1}")
            playNextQueue.removeFirst()
        }
    }

    fun restorePlayerFromQueue(player: Player) {
        if (player.mediaItemCount > 0) return

        // Map off the main thread: mapMediaItems does a blocking lookup per song, so a
        // large saved queue froze the UI on launch (#600).
        Thread {
            while (ConnectionUtil.pingsOutstanding()) {
                if (serviceDestroyed) return@Thread
                Thread.sleep(25)
            }

            val askedBy = SignedInAccount.current()
            // The same queue and resume point a headset or car button resumes (onPlaybackResumption).
            val saved = SavedQueueSource.production().load() ?: return@Thread
            val mediaItems = saved.mediaItems
            val lastIndex = saved.startIndex
            val lastPosition = saved.startPositionMs

            widgetUpdateHandler.post {
                // onDestroy may have released the player while this queue was still mapping, and
                // the mediaItemCount check below cannot detect a released player, so bail first.
                if (serviceDestroyed) return@post
                if (player.mediaItemCount > 0) return@post
                // An answer that arrives after a change of account is for the account that asked, and is dropped. The new one's queue is read.
                if (!SignedInAccount.isInUse(askedBy)) {
                    restorePlayerFromQueue(player)
                    return@post
                }
                player.setMediaItems(mediaItems.map(::named), lastIndex, lastPosition)
                player.prepare()
                updateWidget(player)
            }
        }.start()
    }

    private var lastRadioArtist: String? = null
    private var lastRadioTitle: String? = null

    internal var stoppedSinceError = false

    // Re-prepares the phone's own player after a recoverable network error (#682), within a retry
    // budget (BAT-01). The first retry is posted, never run inside the error callback.
    // With no network it schedules nothing: the network-change hook retries (OUX-3.04).
    private val recovery = PlaybackRecovery(
        widgetUpdateHandler,
        { !serviceDestroyed && !stoppedSinceError },
        hasNetwork = { runCatching { NetworkGraph.offlineMode.isDeviceConnected() }.getOrDefault(true) },
        lastAnswerAt = { answerMeter?.lastAnswerAt },
        onGiveUp = { onConnectivityGiveUp(it) },
        onWaitOpened = { player, connecting -> onWaitOpened(player, connecting) },
    )

    /** When playback data last came from the network: the recovery's proof that the server answers. */
    private var answerMeter: ServerAnswerMeter? = null

    // --- The current song's own copy on the phone, and the failures the person is told about ---
    //
    // The phone's player moves through a bounded state machine (PlaybackRecovery): Connecting (8 s), Reconnecting
    // (12 s), then paused with a notice. The song is never replaced by another one. What the service adds:
    // - an error that can be mended: the song's copy on the phone is played first, otherwise the recovery retries;
    // - a start known to be offline: the song plays from the phone, loads if it needs nothing from the server, or
    //   fails at once;
    // - a give-up: the song's copy on the phone plays (local fallback), otherwise the failure is reported.

    /** What the lookups off the main thread found about the current item. */
    private class CurrentLookup(val playable: Boolean, val remap: List<RemapProposal>, val mapped: Map<Int, MediaItem>) {
        val hasProposal: Boolean get() = remap.isNotEmpty()
    }

    /** Media ids of the current items already played from their copy on the phone in this episode (one try each). */
    private val storedCopyTried = HashSet<String>()

    private fun isMediaType(item: MediaItem, vararg types: String): Boolean =
        item.mediaMetadata.extras?.getString("type", "") in types

    /**
     * Whether [item] plays with no server, and the proposal that gives it the address of its copy on the phone.
     * Blocking (Room, Media3's index, the cache): off the main thread. Radio stations have neither. A podcast
     * episode is looked up by its stream id ([EpisodeStorage]) and keeps its media id and extras when re-addressed.
     */
    private fun lookupCurrent(serverId: String?, item: MediaItem, index: Int, withPlayable: Boolean): CurrentLookup {
        val uri = item.requestMetadata.mediaUri ?: item.localConfiguration?.uri
        val isRadio = isMediaType(item, Constants.MEDIA_TYPE_RADIO) || item.mediaId.startsWith("ir-")
        if (isRadio) return CurrentLookup(false, emptyList(), emptyMap())
        if (uri != null && (uri.scheme == "file" || uri.scheme == "content")) return CurrentLookup(true, emptyList(), emptyMap())
        val mapped = HashMap<Int, MediaItem>()
        var remap: List<RemapProposal> = emptyList()
        val decision = EpisodeStorage.decide(
            isRadio = false,
            oldUri = uri?.toString(),
            scheme = uri?.scheme,
            serverKnown = serverId != null,
            withPlayable = withPlayable,
            storedUri = {
                remap = storedProposals(serverId!!, listOf(Pair(index, item)), mapped)
                    .filter { it.newUri != null && it.newUri != it.oldUri }
                remap.firstOrNull()?.newUri
            },
            playableOffline = {
                MappingUtil.mapToStoredChild(item)?.let { OfflinePlayability.create(this).playableOffline(serverId!!, listOf(it)).isNotEmpty() } == true
            },
        )
        val playable = decision.playable
        return CurrentLookup(playable, remap, mapped)
    }

    /**
     * Looks the current item of [player] up off the main thread and calls [then] on the main thread with the result
     * (null when the lookup failed). [then] must check that the item is still the current one.
     */
    private fun lookupCurrentItem(player: Player, withPlayable: Boolean, then: (CurrentLookup?) -> Unit) {
        val item = player.currentMediaItem ?: return
        val index = player.currentMediaItemIndex
        val serverId = ActiveServer.current()
        if (serviceDestroyed) return
        remapExecutor.execute {
            val lookup = try {
                lookupCurrent(serverId, item, index, withPlayable)
            } catch (e: RuntimeException) {
                Log.e(TAG, "current item lookup failed", e)
                null
            }
            widgetUpdateHandler.post { if (!serviceDestroyed) then(lookup) }
        }
    }

    private fun isStillCurrent(player: Player, item: MediaItem, index: Int): Boolean =
        player.currentMediaItemIndex == index && player.currentMediaItem?.mediaId == item.mediaId

    /**
     * Plays the current song from its copy on the phone: the item gets the address of the copy and the player is
     * prepared with it. The one place where the service prepares a player to play a stored copy. [stopFirst] stops the
     * player first (a re-map replaces the current item only when it is idle or failed), [play] also asks for sound.
     * Returns false, having changed nothing, when the item is no longer the one the lookup was made for.
     */
    private fun playStoredCopy(player: Player, lookup: CurrentLookup, stopFirst: Boolean, play: Boolean): Boolean {
        val proposal = lookup.remap.firstOrNull() ?: return false
        val current = player.currentMediaItem ?: return false
        if (player.currentMediaItemIndex != proposal.index || current.mediaId != proposal.mediaId ||
            current.requestMetadata.mediaUri?.toString() != proposal.oldUri
        ) return false
        storedCopyTried.add(current.mediaId)
        if (stopFirst) player.stop()
        applyStoredRemap(player, lookup.remap, lookup.mapped)
        Log.i(TAG, "The current song is on the phone, playing its copy")
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        if (play) player.play()
        return true
    }

    private fun deviceOnline(): Boolean = runCatching { NetworkGraph.offlineMode.isDeviceConnected() }.getOrDefault(true)

    /** The phone's player failed while the person wants sound. Errors with no play request are not reported. */
    private fun onPhonePlayerError(player: Player, error: PlaybackException) {
        if (!player.playWhenReady) {
            // A restored queue nobody played: no report, no retry.
            recovery.onPlayerError(player, error)
            return
        }
        if (!PlaybackFailure.isRecoverable(error)) {
            recovery.onPlayerError(player, error)
            player.pause()
            reportFailure(player.currentMediaItem?.mediaId, error)
            return
        }
        val item = player.currentMediaItem
        if (item == null || item.mediaId in storedCopyTried) {
            recovery.onPlayerError(player, error)
            return
        }
        val index = player.currentMediaItemIndex
        lookupCurrentItem(player, withPlayable = false) { lookup ->
            // The user or a re-map already moved on: nothing to mend.
            if (player.playerError == null) return@lookupCurrentItem
            val unchanged = isStillCurrent(player, item, index)
            if (unchanged && lookup != null && StoredCopyFallback.shouldPlayStoredCopy(lookup.hasProposal, item.mediaId in storedCopyTried) &&
                playStoredCopy(player, lookup, stopFirst = false, play = false)
            ) return@lookupCurrentItem
            recovery.onPlayerError(player, error)
        }
    }

    private fun reportFailure(mediaId: String?, error: PlaybackException) {
        PlaybackFailureNotices.report(
            mediaId, PlaybackFailure.reasonOf(error, deviceOnline()), PlaybackFailure.subsonicCodeOf(error),
        )
    }

    /**
     * The server did not answer in time. The player stops (it keeps the queue, the position and the error, and
     * releases its loader); then the song's own copy on the phone plays when there is one, otherwise the failure is
     * reported and nothing is retried until the person plays again.
     */
    private fun onConnectivityGiveUp(player: Player) {
        player.pause()
        player.stop()
        val item = player.currentMediaItem
        if (item == null || player !== exoplayer) return
        if (item.mediaId in storedCopyTried) {
            reportConnectivityFailure(item.mediaId)
            return
        }
        val index = player.currentMediaItemIndex
        lookupCurrentItem(player, withPlayable = false) { lookup ->
            // The person may have pressed Play meanwhile: then nothing is ours to do.
            if (!isStillCurrent(player, item, index) || player.playbackState != Player.STATE_IDLE || player.playWhenReady) {
                return@lookupCurrentItem
            }
            if (lookup != null && playStoredCopy(player, lookup, stopFirst = false, play = true)) return@lookupCurrentItem
            reportConnectivityFailure(item.mediaId)
        }
    }

    private fun reportConnectivityFailure(mediaId: String) {
        val reason = if (deviceOnline()) PlaybackFailureReason.SERVER_STOPPED else PlaybackFailureReason.NO_CONNECTION
        PlaybackFailureNotices.report(mediaId, reason, null)
        showStopNotice(notices.playbackStoppedText(), notices.playbackFailed(PlaybackFailureText.text(this, reason, null)))
    }

    /**
     * A wait for the first connection of a song opened. When the app already knows it is offline there is nothing
     * to wait for: the song plays from the phone, loads when it needs nothing from the server, or fails now.
     */
    private fun onWaitOpened(player: Player, connecting: Boolean) {
        if (!connecting || player !== exoplayer || !NetworkGraph.offlineMode.current()) return
        val item = player.currentMediaItem ?: return
        val index = player.currentMediaItemIndex
        lookupCurrentItem(player, withPlayable = true) { lookup ->
            if (lookup == null) return@lookupCurrentItem // the deadline decides
            if (!isStillCurrent(player, item, index) || !player.playWhenReady || player.playbackState == Player.STATE_READY) {
                return@lookupCurrentItem
            }
            when (StoredCopyFallback.startOutcome(true, lookup.playable, lookup.hasProposal, item.mediaId in storedCopyTried)) {
                StoredCopyFallback.StartOutcome.PLAY_STORED_COPY ->
                    playStoredCopy(player, lookup, stopFirst = true, play = false)
                StoredCopyFallback.StartOutcome.LET_IT_LOAD -> Unit
                StoredCopyFallback.StartOutcome.GIVE_UP -> {
                    // Tried: the give-up does not look for a copy again.
                    storedCopyTried.add(item.mediaId)
                    recovery.giveUpNow(player)
                }
            }
        }
    }

    /** The offline notice the media notification shows in place of the artist (OUX-3.04, COR-26). */
    private val offlineNotice = PlaybackNotice()

    /** One line for the notification and the cars (a session error carries it to every controller). */
    private fun sendPlaybackNotice(error: SessionError) {
        // A notice may follow a raw stop() in the same message: ask the session's wrapper to read the player again
        // before the notice (invalidateState, documented for changes independent of Player method calls). The notice
        // does not depend on when that is observed: it is a session error, not a player state.
        sessionWrappers[currentPlayer]?.refresh()
        sendNotice(mediaLibrarySession, error, TAG)
    }

    /**
     * The song failed and nothing is retried: the notification says so until playback is asked for again or the media item
     * changes ([clearStopNotice]). The session is left without a custom error state, which would block every
     * controller's player commands.
     */
    private fun showStopNotice(message: String, sessionNotice: SessionError) {
        sendPlaybackNotice(sessionNotice)
        offlineNotice.showStop(message)
        runCatching { triggerNotificationUpdate() }
    }

    private fun clearStopNotice(playRequested: Boolean) {
        val cleared = if (playRequested) offlineNotice.onPlayRequested() else offlineNotice.onItemTransition()
        if (!cleared) return
        runCatching { triggerNotificationUpdate() }
    }

    // One lock guard per player this service listened to, so onDestroy can take them all off again.
    private val lockGuards = mutableListOf<Pair<Player, Player.Listener>>()

    fun initializePlayerListener(player: Player) {
        // The Play trial lock for every route that starts playback, wherever the player came from.
        val guard = LockGuardListener(
            player,
            isAllowed = { AppAccess.isPlaybackAllowed() },
            onRefused = {
                (sessionCallback as? BaseSessionCallback)?.tellTrialEndedToAll(mediaLibrarySession)
            },
        )
        player.addListener(guard)
        lockGuards.add(player to guard)
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                // A network switch (WiFi <-> mobile) surfaces here as a source/network
                // error. Without recovery the player goes idle and stays silent until the
                // app is restarted (issue #682). PlaybackRecovery re-prepares to resume from the
                // current position, but only for recoverable IO errors and within a budget, so
                // a permanent failure (bad URL, auth) or a server that never answers can't spin
                // in an endless prepare loop.
                Log.w(TAG, "onPlayerError: ${error.errorCodeName}", error)

                // The phone's player goes through the bounded recovery (it publishes the failure
                // notice when it gives up); Cast and UPnP have no retry.
                if (player === exoplayer) {
                    onPhonePlayerError(player, error)
                } else if (player.playWhenReady) {
                    // Cast and UPnP: no retry, the person is told at once.
                    reportFailure(player.currentMediaItem?.mediaId, error)
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (playWhenReady) {
                    clearStopNotice(playRequested = true)
                    PlaybackFailureNotices.clear()
                }
                if (player === exoplayer) recovery.onPlayWhenReadyChanged(player)
            }

            override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                if (player === exoplayer) recovery.onPlaybackSuppressionReasonChanged(player)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                Log.d(TAG, "onMediaItemTransition" + player.currentMediaItemIndex)
                clearStopNotice(playRequested = false)
                // Another song: the old song's failure is not news. The same song replaced in place keeps its notice.
                if (mediaItem?.mediaId != PlaybackFailureNotices.currentValue()?.mediaId) PlaybackFailureNotices.clear()
                if (player === exoplayer) {
                    applySkipSilence()
                    applyPlaybackSpeed()
                    recovery.onMediaItemTransition(player, mediaItem?.mediaId)
                }
                if (mediaItem == null) return
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) {
                    scheduleQueueSync()
                }
                ReplayGainUtil.applyGain(player, mediaItem)
                try {
                    ReplayGainUtil.prefetchQueueGains(player)
                } catch (t: Throwable) {
                    Log.w(TAG, "prefetchQueueGains failed: $t")
                }

                // --- Add for AA : Constants.AA_START_INDEX if présent ---
                val extras = mediaItem.mediaMetadata.extras
                val startIndex = extras?.getInt(Constants.AA_START_INDEX, -1) ?: -1
                if (startIndex >= 0 ) {
                    val cleanExtras = Bundle(extras).apply {
                        remove(Constants.AA_START_INDEX)
                    }
                    val newMetadata = mediaItem.mediaMetadata.buildUpon()
                        .setExtras(cleanExtras)
                        .build()
                    val currentIdx = player.currentMediaItemIndex
                    if (player is ExoPlayer && currentIdx != C.INDEX_UNSET) {
                        player.replaceMediaItem(
                            currentIdx,
                            mediaItem.buildUpon().setMediaMetadata(newMetadata).build()
                        )
                    }
                    if (startIndex in 0 until player.mediaItemCount && startIndex != currentIdx) {
                        player.seekTo(startIndex, 0L)
                    }
                }
                // --- End add for AA ---
                if ((reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK || reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) &&
                    !showsHeldItem(player)) {
                    MediaManager.setLastPlayedTimestamp(mediaItem, player.currentMediaItemIndex)
                }

                // Safety net: if a track transition fires while end-of-track is armed
                // (e.g. stream with unknown duration that ended before the poller could
                // trigger the fade), abort any in-progress fade and pause immediately.
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO &&
                    SleepTimerManager.getInstance().isEndOfTrack) {
                    SleepTimerManager.getInstance().stopEndOfTrackPoller()
                    SleepTimerManager.getInstance().cancelTimer()
                    player.volume = 1f
                    player.pause()
                }

                // Restart header checks for radio streams when media item changes
                val mediaType = mediaItem.mediaMetadata.extras?.getString("type")
                if (mediaType == Constants.MEDIA_TYPE_RADIO && player.isPlaying) {
                    stopRadioHeaderChecks()
                    scheduleRadioHeaderChecks()
                } else if (mediaType != Constants.MEDIA_TYPE_RADIO) {
                    stopRadioHeaderChecks()
                }

                updateWidget(player)
                QueuePreloader.preload(this@BaseMediaService, player)
                prewarmUpcomingArtwork(player)
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                Log.d(TAG, "onTimelineChanged reason=$reason")
                tryApplyPlayNextFixup()
                try {
                    ReplayGainUtil.prefetchQueueGains(player)
                } catch (t: Throwable) {
                    Log.w(TAG, "prefetchQueueGains failed: $t")
                }
                QueuePreloader.preload(this@BaseMediaService, player)
                prewarmUpcomingArtwork(player)
                // An edited queue is saved with the position last written: a player that is playing, or about to, knows
                // better. A change of the player alone, with no change asked of the saved queue, is not one.
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                    val changes = QueueRepository.changeRequests()
                    if (changes != queueChangesSeen && player.playWhenReady && player.playbackState != Player.STATE_ENDED) {
                        scheduleQueueSync()
                    }
                    queueChangesSeen = changes
                }
            }

            override fun onTracksChanged(tracks: Tracks) {
                Log.d(TAG, "onTracksChanged: " + player.currentMediaItemIndex)
                ReplayGainUtil.setReplayGain(player, tracks)
                val currentMediaItem = player.currentMediaItem
                if (currentMediaItem != null) {
                    val item = MappingUtil.mapMediaItem(currentMediaItem)
                    val fromBefore = isFromBefore(player, currentWindowUid(player), currentMediaItem)
                    // "Now playing" is for media files only: never a radio station or a podcast episode. A held item
                    // is not announced, nor remembered by the gate: the new queue may hold the same song.
                    if (!fromBefore && MediaManager.isScrobbleable(item) && nowPlayingGate.shouldSend(currentMediaItem.mediaId))
                        MediaManager.scrobble(item, false)

                    // An item from before must not start a mix: its ids are not the server's in use.
                    val handled = MediaServiceExtensionRegistry.handler
                        ?.takeUnless { fromBefore }
                        ?.handle(player, currentMediaItem, this@BaseMediaService)
                        ?: false

                    if (!fromBefore && player.nextMediaItemIndex == C.INDEX_UNSET) {
                        val type = currentMediaItem.mediaMetadata.extras?.getString("type")
                        if (PlayerChoiceGate.shouldContinuePlay(
                                Preferences.isContinuousPlayEnabled(), handled, type, currentMediaItem.mediaId)) {
                            MediaManager.continuousPlay(currentMediaItem, this@BaseMediaService)
                        }
                    }
                }

                if (player is ExoPlayer) {
                    // https://stackoverflow.com/questions/56937283/exoplayer-shuffle-doesnt-reproduce-all-the-songs
                    if (MediaManager.justStarted.get()) {
                        Log.d(TAG, "update shuffle order")
                        MediaManager.justStarted.set(false)
                        val shuffledList = IntArray(player.mediaItemCount) { i -> i }
                        shuffledList.shuffle()
                        val index = shuffledList.indexOf(player.currentMediaItemIndex)
                        // swap current media index to the first index
                        if (index > -1 && shuffledList.isNotEmpty()) {
                            val tmp = shuffledList[0]
                            shuffledList[0] = shuffledList[index]
                            shuffledList[index] = tmp
                        }
                        player.shuffleOrder =
                            DefaultShuffleOrder(shuffledList, Random.nextLong())
                    }
                }
            }

            override fun onMetadata(metadata: Metadata) {
                // Handle streaming metadata (ICY, ID3) for radio / streaming content
                val currentItem = player.currentMediaItem ?: return
                val extras = currentItem.mediaMetadata.extras
                if (extras?.getString("type") != Constants.MEDIA_TYPE_RADIO) return

                var artist: String? = null
                var title: String? = null

                // Extract metadata from ICY/ID3/Vorbis
                for (i in 0 until metadata.length()) {
                    when (val entry = metadata[i]) {
                        is IcyInfo -> {
                            entry.title?.let { icyTitle ->
                                val parts = icyTitle.split(" - ", limit = 2)
                                if (parts.size == 2) {
                                    artist = parts[0].trim().ifEmpty { null }
                                    title = parts[1].trim().ifEmpty { null }
                                } else {
                                    title = icyTitle.trim().ifEmpty { null }
                                }
                            }
                        }
                        is TextInformationFrame -> {
                            @Suppress("DEPRECATION")
                            val value = entry.value
                            when (entry.id) {
                                "TPE1" -> if (!value.isNullOrBlank()) artist = value
                                "TIT2" -> if (!value.isNullOrBlank()) title = value
                            }
                        }
                        is VorbisComment -> {
                            @Suppress("DEPRECATION")
                            val value = entry.value
                            when (entry.key) {
                                "ARTIST" -> if (!value.isNullOrBlank()) artist = value
                                "TITLE" -> if (!value.isNullOrBlank()) title = value
                            }
                        }
                    }
                }

                if (artist.isNullOrBlank() && title.isNullOrBlank()) return
                if (artist == lastRadioArtist && title == lastRadioTitle) return // Deduplicate
                
                lastRadioArtist = artist
                lastRadioTitle = title

                // Stop HTTP header checks since we have embedded metadata
                stopRadioHeaderChecks()

                val currentIndex = player.currentMediaItemIndex
                if (currentIndex == C.INDEX_UNSET) return

                val metadataBuilder = currentItem.mediaMetadata.buildUpon()
                val newExtras = Bundle(extras ?: Bundle())

                // Store individual values in extras for UI
                artist?.let { newExtras.putString("radioArtist", it) }
                title?.let { newExtras.putString("radioTitle", it) }

                // Get station name (preserve if already set)
                val stationName = extras?.getString("stationName")
                    ?: currentItem.mediaMetadata.title?.toString()
                    ?: ""
                if (stationName.isNotBlank()) {
                    newExtras.putString("stationName", stationName)
                }

                // Format for notification/player: Title = "Artist - Song", Artist = "Station Name"
                val formattedTitle = when {
                    !artist.isNullOrBlank() && !title.isNullOrBlank() -> "$artist - $title"
                    !title.isNullOrBlank() -> title
                    !artist.isNullOrBlank() -> artist
                    else -> stationName
                }

                metadataBuilder.setTitle(formattedTitle)
                if (stationName.isNotBlank()) {
                    metadataBuilder.setArtist(stationName)
                }

                (player as? ExoPlayer)?.let { exo ->
                    exo.replaceMediaItem(currentIndex, currentItem.buildUpon()
                        .setMediaMetadata(metadataBuilder.setExtras(newExtras).build())
                        .build())
                    updateWidget(exo)
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                Log.d(TAG, "onIsPlayingChanged " + player.currentMediaItemIndex + " isPlaying=" + isPlaying)
                if (isPlaying) {
                    hasPlayedSinceRestore = true
                    storedCopyTried.clear()
                    PlaybackFailureNotices.clear()
                    // Playing again starts a new listening session, except what another player or a held item reports.
                    if (reportsTheSessionsItem(player)) finishedMediaId = null
                }
                if (!isPlaying) {
                    saveResumePoint(
                        player, player.currentMediaItem, currentWindowUid(player),
                        if (player.playbackState == Player.STATE_ENDED) 0L else player.currentPosition
                    )
                } else {
                    val nowPlayingItem = player.currentMediaItem
                    if (nowPlayingItem != null && !showsHeldItem(player) && MediaManager.isScrobbleable(nowPlayingItem) &&
                        nowPlayingGate.shouldSend(nowPlayingItem.mediaId))
                        MediaManager.scrobble(nowPlayingItem, false)
                }
                if (isPlaying) {
                    scheduleResumeSave()
                    scheduleRadioHeaderChecks()
                    scheduleQueueSync()
                } else {
                    stopResumeSave()
                    stopRadioHeaderChecks()
                    // Auto-push the queue + position to the server so resume works without a
                    // manual button press. Debounced: a stream that rebuffers or a quick pause and
                    // play sends one save, once the play state has been quiet for longer than
                    // Ampache's 2 s, with the position at that time. A stop flushes it.
                    queueSaves.schedule(QUEUE_SAVE_QUIET_MS)
                }
                updateWidget(player)
                reevaluateWidgetTick()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                Log.d(TAG, "onPlaybackStateChanged")
                super.onPlaybackStateChanged(playbackState)
                if (playbackState != Player.STATE_IDLE) stoppedSinceError = false
                if (player === exoplayer) recovery.onPlaybackStateChanged(player, playbackState)
                // Not from another player (an emptied renderer reports an end too), nor about a held item.
                if (!player.hasNextMediaItem() && playbackState == Player.STATE_ENDED && reportsTheSessionsItem(player)) {
                    if (player.mediaMetadata.extras?.getString("type") == Constants.MEDIA_TYPE_MUSIC) {
                        MediaManager.scrobble(player.currentMediaItem, true)
                        MediaManager.saveChronology(player.currentMediaItem)
                    }
                    // Last track played to completion - drop it from Continue listening.
                    MediaManager.deleteResumePoint(player.currentMediaItem)
                    finishedMediaId = player.currentMediaItem?.mediaId
                }
                updateWidget(player)
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int
            ) {
                Log.d(TAG, "onPositionDiscontinuity reason=$reason old=${oldPosition.mediaItemIndex} new=${newPosition.mediaItemIndex}")
                super.onPositionDiscontinuity(oldPosition, newPosition, reason)
                if (reason == Player.DISCONTINUITY_REASON_SEEK) scheduleQueueSync()
                val leavesHeld = isHeld(player, oldPosition.windowUid, oldPosition.mediaItem)
                // Save the resume point of the track we're leaving whenever we move to a
                // different track, so coming back to it later resumes where it was. (Pause
                // is handled separately in onIsPlayingChanged; this covers switching tracks
                // while still playing, where no pause fires.) Skip natural auto-transition,
                // where the track already ended, so a finished track doesn't grab a near-end
                // resume point.
                if (oldPosition.mediaItemIndex != newPosition.mediaItemIndex &&
                    reason != Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                    saveResumePoint(player, oldPosition.mediaItem, oldPosition.windowUid, oldPosition.positionMs,
                        oldPosition.mediaItemIndex)
                }
                // Only then does leaving the item finish a listening session, a play or a song.
                val leavesSessionsItem = player === sessionPlayer && !leavesHeld
                if (leavesSessionsItem) finishedMediaId = null
                if (reason == Player.DISCONTINUITY_REASON_REMOVE &&
                    isShownFromBefore(player, oldPosition.windowUid, oldPosition.mediaItem)) held = null

                // Re-apply gain whenever we stay on the same track for any reason
                // except an automatic transition to the next track.
                if (reason != Player.DISCONTINUITY_REASON_AUTO_TRANSITION &&
                    oldPosition.mediaItemIndex == newPosition.mediaItemIndex) {
                    // Clear pending gain immediately (main thread) before reapplying.
                    // This pre-empts the same-format gapless promotion in onFlush: if
                    // the decoder ran ahead (endOfStreamPending=true) before the seek,
                    // hasPendingFlushGain being false when onFlush fires ensures we
                    // restore to the correct current-track baseline instead of applying
                    // the next track's gain mid-track.
                    ReplayGainUtil.getAudioProcessor().clearPendingGain()
                    ReplayGainUtil.reapplyCurrentTrackGain(player)
                }

                if (!leavesSessionsItem) return

                if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                    if (oldPosition.mediaItem?.mediaMetadata?.extras?.getString("type") == Constants.MEDIA_TYPE_MUSIC) {
                        MediaManager.scrobble(oldPosition.mediaItem, true)
                        MediaManager.saveChronology(oldPosition.mediaItem)
                    }
                    // The old track played to completion - drop it from Continue listening.
                    MediaManager.deleteResumePoint(oldPosition.mediaItem)

                    if (newPosition.mediaItem?.mediaMetadata?.extras?.getString("type") == Constants.MEDIA_TYPE_MUSIC &&
                        !isHeld(player, newPosition.windowUid, newPosition.mediaItem)) {
                        MediaManager.setLastPlayedTimestamp(newPosition.mediaItem, newPosition.mediaItemIndex)
                    }
                } else if (reason == Player.DISCONTINUITY_REASON_SEEK && oldPosition.mediaItemIndex != newPosition.mediaItemIndex) {
                    // SEEK only: scrobble a genuine user skip, not other index changes such as removing the currently playing track (REMOVE).
                    if (oldPosition.mediaItem?.mediaMetadata?.extras?.getString("type") == Constants.MEDIA_TYPE_MUSIC) {
                        val durationMs = ((oldPosition.mediaItem?.mediaMetadata?.extras?.getInt("duration") ?: 0).toLong()) * 1000L
                        if (MediaManager.meetsScrobbleThreshold(oldPosition.positionMs, durationMs)) {
                            MediaManager.scrobble(oldPosition.mediaItem, true)
                            MediaManager.saveChronology(oldPosition.mediaItem)
                        }
                    }
                }
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                Preferences.setShuffleModeEnabled(shuffleModeEnabled)
                updateWidget(player)
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                Preferences.setRepeatMode(repeatMode)
                updateWidget(player)
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                Log.d(TAG, "onAudioSessionIdChanged")
                equalizerManager.attach(audioSessionId)
                sendBroadcast(Intent(ACTION_EQUALIZER_UPDATED))
            }
        })
        if (player.isPlaying) {
            scheduleResumeSave()
            reevaluateWidgetTick()
        }
    }

    private fun prewarmUpcomingArtwork(player: Player) {
        val timeline = player.currentTimeline
        if (timeline.isEmpty) return
        val window = Timeline.Window()
        val currentIndex = player.currentMediaItemIndex
        if (currentIndex == C.INDEX_UNSET) {
            val end = PREWARM_WINDOW_SIZE.coerceAtMost(timeline.windowCount)
            for (i in 0 until end) {
                timeline.getWindow(i, window)
                window.mediaItem.mediaMetadata.artworkUri?.let { bitmapLoader.prewarm(it) }
            }
        } else {
            var idx: Int = currentIndex
            var count = 0
            while (idx != C.INDEX_UNSET && count < PREWARM_WINDOW_SIZE) {
                timeline.getWindow(idx, window)
                window.mediaItem.mediaMetadata.artworkUri?.let { bitmapLoader.prewarm(it) }
                idx = timeline.getNextWindowIndex(idx, player.repeatMode, player.shuffleModeEnabled)
                count++
            }
        }
    }

    // -------------------------------------------------------------------------
    // Sleep timer
    // -------------------------------------------------------------------------

    /**
     * Registers a [SleepTimerManager.ServiceActionListener] on the singleton so
     * that fade-out and pause happen in the service regardless of whether the
     * Fragment is attached. Call once after the player is ready.
     */
    private fun initializeSleepTimer() {
        SleepTimerManager.getInstance().setServiceActionListener(object : SleepTimerManager.ServiceActionListener {
            override fun onTick(expired: Boolean) {
                if (expired) SleepTimerManager.getInstance().startFadeOutThenPause(sessionPlayer)
            }
            override fun onEndOfTrackArmed() {
                SleepTimerManager.getInstance().armEndOfTrackFadePoller(sessionPlayer)
            }
        })
        // If end-of-track was already armed when the service restarted (state
        // restored from SharedPreferences), re-arm the poller against the live player.
        if (SleepTimerManager.getInstance().isActive &&
                SleepTimerManager.getInstance().isEndOfTrack) {
            SleepTimerManager.getInstance().armEndOfTrackFadePoller(sessionPlayer)
        }
    }

    open fun onInstantMix(session: MediaSession, onComplete: Runnable? = null) {
        val currentMediaItem = session.player.currentMediaItem

        // The mix is fetched first and the upcoming songs are replaced only when it arrived (OUX-3.03): a button
        // that failed used to leave the queue with nothing after the current song.
        Log.d(TAG, "onInstantMix: fetch a mix for $currentMediaItem")
        MediaManager.instantMixReplacingUpcoming(
            currentMediaItem,
            this,
            {
                sendNotice(session, notices.mixFailed(), TAG)
            },
            { Handler(Looper.getMainLooper()).post { onComplete?.run() } },
        )
    }

    fun setPlayer(oldPlayer: Player?, newPlayer: Player) {
        if (oldPlayer === newPlayer) return
        recovery.reset()
        var partial: PartialHandOver? = null
        if (oldPlayer != null) {
            val currentQueue = getQueueFromPlayer(oldPlayer)
            val currentIndex = oldPlayer.currentMediaItemIndex
            val currentPosition = oldPlayer.currentPosition
            val isPlaying = oldPlayer.playWhenReady
            oldPlayer.stop()
            // A Cast receiver does not describe its whole queue, and no player can load an entry without an address.
            val playable = currentQueue.indices.filter { currentQueue[it].localConfiguration != null }
            val complete = playable.size == currentQueue.size
            // The current song is one of those left out: the nearest one is shown, but none starts by itself.
            val lost = !complete && currentIndex !in playable
            val startIndex = when {
                complete -> currentIndex
                !lost -> playable.indexOf(currentIndex)
                // Reversed: of two at the same distance, the following one.
                else -> playable.indices.reversed().minByOrNull { abs(playable[it] - currentIndex) } ?: 0
            }
            if (!complete && !lost) partial = PartialHandOver(currentQueue, playable)
            // Judged before the name is renewed.
            val queue = playable.map { withoutForeignData(currentQueue[it]) }
            // Set after the stop, whose own pause save still follows the previous hand-over, and before the load.
            // Every loaded item carries the new name, which also removes an older one. A Cast player keeps its queue
            // when its session is gone, and can show it before the receiver answers: those items are also held here,
            // some without a name. With an empty queue nothing replaces what the receiver plays: it is then the real
            // session.
            handOverName = HandOverName.random(SignedInAccount.current())
            handOverLoadedAQueue = queue.isNotEmpty()
            held = if (queue.isEmpty()) null else newPlayer to windowsOf(newPlayer)
            val repeatFrom = if (oldPlayer.isCommandAvailable(Player.COMMAND_SET_REPEAT_MODE)) oldPlayer else exoplayer
            if (oldPlayer is UpnpPlayer || newPlayer is UpnpPlayer) newPlayer.repeatMode = repeatFrom.repeatMode
            val namedQueue = queue.map { it.buildUpon().setTag(handOverName).build() }
            newPlayer.setMediaItems(namedQueue, startIndex, if (lost) 0L else currentPosition)
            newPlayer.playWhenReady = isPlaying && !lost
            newPlayer.prepare()
        }
        currentPlayer = newPlayer
        // The callback's listener was added through the session's player, so it is moved through the wrappers.
        handOverSession(
            mediaLibrarySession, oldPlayer?.let(::wrap), wrap(newPlayer),
        ) { from, to -> (sessionCallback as? BaseSessionCallback)?.handlePlayerChanged(from, to) }
        // The player that is no longer the session's gives up its queue, so a later load into it has no item to
        // report as removed, whenever a listener runs. What the clear itself reports comes from a player that is
        // no longer current, which the position saves ignore. A player that cannot be emptied (a Cast player
        // without a session) keeps its items; they carry an older name, which the next hand-over to it refuses.
        if (oldPlayer != null && oldPlayer.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) oldPlayer.clearMediaItems()
        // The widget's tick follows the session's player, which just changed.
        reevaluateWidgetTick()
        if (partial != null && newPlayer === exoplayer) restoreSavedQueueAround(partial)
    }

    /** The queue the player left showed, when some of it was left out but not its current song. */
    private class PartialHandOver(val received: List<MediaItem>, val kept: List<Int>)

    /**
     * Puts the phone's saved queue back around the current song, which is not touched. Nothing is assumed about the
     * two queues being the same: only that song must be the account's and be saved. The queue is read in the
     * background, and nothing changes unless everything is still as the hand-over left it.
     */
    private fun restoreSavedQueueAround(handOver: PartialHandOver) {
        val player = sessionPlayer
        if (showsHeldItem(player)) return
        val song = player.currentMediaItem?.mediaId ?: return
        val name = handOverName
        val account = SignedInAccount.current()
        val entries = entriesOf(player)
        val changes = QueueRepository.changeRequests()
        val source = savedQueueSource()
        remapExecutor.execute {
            val saved = try {
                // A change asked for before this one must be in what is read.
                QueueRepository.awaitWrites()
                source.load()?.mediaItems
            } catch (e: Exception) {
                Log.w(TAG, "The saved queue could not be read", e)
                null
            } ?: return@execute
            widgetUpdateHandler.post {
                if (serviceDestroyed || player !== sessionPlayer || name != handOverName ||
                    !SignedInAccount.isInUse(account) || entries != entriesOf(player) ||
                    changes != QueueRepository.changeRequests() || showsHeldItem(player) ||
                    saved.none { it.mediaId == song }
                ) return@post
                // The current song can be a later one by now: it is looked for, not the one of the hand-over.
                val index = player.currentMediaItemIndex
                val at = placeInSavedQueue(saved, handOver.received, handOver.kept[index])
                if (at < 0) return@post
                player.replaceMediaItems(index + 1, player.mediaItemCount, saved.drop(at + 1).map(::named))
                player.replaceMediaItems(0, index, saved.take(at).map(::named))
            }
        }
    }

    /**
     * Where the song at [current] of [received] stands in [saved]: of repeated songs, the one with the most of the same
     * neighbours, else the first. -1 when it is not saved. An entry that was not described matches no neighbour.
     */
    private fun placeInSavedQueue(saved: List<MediaItem>, received: List<MediaItem>, current: Int): Int =
        saved.indices.filter { saved[it].mediaId == received[current].mediaId }.maxByOrNull { place ->
            listOf(-1, 1).count { received.getOrNull(current + it)?.mediaId == saved.getOrNull(place + it)?.mediaId }
        } ?: -1

    /**
     * Every save of a resume point. Refused from a player that is not the session's (it holds a stale position), for an
     * item that is not recorded ([isHeld]), and past the start for the item that just finished, whose bookmark stays deleted.
     */
    private fun saveResumePoint(player: Player, item: MediaItem?, windowUid: Any?, positionMs: Long,
        index: Int = player.currentMediaItemIndex) {
        if (player !== sessionPlayer || item == null || isHeld(player, windowUid, item)) return
        if (positionMs != 0L && item.mediaId == finishedMediaId) return
        MediaManager.setResumePoint(item, positionMs, index)
    }

    /** Whether nothing about [item] is recorded or sent: it is not known as the app's, or it is from before. */
    private fun isHeld(player: Player, windowUid: Any?, item: MediaItem?): Boolean =
        isUnknown(item) || isFromBefore(player, windowUid, item)

    // Apart from what is recorded: a queue from before does not start continuous play either.
    private fun isFromBefore(player: Player, windowUid: Any?, item: MediaItem?): Boolean =
        isFromAnEarlierQueue(item) || isShownFromBefore(player, windowUid, item)

    // Every item the app loads says its type. One without it is another sender's, or a Cast receiver's that could not
    // be verified for the server and account in use: it plays, and changes nothing the app keeps.
    private fun isUnknown(item: MediaItem?): Boolean =
        item != null && item.mediaMetadata.extras?.getString("type") == null

    // A receiver repeats the name it was sent with an item, so this holds whatever the order of the reports.
    private fun isFromAnEarlierQueue(item: MediaItem?): Boolean {
        val name = item?.localConfiguration?.tag as? HandOverName ?: return false
        return (handOverLoadedAQueue && name != handOverName) || isForAnotherAccount(item)
    }

    // Under the current name the item was given in this queue, which an edit of the address or of the user name in
    // place keeps. Under any other it must be for the very account in use.
    private fun isForAnotherAccount(item: MediaItem): Boolean {
        val name = item.localConfiguration?.tag as? HandOverName ?: return false
        val account = SignedInAccount.current()
        return if (name == handOverName) name.account?.server != account?.server else name.account != account
    }

    // Every item this service or its session gives a player says which account it was given for. The name is renewed
    // for another server entry, so that two entries never send the same song under the same content id.
    private fun named(item: MediaItem): MediaItem {
        if (item.localConfiguration?.tag is HandOverName) return item
        val account = SignedInAccount.current()
        if (account?.server != handOverName.account?.server) handOverName = HandOverName.random(account)
        return item.buildUpon().setTag(HandOverName(handOverName.value, account)).build()
    }

    // Without its data an item is like one that cannot be verified: a screen that gives it back changes nothing.
    private fun withoutForeignData(item: MediaItem): MediaItem =
        if (!isForAnotherAccount(item)) item else item.buildUpon()
            .setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(null).build())
            .setRequestMetadata(item.requestMetadata.buildUpon().setExtras(null).build())
            .build()

    // The media id too: a receiver can restart its window ids in a new session, so an id can name another song.
    private fun isShownFromBefore(player: Player, windowUid: Any?, item: MediaItem?): Boolean =
        held?.let { (holder, items) -> holder === player && (windowUid to item?.mediaId) in items } == true

    private fun showsHeldItem(player: Player): Boolean =
        isHeld(player, currentWindowUid(player), player.currentMediaItem)

    private fun reportsTheSessionsItem(player: Player): Boolean = player === sessionPlayer && !showsHeldItem(player)

    private fun windowsOf(player: Player): Set<Pair<Any, String>> = entriesOf(player).toHashSet()

    // Window uid and media id of each entry, in order.
    private fun entriesOf(player: Player): List<Pair<Any, String>> {
        val timeline = player.currentTimeline
        val window = Timeline.Window()
        return (0 until timeline.windowCount).map { index ->
            timeline.getWindow(index, window).let { it.uid to it.mediaItem.mediaId }
        }
    }

    private fun windowUid(player: Player, index: Int): Any =
        player.currentTimeline.getWindow(index, Timeline.Window()).uid

    private fun currentWindowUid(player: Player): Any? {
        val timeline = player.currentTimeline
        val index = player.currentMediaItemIndex
        return if (index < timeline.windowCount) timeline.getWindow(index, Timeline.Window()).uid else null
    }

    /** Offers renderers as routes and moves playback onto one through [setPlayer], as Cast does. */
    private fun initializeUpnpRoutes() {
        val controlPoint = upnpControlPoint
        val provider = UpnpRouteProvider(this, controlPoint)
        provider.selectionListener = object : UpnpRouteProvider.SelectionListener {
            override fun onRendererSelected(device: UpnpDevice) {
                val previous = upnpPlayer
                val player = UpnpPlayer(controlPoint, device, mainLooper, context = this@BaseMediaService)
                upnpPlayer = player
                initializePlayerListener(player)
                setPlayer(sessionPlayer, player)
                // The unselect that follows names the old renderer, so it is released here.
                previous?.let(::releaseUpnpPlayer)
            }

            override fun onRendererUnselected(device: UpnpDevice) {
                val player = upnpPlayer ?: return
                if (player.device != device) return
                upnpPlayer = null
                // Only if it still plays: Cast may have taken over before this route is left.
                if (sessionPlayer === player) {
                    setPlayer(player, exoplayer)
                    // Paused, as when Bluetooth headphones drop, so ending the cast does not start the phone's speaker.
                    exoplayer.playWhenReady = false
                }
                releaseUpnpPlayer(player)
            }
        }
        MediaRouter.getInstance(this).addProvider(provider)
        upnpRouteProvider = provider
    }

    // One per service, so turning the UPnP switch off and on again does not leave an HTTP client behind each time.
    private val upnpControlPoint by lazy { UpnpControlPoint() }

    // The UPnP switch is read at start and on every change, so turning it off takes effect without a restart.
    private val upnpSwitchListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Preferences.UPNP_ENABLED) applyUpnpSwitch()
    }

    // The player buttons of the notification, the lock screen and the car are built from two settings; the layout
    // is rebuilt here, at the change, and not only at the next song or state change (F-024 e, F-041).
    private val playerButtonsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (PlayerSettingKeys.rebuildsPlayerButtons(key)) {
            (sessionCallback as? BaseSessionCallback)?.refreshCustomLayout()
        }
    }

    // ReplayGain mode, clipping prevention and pre-amp take effect on the song that is playing, not at the
    // next song or seek (F-024 f, F-042).
    private val replayGainListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (PlayerSettingKeys.changesGain(key) && ::exoplayer.isInitialized) {
            try {
                ReplayGainUtil.refreshAfterSettingChange(sessionPlayer)
            } catch (t: Throwable) {
                Log.w(TAG, "ReplayGain refresh failed: $t")
            }
        }
    }

    // Applied to the local player only, at start, on every change of the setting and on every item change.
    private val skipSilenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Preferences.SKIP_SILENCE) applySkipSilence()
    }

    private fun applySkipSilence() {
        if (!::exoplayer.isInitialized) return
        val isPodcast = exoplayer.currentMediaItem?.mediaMetadata?.extras?.getString("type") == Constants.MEDIA_TYPE_PODCAST
        val skip = SkipSilenceGate.shouldSkip(Preferences.isSkipSilenceMode(), isPodcast)
        if (exoplayer.skipSilenceEnabled != skip) exoplayer.skipSilenceEnabled = skip
    }

    // A radio station plays at 1.0x whatever speed the podcast dialog saved; the saved value is not touched,
    // so the next item that is not radio gets it back. Between two non-radio items nothing is applied: a speed
    // a LAN remote set without saving it must last across songs.
    private var lastItemWasRadio = false

    private fun applyPlaybackSpeed() {
        if (!::exoplayer.isInitialized) return
        val item = exoplayer.currentMediaItem ?: return
        val isRadio = PlayerChoiceGate.isRadio(item.mediaMetadata.extras?.getString("type"), item.mediaId)
        val wasRadio = lastItemWasRadio
        lastItemWasRadio = isRadio
        if (!PlayerChoiceGate.shouldReapplySpeed(wasRadio, isRadio)) return
        val params = if (isRadio) PlayerChoiceGate.playbackParameters(true, 1f, 1f)
        else getPlaybackParameters(Preferences.getPlaybackSpeed())
        if (exoplayer.playbackParameters != params) exoplayer.playbackParameters = params
    }

    private fun applyUpnpSwitch() {
        when (UpnpRoutesGate.change(Preferences.isUpnpEnabled(), upnpRouteProvider != null)) {
            UpnpRoutesGate.Change.REGISTER -> initializeUpnpRoutes()
            UpnpRoutesGate.Change.RELEASE -> {
                // Bring playback home first, or the renderer keeps playing with nothing left to control it.
                // Paused there, since a settings switch should not start the phone's speaker by itself.
                upnpPlayer?.takeIf { it === sessionPlayer }?.let {
                    setPlayer(it, exoplayer)
                    exoplayer.playWhenReady = false
                }
                releaseUpnpRoutes()
            }
            UpnpRoutesGate.Change.NONE -> Unit
        }
    }

    private fun releaseUpnpRoutes() {
        upnpRouteProvider?.let { provider ->
            provider.selectionListener = null
            MediaRouter.getInstance(this).removeProvider(provider)
            provider.release()
        }
        upnpRouteProvider = null
        // Left playing on the renderer otherwise, with nothing left to control it.
        upnpPlayer?.let(::releaseUpnpPlayer)
        upnpPlayer = null
    }

    open fun releasePlayers() {
        exoplayer.release()
    }

    fun getQueueFromPlayer(player: Player): List<MediaItem> {
        return (0..player.mediaItemCount - 1).map(player::getMediaItemAt)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = sessionPlayer

        if (!player.playWhenReady || player.mediaItemCount == 0) {
            // App swiped away while paused - write the final position so the resume
            // point (and server bookmark) reflect exactly where the user stopped.
            if (player.currentMediaItem != null && player.currentPosition > 0 &&
                player.playbackState != Player.STATE_ENDED) {
                saveResumePoint(player, player.currentMediaItem, currentWindowUid(player), player.currentPosition)
            }
            stopSelf()
        }
    }

    // On Android 7-12 the language chosen in Settings reaches activities only; this gives the service's
    // own strings (notification and car button labels) the same language. A no-op on 13+ and when
    // the language is "System language". Both MediaService flavours inherit it.
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(localizedResources.attach(newBase))
    }

    // A language chosen while the service runs (Android 7-12 only): the service's strings, and so those of
    // the session callback and Media3's notification provider, which read them from the service at each
    // update, come from the helper's context from then on.
    private val localizedResources = LocalizedResources()

    override fun getResources(): Resources = localizedResources.resourcesOr { super.getResources() }

    override fun onCreate() {
        super.onCreate()
        // Media3's default notification, with the offline notice in the content text (COR-26).
        setMediaNotificationProvider(PlaybackNoticeNotificationProvider(this, offlineNotice))

        // Placing the first widget or removing the last one starts or stops the widget's tick.
        WidgetUpdateManager.setWidgetsListener { reevaluateWidgetTick() }
        playerInitHook()
        foreignItem = ::isForAnotherAccount
        initializeEqualizer()
        initializeNetworkListener()
        applyUpnpSwitch()
        App.getInstance().preferences.registerOnSharedPreferenceChangeListener(upnpSwitchListener)
        App.getInstance().preferences.registerOnSharedPreferenceChangeListener(skipSilenceListener)
        App.getInstance().preferences.registerOnSharedPreferenceChangeListener(playerButtonsListener)
        App.getInstance().preferences.registerOnSharedPreferenceChangeListener(replayGainListener)
        localizedResources.start(App.getInstance().preferences) { changed ->
            // Rebuilds the buttons with the new labels; Media3 rebuilds the notification from them.
            if (changed) (sessionCallback as? BaseSessionCallback)?.refreshCustomLayout()
            // The widget's placeholder texts follow the new language now, not at the next track change.
            updateWidget(sessionPlayer)
        }
        restorePlayerFromQueue(sessionPlayer)
        applySkipSilence()
    }

    override fun onGetSession(controllerInfo: ControllerInfo): MediaLibrarySession {
        return mediaLibrarySession
    }

    override fun onDestroy() {
        // A pause followed by closing the app: the debounced save is sent now, while the player is alive.
        queueSaves.flush()
        QueuePreloader.cancel()
        serviceDestroyed = true
        foreignItem = null
        recovery.release()
        // Process scoped, so it outlives the service unless it is cleared here.
        MediaServiceExtensionRegistry.handler = null
        FavoriteRegistry.onChange = null
        (sessionCallback as? BaseSessionCallback)?.release()
        sessionCallback = null
        releaseNetworkCallback()
        equalizerManager.release(exoplayer.audioSessionId)
        ReplayGainUtil.release()
        // Process scoped like the registry above.
        WidgetUpdateManager.setWidgetsListener(null)
        screenWatcher.stop()
        stopWidgetTick()
        stopResumeSave()
        queueSaves.cancel()
        stopRadioHeaderChecks()
        SleepTimerManager.getInstance().stopEndOfTrackPoller()
        SleepTimerManager.getInstance().setServiceActionListener(null)
        radioHeaderCheckExecutor.shutdown()
        if (::bitmapLoader.isInitialized) bitmapLoader.shutdown()
        App.getInstance().preferences.unregisterOnSharedPreferenceChangeListener(upnpSwitchListener)
        App.getInstance().preferences.unregisterOnSharedPreferenceChangeListener(skipSilenceListener)
        App.getInstance().preferences.unregisterOnSharedPreferenceChangeListener(playerButtonsListener)
        App.getInstance().preferences.unregisterOnSharedPreferenceChangeListener(replayGainListener)
        localizedResources.stop(App.getInstance().preferences)
        lockGuards.forEach { (player, guard) -> runCatching { player.removeListener(guard) } }
        lockGuards.clear()
        releaseUpnpRoutes()
        releasePlayers()
        mediaLibrarySession.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? {
        // Check if the intent is for our custom equalizer binder
        if (intent?.action == ACTION_BIND_EQUALIZER) {
            return binder
        }
        // Otherwise, handle it as a normal MediaLibraryService connection
        return super.onBind(intent)
    }

    private fun initializeExoPlayer() {
        val meter = ServerAnswerMeter.create(this)
        answerMeter = meter
        exoplayer = ExoPlayer.Builder(this)
            .setBandwidthMeter(meter)
            .setRenderersFactory(getRenderersFactory())
            .setMediaSourceFactory(getMediaSourceFactory())
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setLoadControl(initializeLoadControl())
            .build()

        exoplayer.shuffleModeEnabled = Preferences.isShuffleModeEnabled()
        exoplayer.repeatMode = Preferences.getRepeatMode()
        exoplayer.playbackParameters = getPlaybackParameters(Preferences.getPlaybackSpeed())
    }

    private fun getPlaybackParameters(speed: Float): PlaybackParameters {
        val pitch = PlaybackPitch.forSpeed(
            speed,
            Preferences.isPlaybackSpeedPitchEnabled(),
            Preferences.isPlaybackSpeedManualPitchEnabled(),
            Preferences.getPlaybackSpeedManualPitch(),
        )
        return PlayerChoiceGate.playbackParameters(false, speed, pitch)
    }

    private fun buildBackend(): EqualizerBackend =
        when (Preferences.getSelectedEqualizer()) {
            1 -> BuiltinBackend()
            2 -> ExternalBackend()
            3 -> ParametricBackend(parametricEqProcessor)
            else -> DefaultBackend()
        }

    private fun initializeEqualizer() {
        equalizerManager = EqualizerManager(buildBackend(), baseContext)
        equalizerManager.attach(exoplayer.audioSessionId)
        sendBroadcast(Intent(ACTION_EQUALIZER_UPDATED))
    }

    fun reloadEqualizer() {
        equalizerManager.release(exoplayer.audioSessionId)
        equalizerManager = EqualizerManager(buildBackend(), baseContext)
        equalizerManager.attach(exoplayer.audioSessionId)
        sendBroadcast(Intent(ACTION_RELOAD_EQUALIZER))
    }

    private fun initializeMediaLibrarySession(player: Player) {
        Log.d(TAG, "initializeMediaLibrarySession")
        currentPlayer = player
        val sessionIntent = Intent(this, MainActivity::class.java).apply {
            action = Constants.ACTION_OPEN_NOW_PLAYING
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val sessionActivityPendingIntent =
            PendingIntent.getActivity(
                this,
                0,
                sessionIntent,
                FLAG_IMMUTABLE or FLAG_UPDATE_CURRENT
            )

        bitmapLoader = SyncBitmapLoader(applicationContext)

        val callback = getMediaLibrarySessionCallback()
        sessionCallback = callback
        mediaLibrarySession =
            MediaLibrarySession.Builder(this, wrap(player), callback)
                .setSessionActivity(sessionActivityPendingIntent)
                // A library error with code -102 (sign in needed) is replicated as the fatal sign-in
                // state: Android Auto shows the sign-in sentence on the playback screen and its own "No items"
                // on the browse screen; it does not draw the "Open Cithara" button (head-unit check)
                .setLibraryErrorReplicationMode(MediaLibrarySession.LIBRARY_ERROR_REPLICATION_MODE_FATAL)
                .setPeriodicPositionUpdateEnabled(false)
                .setBitmapLoader(bitmapLoader)
                .build()
    }

    private fun initializeNetworkListener() {
        // No network callback of its own (OUX-4.03): the app has one default-network callback, owned by the
        // connectivity monitor, and this service collects its snapshot. The first value arrives at once, as the
        // first callback of a new registration did.
        networkWatcher = NetworkWatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        networkScope = scope
        scope.launch {
            NetworkGraph.networkSnapshot.collect { snapshot ->
                try {
                    networkWatcher.onSnapshot(snapshot)
                } catch (e: Exception) {
                    Log.w(TAG, "network change not handled: ${e.javaClass.simpleName}")
                }
            }
        }
        updateMediaItems(sessionPlayer)
        // The app's offline state, and the completions of downloads.
        QueueRemapSignals.register(downloadCompletedSignal)
        QueueRemapSignals.registerCredentials(credentialsChangedSignal)
        offlineSource = NetworkGraph.offlineMode.isOfflineLiveData().also { it.observeForever(offlineObserver) }
    }

    private fun initializeLoadControl(): DefaultLoadControl {
        val preloadSec = Preferences.getSongPreloadBuffer().toLong()
        val preloadMs = TimeUnit.SECONDS.toMillis(preloadSec).toInt()
        return DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                preloadMs,
                preloadMs,
                DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
                DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            )
            .build()
    }

    private fun releaseNetworkCallback() {
        QueueRemapSignals.unregister(downloadCompletedSignal)
        QueueRemapSignals.unregisterCredentials(credentialsChangedSignal)
        offlineSource?.removeObserver(offlineObserver)
        offlineSource = null
        widgetUpdateHandler.removeCallbacks(remapStoredRunnable)
        remapExecutor.shutdown()
        networkScope?.cancel()
        networkScope = null
    }

    private fun updateWidget(player: Player) {
        // No widget placed: nothing to build, no cover request.
        if (!WidgetUpdateManager.hasWidgets(this)) return
        val mi = player.currentMediaItem
        val title = mi?.mediaMetadata?.title?.toString()
            ?: mi?.mediaMetadata?.extras?.getString("title")
        val artist = mi?.mediaMetadata?.artist?.toString()
            ?: mi?.mediaMetadata?.extras?.getString("artist")
        val album = mi?.mediaMetadata?.albumTitle?.toString()
            ?: mi?.mediaMetadata?.extras?.getString("album")
        val extras = mi?.mediaMetadata?.extras
        val coverId = extras?.getString("coverArtId")
        val songLink = extras?.getString("assetLinkSong")
            ?: AssetLinkUtil.buildLink(AssetLinkUtil.TYPE_SONG, extras?.getString("id"))
        val albumLink = extras?.getString("assetLinkAlbum")
            ?: AssetLinkUtil.buildLink(AssetLinkUtil.TYPE_ALBUM, extras?.getString("albumId"))
        val artistLink = extras?.getString("assetLinkArtist")
            ?: AssetLinkUtil.buildLink(AssetLinkUtil.TYPE_ARTIST, extras?.getString("artistId"))
        val position = player.currentPosition.takeIf { it != C.TIME_UNSET } ?: 0L
        val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        WidgetUpdateManager.updateFromState(
            this,
            title ?: "",
            artist ?: "",
            album ?: "",
            coverId,
            player.isPlaying,
            player.shuffleModeEnabled,
            player.repeatMode,
            position,
            duration,
            songLink,
            albumLink,
            artistLink
        )
    }

    // Gated (syncing on, something played since the restore) by queueSaves.
    private fun scheduleQueueSync() {
        queueSaves.schedule(QUEUE_SYNC_DEBOUNCE_MS)
    }

    private fun saveQueueNow() {
        val player = sessionPlayer
        // A queue from before a hand-over must not become the server's play queue.
        if (showsHeldItem(player)) return
        player.currentMediaItem?.mediaId?.let { id ->
            QueueRepository().savePlayQueueToServer(id, player.currentPosition, player.currentMediaItemIndex)
        }
    }

    private fun scheduleResumeSave() {
        if (resumeSaveScheduled) return
        val delay = ResumeSaveSchedule.firstDelayMs(SystemClock.elapsedRealtime(), lastResumeSaveAt)
        widgetUpdateHandler.postDelayed(resumeSaveRunnable, delay)
        resumeSaveScheduled = true
    }

    private fun stopResumeSave() {
        if (!resumeSaveScheduled) return
        widgetUpdateHandler.removeCallbacks(resumeSaveRunnable)
        resumeSaveScheduled = false
    }

    private fun startWidgetTick() {
        if (widgetTickScheduled) return
        widgetUpdateHandler.postDelayed(widgetTickRunnable, WIDGET_TICK_INTERVAL_MS)
        widgetTickScheduled = true
    }

    private fun stopWidgetTick() {
        if (!widgetTickScheduled) return
        widgetUpdateHandler.removeCallbacks(widgetTickRunnable)
        widgetTickScheduled = false
    }

    /**
     * Starts or stops the widget's per-second tick and the screen watcher from what is true now:
     * the session's current player (not the one whose event brought us here, which may be an
     * inactive Cast or UPnP player), whether a widget is placed, and whether the screen is on.
     */
    private fun reevaluateWidgetTick() {
        if (serviceDestroyed || !::mediaLibrarySession.isInitialized) return
        val playing = sessionPlayer.isPlaying
        val hasWidgets = WidgetUpdateManager.hasWidgets(this)
        // Starting the watcher reports the screen state at once, which may call back in here.
        if (WidgetTickPolicy.shouldWatchScreen(playing, hasWidgets)) screenWatcher.start() else screenWatcher.stop()
        if (WidgetTickPolicy.shouldTick(playing, hasWidgets, screenInteractive)) startWidgetTick() else stopWidgetTick()
    }

    private fun onScreenChanged(interactive: Boolean) {
        if (serviceDestroyed || interactive == screenInteractive) return
        screenInteractive = interactive
        // The widget did not move while the screen was off: one full update, then the ticks.
        if (interactive && ::mediaLibrarySession.isInitialized) updateWidget(sessionPlayer)
        reevaluateWidgetTick()
    }

    private fun scheduleRadioHeaderChecks() {
        val player = sessionPlayer
        val currentItem = player.currentMediaItem ?: return
        val mediaType = currentItem.mediaMetadata.extras?.getString("type")
        if (mediaType != Constants.MEDIA_TYPE_RADIO) return
        
        if (radioHeaderCheckScheduled) return
        
        // Check immediately, then periodically
        checkRadioHttpHeaders()
        radioHeaderCheckFuture = radioHeaderCheckExecutor.scheduleWithFixedDelay(
            radioHeaderCheckRunnable,
            RADIO_HEADER_CHECK_INTERVAL_SECONDS,
            RADIO_HEADER_CHECK_INTERVAL_SECONDS,
            TimeUnit.SECONDS
        )
        radioHeaderCheckScheduled = true
    }

    private fun stopRadioHeaderChecks() {
        if (!radioHeaderCheckScheduled) return
        radioHeaderCheckFuture?.cancel(false)
        radioHeaderCheckFuture = null
        radioHeaderCheckScheduled = false
    }

    private fun checkRadioHttpHeaders() {
        val player = sessionPlayer
        val currentItem = player.currentMediaItem ?: return
        val extras = currentItem.mediaMetadata.extras
        val mediaType = extras?.getString("type")
        if (mediaType != Constants.MEDIA_TYPE_RADIO) return
        
        // Skip if we already have embedded metadata (ICY/ID3) - HTTP headers are only fallback
        val hasEmbeddedMetadata = !currentItem.mediaMetadata.artist.isNullOrBlank() ||
                !currentItem.mediaMetadata.title.isNullOrBlank() ||
                (!extras.getString("radioArtist").isNullOrBlank()) ||
                (!extras.getString("radioTitle").isNullOrBlank())
        if (hasEmbeddedMetadata) return
        
        val streamUrl = extras?.getString("uri") ?: currentItem.requestMetadata.mediaUri?.toString()
        if (streamUrl.isNullOrBlank()) return

        try {
            val url = URL(streamUrl)
            val connection = url.openConnection() as? HttpURLConnection ?: return
            
            // Only try HEAD request (lightweight) - skip GET fallback as it's unreliable
            connection.requestMethod = "HEAD"
            connection.setRequestProperty("Icy-MetaData", "1")
            connection.setRequestProperty("User-Agent", "Cithara/1.0")
            connection.connectTimeout = 3000 // Reduced timeout
            connection.readTimeout = 3000
            
            connection.connect()
            
            if (connection.responseCode >= 400) {
                connection.disconnect()
                return
            }
            
            // Check for metadata in HTTP headers
            val streamTitle = connection.getHeaderField("icy-name")
                ?: connection.getHeaderField("StreamTitle")
                ?: connection.getHeaderField("stream-title")
            
            connection.disconnect()
            
            if (!streamTitle.isNullOrBlank()) {
                processStreamTitle(streamTitle, player)
            }
        } catch (e: Exception) {
            // Silently fail - this is a fallback mechanism, ICY metadata is primary
        }
    }
    
    private fun processStreamTitle(streamTitle: String, player: Player) {
        // Parse "Artist - Title" format
        val parts = streamTitle.split(" - ", limit = 2)
        val artist = if (parts.size == 2) parts[0].trim().ifEmpty { null } else null
        val title = if (parts.size == 2) parts[1].trim().ifEmpty { null } else streamTitle.trim().ifEmpty { null }
        
        if (artist.isNullOrBlank() && title.isNullOrBlank()) return
        if (artist == lastRadioArtist && title == lastRadioTitle) return // Deduplicate
        
        lastRadioArtist = artist
        lastRadioTitle = title
        
        // Update on main thread
        widgetUpdateHandler.post {
            val currentItemNow = player.currentMediaItem ?: return@post
            val currentIndex = player.currentMediaItemIndex
            if (currentIndex == C.INDEX_UNSET) return@post
            
            val currentExtras = currentItemNow.mediaMetadata.extras
            if (currentExtras?.getString("type") != Constants.MEDIA_TYPE_RADIO) return@post
            
            // Double-check we still don't have embedded metadata (might have arrived since check)
            val hasEmbeddedMetadata = !currentItemNow.mediaMetadata.artist.isNullOrBlank() ||
                    !currentItemNow.mediaMetadata.title.isNullOrBlank() ||
                    (!currentExtras.getString("radioArtist").isNullOrBlank()) ||
                    (!currentExtras.getString("radioTitle").isNullOrBlank())
            if (hasEmbeddedMetadata) return@post
            
            val metadataBuilder = currentItemNow.mediaMetadata.buildUpon()
            val newExtras = Bundle(currentExtras ?: Bundle())
            
            // Store individual values in extras for UI
            artist?.let { newExtras.putString("radioArtist", it) }
            title?.let { newExtras.putString("radioTitle", it) }
            
            // Get station name (preserve if already set)
            val stationName = currentExtras?.getString("stationName")
                ?: currentItemNow.mediaMetadata.title?.toString()
                ?: ""
            if (stationName.isNotBlank()) {
                newExtras.putString("stationName", stationName)
            }
            
            // Format for notification/player: Title = "Artist - Song", Artist = "Station Name"
            val formattedTitle = when {
                !artist.isNullOrBlank() && !title.isNullOrBlank() -> "$artist - $title"
                !title.isNullOrBlank() -> title
                !artist.isNullOrBlank() -> artist
                else -> stationName
            }
            
            metadataBuilder.setTitle(formattedTitle)
            if (stationName.isNotBlank()) {
                metadataBuilder.setArtist(stationName)
            }
            metadataBuilder.setExtras(newExtras)
            
            (player as? ExoPlayer)?.let { exo ->
                exo.replaceMediaItem(currentIndex, currentItemNow.buildUpon()
                    .setMediaMetadata(metadataBuilder.build())
                    .build())
                updateWidget(exo)
            }
        }
    }

    private fun getRenderersFactory(): DefaultRenderersFactory {
        val extensionRendererMode = if (DownloadUtil.useExtensionRenderers())
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
        else
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF

        return object : DefaultRenderersFactory(this) {
            init {
                setExtensionRendererMode(extensionRendererMode)
            }

            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setAudioProcessors(arrayOf<AudioProcessor>(ReplayGainUtil.getAudioProcessor(), parametricEqProcessor))
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioOutputPlaybackParameters(enableAudioTrackPlaybackParams)
                    .build()
            }
        }
    }

    private fun getMediaSourceFactory(): MediaSource.Factory = DynamicMediaSourceFactory(this)

    /**
     * What the service does when the default network changes, driven by the app's connectivity snapshot
     * ([NetworkGraph.networkSnapshot]) instead of a callback of its own: a new network, or the same one with
     * another transport, recovers a failed player; a new transport also re-maps the
     * upcoming items and preloads again; losing the network re-maps stored songs (OUX-2.07, 3.02, 3.04).
     * A change of the same network and transport (validation, metering) does nothing, as before.
     */
    private inner class NetworkWatcher {
        @Volatile
        private var lastTransport = MusicUtil.getActiveTransport()

        // The handle of the default network last handled; null until one was.
        @Volatile
        private var lastHandle: Long? = null

        private fun restartIfFailed() {
            val player = sessionPlayer
            if (player === exoplayer) recovery.onNetworkChanged(player)
        }

        fun onSnapshot(snapshot: NetworkSnapshot?) {
            if (snapshot == null) {
                // The default network is gone (or cannot reach the internet): stored songs get the address of
                // their copy on the phone (OUX-3.02).
                if (lastHandle != null) requestStoredRemap()
                return
            }
            val handle = snapshot.networkHandle
            val transport = MusicUtil.transportOfSnapshot(snapshot.transport)
            val transportChanged = transport != lastTransport
            if (handle == lastHandle && !transportChanged) return
            lastHandle = handle
            lastTransport = transport

            // A failed player is retried at once on every handled network change.
            widgetUpdateHandler.post { if (!serviceDestroyed) restartIfFailed() }
            if (!transportChanged) return

            val resolvable = transport == NetworkCapabilities.TRANSPORT_WIFI ||
                    transport == NetworkCapabilities.TRANSPORT_CELLULAR
            if (resolvable) MusicUtil.primeActiveTransport(transport)

            widgetUpdateHandler.post {
                if (serviceDestroyed) return@post
                if (resolvable) updateMediaItems(sessionPlayer)
                QueuePreloader.preload(this@BaseMediaService, sessionPlayer)
            }
        }
    }

    inner class LocalBinder : Binder() {
        fun getEqualizerManager(): EqualizerManager {
            return equalizerManager
        }

        fun getPlayer(): ExoPlayer {
            return exoplayer
        }

        fun reloadEqualizer() {
            this@BaseMediaService.reloadEqualizer()
        }
    }
}
private const val QUEUE_SYNC_DEBOUNCE_MS = 2000L
// Quiet time of the play state before the save on pause is sent: longer than Ampache's 2 s window.
private const val QUEUE_SAVE_QUIET_MS = 3000L
// Delay after the last skip/seek/play before saving; each new trigger restarts it,
// so skipping several songs in quick succession causes only one save.
private const val WIDGET_TICK_INTERVAL_MS = 1000L
private const val RADIO_HEADER_CHECK_INTERVAL_SECONDS = 30L // Reduced frequency - only fallback when ICY fails
