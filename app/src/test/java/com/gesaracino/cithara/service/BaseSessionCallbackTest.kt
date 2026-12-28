package com.gesaracino.cithara.service

import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import androidx.media3.common.HeartRating
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Rating
import androidx.media3.common.Timeline
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.media3.session.MediaSession.ControllerInfo
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.feedback.OfflineNotice
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.FavoriteRegistry
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.mockito.kotlin.any as kAny
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.mockito.kotlin.verify
import org.mockito.kotlin.times
import org.mockito.kotlin.never
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.any
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic

// Robolectric: the commands are flag sets backed by Android's SparseBooleanArray, which the plain
// JVM stubs leave empty, so `contains` and `equals` on them only mean something here.
@RunWith(AndroidJUnit4::class)
class BaseSessionCallbackTest {

    /**
     * Under Robolectric the first install time is 0, so the Play trial counts as ended and the lock
     * refuses resumption. The cached purchase confirmation unlocks it; the key is ignored by the
     * other flavours, so the test stays the same everywhere.
     */
    @Before
    fun startUnlocked() {
        // The queue's resumption waits while a ping is out: none of an earlier test's may be.
        com.gesaracino.cithara.testutil.forgetOutstandingPings()
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(App.getContext())
            .edit().putBoolean("play_unlock_confirmed", true).commit()
    }

    @After
    fun dropTheRegistryListener() {
        FavoriteRegistry.onChange = null
        FavoriteRegistry.clear()
    }

    @Test
    fun updateMediaNotificationCustomLayout_doesNotCrashWhenControllerInfoIsNull() {
        val context = mock<Context>()
        val service = mock<BaseMediaService>()
        val session = mock<MediaSession>()
        val player = mock<Player>()
        val mediaMetadata = mock<MediaMetadata>()

        whenever(context.getString(anyInt())).thenReturn("mock_string")
        whenever(session.player).thenReturn(player)
        whenever(player.mediaMetadata).thenReturn(mediaMetadata)
        whenever(session.mediaNotificationControllerInfo).thenReturn(null)

        mockConstruction(SessionCommand::class.java).use {
            val callback = object : BaseSessionCallback(context, service) {
                fun triggerUpdate() {
                    updateMediaNotificationCustomLayout(session)
                }
            }
            callback.triggerUpdate()
        }
    }

    @Test
    fun onConnect_registersListenerOnlyOnce() {
        val context = mock<Context>()
        val service = mock<BaseMediaService>()
        val session = mock<MediaSession>()
        val controller = mock<ControllerInfo>()
        val player = mock<Player>()

        whenever(context.getString(anyInt())).thenReturn("mock_string")
        whenever(session.player).thenReturn(player)
        // Assume NOT a notification controller for simplicity in this test
        whenever(session.isMediaNotificationController(any())).thenReturn(false)
        whenever(session.isAutomotiveController(any())).thenReturn(false)
        whenever(session.isAutoCompanionController(any())).thenReturn(false)

        mockConstruction(SessionCommand::class.java).use {
            val callback = BaseSessionCallback(context, service)
            
            callback.onConnect(session, controller)
            callback.onConnect(session, controller)
            
            // Should be called only once because of currentSession check
            verify(player, times(1)).addListener(any())
        }
    }

    // ─── The queue the car and the notification see (C1) ───────────────────────────────────────

    /**
     * Runs [block] with the app's preferences answering from [strings] (the default for a key that
     * is not there) and the last instant mix made [lastMixAgoMs] ago.
     */
    private inline fun <T> withApp(
        strings: Map<String, String> = emptyMap(),
        lastMixAgoMs: Long = Long.MAX_VALUE / 2,
        block: () -> T
    ): T {
        val app = mock<App>()
        val preferences = mock<SharedPreferences>()
        whenever(app.preferences).thenReturn(preferences)
        whenever(preferences.getString(anyString(), anyOrNull())).thenAnswer { call ->
            strings[call.getArgument<String>(0)] ?: call.getArgument<String?>(1)
        }
        whenever(preferences.getLong(anyString(), anyLong()))
            .thenReturn(System.currentTimeMillis() - lastMixAgoMs)
        mockStatic(App::class.java).use { appStatic ->
            appStatic.`when`<App> { App.getInstance() }.thenReturn(app)
            return block()
        }
    }

    private fun connectOne(
        queueSize: Int,
        version: Int,
        isNotification: Boolean
    ): Player.Commands {
        val context = mock<Context>()
        val service = mock<BaseMediaService>()
        val session = mock<MediaSession>()
        val controller = mock<ControllerInfo>()
        val player = mock<Player>()

        whenever(context.getString(anyInt())).thenReturn("mock_string")
        whenever(session.player).thenReturn(player)
        whenever(player.mediaItemCount).thenReturn(queueSize)
        whenever(session.isMediaNotificationController(any())).thenReturn(isNotification)
        whenever(session.isAutomotiveController(any())).thenReturn(false)
        whenever(session.isAutoCompanionController(any())).thenReturn(false)
        whenever(controller.controllerVersion).thenReturn(version)

        withApp {
            mockConstruction(SessionCommand::class.java).use {
                return BaseSessionCallback(context, service)
                    .onConnect(session, controller).availablePlayerCommands
            }
        }
    }

    private val legacy = ControllerInfo.LEGACY_CONTROLLER_VERSION

