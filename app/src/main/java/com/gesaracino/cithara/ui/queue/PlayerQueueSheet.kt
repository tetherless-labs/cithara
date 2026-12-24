package com.gesaracino.cithara.ui.queue

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.heightIn
import android.os.Build
import androidx.annotation.AttrRes
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.gesaracino.cithara.R
import com.gesaracino.cithara.library.server.SignedInAccount
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.ui.components.CitharaTypography
import com.gesaracino.cithara.ui.feedback.ActionFeedback
import com.gesaracino.cithara.ui.feedback.AppSnackbar
import com.gesaracino.cithara.ui.feedback.rememberBarDuration
import com.gesaracino.cithara.ui.feedback.showForMillis
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.launch
import sh.calvin.reorderable.rememberReorderableLazyListState

/**
 * Songs that just left the queue, and where they were, so an undo can put them back. [index] is
 * the first position they held.
 */
data class QueueRemoval(val songs: List<Child>, val index: Int, val account: SignedInAccount? = SignedInAccount.current())

/** The part of the available height the queue sheet takes. */
private const val SHEET_HEIGHT_FRACTION = 0.86f

@Composable
fun rememberAppColorScheme(): ColorScheme {
    val context = LocalContext.current
    val isSystemDark = isSystemInDarkTheme()
    val isDark = when (Preferences.getTheme()) {
        "light" -> false
        "dark" -> true
        else -> isSystemDark
    }

    val defaultScheme = when {
        Preferences.isDynamicColorAccent() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        isDark -> darkColorScheme()
        else -> lightColorScheme()
    }

    val isAmoled = isDark && Preferences.isDarkThemeBlack()

    return remember(context, isDark, isAmoled) {
        // MaterialColors resolves references and ColorStateLists correctly;
        // reading TypedValue.data by hand does not (yielding transparent garbage).
        fun resolveColor(@AttrRes attr: Int, fallback: Color): Color {
            val resolved = Color(
                com.google.android.material.color.MaterialColors.getColor(
                    context, attr, fallback.toArgb()
                )
            )
            return if (resolved.alpha == 0f) fallback else resolved
        }

        val primary = resolveColor(com.google.android.material.R.attr.colorPrimary, defaultScheme.primary)
        val onPrimary = resolveColor(com.google.android.material.R.attr.colorOnPrimary, defaultScheme.onPrimary)
        val surface = resolveColor(com.google.android.material.R.attr.colorSurface, defaultScheme.surface)
        val onSurface = resolveColor(com.google.android.material.R.attr.colorOnSurface, defaultScheme.onSurface)
        val onSurfaceVariant = resolveColor(com.google.android.material.R.attr.colorOnSurfaceVariant, defaultScheme.onSurfaceVariant)
        val surfaceContainer = resolveColor(com.google.android.material.R.attr.colorSurfaceContainer, defaultScheme.surfaceContainer)
        val surfaceContainerLow = resolveColor(com.google.android.material.R.attr.colorSurfaceContainerLow, defaultScheme.surfaceContainerLow)
        val surfaceContainerHighest = resolveColor(com.google.android.material.R.attr.colorSurfaceContainerHighest, defaultScheme.surfaceContainerHighest)
        val secondaryContainer = resolveColor(com.google.android.material.R.attr.colorSecondaryContainer, defaultScheme.secondaryContainer)
        val onSecondaryContainer = resolveColor(com.google.android.material.R.attr.colorOnSecondaryContainer, defaultScheme.onSecondaryContainer)
        val error = resolveColor(com.google.android.material.R.attr.colorError, defaultScheme.error)
        val onError = resolveColor(com.google.android.material.R.attr.colorOnError, defaultScheme.onError)
        val errorContainer = resolveColor(com.google.android.material.R.attr.colorErrorContainer, defaultScheme.errorContainer)
        val onErrorContainer = resolveColor(com.google.android.material.R.attr.colorOnErrorContainer, defaultScheme.onErrorContainer)

        defaultScheme.copy(
            primary = primary,
            onPrimary = onPrimary,
            secondaryContainer = secondaryContainer,
            onSecondaryContainer = onSecondaryContainer,
            surface = if (isAmoled) Color.Black else surface,
            surfaceContainerLow = if (isAmoled) Color.Black else surfaceContainerLow,
            surfaceContainer = if (isAmoled) Color(0xFF121212) else surfaceContainer,
            surfaceContainerHighest = if (isAmoled) Color(0xFF1E1E1E) else surfaceContainerHighest,
            onSurface = onSurface,
            onSurfaceVariant = onSurfaceVariant,
            error = error,
            onError = onError,
            errorContainer = errorContainer,
            onErrorContainer = onErrorContainer
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerQueueSheet(
    conflict: com.gesaracino.cithara.library.queue.QueueConflict? = null,
    onConflictChoice: (com.gesaracino.cithara.library.queue.QueueConflict, Boolean) -> Unit = { _, _ -> },
    isOpen: Boolean,
    onDismissRequest: () -> Unit,
    queueSongs: List<Child>,
    savedFavorites: Map<String, Boolean> = emptyMap(),
    savedRatings: Map<String, Int?> = emptyMap(),
    localQueue: Boolean = true,
    currentIndex: Int,
    isPlaying: Boolean,
    downloadedIds: Set<String>,
    unavailableOfflineIds: Set<String> = emptySet(),
    onTrackClick: (Int, Child, List<Child>) -> Unit,
    onRemoveTrack: (Int) -> QueueRemoval?,
    onSwapTracks: (from: Int, to: Int) -> Unit,
    onClearUpcoming: (List<Child>, Int) -> QueueRemoval?,
    onShuffleUpcoming: (List<Child>, Int) -> Unit,
    onSaveToPlaylist: (List<Child>) -> Unit,
    onDownloadAll: (List<Child>) -> Unit,
    onLoadSavedQueue: () -> Unit,
    modifier: Modifier = Modifier,
    onRestoreTracks: (QueueRemoval) -> Unit = {},
    canUndo: Boolean = true,
    currentSongId: String? = null,
    externalRefreshTrigger: Any? = null,
    onSheetReady: ((suspend () -> Unit)) -> Unit = {},
    notice: QueueNotice? = null,
    onNoticeShown: (QueueNotice) -> Unit = {},
) {
    if (!isOpen) return

    val isSystemDark = isSystemInDarkTheme()
    val isDark = when (Preferences.getTheme()) {
        "light" -> false
        "dark" -> true
        else -> isSystemDark
    }
    val isAmoled = isDark && Preferences.isDarkThemeBlack()

    val colorScheme = rememberAppColorScheme()
    val containerColor = if (isAmoled) Color.Black else colorScheme.surfaceContainerLow

    var reorderedChildList by remember { mutableStateOf<List<Child>?>(null) }
    val currentRawSongs = reorderedChildList ?: queueSongs

    val currentSongs = remember(currentRawSongs) {
        // Duplicate tracks need distinct keys, hence "id#n" past the first occurrence.
        val counts = HashMap<String, Int>()
        currentRawSongs.map { child ->
            val occ = counts.getOrDefault(child.id, 0)
            counts[child.id] = occ + 1
            val stableId = if (occ == 0) child.id else "${child.id}#$occ"
            QueueSongItem(
                stableId = stableId,
                song = child
            )
        }
    }

    val currentPlayingStableId = remember(queueSongs, currentIndex, currentSongId) {
        if (currentIndex in queueSongs.indices) {
            val counts = HashMap<String, Int>()
            var targetStableId: String? = null
            for ((i, song) in queueSongs.withIndex()) {
                val occ = counts.getOrDefault(song.id, 0)
                counts[song.id] = occ + 1
                if (i == currentIndex) {
                    targetStableId = if (occ == 0) song.id else "${song.id}#$occ"
                    break
                }
            }
            targetStableId
        } else {
            null
        }
    }

    val effectiveCurrentIndex = remember(currentSongs, currentIndex, currentPlayingStableId, currentSongId) {
        if (currentPlayingStableId != null) {
            val idx = currentSongs.indexOfFirst { it.stableId == currentPlayingStableId }
            if (idx >= 0) idx else currentIndex
        } else if (currentSongId != null) {
            val idx = currentSongs.indexOfFirst { it.song.id == currentSongId }
            if (idx >= 0) idx else currentIndex
        } else {
            currentIndex
        }
    }

    // One height, below the top of the screen: the player's top stays visible behind the sheet.
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val dragHandleLabel = stringResource(R.string.player_drag_handle)
    LaunchedEffect(sheetState) {
        onSheetReady { sheetState.hide() }
    }
    val lazyListState = rememberLazyListState(
        initialFirstVisibleItemIndex = effectiveCurrentIndex.coerceAtLeast(0)
    )

    val hapticFeedback = LocalHapticFeedback.current
    var dragStartIndex by remember { mutableStateOf<Int?>(null) }
    var dragEndIndex by remember { mutableStateOf<Int?>(null) }

    val navBarPadding = WindowInsets.navigationBars.asPaddingValues()
    val reorderScrollPadding = PaddingValues(
        bottom = 72.dp + navBarPadding.calculateBottomPadding()
    )

    val reorderableState = rememberReorderableLazyListState(
        lazyListState = lazyListState,
        scrollThresholdPadding = reorderScrollPadding
    ) { from, to ->
        if (dragStartIndex == null) {
            dragStartIndex = from.index
        }
        dragEndIndex = to.index
        val current = currentRawSongs.toMutableList()
        if (from.index in current.indices && to.index in current.indices) {
            val item = current.removeAt(from.index)
            current.add(to.index, item)
            reorderedChildList = current
        }
        hapticFeedback.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
    }

    // One message at a time, a new one takes the place of the one on screen. It lives in the
    // sheet, so it goes away with it, and no undo outlasts the list it would put the songs into.
    val snackbarHostState = remember { SnackbarHostState() }
    val snackbarScope = rememberCoroutineScope()
    val resources = LocalResources.current
    val currentCanUndo by rememberUpdatedState(canUndo)
    val currentOnRestore by rememberUpdatedState(onRestoreTracks)
    // The app's bar timing (ActionFeedback): about 2.75 s, 5 s with Undo, longer if accessibility asks.
    val barDuration = rememberBarDuration()
    fun announceRemoval(removal: QueueRemoval?) {
        if (removal == null || removal.songs.isEmpty()) return
        val message = if (removal.songs.size == 1) {
            resources.getString(R.string.player_queue_removed_song, removal.songs[0].title.orEmpty())
        } else {
            resources.getQuantityString(
                R.plurals.player_queue_cleared_upcoming, removal.songs.size, removal.songs.size
            )
        }
        val undoLabel = if (currentCanUndo) resources.getString(ActionFeedback.UNDO_LABEL) else null
        snackbarHostState.currentSnackbarData?.dismiss()
        snackbarScope.launch {
            val result = snackbarHostState.showForMillis(
                message, undoLabel, barDuration(undoLabel != null, undoLabel != null)
            )
            if (result == SnackbarResult.ActionPerformed) currentOnRestore(removal)
        }
    }

    // A message from the bridge (an answer to an action started in this sheet): the same host, a new
    // one takes the place of the one on screen. It is handed over at once, and shown from the
    // sheet's own scope, so clearing it in the bridge does not cancel the snackbar.
    val currentOnNoticeShown by rememberUpdatedState(onNoticeShown)
    LaunchedEffect(notice) {
        val shown = notice ?: return@LaunchedEffect
        currentOnNoticeShown(shown)
        snackbarHostState.currentSnackbarData?.dismiss()
        snackbarScope.launch {
            // A message whose action is long-lived (Undo, Retry) keeps the app-wide Undo duration, as announceRemoval does.
            val isUndo = shown.long
            val result = snackbarHostState.showForMillis(
                shown.text.toString(), shown.actionLabel?.toString(), barDuration(isUndo, shown.actionLabel != null)
            )
            if (result == SnackbarResult.ActionPerformed) shown.action?.invoke()
        }
    }

    val totalDurationSeconds = remember(currentSongs) {
        currentSongs.sumOf { (it.song.duration ?: 0).toLong() }
    }

    val upcomingCount = remember(currentSongs.size, effectiveCurrentIndex) {
        if (effectiveCurrentIndex >= 0) {
            (currentSongs.size - (effectiveCurrentIndex + 1)).coerceAtLeast(0)
        } else {
            currentSongs.size
        }
    }

    MaterialTheme(colorScheme = colorScheme, typography = CitharaTypography) {
        ModalBottomSheet(
            onDismissRequest = onDismissRequest,
            sheetState = sheetState,
            containerColor = containerColor,
            contentColor = colorScheme.onSurface,
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            dragHandle = {
                // The standard handle, read by accessibility services as "Drag to close".
                Box(modifier = Modifier.clearAndSetSemantics { contentDescription = dragHandleLabel }) {
                    BottomSheetDefaults.DragHandle()
                }
            },
            modifier = modifier
        ) {
            Box(modifier = Modifier.fillMaxWidth().fillMaxHeight(SHEET_HEIGHT_FRACTION)) {
                Column(modifier = Modifier.fillMaxSize()) {
                    PlayerQueueHeader(
                        songCount = currentSongs.size,
                        totalDurationSeconds = totalDurationSeconds,
                        upcomingSongsCount = upcomingCount,
                        isSyncEnabled = Preferences.isSyncronizationEnabled(),
                        onClearUpcoming = { announceRemoval(onClearUpcoming(currentRawSongs, effectiveCurrentIndex)) },
                        onShuffleUpcoming = { onShuffleUpcoming(currentRawSongs, effectiveCurrentIndex) },
                        onSaveToPlaylist = { onSaveToPlaylist(currentSongs.map { it.song }) },
                        onDownloadAll = { onDownloadAll(currentSongs.map { it.song }) },
                        onLoadSavedQueue = onLoadSavedQueue
                    )

                    if (conflict != null) {
                        androidx.compose.ui.viewinterop.AndroidView(
                            factory = { com.gesaracino.cithara.ui.feedback.ActionMessageCard(it) },
                            modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                            update = { card ->
                                val context = card.context
                                card.bind(
                                    context.getString(R.string.queue_conflict_title),
                                    context.getString(R.string.queue_conflict_message, conflict.serverItems, conflict.deviceItems),
                                    com.gesaracino.cithara.ui.feedback.ActionMessageCard.Action(context.getString(R.string.queue_conflict_keep_device), Runnable { onConflictChoice(conflict, true) }),
                                    com.gesaracino.cithara.ui.feedback.ActionMessageCard.Action(context.getString(R.string.queue_conflict_keep_server), Runnable { onConflictChoice(conflict, false) }),
                                )
                            },
                        )
                    }

                    PlayerQueueList(
                        items = currentSongs,
                        savedFavorites = savedFavorites,
                        savedRatings = savedRatings,
                        localQueue = localQueue,
                        currentIndex = effectiveCurrentIndex,
                        isPlaying = isPlaying,
                        lazyListState = lazyListState,
                        reorderableState = reorderableState,
                        itemContainerColor = containerColor,
                        downloadedIds = downloadedIds,
                        unavailableOfflineIds = unavailableOfflineIds,
                        externalRefreshTrigger = externalRefreshTrigger,
                        onDragStarted = {
                            dragStartIndex = null
                            dragEndIndex = null
                        },
                        onDragStopped = {
                            val initialIndex = dragStartIndex
                            val finalIndex = dragEndIndex
                            dragStartIndex = null
                            dragEndIndex = null
                            reorderedChildList = null
                            if (initialIndex != null && finalIndex != null && initialIndex != finalIndex) {
                                onSwapTracks(initialIndex, finalIndex)
                            }
                        },
                        onTrackClick = { clickedIdx, clickedChild ->
                            onTrackClick(clickedIdx, clickedChild, currentRawSongs)
                        },
                        onRemoveTrack = { removeIndex, _ ->
                            reorderedChildList = null
                            announceRemoval(onRemoveTrack(removeIndex))
                        }
                    )
                }

                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = navBarPadding.calculateBottomPadding() + 8.dp),
                    snackbar = { AppSnackbar(it) }
                )
            }
        }
    }
}
