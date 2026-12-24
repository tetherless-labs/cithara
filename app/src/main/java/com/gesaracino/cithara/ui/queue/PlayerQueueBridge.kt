package com.gesaracino.cithara.ui.queue

import android.os.Bundle
import android.util.Log
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.annotation.StringRes
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.Observer
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.lan.LanRemoteSession
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.SignedInAccount
import com.gesaracino.cithara.ui.feedback.OfflineNotice
import com.gesaracino.cithara.util.UnavailableOfflineRows
import com.gesaracino.cithara.library.favorites.SavedFavorite
import com.gesaracino.cithara.library.rating.QueueRatingProjection
import com.gesaracino.cithara.repository.ActionResult
import com.gesaracino.cithara.repository.DownloadRepository
import com.gesaracino.cithara.service.MediaManager
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.PlayQueue
import com.gesaracino.cithara.ui.dialog.PlaylistChooserDialog
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.ui.feedback.ActionFeedback
import com.gesaracino.cithara.ui.feedback.LegacyActionMessages
import com.gesaracino.cithara.ui.feedback.NotificationPermission
import com.gesaracino.cithara.ui.fragment.PlayerBottomSheetFragment
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.DownloadStorage
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.ExternalAudioReader
import com.gesaracino.cithara.util.Preferences
import com.gesaracino.cithara.viewmodel.PlaybackViewModel
import com.gesaracino.cithara.viewmodel.PlayerBottomSheetViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlayerQueueBridge @JvmOverloads constructor(
    private val composeView: ComposeView,
    private val fragment: PlayerBottomSheetFragment,
    private val playerBottomSheetViewModel: PlayerBottomSheetViewModel,
    private val playbackViewModel: PlaybackViewModel,
    private val downloadRepository: DownloadRepository = DownloadRepository()
) {
    var isQueueOpen by mutableStateOf(false)
        private set

    // The message waiting to be shown by the open sheet, cleared when the sheet takes it.
    private var queueNotice by mutableStateOf<QueueNotice?>(null)

    // While the sheet is open it covers the screen: every message of ActionFeedback for the
    // activity (the answers to Save Queue to Playlist and to the chooser and the new playlist
    // dialog it opens, downloads, the saved queue…) goes into the sheet's own snackbar host.
    private val feedbackOverlay = ActionFeedback.OverlayHost { text, actionLabel, action ->
        val label = if (actionLabel != 0) fragment.context?.getString(actionLabel) else null
        val long = actionLabel != 0 && ActionFeedback.durationFor(actionLabel) == ActionFeedback.UNDO_DURATION_MS
        queueNotice = QueueNotice(text, label, action?.let { run -> { run.run() } }, long)
    }

    private var backCallback: OnBackPressedCallback? = null
    private var sheetHide: (suspend () -> Unit)? = null

    fun init() {
        composeView.visibility = View.GONE
        backCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                closeQueue()
            }
        }
        fragment.requireActivity().onBackPressedDispatcher.addCallback(
            fragment.viewLifecycleOwner,
            backCallback!!
        )
        // The sheet goes with the view (rotation, the player closing): messages go back to the activity.
        fragment.viewLifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                (fragment.activity as? MainActivity)?.clearFeedbackOverlay(feedbackOverlay)
            }
        })

        composeView.apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent {
                val rawQueueState by playerBottomSheetViewModel.queueSong.observeAsState(
                    playerBottomSheetViewModel.queueSong.value ?: emptyList()
                )
                val rawChildList = remember(rawQueueState) {
                    rawQueueState.map { it as Child }
                }
                var queueState by remember { mutableStateOf(rawChildList) }
                var previousRawIds by remember { mutableStateOf(rawChildList.map { it.id }) }
                LaunchedEffect(rawChildList) {
                    val newIds = rawChildList.map { it.id }
                    queueState = if (previousRawIds != newIds) rawChildList
                        else mergeQueueMetadata(queueState, rawChildList)
                    previousRawIds = newIds
                }

                val currentItemIndexState by playbackViewModel.currentMediaItemIndex.observeAsState(
                    playbackViewModel.currentMediaItemIndex.value ?: -1
                )
                val currentSongIdState by playbackViewModel.currentSongId.observeAsState(
                    playbackViewModel.currentSongId.value
                )
                val isPlayingState by playbackViewModel.isPlaying.observeAsState(
                    playbackViewModel.isPlaying.value ?: false
                )

                val lanQueue by LanRemoteSession.queueState().observeAsState(emptyList())
                val lanState by LanRemoteSession.state().observeAsState(LanRemoteSession.current())
                val isLanActive = lanState?.active == true

                val liveDownloads by downloadRepository.liveDownload.observeAsState(emptyList())
                val downloadedIds = remember(liveDownloads) {
                    liveDownloads?.mapNotNull { it.id }?.toSet() ?: emptySet()
                }
                val externalRefresh by ExternalAudioReader.getRefreshEvents().observeAsState()
                val scope = rememberCoroutineScope()
                val latestRaw by rememberUpdatedState(rawChildList)

                // Reads the player, not the UI mirror: positions for edits must
                // come from the browser (or the remote session), never from a
                // potentially stale displayed index.
                fun browserSnapshot() = try {
                    fragment.mediaBrowserListenableFuture
                        ?.takeIf { it.isDone }?.get()
                } catch (_: Exception) {
                    null
                }

                // Optimistic edits assume the backend applies them. If no
                // confirming emission arrives, fall back to last known-good
                // instead of stranding a divergent list.
                fun watchConvergence(preIds: List<String>) {
                    val pre = preIds.toList()
                    scope.launch {
                        delay(2000)
                        if (!LanRemoteSession.isActive() && latestRaw.map { it.id } == pre) {
                            queueState = latestRaw
                        }
                    }
                }

                val currentRawSongs = if (isLanActive) (lanQueue ?: emptyList()) else queueState

                // OUX-3.03: offline, the rows that cannot play are dimmed. Worked out off the main thread
                // (Room, Media3's index and the cache), only while the sheet is open on the phone's own queue.
                val offlineNow by NetworkGraph.offlineMode.isOfflineLiveData().observeAsState(OfflineNotice.isOffline())
                var unavailableOfflineIds by remember { mutableStateOf<Set<String>>(emptySet()) }
                LaunchedEffect(isQueueOpen, isLanActive, offlineNow, currentRawSongs, liveDownloads) {
                    unavailableOfflineIds = if (!isQueueOpen || isLanActive || offlineNow != true) {
                        emptySet()
                    } else {
                        val songs = currentRawSongs.filter(::isQueueMusic)
                        withContext(Dispatchers.IO) {
                            UnavailableOfflineRows.unavailableIds(
                                true, ActiveServer.current(), songs, UnavailableOfflineRows.Companion::productionPlayable
                            )
                        }
                    }
                }

                val localIds = remember(currentRawSongs, isLanActive, isQueueOpen) {
                    if (!isQueueOpen || isLanActive) emptyList() else currentRawSongs.filter(::isQueueMusic).map { it.id }.distinct()
                }
                val favoritesSource = remember(localIds, isQueueOpen, isLanActive) {
                    if (isQueueOpen && !isLanActive && localIds.isNotEmpty() && Preferences.showItemRating()) SavedFavorite.observeSongs(localIds) else null
                }
                val savedFavorites = favoritesSource?.observeAsState(emptyMap())?.value ?: emptyMap()
                val ratingsSource = remember(isQueueOpen, isLanActive) {
                    if (isQueueOpen && !isLanActive && Preferences.showItemRating()) QueueRatingProjection.observe() else null
                }
                val savedRatings = ratingsSource?.observeAsState(emptyMap())?.value ?: emptyMap()

                val currentIndex = if (isLanActive) {
                    lanState?.index ?: -1
                } else remember(currentRawSongs, currentItemIndexState, currentSongIdState) {
                    val playerIdx = currentItemIndexState ?: -1
                    if (playerIdx in currentRawSongs.indices &&
                        (currentSongIdState == null || currentRawSongs[playerIdx].id == currentSongIdState)
                    ) {
                        playerIdx
                    } else if (currentSongIdState != null) {
                        val idx = currentRawSongs.indexOfFirst { it.id == currentSongIdState }
                        if (idx >= 0) idx else -1
                    } else {
                        -1
                    }
                }
                val effectiveIsPlaying = if (isLanActive) (lanState?.playing == true) else (isPlayingState ?: false)

                val conflictPrompt = fragment.queueConflictPrompt
                val queueConflict by conflictPrompt?.conflict?.observeAsState() ?: remember { mutableStateOf(null) }
                PlayerQueueSheet(
                    conflict = queueConflict,
                    onConflictChoice = { conflict, keep -> conflictPrompt?.choose(conflict, keep) },
                    isOpen = isQueueOpen,
                    onDismissRequest = { closeQueue() },
                    queueSongs = currentRawSongs,
                    savedFavorites = if (isLanActive) emptyMap() else savedFavorites,
                    savedRatings = savedRatings,
                    localQueue = !isLanActive,
                    currentIndex = currentIndex,
                    currentSongId = currentSongIdState,
                    isPlaying = effectiveIsPlaying,
                    downloadedIds = downloadedIds,
                    unavailableOfflineIds = unavailableOfflineIds,
                    externalRefreshTrigger = externalRefresh,
                    onTrackClick = { clickedIndex, clickedSong, currentSnapshot ->
                        if (LanRemoteSession.isActive()) {
                            val state = LanRemoteSession.current()
                            if (clickedIndex == state.index) {
                                LanRemoteSession.command(if (state.playWhenReady) "pause" else "play")
                            } else {
                                LanRemoteSession.routeEdit("select", clickedIndex, clickedIndex)
                            }
                            return@PlayerQueueSheet
                        }
                        val browserFuture = fragment.mediaBrowserListenableFuture ?: return@PlayerQueueSheet
                        browserFuture.addListener({
                            try {
                                val mediaBrowser = browserFuture.get()
                                val currentIdx = mediaBrowser.currentMediaItemIndex
                                val currentItem = mediaBrowser.currentMediaItem
                                if (currentIdx == clickedIndex && currentItem != null && currentItem.mediaId == clickedSong.id) {
                                    if (mediaBrowser.isPlaying) {
                                        mediaBrowser.pause()
                                    } else {
                                        mediaBrowser.play()
                                    }
                                } else {
                                    if (clickedIndex in 0 until mediaBrowser.mediaItemCount &&
                                        mediaBrowser.getMediaItemAt(clickedIndex).mediaId == clickedSong.id
                                    ) {
                                        mediaBrowser.seekTo(clickedIndex, 0)
                                        mediaBrowser.play()
                                    } else {
                                        MediaManager.startQueue(browserFuture, currentSnapshot, clickedIndex)
                                    }
                                }
                            } catch (e: Exception) {
                                Log.e("PlayerQueueBridge", "Error triggering playback", e)
                            }
                        }, ContextCompat.getMainExecutor(context))
                    },
                    onRemoveTrack = { removeIndex ->
                        val removed = currentRawSongs.getOrNull(removeIndex)
                        if (LanRemoteSession.isActive()) {
                            MediaManager.remove(
                                fragment.mediaBrowserListenableFuture,
                                ArrayList(currentRawSongs),
                                removeIndex
                            )
                            removed?.let { QueueRemoval(listOf(it), removeIndex) }
                        } else {
                            val browser = browserSnapshot()
                            val goesAhead = if (browser != null) {
                                MediaManager.canRemove(browser, currentRawSongs, removeIndex)
                            } else {
                                currentRawSongs.size > 1 && removeIndex != currentIndex
                            }
                            if (browser != null && goesAhead && removeIndex in currentRawSongs.indices) {
                                watchConvergence(latestRaw.map { it.id })
                                queueState = queueState.toMutableList().also { it.removeAt(removeIndex) }
                            }
                            MediaManager.remove(
                                fragment.mediaBrowserListenableFuture,
                                ArrayList(currentRawSongs),
                                removeIndex
                            )
                            // The player refuses the current song and the last one left, which the
                            // row already does not offer to swipe. Only a removal that goes
                            // ahead is announced.
                            removed?.takeIf { goesAhead }?.let { QueueRemoval(listOf(it), removeIndex) }
                        }
                    },
                    onRestoreTracks = { removal ->
                        // The remote device owns the queue in a remote session, and the sheet does
                        // not offer the undo there. Same bookkeeping as a remove or a clear: the
                        // list shows the songs at once and watchConvergence puts the player's
                        // list back if it never confirms.
                        if (!LanRemoteSession.isActive() && SignedInAccount.isInUse(removal.account)) {
                            val browserFuture = fragment.mediaBrowserListenableFuture
                            if (browserFuture != null) {
                                val shown = ArrayList(queueState)
                                val at = removal.index.coerceIn(0, shown.size)
                                watchConvergence(latestRaw.map { it.id })
                                queueState = queueState.toMutableList().also { it.addAll(at, removal.songs) }
                                MediaManager.undoRemoval(browserFuture, shown, ArrayList(removal.songs), at, removal.account)
                            }
                        }
                    },
                    canUndo = !isLanActive,
                    onSwapTracks = { from, to ->
                        if (LanRemoteSession.isActive()) {
                            MediaManager.swap(
                                fragment.mediaBrowserListenableFuture,
                                currentRawSongs,
                                from,
                                to
                            )
                        } else {
                            val reordered = queueState.toMutableList()
                            if (from in reordered.indices && to in reordered.indices) {
                                watchConvergence(latestRaw.map { it.id })
                                val item = reordered.removeAt(from)
                                reordered.add(to, item)
                                queueState = reordered
                                MediaManager.swap(
                                    fragment.mediaBrowserListenableFuture,
                                    ArrayList(reordered),
                                    from,
                                    to
                                )
                            }
                        }
                    },
                    onClearUpcoming = { songs, curIdx ->
                        val browserFuture = fragment.mediaBrowserListenableFuture ?: return@PlayerQueueSheet null
                        val startPos = if (LanRemoteSession.isActive()) {
                            LanRemoteSession.current().index + 1
                        } else {
                            upcomingStart(browserSnapshot(), songs, curIdx) ?: return@PlayerQueueSheet null
                        }
                        val endPos = songs.size
                        if (startPos in 1..endPos) {
                            val cleared = songs.subList(startPos, endPos).toList()
                            if (!LanRemoteSession.isActive()) {
                                watchConvergence(latestRaw.map { it.id })
                                queueState = queueState.take(startPos)
                            }
                            MediaManager.removeRange(browserFuture, ArrayList(songs), startPos, endPos)
                            if (cleared.isNotEmpty()) QueueRemoval(cleared, startPos) else null
                        } else {
                            null
                        }
                    },
                    onShuffleUpcoming = { songs, curIdx ->
                        val browserFuture = fragment.mediaBrowserListenableFuture ?: return@PlayerQueueSheet
                        val startPos = if (LanRemoteSession.isActive()) {
                            LanRemoteSession.current().index + 1
                        } else {
                            upcomingStart(browserSnapshot(), songs, curIdx) ?: return@PlayerQueueSheet
                        }
                        val endPos = songs.size - 1
                        if (startPos in 1..endPos && startPos < endPos) {
                            val childList = songs.toMutableList()
                            childList.subList(startPos, endPos + 1).shuffle()
                            if (!LanRemoteSession.isActive()) {
                                watchConvergence(latestRaw.map { it.id })
                                queueState = ArrayList(childList)
                            }
                            MediaManager.shuffle(browserFuture, ArrayList(songs), childList, startPos, endPos)
                        }
                    },
                    onSaveToPlaylist = ::saveToPlaylist,
                    onDownloadAll = ::downloadAll,
                    onLoadSavedQueue = ::loadSavedQueue,
                    onSheetReady = { sheetHide = it },
                    notice = queueNotice,
                    onNoticeShown = { if (queueNotice === it) queueNotice = null }
                )
            }
        }
    }

    fun openQueue() {
        if (isQueueOpen) return
        composeView.visibility = View.VISIBLE
        isQueueOpen = true
        (fragment.activity as? MainActivity)?.setFeedbackOverlay(feedbackOverlay)
        backCallback?.isEnabled = true
        fragment.updateBottomSheetDraggableState()
    }

    fun closeQueue() {
        if (!isQueueOpen) return
        val hide = sheetHide
        val canAnimate = hide != null &&
            fragment.viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (!canAnimate) {
            closeImmediate()
            return
        }
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            try {
                hide()
            } catch (_: Exception) {
            } finally {
                closeImmediate()
            }
        }
    }

    private fun closeImmediate() {
        if (!isQueueOpen) return
        isQueueOpen = false
        (fragment.activity as? MainActivity)?.clearFeedbackOverlay(feedbackOverlay)
        composeView.visibility = View.GONE
        backCallback?.isEnabled = false
        fragment.updateBottomSheetDraggableState()
    }

    fun toggleQueue() {
        if (isQueueOpen) closeQueue() else openQueue()
    }

    /**
     * The answer to an action started in the Up next sheet, through ActionFeedback: in the sheet
     * while it is open (feedbackOverlay), on the activity once it closed (an answer that comes later).
     */
    private fun say(text: CharSequence, @StringRes actionLabel: Int = 0, action: (() -> Unit)? = null) {
        if (fragment.context == null) return
        if (actionLabel != 0 && action != null) {
            ActionFeedback.show(fragment.activity, text, actionLabel) { action() }
        } else {
            ActionFeedback.show(fragment.activity, text)
        }
    }

    private fun say(@StringRes text: Int) {
        val context = fragment.context ?: return
        say(context.getString(text))
    }

    private fun saveToPlaylist(songs: List<Child>) {
        if (fragment.context == null) return
        if (songs.isEmpty()) {
            say(R.string.player_queue_empty)
            return
        }
        val bundle = Bundle().apply {
            putParcelableArrayList(Constants.TRACKS_OBJECT, ArrayList(songs))
        }
        PlaylistChooserDialog().apply {
            arguments = bundle
        }.show(fragment.parentFragmentManager, null)
    }

    private fun downloadAll(songs: List<Child>) {
        val context = fragment.context ?: return
        if (songs.isEmpty()) {
            say(R.string.player_queue_empty)
            return
        }
        // Locked after the Play trial: the unlock dialog, not a silent "download failed".
        if (com.gesaracino.cithara.util.LockedPrompt.downloadBlocked()) return
        fragment.viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            // The folder index builds off the main thread, so what is already in the folder is left out here.
            val toDownload = if (DownloadStorage.isDirectory(Preferences.getDownloadDirectoryUri())) {
                songs.filter { ExternalAudioReader.getUri(it) == null }
            } else {
                songs
            }
            // The one way to download, which has to be called on the main thread.
            val count = if (toDownload.isEmpty()) {
                0
            } else {
                withContext(Dispatchers.Main) { DownloadUtil.download(context, toDownload, null, null) }
            }
            if (count == 0 && toDownload.isNotEmpty()) {
                // Android refused to start the download service.
                withContext(Dispatchers.Main) {
                    if (fragment.context == null) return@withContext
                    say(
                        context.getString(R.string.notification_download_failed),
                        R.string.action_feedback_retry,
                    ) { if (fragment.isAdded) downloadAll(songs) }
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                val currentContext = fragment.context ?: return@withContext
                val msg = if (count > 0) {
                    ActionFeedback.downloadingText(currentContext.resources, count)
                } else {
                    currentContext.getString(R.string.player_queue_all_downloaded)
                }
                say(msg)
                if (count > 0) NotificationPermission.maybeAskForDownloads(fragment.activity)
            }
        }
    }

    private fun loadSavedQueue() {
        if (fragment.reviewQueueConflict()) return
        if (!Preferences.isSyncronizationEnabled()) return
        if (fragment.context == null) return
        // The repository reports how the call ended just before it posts the queue.
        var outcome: ActionResult = ActionResult.FAILED
        val askedBy = SignedInAccount.current()
        val liveData = playerBottomSheetViewModel.getPlayQueue { outcome = it }
        val observer = object : Observer<PlayQueue?> {
            override fun onChanged(value: PlayQueue?) {
                liveData.removeObserver(this)
                // An answer that arrives after a change of account is for the account that asked, and is dropped.
                if (!SignedInAccount.isInUse(askedBy)) return
                if (fragment.reviewQueueConflict()) return
                val entries = value?.entries
                if (!entries.isNullOrEmpty()) {
                    val currentId = value?.current
                    val matchIndex = entries.indexOfFirst { it.id == currentId }
                    val targetIndex = matchIndex.coerceAtLeast(0)
                    val startPositionMs = if (matchIndex >= 0) (value?.position ?: 0L) else 0L
                    MediaManager.startQueue(fragment.mediaBrowserListenableFuture, entries, targetIndex, startPositionMs)
                    say(R.string.player_queue_loaded)
                } else {
                    say(LegacyActionMessages.loadQueueText(outcome))
                }
            }
        }
        liveData.observe(fragment.viewLifecycleOwner, observer)
    }
}

/**
 * The first upcoming row of the shown queue: the one after the current song, which is found by its id because the
 * player's index means another list where the two differ. Null when that song is not shown.
 */
internal fun upcomingStart(player: Player?, shown: List<Child>, screenIndex: Int): Int? {
    val song = player?.currentMediaItem?.mediaId ?: return screenIndex + 1
    val current = listOf(player.currentMediaItemIndex, screenIndex, shown.indexOfFirst { it.id == song })
        .firstOrNull { shown.getOrNull(it)?.id == song }
    return current?.plus(1)
}