    @Test
    fun onConnect_legacyControllerWithASmallQueueGetsTheTimeline() {
        for (size in listOf(0, 1, BaseSessionCallback.LEGACY_QUEUE_LIMIT)) {
            val commands = connectOne(size, legacy, isNotification = false)
            assertTrue("size $size", commands.contains(Player.COMMAND_GET_TIMELINE))
            assertEquals(BaseSessionCallback.legacyPlayerCommands(size), commands)
        }
    }

    @Test
    fun onConnect_legacyControllerWithALargeQueueDoesNotGetTheTimeline() {
        val commands = connectOne(BaseSessionCallback.LEGACY_QUEUE_LIMIT + 1, legacy, isNotification = false)
        assertFalse(commands.contains(Player.COMMAND_GET_TIMELINE))
        // Everything else stays as it was.
        assertTrue(commands.contains(Player.COMMAND_SEEK_TO_NEXT))
        assertTrue(commands.contains(Player.COMMAND_GET_CURRENT_MEDIA_ITEM))
    }

    @Test
    fun onConnect_mediaNotificationControllerFollowsTheQueueLimit() {
        val small = connectOne(10, Int.MAX_VALUE, isNotification = true)
        val large = connectOne(5000, Int.MAX_VALUE, isNotification = true)
        assertTrue(small.contains(Player.COMMAND_GET_TIMELINE))
        assertFalse(large.contains(Player.COMMAND_GET_TIMELINE))
    }

    @Test
    fun onConnect_modernControllersKeepTimelineCommand() {
        for (size in listOf(10, 5000)) {
            assertEquals(
                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS,
                connectOne(size, Int.MAX_VALUE, isNotification = false)
            )
        }
    }

    /** A connected callback with a legacy controller, the notification controller and a modern one. */
    private inner class Connected(queueSize: Int) {
        val service = mock<BaseMediaService>()
        val session = mock<MediaSession>()
        val player = mock<Player>()
        val legacyController = mock<ControllerInfo>()
        val notificationController = mock<ControllerInfo>()
        val modernController = mock<ControllerInfo>()
        val listener: Player.Listener
        val callback: BaseSessionCallback

        init {
            val context = mock<Context>()
            whenever(context.getString(anyInt())).thenReturn("mock_string")
            whenever(session.player).thenReturn(player)
            whenever(player.mediaItemCount).thenReturn(queueSize)
            whenever(session.isMediaNotificationController(any())).thenReturn(false)
            whenever(session.isMediaNotificationController(notificationController)).thenReturn(true)
            whenever(session.isAutomotiveController(any())).thenReturn(false)
            whenever(session.isAutoCompanionController(any())).thenReturn(false)
            whenever(session.mediaNotificationControllerInfo).thenReturn(notificationController)
            whenever(legacyController.controllerVersion).thenReturn(legacy)
            whenever(notificationController.controllerVersion).thenReturn(Int.MAX_VALUE)
            whenever(modernController.controllerVersion).thenReturn(Int.MAX_VALUE)
            whenever(session.connectedControllers)
                .thenReturn(listOf(legacyController, notificationController, modernController))

            callback = BaseSessionCallback(context, service)
            withApp {
                callback.onConnect(session, legacyController)
                callback.onConnect(session, notificationController)
                callback.onConnect(session, modernController)
            }
            val captor = argumentCaptor<Player.Listener>()
            verify(player).addListener(captor.capture())
            listener = captor.firstValue
        }

        fun playlistChangedTo(size: Int, reason: Int = Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
            val timeline = mock<Timeline>()
            whenever(timeline.windowCount).thenReturn(size)
            listener.onTimelineChanged(timeline, reason)
        }

        fun verifyRenewed(controller: ControllerInfo, withTimeline: Boolean, times: Int = 1) {
            verify(session, times(times)).setAvailableCommands(
                eq(controller),
                any(),
                argThat<Player.Commands> { contains(Player.COMMAND_GET_TIMELINE) == withTimeline }
            )
        }

        fun verifyNothingRenewed() {
            verify(session, never()).setAvailableCommands(any(), any(), any())
        }
    }

    @Test
    fun growingPastTheLimit_withdrawsTheTimelineOnceFromLegacyAndNotification() {
        mockConstruction(SessionCommand::class.java).use {
            val c = Connected(queueSize = 10)

            c.playlistChangedTo(BaseSessionCallback.LEGACY_QUEUE_LIMIT + 1)

            c.verifyRenewed(c.legacyController, withTimeline = false)
            c.verifyRenewed(c.notificationController, withTimeline = false)
            verify(c.session, never()).setAvailableCommands(eq(c.modernController), any(), any())

            // Still beyond the limit: nothing more is sent.
            c.playlistChangedTo(BaseSessionCallback.LEGACY_QUEUE_LIMIT + 500)
            c.playlistChangedTo(BaseSessionCallback.LEGACY_QUEUE_LIMIT + 2)
            verify(c.session, times(2)).setAvailableCommands(any(), any(), any())
        }
    }

    @Test
    fun shrinkingWithinTheLimit_givesTheTimelineBackOnce() {
        mockConstruction(SessionCommand::class.java).use {
            val c = Connected(queueSize = 5000)

            c.playlistChangedTo(BaseSessionCallback.LEGACY_QUEUE_LIMIT)

            c.verifyRenewed(c.legacyController, withTimeline = true)
            c.verifyRenewed(c.notificationController, withTimeline = true)
            verify(c.session, never()).setAvailableCommands(eq(c.modernController), any(), any())

            c.playlistChangedTo(3)
            c.playlistChangedTo(0)
            verify(c.session, times(2)).setAvailableCommands(any(), any(), any())
        }
    }

