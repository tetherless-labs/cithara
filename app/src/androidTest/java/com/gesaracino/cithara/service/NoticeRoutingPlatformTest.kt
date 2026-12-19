package com.gesaracino.cithara.service

import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assume.assumeTrue
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * The platform side that Robolectric cannot observe: what the platform media session records when a
 * notice is sent for a platform requester. The platform session must receive the error message once and then clear
 * it, and its playback state must not change.
 *
 * The record is read from system_server's `MediaSessionService` debug log (`onSessionPlaybackStateChanged`, written
 * synchronously for every state the session publishes), not from a framework `MediaController` callback: Media3
 * publishes the error and clears it in quick succession (observed, not documented), and the platform pushes only the
 * session's latest state to controllers, so a controller callback can miss the error state. The tests are skipped (assumption)
 * when the platform does not log those lines.
 */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class NoticeRoutingPlatformTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val notices = SessionNotices(context)

    private class Seen(val state: String, val errorMessage: String?)

    private class PlayingPlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        override fun getState(): State = State.Builder()
            .setAvailableCommands(
                Player.Commands.Builder().addAll(
                    Player.COMMAND_PLAY_PAUSE, Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_GET_METADATA,
                ).build(),
            )
            .setPlaylist(listOf(MediaItemData.Builder("song").setMediaItem(MediaItem.fromUri("https://example.org/a")).build()))
            .setPlaybackState(Player.STATE_READY)
            .setPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .build()
    }

    private var session: MediaSession? = null
    private var notification: ListenableFuture<MediaController>? = null
    private val sessionId = "notice-platform-${UUID.randomUUID()}"

    /**
     * The playback states system_server recorded for this test's session, oldest first. Line form:
     * `onSessionPlaybackStateChanged: record=<pkg>/androidx.media3.session.id.<id>/<n> (userId=0)
     * playbackState=PlaybackState {state=PLAYING(3), ..., error=<message or null>}`.
     */
    private fun recorded(): List<Seen> {
        val fd = instrumentation.uiAutomation.executeShellCommand("logcat -d -v raw -s MediaSessionService:D")
        val text = ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes().toString(Charsets.UTF_8) }
        val state = Regex("""state=([A-Z_]+)\(\d+\)""")
        return text.lineSequence()
            .filter { it.contains("onSessionPlaybackStateChanged") && it.contains("androidx.media3.session.id.$sessionId") }
            .map { line ->
                val error = line.substringAfter("error=", "null").substringBeforeLast('}').trim()
                Seen(state.find(line)?.groupValues?.get(1) ?: "?", error.takeIf { it != "null" })
            }
            .toList()
    }

    private fun <T> onMain(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        instrumentation.runOnMainSync { result.set(runCatching(block)) }
        return result.get().getOrThrow()
    }

    private fun until(timeoutMs: Long = 3_000, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(25)
        }
        return condition()
    }

    private fun start(withNotificationController: Boolean) {
        onMain {
            val s = MediaSession.Builder(context, PlayingPlayer()).setId(sessionId).build()
            session = s
            if (withNotificationController) {
                notification = MediaController.Builder(context, s.token)
                    .setConnectionHints(Bundle().apply { putBoolean(MediaController.KEY_MEDIA_NOTIFICATION_CONTROLLER_FLAG, true) })
                    .buildAsync()
            }
        }
        if (withNotificationController) assertTrue("notification controller connects", until(10_000) { notification!!.isDone })
        assumeTrue(
            "the platform does not log MediaSessionService onSessionPlaybackStateChanged at debug level",
            until(5_000) { recorded().isNotEmpty() }
        )
    }

    private fun platformRequester() = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
        "pkg.platform", 1, 1, MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION, 0, false, Bundle.EMPTY, false
    )

    private fun sendAndObserve() {
        val sentence = notices.heartNotSaved().message
        Thread.sleep(300) // let start-up updates settle before marking
        val mark = recorded().size
        onMain { sendNotice(session!!, platformRequester(), notices.heartNotSaved(), "test") }
        assertTrue("the platform session records the message", until { recorded().drop(mark).any { it.errorMessage == sentence } })
        Thread.sleep(300) // a duplicate would arrive by now
        val seen = recorded().drop(mark)
        val states = seen.map { "${it.state}/${it.errorMessage}" }
        assertEquals("exactly one state carries the message: $states", 1, seen.count { it.errorMessage == sentence })
        assertNull("the error is cleared afterwards: $states", seen.last().errorMessage)
        assertTrue("no playback state change: $states", seen.all { it.state == "PLAYING" })
    }

    @Test
    fun withTheNotificationController_thePlatformSessionGetsTheErrorOnceAndStaysPlaying() {
        start(withNotificationController = true)
        assertNotNull(onMain { session!!.mediaNotificationControllerInfo })
        sendAndObserve()
    }

    @Test
    fun withoutTheNotificationController_thePlatformSessionGetsTheErrorOnceAndStaysPlaying() {
        start(withNotificationController = false)
        assertNull(onMain { session!!.mediaNotificationControllerInfo })
        sendAndObserve()
    }

    @After
    fun release() {
        onMain {
            runCatching { notification?.get()?.release() }
            session?.release()
        }
    }
}
