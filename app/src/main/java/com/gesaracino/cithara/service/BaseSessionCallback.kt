package com.gesaracino.cithara.service

import android.annotation.SuppressLint
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.media3.common.HeartRating
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.Rating
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.library.server.SignedInAccount
import com.gesaracino.cithara.ui.feedback.OfflineNotice
import com.gesaracino.cithara.library.favorites.FavoriteOutcomePolicy
import com.gesaracino.cithara.library.favorites.SavedFavorite
import com.gesaracino.cithara.repository.FavoriteRepository
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import com.gesaracino.cithara.util.AppAccess
import com.gesaracino.cithara.util.ConnectionUtil
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.LockedPrompt
import com.gesaracino.cithara.util.TrialEndedNotice
import com.gesaracino.cithara.util.Preferences
import com.gesaracino.cithara.util.StarredAutoDownload
import com.gesaracino.cithara.util.MappingUtil
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.util.FavoriteRegistry
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import java.util.concurrent.Executor
import java.util.concurrent.Executors

private const val TAG = "BaseSessionCallback"

/** What the notification heart does when its request did not succeed (D-6). */
internal enum class HeartFailureAction {
    /** Keep the tap: queue the change for the next flush and report success. */
    QUEUE,

    /** The server refused the change: report the error. */
    FAIL,
}

/**
 * Only the server's final no is a refusal ([refused] is `FavoriteOutcomePolicy.isFinalRefusal`: the
 * item is gone (70), the user may not do it (50), the request is wrong, or an error code other than
 * 0). Every other failure (a sign-in error, error 0, a non-2xx answer such as a proxy's 401 or 429, or no answer at all)
 * is answered by trying again later, so the tap is queued instead of lost, as the outbox keeps
 * those rows (SYNC-001). [httpOk] is part of the signature to document the cases and does not
 * change the decision.
 */
@Suppress("UNUSED_PARAMETER")
internal fun heartFailureAction(refused: Boolean, httpOk: Boolean): HeartFailureAction =
    if (refused) HeartFailureAction.FAIL else HeartFailureAction.QUEUE

/**
 * Whether a player command from a controller may run. While [allowed] is false (the Play trial is over
 * and nothing was bought) only a request to START playback is refused. Media3 sends play and pause as
 * the same [Player.COMMAND_PLAY_PAUSE], so a request to pause is told apart by the player: it can only
 * pause when it is going to play ([playWhenReady]); any other PLAY_PAUSE asks it to start. ExoPlayer keeps
 * playWhenReady true in [Player.STATE_ENDED], where a PLAY_PAUSE restarts the queue, so it is not a pause
 * there. Stop, seek, skip and queue edits stay allowed.
 */
internal fun playerCommandAllowed(
    command: Int,
    playWhenReady: Boolean,
    allowed: Boolean,
    playbackState: Int = Player.STATE_READY,
): Boolean =
    allowed || command != Player.COMMAND_PLAY_PAUSE || (playWhenReady && playbackState != Player.STATE_ENDED)