    @Test
    fun changesWithinTheSameSide_sendNothing() {
        mockConstruction(SessionCommand::class.java).use {
            val c = Connected(queueSize = 10)

            c.playlistChangedTo(11)
            c.playlistChangedTo(150)
            c.playlistChangedTo(0)

            c.verifyNothingRenewed()
        }
    }

    @Test
    fun crossingTheLimitBackAndForth_renewsOncePerFlip() {
        mockConstruction(SessionCommand::class.java).use {
            val c = Connected(queueSize = 10)

            c.playlistChangedTo(300)
            c.playlistChangedTo(20)

            c.verifyRenewed(c.legacyController, withTimeline = false)
            c.verifyRenewed(c.legacyController, withTimeline = true)
        }
    }

    @Test
    fun timelineChangesThatAreNotThePlaylist_areIgnored() {
        mockConstruction(SessionCommand::class.java).use {
            val c = Connected(queueSize = 10)

            c.playlistChangedTo(5000, Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE)

            c.verifyNothingRenewed()
        }
    }

    @Test
    fun switchingToAPlayerOnTheOtherSideOfTheLimit_renewsOnce() {
        mockConstruction(SessionCommand::class.java).use {
            val c = Connected(queueSize = 10)
            val newPlayer = mock<Player>()
            whenever(newPlayer.mediaItemCount).thenReturn(1000)

            c.callback.handlePlayerChanged(c.player, newPlayer)

            verify(newPlayer).addListener(any())
            c.verifyRenewed(c.legacyController, withTimeline = false)
            c.verifyRenewed(c.notificationController, withTimeline = false)

            // A player on the same side changes nothing.
            val another = mock<Player>()
            whenever(another.mediaItemCount).thenReturn(400)
            c.callback.handlePlayerChanged(newPlayer, another)
            verify(c.session, times(2)).setAvailableCommands(any(), any(), any())
        }
    }

    @Test
    fun renewedCommands_keepTheSessionCommandsOfOnConnect() {
        mockConstruction(SessionCommand::class.java).use {
            val c = Connected(queueSize = 10)

            c.playlistChangedTo(1000)

            val notificationCommands = argumentCaptor<SessionCommands>()
            verify(c.session).setAvailableCommands(
                eq(c.notificationController), notificationCommands.capture(), any()
            )
            assertEquals(c.callback.mediaNotificationSessionCommands, notificationCommands.firstValue)
        }
    }

    @Test
    fun handlePlayerChanged_beforeOnConnect_doesNotRegisterListener() {
        val context = mock<Context>()
        val service = mock<BaseMediaService>()
        val session = mock<MediaSession>()
        val controller = mock<ControllerInfo>()
        val player = mock<Player>()

        whenever(context.getString(anyInt())).thenReturn("mock_string")
        whenever(session.player).thenReturn(player)
        whenever(session.isMediaNotificationController(any())).thenReturn(false)
        whenever(session.isAutomotiveController(any())).thenReturn(false)
        whenever(session.isAutoCompanionController(any())).thenReturn(false)

        mockConstruction(SessionCommand::class.java).use {
            val callback = BaseSessionCallback(context, service)
            
            // 1. Player changes before any controller connects (currentSession is null)
            callback.handlePlayerChanged(null, player)
            
            // 2. Controller connects
            callback.onConnect(session, controller)
            
            // Should be registered ONLY ONCE (by onConnect)
            verify(player, times(1)).addListener(any())
        }
    }

    @Test
    fun handlePlayerChanged_afterOnConnect_movesListener() {
        val context = mock<Context>()
        val service = mock<BaseMediaService>()
        val session = mock<MediaSession>()
        val controller = mock<ControllerInfo>()
        val oldPlayer = mock<Player>()
        val newPlayer = mock<Player>()

        whenever(context.getString(anyInt())).thenReturn("mock_string")
        whenever(session.player).thenReturn(oldPlayer)
        whenever(session.isMediaNotificationController(any())).thenReturn(false)
        whenever(session.isAutomotiveController(any())).thenReturn(false)
        whenever(session.isAutoCompanionController(any())).thenReturn(false)

        mockConstruction(SessionCommand::class.java).use {
            val callback = BaseSessionCallback(context, service)
            
            // 1. Initial connection
            callback.onConnect(session, controller)
            verify(oldPlayer, times(1)).addListener(any())
            
            // 2. Player changes (e.g. switch to Cast)
            callback.handlePlayerChanged(oldPlayer, newPlayer)
            
            // Should move the listener
            verify(oldPlayer).removeListener(any())
            verify(newPlayer).addListener(any())
        }
    }

    @Test
    fun onConnect_armsTheRegistryListener() {
        val context = mock<Context>()
        val service = mock<BaseMediaService>()
        val session = mock<MediaSession>()
        val controller = mock<ControllerInfo>()
        val player = mock<Player>()

        whenever(context.getString(anyInt())).thenReturn("mock_string")
        whenever(session.player).thenReturn(player)
        whenever(session.isMediaNotificationController(any())).thenReturn(false)
        whenever(session.isAutomotiveController(any())).thenReturn(false)
        whenever(session.isAutoCompanionController(any())).thenReturn(false)

        FavoriteRegistry.onChange = null

        mockConstruction(SessionCommand::class.java).use {
            val callback = BaseSessionCallback(context, service)
            callback.onConnect(session, controller)

            assertNotNull(FavoriteRegistry.onChange)
        }
    }

