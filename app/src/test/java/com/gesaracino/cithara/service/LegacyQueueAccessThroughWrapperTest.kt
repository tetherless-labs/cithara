package com.gesaracino.cithara.service

import android.content.Context
import android.content.SharedPreferences
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.ControllerInfo
import androidx.media3.session.SessionCommand
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyLong
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.mockConstruction
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeast
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.robolectric.shadows.ShadowLooper

/**
 * The queue the platform controllers (Android Auto on a phone, the media notification) see is bounded:
 * [BaseSessionCallback.LEGACY_QUEUE_LIMIT] items, past which they are not given `COMMAND_GET_TIMELINE`. The session's
 * player is the [CarErrorTextPlayer]; the callback hears the queue's size from the wrapper's `onTimelineChanged` with
 * `TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED` (Media3: "Timeline changed as a result of a change of the playlist items or
 * the order of the items"). The test changes the size of the wrapped player's playlist across the limit and back and
 * asserts, once the main looper has run, what a listener on the wrapper was told last and what the legacy and the
 * notification controllers were last given. How many timeline events arrive, and when, is not asserted.
 */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class LegacyQueueAccessThroughWrapperTest {
    private val legacyVersion = ControllerInfo.LEGACY_CONTROLLER_VERSION
    private val limit = BaseSessionCallback.LEGACY_QUEUE_LIMIT

    /** As in the session callback's own tests: under Robolectric the Play trial counts as ended unless confirmed. */
    @Before
    fun startUnlocked() {
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(App.getContext())
            .edit().putBoolean("play_unlock_confirmed", true).commit()
    }

    @After
    fun dropTheRegistryListener() {
        com.gesaracino.cithara.util.FavoriteRegistry.onChange = null
        com.gesaracino.cithara.util.FavoriteRegistry.clear()
    }

    private inline fun <T> withApp(block: () -> T): T {
        val app = mock<App>()
        val preferences = mock<SharedPreferences>()
        whenever(app.preferences).thenReturn(preferences)
        whenever(preferences.getString(anyString(), anyOrNull())).thenAnswer { it.getArgument<String?>(1) }
        whenever(preferences.getLong(anyString(), anyLong())).thenReturn(0L)
        mockStatic(App::class.java).use { appStatic ->
            appStatic.`when`<App> { App.getInstance() }.thenReturn(app)
            return block()
        }
    }

    /** What a listener on the wrapper was last told about the playlist. */
    private class Heard : Player.Listener {
        var playlistChangedWindowCount: Int? = null
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) playlistChangedWindowCount = timeline.windowCount
        }
    }

    @Test
    fun theQueueSizeThroughTheWrapperDecidesTheTimelineOfTheLegacyAndNotificationControllers() {
        val fake = CastLikePlayer("q").also { it.commit { items = 10; playWhenReadyNow = true } }
        val wrapper = CarErrorTextPlayer(fake) { "sentence" }
        val heard = Heard().also { wrapper.addListener(it) }
        ShadowLooper.idleMainLooper()

        val context = mock<Context>()
        val service = mock<BaseMediaService>()
        val session = mock<MediaSession>()
        val legacy = mock<ControllerInfo>()
        val notification = mock<ControllerInfo>()
        val modern = mock<ControllerInfo>()
        whenever(context.getString(anyInt())).thenReturn("text")
        whenever(session.player).thenReturn(wrapper)
        whenever(session.isMediaNotificationController(any())).thenReturn(false)
        whenever(session.isMediaNotificationController(notification)).thenReturn(true)
        whenever(session.isAutomotiveController(any())).thenReturn(false)
        whenever(session.isAutoCompanionController(any())).thenReturn(false)
        whenever(session.mediaNotificationControllerInfo).thenReturn(notification)
        whenever(legacy.controllerVersion).thenReturn(legacyVersion)
        whenever(notification.controllerVersion).thenReturn(Int.MAX_VALUE)
        whenever(modern.controllerVersion).thenReturn(Int.MAX_VALUE)
        whenever(session.connectedControllers).thenReturn(listOf(legacy, notification, modern))

        mockConstruction(SessionCommand::class.java).use {
            val callback = BaseSessionCallback(context, service)
            val connected = withApp {
                mapOf(
                    legacy to callback.onConnect(session, legacy).availablePlayerCommands,
                    notification to callback.onConnect(session, notification).availablePlayerCommands,
                )
            }

            /** What the controller has: the commands of its last update, or the ones it connected with. */
            fun timelineOf(controller: ControllerInfo): Boolean {
                val given = argumentCaptor<Player.Commands>()
                verify(session, atLeast(0)).setAvailableCommands(eq(controller), any(), given.capture())
                val commands = given.allValues.lastOrNull() ?: connected.getValue(controller)
                return commands.contains(Player.COMMAND_GET_TIMELINE)
            }

            fun resizeTo(size: Int) {
                fake.commit { items = size; index = 0 }
                repeat(3) { ShadowLooper.idleMainLooper() }
                assertEquals("size $size: the wrapper's last PLAYLIST_CHANGED carried the size", size, heard.playlistChangedWindowCount)
                assertEquals("size $size: the wrapper's playlist", size, wrapper.mediaItemCount)
                val within = size <= limit
                assertEquals("size $size: legacy controller has the timeline", within, timelineOf(legacy))
                assertEquals("size $size: notification controller has the timeline", within, timelineOf(notification))
            }

            assertTrue("connected within the limit", timelineOf(legacy) && timelineOf(notification))
            for (size in listOf(limit, limit + 1, limit + 500, limit, 3, 5000, 0, limit + 1, 1)) resizeTo(size)
            // The modern controller is never given a restricted set.
            verify(session, never()).setAvailableCommands(eq(modern), any(), any())
        }
    }
}