@UnstableApi
open class BaseSessionCallback(
    protected val context: Context,
    protected val service: BaseMediaService,
    /** The queue a headset or car "play" resumes ([onPlaybackResumption]). */
    private val savedQueue: SavedQueueSource = SavedQueueSource.production(),
    /** Where the saved queue is read and mapped: off the session's thread, as it blocks. */
    private val resumptionExecutor: Executor = defaultResumptionExecutor,
    /** Whether the device has a network: it decides the text of the notice for a mix refused offline. */
    private val isDeviceConnected: () -> Boolean = { NetworkGraph.offlineMode.isDeviceConnected() },
    /** The active server's name, or null. Reads the database, so it runs on [lookupExecutor]. */
    private val serverName: () -> String? = {
        CarServerName.active()
    },
    /** Where [serverName] runs: off the session's thread. */
    private val lookupExecutor: Executor = defaultResumptionExecutor,
    /** Where a notice built off the session's thread is sent: the session's application thread. */
    private val mainExecutor: Executor = Executor { command -> Handler(Looper.getMainLooper()).post(command) },
    /** The connection status, read when the text of a server notice is built: it picks the words, nothing else. */
    private val connectionStatus: () -> ConnectionStatus = { NetworkGraph.offlineMode.currentStatus() },
) : MediaLibraryService.MediaLibrarySession.Callback {

    /** The notices sent as session errors: texts and codes live in [SessionNotices]. */
    private val notices = SessionNotices(context)

    // ─────────────────────────────────────────────────────────────
    // CommandButtons
    // ─────────────────────────────────────────────────────────────

    @get:SuppressLint("PrivateResource")
    // The buttons are built at each read, not once: their labels come from the service's resources, which
    // follow a language chosen while the service runs (Android 7-12).
    private val customCommandToggleShuffleModeOn get() =
        CommandButton.Builder(CommandButton.ICON_SHUFFLE_OFF)
            .setDisplayName(context.getString(R.string.exo_controls_shuffle_on_description))
            .setSessionCommand(SessionCommand(Constants.CUSTOM_COMMAND_TOGGLE_SHUFFLE_MODE_ON, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()

    @get:SuppressLint("PrivateResource")
    private val customCommandToggleShuffleModeOff get() =
        CommandButton.Builder(CommandButton.ICON_SHUFFLE_ON)
            .setDisplayName(context.getString(R.string.exo_controls_shuffle_off_description))
            .setSessionCommand(SessionCommand(Constants.CUSTOM_COMMAND_TOGGLE_SHUFFLE_MODE_OFF, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()

    @get:SuppressLint("PrivateResource")
    private val customCommandToggleRepeatModeOff get() =
        CommandButton.Builder(CommandButton.ICON_REPEAT_OFF)
            .setDisplayName(context.getString(R.string.exo_controls_repeat_off_description))
            .setSessionCommand(SessionCommand(Constants.CUSTOM_COMMAND_TOGGLE_REPEAT_MODE_OFF, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()

    @get:SuppressLint("PrivateResource")
    private val customCommandToggleRepeatModeOne get() =
        CommandButton.Builder(CommandButton.ICON_REPEAT_ONE)
            .setDisplayName(context.getString(R.string.exo_controls_repeat_one_description))
            .setSessionCommand(SessionCommand(Constants.CUSTOM_COMMAND_TOGGLE_REPEAT_MODE_ONE, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()

    @get:SuppressLint("PrivateResource")
    private val customCommandToggleRepeatModeAll get() =
        CommandButton.Builder(CommandButton.ICON_REPEAT_ALL)
            .setDisplayName(context.getString(R.string.exo_controls_repeat_all_description))
            .setSessionCommand(SessionCommand(Constants.CUSTOM_COMMAND_TOGGLE_REPEAT_MODE_ALL, Bundle.EMPTY))
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()

    @Suppress("DEPRECATION")
    private val customCommandToggleHeartOn get() =
        CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setDisplayName(context.getString(R.string.exo_controls_heart_on_description))
            .setSessionCommand(SessionCommand(Constants.CUSTOM_COMMAND_TOGGLE_HEART_ON, Bundle.EMPTY))
            .setIconResId(R.drawable.ic_favorite)
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()

    @Suppress("DEPRECATION")
    private val customCommandToggleHeartOff get() =
        CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setDisplayName(context.getString(R.string.exo_controls_heart_off_description))
            .setSessionCommand(SessionCommand(Constants.CUSTOM_COMMAND_TOGGLE_HEART_OFF, Bundle.EMPTY))
            .setIconResId(R.drawable.ic_favorites_outlined)
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()

    @Suppress("DEPRECATION")
    private val customCommandToggleHeartLoading get() =
        CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setDisplayName(context.getString(R.string.cast_expanded_controller_loading))
            .setSessionCommand(SessionCommand(Constants.CUSTOM_COMMAND_TOGGLE_HEART_LOADING, Bundle.EMPTY))
            .setIconResId(R.drawable.ic_bookmark_sync)
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()

    @Suppress("DEPRECATION")
    private val customCommandInstantMixOn get() =
        CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setDisplayName(context.getString(R.string.session_instant_mix_start))
            .setSessionCommand(SessionCommand(Constants.CUSTOM_COMMAND_INSTANT_MIX_ON, Bundle.EMPTY))
            .setIconResId(R.drawable.ic_instantmix_on)
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()

    // No longer shown; kept in the session's commands for a controller that still holds an old layout
    @Suppress("DEPRECATION")
    private val customCommandInstantMixOff get() =
        CommandButton.Builder(CommandButton.ICON_UNDEFINED)
            .setDisplayName(context.getString(R.string.session_instant_mix_stop))
            .setSessionCommand(SessionCommand(Constants.CUSTOM_COMMAND_INSTANT_MIX_OFF, Bundle.EMPTY))
            .setIconResId(R.drawable.media3_icon_minus_circle_unfilled)
            .setSlots(CommandButton.SLOT_OVERFLOW)
            .build()

    // Standard transport controls. Kept pinned in setMediaButtonPreferences so the custom
    // overflow buttons can't take their place on the last track (see #663).
    private val previousButton get() =
        CommandButton.Builder(CommandButton.ICON_PREVIOUS)
            .setPlayerCommand(Player.COMMAND_SEEK_TO_PREVIOUS)
            .setDisplayName(context.getString(R.string.player_control_previous))
            .build()

    private val playPauseButton get() =
        CommandButton.Builder(CommandButton.ICON_PLAY)
            .setPlayerCommand(Player.COMMAND_PLAY_PAUSE)
            .setDisplayName(context.getString(R.string.session_play_pause))
            .build()

    private val nextButton get() =
        CommandButton.Builder(CommandButton.ICON_NEXT)
            .setPlayerCommand(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            .setDisplayName(context.getString(R.string.player_control_next))
            .build()

    private val customLayoutCommandButtons get() = listOf(
        customCommandToggleShuffleModeOn,
        customCommandToggleShuffleModeOff,
        customCommandToggleRepeatModeOff,
        customCommandToggleRepeatModeOne,
        customCommandToggleRepeatModeAll,
        customCommandToggleHeartOn,
        customCommandToggleHeartOff,
        customCommandToggleHeartLoading,
        customCommandInstantMixOn,
        customCommandInstantMixOff
    )

    private val playerListener = object : Player.Listener {
        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            currentSession?.let { updateMediaNotificationCustomLayout(it) }
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            currentSession?.let { updateMediaNotificationCustomLayout(it) }
        }

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            currentSession?.let { updateMediaNotificationCustomLayout(it) }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            watchCurrentFavorite(mediaItem)
            currentSession?.let { updateMediaNotificationCustomLayout(it) }
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (reason != Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) return
            currentSession?.let { updateLegacyQueueAccess(it, timeline.windowCount) }
        }
    }

    private var currentSession: MediaSession? = null
    private var favoriteSource: LiveData<Boolean?>? = null
    private var favoriteObserver: Observer<Boolean?>? = null
    private var favoriteId: String? = null
    private var savedFavorite: Boolean? = null
    private var released = false

    private fun watchCurrentFavorite(item: MediaItem?) {
        val id = item?.takeIf { it.mediaMetadata.extras?.getString("type") == Constants.MEDIA_TYPE_MUSIC }?.mediaId
        if (id == favoriteId && (id == null || favoriteSource != null)) return
        favoriteObserver?.let { favoriteSource?.removeObserver(it) }
        favoriteSource = null
        favoriteObserver = null
        favoriteId = id
        savedFavorite = null
        if (id == null || released) return
        val source = SavedFavorite.observe(FavoriteRegistry.Kind.SONG, id)
        val observer = Observer<Boolean?> { saved ->
            if (!released && favoriteId == id) {
                savedFavorite = saved
                mainHandler.removeCallbacks(layoutUpdate)
                mainHandler.post(layoutUpdate)
            }
        }
        favoriteSource = source
        favoriteObserver = observer
        source.observeForever(observer)
    }

    /** Rebuilds the notification, lock-screen and car buttons now; used when the player-button settings change. */
    fun refreshCustomLayout() {
        if (released) return
        currentSession?.let { updateMediaNotificationCustomLayout(it) }
    }

    fun release() {
        released = true
        favoriteObserver?.let { favoriteSource?.removeObserver(it) }
        favoriteSource = null
        favoriteObserver = null
        favoriteId = null
        savedFavorite = null
        currentSession?.player?.removeListener(playerListener)
        currentSession = null
        mainHandler.removeCallbacks(layoutUpdate)
    }


    /**
     * Whether the legacy controllers and the media-notification controller were last given
     * [Player.COMMAND_GET_TIMELINE] (the queue is within [LEGACY_QUEUE_LIMIT]). `null` until one of
     * them connects, so nothing is sent while nobody can have a stale answer.
     */
    private var legacyQueueWithinLimit: Boolean? = null

    private val mainHandler = Handler(Looper.getMainLooper())

    private val layoutUpdate =
        Runnable { currentSession?.let { updateMediaNotificationCustomLayout(it) } }

    /**
     * Updates the player listener when the player changes (e.g., when switching to Cast).
     */
    fun handlePlayerChanged(oldPlayer: Player?, newPlayer: Player) {
        oldPlayer?.removeListener(playerListener)
        val session = currentSession
        if (session != null) {
            newPlayer.addListener(playerListener)
            watchCurrentFavorite(newPlayer.currentMediaItem)
            // The new player has its own queue: it may be on the other side of the limit.
            updateLegacyQueueAccess(session, newPlayer.mediaItemCount)
        }
    }

    /**
     * Re-evaluates the queue bound for a queue of [queueSize] items. Only when "within the limit"
     * flips, the media-notification controller and every connected legacy controller get their
     * commands again, which makes Media3 fill or clear the platform queue (once per flip).
     */
    @OptIn(UnstableApi::class)
    private fun updateLegacyQueueAccess(session: MediaSession, queueSize: Int) {
        val within = queueSize <= LEGACY_QUEUE_LIMIT
        val previous = legacyQueueWithinLimit
        if (previous == within) return
        legacyQueueWithinLimit = within
        // Nobody had connected yet: whoever connects next is given the current answer.
        if (previous == null) return

        val playerCommands = legacyPlayerCommands(queueSize)
        val controllers = LinkedHashSet<MediaSession.ControllerInfo>()
        session.mediaNotificationControllerInfo?.let { controllers.add(it) }
        session.connectedControllers.filterTo(controllers) {
            it.controllerVersion == MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION
                    || session.isMediaNotificationController(it)
        }
        controllers.forEach {
            session.setAvailableCommands(it, sessionCommandsFor(session, it), playerCommands)
        }
    }

    @OptIn(UnstableApi::class)
    val mediaNotificationSessionCommands =
        MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
            .also { builder ->
                customLayoutCommandButtons.forEach { commandButton ->
                    commandButton.sessionCommand?.let { builder.add(it) }
                }
            }.build()

    companion object {
        private val defaultResumptionExecutor: Executor by lazy { Executors.newSingleThreadExecutor() }

        /** How long a resumption waits for the server address to settle before it maps the queue. */
        private const val RESUMPTION_PING_WAIT_MS = 3_000L

        /**
         * The longest queue the legacy controllers (Android Auto on a phone) and the media
         * notification see. Media3 copies the whole timeline into the platform queue, with every
         * item's metadata extras, and sends it again on every change: thousands of items caused a
         * system-wide out of memory (upstream #1265). Past this size [Player.COMMAND_GET_TIMELINE] is
         * withheld from them, so this bounds the memory that fix protected, while shorter queues
         * show in the car.
         */
        const val LEGACY_QUEUE_LIMIT = 200

        /**
         * The player commands of a legacy controller or the media notification controller for a
         * queue of [queueSize] items: the default ones, with the timeline (the car's queue) only
         * when the queue is within [LEGACY_QUEUE_LIMIT].
         */
        @OptIn(UnstableApi::class)
        fun legacyPlayerCommands(queueSize: Int): Player.Commands {
            val builder = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
            if (queueSize > LEGACY_QUEUE_LIMIT) builder.remove(Player.COMMAND_GET_TIMELINE)
            return builder.build()
        }
    }

    // ─────────────────────────────────────────────────────────────
    // Playback resumption
    // ─────────────────────────────────────────────────────────────

    /**
     * A headset or car button (or the system's resume card) asked to play while the app is closed
     * and the player has no queue: the queue the app saved, at the song and position it stopped at
     * (the same one the service restores at launch, [SavedQueueSource]). Fails at once when nobody
     * is signed in and when nothing is saved, so the button does nothing instead of playing nothing.
     */
    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        isForPlayback: Boolean
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        Log.d(TAG, "onPlaybackResumption forPlayback=$isForPlayback")
        // Media3 starts playing itself once this future completes, without asking onPlayerCommandRequest.
        if (isForPlayback && !AppAccess.isPlaybackAllowed()) {
            tellTrialEnded(mediaSession, controller)
            return Futures.immediateFailedFuture(IllegalStateException("The trial has ended"))
        }
        val signedIn = try {
            savedQueue.isSignedIn()
        } catch (e: Exception) {
            false
        }
        if (!signedIn) {
            return Futures.immediateFailedFuture(IllegalStateException("Nobody is signed in"))
        }

        val result = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
        val askedBy = SignedInAccount.current()
        resumptionExecutor.execute {
            try {
                // The first ping of a restart is still outstanding; its answer settles the session.
                val until = SystemClock.elapsedRealtime() + RESUMPTION_PING_WAIT_MS
                while (ConnectionUtil.pingsOutstanding() && SystemClock.elapsedRealtime() < until) {
                    Thread.sleep(25)
                }
                val saved = savedQueue.load()
                Util.postOrRun(Handler(Looper.getMainLooper())) {
                    // An answer that arrives after a change of account is for the account that asked, and is dropped.
                    if (saved == null || !SignedInAccount.isInUse(askedBy)) {
                        result.setException(IllegalStateException("No queue is saved"))
                    } else {
                        result.set(saved)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "onPlaybackResumption failed", e)
                result.setException(e)
            }
        }
        return result
    }

    // ─────────────────────────────────────────────────────────────
    // onConnect
    // ─────────────────────────────────────────────────────────────

    /**
     * The one gate for every controller's play (app, notification, lock screen, widget, Android Auto,
     * media buttons): after the Play trial a request to start playback is refused and the controller is
     * told why. Pause, stop and seek are not touched. A per-command hook, not a player wrapper, because
     * the service swaps its player (cast, renderers) and plays from its own code on the player directly.
     */
    @OptIn(UnstableApi::class)
    override fun onPlayerCommandRequest(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        playerCommand: Int
    ): Int {
        if (playerCommand != Player.COMMAND_PLAY_PAUSE) return SessionResult.RESULT_SUCCESS
        if (playerCommandAllowed(
                playerCommand,
                session.player.playWhenReady,
                AppAccess.isPlaybackAllowed(),
                session.player.playbackState,
            )
        ) {
            return SessionResult.RESULT_SUCCESS
        }
        Log.i(TAG, "Play refused: the trial has ended")
        tellTrialEnded(session, controller)
        return SessionResult.RESULT_ERROR_PERMISSION_DENIED
    }

    /**
     * One non-fatal session error for the controller, plus the phone notification. Android Auto did not
     * display it after a refused Play (head-unit check); the notification informs the person.
     */
    @OptIn(UnstableApi::class)
    private fun tellTrialEnded(session: MediaSession, controller: MediaSession.ControllerInfo) {
        // The app's own screens get the unlock dialog; a car or another app only gets the error below.
        runCatching { LockedPrompt.requestFromPlayback(controller.packageName == context.packageName) }
        // With no screen open nothing else says why the play did nothing.
        TrialEndedNotice.postIfNeeded(context)
        sendTrialEndedError(session, controller)
    }

    /**
     * The safety net ([LockGuardListener]) has no requesting controller: playback started by a legacy
     * car or voice request, continuous play or the LAN receiver. The error is broadcast once so every
     * controller gets one report (Android Auto did not display it in the head-unit check; the phone
     * notification informs the person), and the app's own screens get the unlock dialog.
     */
    @OptIn(UnstableApi::class)
    fun tellTrialEndedToAll(session: MediaSession) {
        val controllers = runCatching { session.connectedControllers }.getOrDefault(emptyList())
        runCatching { LockedPrompt.requestFromPlayback(controllers.any { it.packageName == context.packageName }) }
        TrialEndedNotice.postIfNeeded(context)
        // One report for the event: it is sent once to the session (a broadcast), not once per connected controller.
        sendNotice(session, notices.trialEnded(), TAG)
    }

    @OptIn(UnstableApi::class)
    private fun sendTrialEndedError(session: MediaSession, controller: MediaSession.ControllerInfo) {
        sendNotice(session, controller, notices.trialEnded(), TAG)
    }

    @OptIn(UnstableApi::class)
    override fun onPlayerInteractionFinished(
        session: MediaSession,
        controllerInfo: MediaSession.ControllerInfo,
        playerCommands: Player.Commands
    ) {
        if (playerCommands.contains(Player.COMMAND_STOP) && session.player.playbackState == Player.STATE_IDLE) {
            service.stoppedSinceError = true
        }
    }

    @OptIn(UnstableApi::class)
    override fun onConnect(
        session: MediaSession,
        controller: MediaSession.ControllerInfo
    ): MediaSession.ConnectionResult {
        val isLegacyOrNotification =
            controller.controllerVersion == MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION
                    || session.isMediaNotificationController(controller)
        val queueSize = session.player.mediaItemCount
        val playerCommands =
            if (isLegacyOrNotification) {
                legacyQueueWithinLimit = queueSize <= LEGACY_QUEUE_LIMIT
                legacyPlayerCommands(queueSize)
            } else {
                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
            }

        // Reset listener on every AA connection to avoid stale state after reconnection.
        // AA may call onConnect multiple times (double gearhead event observed in logs).
        if (currentSession == null
            || session.isAutomotiveController(controller)
            || session.isAutoCompanionController(controller)) {
            Log.d(TAG, "onConnect: remove and add listener")
            currentSession?.let { session.player.removeListener(playerListener) }
            currentSession = session
            session.player.addListener(playerListener)
            watchCurrentFavorite(session.player.currentMediaItem)
            FavoriteRegistry.onChange = Runnable {
                mainHandler.removeCallbacks(layoutUpdate)
                mainHandler.post(layoutUpdate)
            }
        }

        if (usesNotificationCommands(session, controller)) {
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(mediaNotificationSessionCommands)
                .setAvailablePlayerCommands(playerCommands)
                .setMediaButtonPreferences(buildMediaButtonPreferences(session.player))
                .build()
        }

        return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            .setAvailableSessionCommands(sessionCommandsFor(session, controller))
            .setAvailablePlayerCommands(playerCommands)
            .build()
    }

    /** The media notification and the car controllers get the custom buttons' commands. */
    private fun usesNotificationCommands(session: MediaSession, controller: MediaSession.ControllerInfo) =
        session.isMediaNotificationController(controller) ||
                session.isAutomotiveController(controller) ||
                session.isAutoCompanionController(controller)

    /** The session commands [controller] gets: the same rule at connection and when they are renewed. */
    @OptIn(UnstableApi::class)
    private fun sessionCommandsFor(
        session: MediaSession,
        controller: MediaSession.ControllerInfo
    ): SessionCommands =
        if (usesNotificationCommands(session, controller)) {
            mediaNotificationSessionCommands
        } else {
            MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                .add(SessionCommand(Constants.CUSTOM_COMMAND_PLAY_NEXT, Bundle.EMPTY))
                .build()
        }

    // ─────────────────────────────────────────────────────────────
    // Custom layout
    // ─────────────────────────────────────────────────────────────

    @OptIn(UnstableApi::class)
    protected fun updateMediaNotificationCustomLayout(
        session: MediaSession,
        isRatingPending: Boolean = false
    ) {
        val controller = session.mediaNotificationControllerInfo ?: return
        session.setMediaButtonPreferences(
            controller,
            buildMediaButtonPreferences(session.player, isRatingPending)
        )
    }

    // Pinned transport controls + the custom buttons (each in SLOT_OVERFLOW), built as one
    // media-button-preferences list so the custom buttons actually render in the notification on
    // Android 13 (#787); the deprecated setCustomLayout stopped applying them there once
    // setMediaButtonPreferences was introduced for #663.
    private fun buildMediaButtonPreferences(
        player: Player,
        isRatingPending: Boolean = false
    ): ImmutableList<CommandButton> {
        val buttons = mutableListOf(previousButton, playPauseButton, nextButton)
        buttons.addAll(buildCustomLayout(player, isRatingPending))
        return ImmutableList.copyOf(buttons)
    }

    protected fun buildCustomLayout(
        player: Player,
        isRatingPending: Boolean = false
    ): ImmutableList<CommandButton> {
        val customLayout = mutableListOf<CommandButton>()

        // The instant-mix bolt replaces every song after the current one and says nothing about it
        // but an icon, so it is only shown when the user chose it as the first or second button.
        val allButtons = listOf(
            "[heartID]",
            "[repeatID]",
            "[shuffleID]")
        val tabButton = listOfNotNull(
            Preferences.getCustomCommandFirstButton(),
            Preferences.getCustomCommandSecondButton()
        ).distinct()

        val remainingButtons = allButtons.filter { it !in tabButton }

        tabButton.forEach { id ->
            getCommandButton(id, player, isRatingPending)?.let { customLayout.add(it) }
        }

        remainingButtons.forEach { id ->
            getCommandButton(id, player, isRatingPending)?.let { customLayout.add(it) }
        }

        return ImmutableList.copyOf(customLayout)
    }

    private fun getCommandButton(id: String, player: Player, isRatingPending: Boolean): CommandButton? {
        return when (id) {
            "[heartID]" -> when {
                player.currentMediaItem == null || isRatingPending -> null
                isCurrentItemStarred(player) -> customCommandToggleHeartOn
                else -> customCommandToggleHeartOff
            }

            "[shuffleID]" -> if (player.shuffleModeEnabled) customCommandToggleShuffleModeOff
            else customCommandToggleShuffleModeOn

            "[repeatID]" -> when (player.repeatMode) {
                Player.REPEAT_MODE_ONE -> customCommandToggleRepeatModeOne
                Player.REPEAT_MODE_ALL -> customCommandToggleRepeatModeAll
                else -> customCommandToggleRepeatModeOff
            }

            // Always the bolt: nothing can be stopped while a mix loads, a tap then says a mix is coming
            "[instantMixID]" -> customCommandInstantMixOn
            else -> null
        }
    }

    // A star made in the app writes the registry and never the session, so the playing item keeps
    // whatever rating it was loaded with. Read the registry first and keep the item's own rating
    // as the fallback.
    private fun isCurrentItemStarred(player: Player): Boolean {
        val item = player.currentMediaItem ?: return false
        val itemRating = (player.mediaMetadata.userRating as? HeartRating)?.isHeart == true
        if (item.mediaMetadata.extras?.getString("type") != Constants.MEDIA_TYPE_MUSIC) return itemRating
        val saved = savedFavorite.takeIf { favoriteId == item.mediaId }
        return if (saved != null) FavoriteRegistry.resolveSaved(FavoriteRegistry.Kind.SONG, item.mediaId, saved)
        else FavoriteRegistry.resolveStale(FavoriteRegistry.Kind.SONG, item.mediaId, itemRating)
    }

    // ─────────────────────────────────────────────────────────────
    // Rating (heart)
    // ─────────────────────────────────────────────────────────────

    override fun onSetRating(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        rating: Rating
    ): ListenableFuture<SessionResult> {
        return onSetRating(
            session,
            controller,
            session.player.currentMediaItem!!.mediaId,
            rating
        )
    }

    override fun onSetRating(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaId: String,
        rating: Rating
    ): ListenableFuture<SessionResult> {
        val isStarring = (rating as HeartRating).isHeart
        val future = SettableFuture.create<SessionResult>()
        FavoriteRepository().enqueue(mediaId, null, null, isStarring) { saved ->
            if (saved) {
                applyHeartToQueue(session, mediaId, isStarring)
                // The heart works on the song in the queue; a song the queue no longer holds has nothing to download from.
                if (isStarring) {
                    StarredAutoDownload.onSongStarred(context, queuedSong(session, mediaId))
                }
                updateMediaNotificationCustomLayout(session)
                // This reports that the local action was saved, not server acknowledgement.
                future.set(SessionResult(SessionResult.RESULT_SUCCESS))
            } else {
                updateMediaNotificationCustomLayout(session)
                // The requesting controller (a car) is told too; the phone app's controller has no error listener.
                sendNotice(session, controller, notices.heartNotSaved(), TAG)
                future.set(SessionResult(SessionError(SessionError.ERROR_UNKNOWN, context.getString(R.string.session_error_generic))))
            }
        }
        return future
    }

    private fun queuedSong(session: MediaSession, mediaId: String): Child? {
        for (i in 0 until session.player.mediaItemCount) {
            val mediaItem = session.player.getMediaItemAt(i)
            if (mediaItem.mediaId == mediaId) return MappingUtil.mapToChild(mediaItem)
        }
        return null
    }

    /** Shows the new heart on every queue item with [mediaId]. */
    private fun applyHeartToQueue(session: MediaSession, mediaId: String, isStarring: Boolean) {
        for (i in 0 until session.player.mediaItemCount) {
            val mediaItem = session.player.getMediaItemAt(i)
            if (mediaItem.mediaId == mediaId) {
                val newMetadata = mediaItem.mediaMetadata.buildUpon()
                    .setUserRating(HeartRating(isStarring)).build()
                session.player.replaceMediaItem(
                    i,
                    mediaItem.buildUpon().setMediaMetadata(newMetadata).build()
                )
            }
        }
    }

    // ─────────────────────────────────────────────────────────────
    // Custom commands dispatcher
    // ─────────────────────────────────────────────────────────────

    @OptIn(UnstableApi::class)
    override fun onCustomCommand(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle
    ): ListenableFuture<SessionResult> {
        Log.d(TAG, "onCustomCommand: ${customCommand.customAction}")

        return when (customCommand.customAction) {
            Constants.CUSTOM_COMMAND_INSTANT_MIX_ON -> {
                if (OfflineNotice.isOffline()) {
                    // A mix needs the server: the queue stays as it is and the button says why (OUX-3.03).
                    Log.d(TAG, "onCustomCommand: instant mix offline")
                    tellInstantMixOffline(session)
                } else if (!MediaManager.continuousPlayIsRunning.get() && Preferences.isInstantMixUsable()) {
                    Log.d(TAG, "onCustomCommand: start onInstantMix")
                    service.onInstantMix(session) { updateMediaNotificationCustomLayout(session) }
                } else {
                    Log.d(TAG, "onCustomCommand: onInstantMix not usable")
                    tellInstantMixBusy(session)
                }

                updateMediaNotificationCustomLayout(session)
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            // The button shown while a mix is being fetched: nothing to stop, so say a mix is coming.
            Constants.CUSTOM_COMMAND_INSTANT_MIX_OFF -> {
                tellInstantMixBusy(session)
                updateMediaNotificationCustomLayout(session)
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            Constants.CUSTOM_COMMAND_PLAY_NEXT -> {
                service.requestPlayNextFixup(
                    args.getInt(Constants.PLAY_NEXT_INSERT_POS, -1),
                    args.getInt(Constants.PLAY_NEXT_COUNT, 0),
                    args.getInt(Constants.PLAY_NEXT_TARGET_COUNT, -1)
                )
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            Constants.CUSTOM_COMMAND_TOGGLE_SHUFFLE_MODE_ON -> {
                session.player.shuffleModeEnabled = true
                updateMediaNotificationCustomLayout(session)
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            Constants.CUSTOM_COMMAND_TOGGLE_SHUFFLE_MODE_OFF -> {
                session.player.shuffleModeEnabled = false
                updateMediaNotificationCustomLayout(session)
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            Constants.CUSTOM_COMMAND_TOGGLE_REPEAT_MODE_OFF,
            Constants.CUSTOM_COMMAND_TOGGLE_REPEAT_MODE_ONE,
            Constants.CUSTOM_COMMAND_TOGGLE_REPEAT_MODE_ALL -> {
                val nextMode = when (session.player.repeatMode) {
                    Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_ALL
                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ONE
                    else -> Player.REPEAT_MODE_OFF
                }
                session.player.repeatMode = nextMode
                updateMediaNotificationCustomLayout(session)
                Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            Constants.CUSTOM_COMMAND_TOGGLE_HEART_ON,
            Constants.CUSTOM_COMMAND_TOGGLE_HEART_OFF -> {
                val isCurrentlyLiked = isCurrentItemStarred(session.player)
                updateMediaNotificationCustomLayout(session, isRatingPending = true)
                onSetRating(session, controller, HeartRating(!isCurrentlyLiked))
            }
            else -> Futures.immediateFuture(
                SessionResult(SessionError(SessionError.ERROR_NOT_SUPPORTED, customCommand.customAction))
            )
        }
    }

    /**
     * An instant-mix tap that was ignored (a mix is being fetched, or the last one was less than
     * 10 s ago) is answered with a non-fatal message (code INVALID_STATE) instead of silence.
     * Runs on the session's application thread, like [onCustomCommand].
     */
    @OptIn(UnstableApi::class)
    private fun tellInstantMixBusy(session: MediaSession) {
        sendNotice(session, notices.mixBusy(), TAG)
    }

    /**
     * The instant-mix button pressed offline: one non-fatal session error, no queue change. It says "No
     * connection" without a network and the server's title otherwise, like the browse rows do.
     */
    @OptIn(UnstableApi::class)
    private fun tellInstantMixOffline(session: MediaSession) {
        if (!isDeviceConnected()) {
            sendNotice(session, notices.mixOffline(noNetwork = true, serverName = null), TAG)
            return
        }
        // the name may come from the database: not on the session's thread
        lookupExecutor.execute {
            val name = runCatching { serverName() }.getOrNull()
            mainExecutor.execute { sendNotice(session, notices.mixOffline(noNetwork = false, serverName = name, status = connectionStatus()), TAG) }
        }
    }

    // ─────────────────────────────────────────────────────────────
    // onAddMediaItems — basic version (without AA)
    // should be overridden in MediaLibrarySessionCallback for the full Cithara release
    // ─────────────────────────────────────────────────────────────

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: List<MediaItem>
    ): ListenableFuture<List<MediaItem>> {
        Log.d(TAG, "onAddMediaItems")
        val updatedMediaItems = mediaItems.map { mediaItem ->
            val mediaMetadata = mediaItem.mediaMetadata
            val newMetadata = mediaMetadata.buildUpon()
                .setArtist(
                    mediaMetadata.artist
                        ?: radioStationAddress(mediaMetadata)
                        ?: ""
                )
                .build()
            mediaItem.buildUpon()
                .setUri(mediaItem.requestMetadata.mediaUri)
                .setMediaMetadata(newMetadata)
                .setMimeType(MimeTypes.BASE_TYPE_AUDIO)
                .build()
        }
        return Futures.immediateFuture(updatedMediaItems)
    }

    /**
     * The artist line of a radio item without an artist is its station address, which the player
     * shows; any other item without an artist has no artist line.
     */
    private fun radioStationAddress(mediaMetadata: MediaMetadata): String? =
        if (mediaMetadata.extras?.getString("type") == Constants.MEDIA_TYPE_RADIO)
            mediaMetadata.extras?.getString("uri")
        else null
}