    @Test
    fun heartButton_readsTheRegistryWhenTheItemRatingIsStale() {
        val context = mock<Context>()
        val service = mock<BaseMediaService>()
        val player = mock<Player>()
        val app = mock<App>()
        val preferences = mock<SharedPreferences>()
        val extras = mock<Bundle>()

        whenever(context.getString(anyInt())).thenReturn("mock_string")
        whenever(extras.getString("type")).thenReturn(Constants.MEDIA_TYPE_MUSIC)
        whenever(preferences.getString(any(), any())).thenReturn("[heartID]")
        whenever(app.preferences).thenReturn(preferences)

        // The item was loaded before the star, so its own rating is the stale half of the bug.
        val metadata = MediaMetadata.Builder()
            .setExtras(extras)
            .setUserRating(HeartRating(false))
            .build()
        val item = MediaItem.Builder().setMediaId("song1").setMediaMetadata(metadata).build()
        whenever(player.currentMediaItem).thenReturn(item)
        whenever(player.mediaMetadata).thenReturn(metadata)

        FavoriteRegistry.set(FavoriteRegistry.Kind.SONG, "song1", true)

        mockStatic(App::class.java).use { appStatic ->
            appStatic.`when`<App> { App.getInstance() }.thenReturn(app)

            mockConstruction(SessionCommand::class.java).use {
                val callback = object : BaseSessionCallback(context, service) {
                    fun firstButton() = buildCustomLayout(player).first()
                }

                assertEquals(R.drawable.ic_favorite, callback.firstButton().iconResId)
            }
        }
    }
    @Test
    fun heartTap_sendsUnstarWhenTheRegistrySaysStarredAndTheItemRatingIsStale() {
        val context = mock<Context>()
        val service = mock<BaseMediaService>()
        val session = mock<MediaSession>()
        val controller = mock<ControllerInfo>()
        val player = mock<Player>()
        val extras = mock<Bundle>()

        whenever(context.getString(anyInt())).thenReturn("mock_string")
        whenever(extras.getString("type")).thenReturn(Constants.MEDIA_TYPE_MUSIC)
        whenever(session.player).thenReturn(player)

        // The item was loaded before the star, so its own rating is the stale half of the bug.
        val metadata = MediaMetadata.Builder()
            .setExtras(extras)
            .setUserRating(HeartRating(false))
            .build()
        val item = MediaItem.Builder().setMediaId("song1").setMediaMetadata(metadata).build()
        whenever(player.currentMediaItem).thenReturn(item)
        whenever(player.mediaMetadata).thenReturn(metadata)

        FavoriteRegistry.set(FavoriteRegistry.Kind.SONG, "song1", true)

        val sent = mutableListOf<HeartRating>()
        val command = SessionCommand(Constants.CUSTOM_COMMAND_TOGGLE_HEART_ON, mock<Bundle>())

        mockConstruction(SessionCommand::class.java).use {
            val callback = object : BaseSessionCallback(context, service) {
                override fun onSetRating(
                    session: MediaSession,
                    controller: ControllerInfo,
                    rating: Rating
                ): ListenableFuture<SessionResult> {
                    sent.add(rating as HeartRating)
                    return Futures.immediateFuture(mock<SessionResult>())
                }
            }

            callback.onCustomCommand(session, controller, command, mock<Bundle>())
        }

        assertEquals(1, sent.size)
        assertFalse(sent[0].isHeart)
    }

    // ─── The default buttons (C4) ──────────────────────────────────────────────────────────────

    /** The display names of the layout: each id of a string resource is its own text here. */
    private fun layoutNames(strings: Map<String, String>): List<String> {
        val context = mock<Context>()
        val service = mock<BaseMediaService>()
        val player = mock<Player>()
        val metadata = MediaMetadata.Builder().build()
        whenever(context.getString(anyInt())).thenAnswer { "string#${it.getArgument<Int>(0)}" }
        whenever(player.currentMediaItem)
            .thenReturn(MediaItem.Builder().setMediaId("song1").setMediaMetadata(metadata).build())
        whenever(player.mediaMetadata).thenReturn(metadata)

        return withApp(strings) {
            mockConstruction(SessionCommand::class.java).use {
                val callback = object : BaseSessionCallback(context, service) {
                    fun layout() = buildCustomLayout(player)
                }
                callback.layout().map { it.displayName.toString() }
            }
        }
    }

    private fun name(id: Int) = "string#$id"

    private val heart = name(R.string.exo_controls_heart_off_description)
    private val repeat = name(R.string.exo_controls_repeat_off_description)
    private val shuffle = name(R.string.exo_controls_shuffle_on_description)
    private val bolt = name(R.string.session_instant_mix_start)

    @Test
    fun defaultLayout_hasHeartRepeatShuffleAndNoBolt() {
        assertEquals(listOf(heart, repeat, shuffle), layoutNames(emptyMap()))
    }

    @Test
    fun boltChosenFirst_isShownFirst() {
        val names = layoutNames(mapOf("custom_command_first_button" to "[instantMixID]"))
        assertEquals(listOf(bolt, repeat, heart, shuffle), names)
    }

    @Test
    fun boltChosenSecond_isShownSecond() {
        val names = layoutNames(mapOf("custom_command_second_button" to "[instantMixID]"))
        assertEquals(listOf(heart, bolt, repeat, shuffle), names)
    }

    @Test
    fun boltWhileAMixIsLoading_staysABolt() {
        val wasRunning = MediaManager.continuousPlayIsRunning.getAndSet(true)
        try {
            val names = layoutNames(mapOf("custom_command_first_button" to "[instantMixID]"))
            assertEquals(listOf(bolt, repeat, heart, shuffle), names)
        } finally {
            MediaManager.continuousPlayIsRunning.set(wasRunning)
        }
    }

    @Test
    fun boltNotChosen_isNotInTheOtherButtons() {
        val names = layoutNames(
            mapOf(
                "custom_command_first_button" to "[shuffleID]",
                "custom_command_second_button" to "[repeatID]"
            )
        )
        assertEquals(listOf(shuffle, repeat, heart), names)
    }

    // ─── An ignored instant-mix tap is not silent ──────────────────────────────────────────────

    private fun tapInstantMix(
        action: String,
        lastMixAgoMs: Long,
        mixRunning: Boolean,
        offline: Boolean = false
    ): Pair<MediaSession, BaseMediaService> {
        val context = mock<Context>()
        val service = mock<BaseMediaService>()
        val session = mock<MediaSession>()
        val controller = mock<ControllerInfo>()
        val player = mock<Player>()
        whenever(context.getString(anyInt())).thenReturn("mock_string")
        whenever(context.getString(R.string.bottom_sheet_generating_instant_mix)).thenReturn("busy message")
        whenever(session.player).thenReturn(player)
        val command = SessionCommand(action, mock<Bundle>())

        val wasRunning = MediaManager.continuousPlayIsRunning.getAndSet(mixRunning)
        val previousSource = OfflineNotice.offlineSource
        OfflineNotice.offlineSource = { offline }
        try {
            withApp(lastMixAgoMs = lastMixAgoMs) {
                mockConstruction(SessionCommand::class.java).use {
                    // no network: the offline notice is built at once, without a database read
                    val result = BaseSessionCallback(context, service, isDeviceConnected = { false })
                        .onCustomCommand(session, controller, command, mock<Bundle>()).get()
                    assertEquals(SessionResult.RESULT_SUCCESS, result.resultCode)
                }
            }
        } finally {
            MediaManager.continuousPlayIsRunning.set(wasRunning)
            OfflineNotice.offlineSource = previousSource
        }
        return session to service
    }

    @Test
    fun instantMixTap_offline_leavesTheQueueAndSendsOneOfflineError() {
        val (session, service) = tapInstantMix(
            Constants.CUSTOM_COMMAND_INSTANT_MIX_ON, lastMixAgoMs = Long.MAX_VALUE / 2, mixRunning = false, offline = true
        )
        verify(service, never()).onInstantMix(kAny(), anyOrNull())
        val error = argumentCaptor<SessionError>()
        verify(session).sendError(error.capture())
        assertEquals(SessionError.ERROR_IO, error.firstValue.code)
        assertEquals("mock_string", error.firstValue.message)
        verify(session.player, never()).removeMediaItems(anyInt(), anyInt())
    }

    private fun verifyBusyMessageSent(session: MediaSession) {
        val error = argumentCaptor<SessionError>()
        verify(session).sendError(error.capture())
        assertEquals(SessionError.ERROR_INVALID_STATE, error.firstValue.code)
        assertEquals("busy message", error.firstValue.message)
    }

    @Test
    fun instantMixTap_withinTheCooldown_succeedsAndTellsTheController() {
        val (session, service) = tapInstantMix(
            Constants.CUSTOM_COMMAND_INSTANT_MIX_ON, lastMixAgoMs = 2_000, mixRunning = false
        )
        verifyBusyMessageSent(session)
        verify(service, never()).onInstantMix(kAny(), anyOrNull())
    }

    @Test
    fun instantMixTap_whileAMixIsRunning_succeedsAndTellsTheController() {
        val (session, service) = tapInstantMix(
            Constants.CUSTOM_COMMAND_INSTANT_MIX_ON, lastMixAgoMs = Long.MAX_VALUE / 2, mixRunning = true
        )
        verifyBusyMessageSent(session)
        verify(service, never()).onInstantMix(kAny(), anyOrNull())
    }

    @Test
    fun instantMixOffTap_succeedsAndTellsTheController() {
        val (session, _) = tapInstantMix(
            Constants.CUSTOM_COMMAND_INSTANT_MIX_OFF, lastMixAgoMs = Long.MAX_VALUE / 2, mixRunning = true
        )
        verifyBusyMessageSent(session)
    }

    @Test
    fun instantMixTap_whenUsable_startsTheMixWithoutAMessage() {
        val (session, service) = tapInstantMix(
            Constants.CUSTOM_COMMAND_INSTANT_MIX_ON, lastMixAgoMs = Long.MAX_VALUE / 2, mixRunning = false
        )
        verify(service).onInstantMix(kAny(), anyOrNull())
        verify(session, never()).sendError(kAny<SessionError>())
    }

    /** The player button pressed offline, with the device [connected] or not, and the active server named [name]. */
    private fun offlineMixNotice(
        connected: Boolean,
        name: String?,
        status: ConnectionStatus = ConnectionStatus.Online
    ): SessionError {
        val context = App.getContext()
        val service = mock<BaseMediaService>()
        val session = mock<MediaSession>()
        whenever(session.player).thenReturn(mock<Player>())
        val command = SessionCommand(Constants.CUSTOM_COMMAND_INSTANT_MIX_ON, Bundle.EMPTY)
        val lookups = mutableListOf<Runnable>()
        val previousSource = OfflineNotice.offlineSource
        OfflineNotice.offlineSource = { true }
        try {
            val callback = BaseSessionCallback(
                context, service,
                isDeviceConnected = { connected },
                serverName = { name },
                lookupExecutor = { lookups.add(it) },
                mainExecutor = { it.run() },
                connectionStatus = { status },
            )
            callback.onCustomCommand(session, mock<ControllerInfo>(), command, Bundle.EMPTY).get()
        } finally {
            OfflineNotice.offlineSource = previousSource
        }
        // the name is read off the session's thread: nothing is sent before that lookup ran
        assertEquals(if (connected) 1 else 0, lookups.size)
        if (connected) verify(session, never()).sendError(kAny<SessionError>())
        lookups.forEach { it.run() }
        val error = argumentCaptor<SessionError>()
        verify(session).sendError(error.capture())
        return error.firstValue
    }

    @Test
    fun instantMixTap_offlineWithNoNetwork_saysNoConnection() {
        val error = offlineMixNotice(connected = false, name = "Home")
        assertEquals(SessionError.ERROR_IO, error.code)
        assertEquals(App.getContext().getString(R.string.offline_sheet_network_title), error.message)
    }

    @Test
    fun instantMixTap_offlineWithAnUnreachableServer_namesTheServer() {
        val error = offlineMixNotice(connected = true, name = "Home")
        assertEquals(SessionError.ERROR_IO, error.code)
        assertEquals(App.getContext().getString(R.string.offline_sheet_server_title, "Home"), error.message)
    }

    @Test
    fun instantMixTap_offlineWithAnUnreachableServerWithoutAName_saysTheServerIsNotAnswering() {
        val error = offlineMixNotice(connected = true, name = null)
        assertEquals(SessionError.ERROR_IO, error.code)
        assertEquals(App.getContext().getString(R.string.offline_sheet_server_title_no_server), error.message)
    }

    private fun carServer(name: String, address: String) =
        com.gesaracino.cithara.model.Server("id", name, "u", "p", address, 0L, false, null)

    @Test
    fun instantMixTap_offlineWithADerivedServerName_saysTheGenericTextWithoutTheAddress() {
        for (address in listOf("https://music.example.invalid:4533", "http://192.0.2.10:4533", "https://[2001:db8::1]")) {
            val derived = com.gesaracino.cithara.ui.server.ServerAddress.defaultName(address)
            val error = offlineMixNotice(connected = true, name = CarServerName.of(carServer(derived, address)))
            assertEquals(App.getContext().getString(R.string.offline_sheet_server_title_no_server), error.message)
        }
    }

    @Test
    fun instantMixTap_offlineWithAChosenServerName_keepsIt() {
        val error = offlineMixNotice(
            connected = true, name = CarServerName.of(carServer("Home music", "https://music.example.invalid:4533"))
        )
        assertEquals(App.getContext().getString(R.string.offline_sheet_server_title, "Home music"), error.message)
    }

    @Test
    fun instantMixTap_offlineWithATlsFailure_saysTheTitleOfThePhonesSheet() {
        val error = offlineMixNotice(
            connected = true, name = "Home", status = ConnectionStatus.Unreachable(FailureCause.TLS)
        )
        assertEquals(App.getContext().getString(R.string.offline_sheet_tls_title, "Home"), error.message)
    }

    @Test
    fun trialEnded_isBroadcastOnce_notPerController() {
        val context = App.getContext()
        val service = mock<BaseMediaService>()
        val session = mock<MediaSession>()
        val first = mock<ControllerInfo>()
        val second = mock<ControllerInfo>()
        whenever(session.connectedControllers).thenReturn(listOf(first, second))
        BaseSessionCallback(context, service).tellTrialEndedToAll(session)
        val error = argumentCaptor<SessionError>()
        verify(session, times(1)).sendError(error.capture())
        verify(session, never()).sendError(kAny<ControllerInfo>(), kAny<SessionError>())
        assertEquals(SessionError.ERROR_SESSION_PREMIUM_ACCOUNT_REQUIRED, error.firstValue.code)
        assertEquals(context.getString(R.string.session_trial_ended), error.firstValue.message)
    }

    // ─── A heart that cannot be saved is reported to the controller that asked ─────────────────

    private fun media3Controller(): ControllerInfo = mock<ControllerInfo>().also {
        whenever(it.controllerVersion).thenReturn(1)
    }

    private fun platformController(): ControllerInfo = mock<ControllerInfo>().also {
        whenever(it.controllerVersion).thenReturn(ControllerInfo.LEGACY_CONTROLLER_VERSION)
    }

    private fun rate(
        saved: Boolean,
        controller: ControllerInfo = media3Controller(),
        notificationController: ControllerInfo? = null,
    ): Pair<MediaSession, ControllerInfo> {
        val context = App.getContext()
        val session = mock<MediaSession>()
        whenever(session.mediaNotificationControllerInfo).thenReturn(notificationController)
        whenever(session.player).thenReturn(mock<Player>())
        mockConstruction(com.gesaracino.cithara.repository.FavoriteRepository::class.java) { repository, _ ->
            whenever(repository.enqueue(anyOrNull(), anyOrNull(), anyOrNull(), kAny(), kAny())).thenAnswer {
                it.getArgument<java.util.function.Consumer<Boolean>>(4).accept(saved)
            }
        }.use {
            val result = BaseSessionCallback(context, mock<BaseMediaService>())
                .onSetRating(session, controller, "song1", HeartRating(true)).get()
            // the result is unchanged by the notice
            assertEquals(if (saved) SessionResult.RESULT_SUCCESS else SessionError.ERROR_UNKNOWN, result.resultCode)
        }
        return session to controller
    }

    @Test
    fun aHeartThatCannotBeSaved_tellsTheRequestingControllerOnly() {
        val (session, controller) = rate(saved = false)
        val error = argumentCaptor<SessionError>()
        verify(session, times(1)).sendError(eq(controller), error.capture())
        verify(session, never()).sendError(kAny<SessionError>())
        assertEquals(SessionError.ERROR_UNKNOWN, error.firstValue.code)
        assertEquals(App.getContext().getString(R.string.favorite_save_failure), error.firstValue.message)
    }

    @Test
    fun aHeartThatCannotBeSaved_forAPlatformController_goesToTheNotificationControllerOnce() {
        val platform = platformController()
        val notification = media3Controller()
        val (session, _) = rate(saved = false, controller = platform, notificationController = notification)
        val error = argumentCaptor<SessionError>()
        verify(session, times(1)).sendError(eq(notification), error.capture())
        verify(session, never()).sendError(eq(platform), kAny<SessionError>())
        verify(session, never()).sendError(kAny<SessionError>())
        assertEquals(SessionError.ERROR_UNKNOWN, error.firstValue.code)
        assertEquals(App.getContext().getString(R.string.favorite_save_failure), error.firstValue.message)
    }

    @Test
    fun aHeartThatIsSaved_sendsNoNotice() {
        val (session, _) = rate(saved = true)
        verify(session, never()).sendError(kAny<SessionError>())
        verify(session, never()).sendError(kAny<ControllerInfo>(), kAny<SessionError>())
    }

    // ─── A refused Play tells the controller that asked (trial ended) ──────────────────────────

    private fun refusePlay(
        playbackAllowed: Boolean,
        controller: ControllerInfo,
        notificationController: ControllerInfo? = null,
    ): Pair<MediaSession, Int> {
        val session = mock<MediaSession>()
        whenever(session.mediaNotificationControllerInfo).thenReturn(notificationController)
        whenever(session.player).thenReturn(mock<Player>())
        val result = mockStatic(com.gesaracino.cithara.util.AppAccess::class.java).use { access ->
            access.`when`<Boolean> { com.gesaracino.cithara.util.AppAccess.isPlaybackAllowed() }
                .thenReturn(playbackAllowed)
            BaseSessionCallback(App.getContext(), mock<BaseMediaService>())
                .onPlayerCommandRequest(session, controller, Player.COMMAND_PLAY_PAUSE)
        }
        return session to result
    }

    @Test
    fun aRefusedPlay_tellsTheMedia3ControllerThatAskedOnce() {
        val controller = media3Controller()
        val (session, result) = refusePlay(playbackAllowed = false, controller = controller)
        assertEquals(SessionResult.RESULT_ERROR_PERMISSION_DENIED, result)
        val error = argumentCaptor<SessionError>()
        verify(session, times(1)).sendError(eq(controller), error.capture())
        verify(session, never()).sendError(kAny<SessionError>())
        assertEquals(SessionError.ERROR_SESSION_PREMIUM_ACCOUNT_REQUIRED, error.firstValue.code)
        assertEquals(App.getContext().getString(R.string.session_trial_ended), error.firstValue.message)
    }

    @Test
    fun aRefusedPlay_fromAPlatformController_goesToTheNotificationControllerOnce() {
        val platform = platformController()
        val notification = media3Controller()
        val (session, result) = refusePlay(
            playbackAllowed = false, controller = platform, notificationController = notification
        )
        assertEquals(SessionResult.RESULT_ERROR_PERMISSION_DENIED, result)
        val error = argumentCaptor<SessionError>()
        verify(session, times(1)).sendError(eq(notification), error.capture())
        verify(session, never()).sendError(eq(platform), kAny<SessionError>())
        verify(session, never()).sendError(kAny<SessionError>())
        assertEquals(SessionError.ERROR_SESSION_PREMIUM_ACCOUNT_REQUIRED, error.firstValue.code)
        assertEquals(App.getContext().getString(R.string.session_trial_ended), error.firstValue.message)
    }

    @Test
    fun aPlayThatIsAllowed_succeedsAndSendsNoNotice() {
        val (session, result) = refusePlay(playbackAllowed = true, controller = media3Controller())
        assertEquals(SessionResult.RESULT_SUCCESS, result)
        verify(session, never()).sendError(kAny<SessionError>())
        verify(session, never()).sendError(kAny<ControllerInfo>(), kAny<SessionError>())
    }

    @Test
    fun stopInteraction_marksThePlayerStopped() {
        val context = mock<Context>()
        val service = mock<BaseMediaService>()
        val commands = mock<Player.Commands>()
        whenever(context.getString(anyInt())).thenReturn("mock_string")
        whenever(commands.contains(Player.COMMAND_STOP)).thenReturn(true)
        val session = sessionWithPlayerIn(Player.STATE_IDLE)

        mockConstruction(SessionCommand::class.java).use {
            BaseSessionCallback(context, service).onPlayerInteractionFinished(session, mock(), commands)
        }

        verify(service).stoppedSinceError = true
    }

    @Test
    fun stopBatchedWithPlay_leavesThePlayerUnmarked() {
        val context = mock<Context>()
        val service = mock<BaseMediaService>()
        val commands = mock<Player.Commands>()
        whenever(context.getString(anyInt())).thenReturn("mock_string")
        whenever(commands.contains(Player.COMMAND_STOP)).thenReturn(true)
        val session = sessionWithPlayerIn(Player.STATE_BUFFERING)

        mockConstruction(SessionCommand::class.java).use {
            BaseSessionCallback(context, service).onPlayerInteractionFinished(session, mock(), commands)
        }

        verify(service, never()).stoppedSinceError = true
    }

    private fun sessionWithPlayerIn(state: Int): MediaSession {
        val session = mock<MediaSession>()
        val player = mock<Player>()
        whenever(player.playbackState).thenReturn(state)
        whenever(session.player).thenReturn(player)
        return session
    }

    @Test
    fun interactionWithoutStop_leavesThePlayerUnmarked() {
        val context = mock<Context>()
        val service = mock<BaseMediaService>()
        val commands = mock<Player.Commands>()
        whenever(context.getString(anyInt())).thenReturn("mock_string")
        whenever(commands.contains(Player.COMMAND_PLAY_PAUSE)).thenReturn(true)

        mockConstruction(SessionCommand::class.java).use {
            BaseSessionCallback(context, service).onPlayerInteractionFinished(mock(), mock(), commands)
        }

        verify(service, never()).stoppedSinceError = true
        verify(service, never()).stoppedSinceError = false
    }

    // ─── Playback resumption from a headset or car button (A6) ─────────────────────────────────

    private fun resume(
        signedIn: Boolean = true,
        saved: MediaSession.MediaItemsWithStartPosition? = null
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
        val context = mock<Context>()
        val service = mock<BaseMediaService>()
        whenever(context.getString(anyInt())).thenReturn("mock_string")
        val source = SavedQueueSource(
            isSignedIn = { signedIn },
            storedQueue = { if (saved == null) emptyList() else listOf(com.gesaracino.cithara.subsonic.models.Child("x")) },
            lastPlayed = { null },
            mapItems = { saved?.mediaItems ?: emptyList() },
            resumePosition = { 0L },
        )
        mockConstruction(SessionCommand::class.java).use {
            val callback = BaseSessionCallback(
                context, service, source, com.google.common.util.concurrent.MoreExecutors.directExecutor()
            )
            return callback.onPlaybackResumption(mock(), mock(), true)
        }
    }

    @Test
    fun onPlaybackResumption_returnsTheSavedQueueAndPosition() {
        val items = listOf(
            MediaItem.Builder().setMediaId("a").build(),
            MediaItem.Builder().setMediaId("b").build(),
        )

        val result = resume(saved = MediaSession.MediaItemsWithStartPosition(items, 0, 0L)).get()

        assertEquals(listOf("a", "b"), result.mediaItems.map { it.mediaId })
        assertEquals(0, result.startIndex)
        assertEquals(0L, result.startPositionMs)
    }

    @Test
    fun onPlaybackResumption_failsWhenNothingIsSaved() {
        val future = resume(saved = null)

        assertTrue(future.isDone)
        assertTrue(runCatching { future.get() }.isFailure)
    }

    @Test
    fun onPlaybackResumption_failsAtOnceWhenNobodyIsSignedIn() {
        val items = listOf(MediaItem.Builder().setMediaId("a").build())

        val future = resume(signedIn = false, saved = MediaSession.MediaItemsWithStartPosition(items, 0, 0L))

        assertTrue(future.isDone)
        assertTrue(runCatching { future.get() }.isFailure)
    }

    @Test
    fun onPlaybackResumption_resumesTheSongAndPositionTheQueueStoppedAt() {
        val context = mock<Context>()
        val service = mock<BaseMediaService>()
        whenever(context.getString(anyInt())).thenReturn("mock_string")
        val source = SavedQueueSource(
            isSignedIn = { true },
            storedQueue = { listOf(com.gesaracino.cithara.subsonic.models.Child("a"), com.gesaracino.cithara.subsonic.models.Child("b")) },
            lastPlayed = { com.gesaracino.cithara.model.Queue("b") },
            mapItems = { list -> list.map { MediaItem.Builder().setMediaId(it.id).build() } },
            resumePosition = { 91_000L },
        )

        val result = mockConstruction(SessionCommand::class.java).use {
            BaseSessionCallback(context, service, source, com.google.common.util.concurrent.MoreExecutors.directExecutor())
                .onPlaybackResumption(mock(), mock(), true).get()
        }

        assertEquals(1, result.startIndex)
        assertEquals(91_000L, result.startPositionMs)
    }
}
