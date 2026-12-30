package com.gesaracino.cithara.service

import android.content.Context
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.google.common.util.concurrent.ListenableFuture
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLooper
import java.io.File

/**
 * Behavioural proof, with real Media3 objects, of where a notice meant for ONE requesting
 * controller (`sendNotice(session, controller, error, tag)`) arrives.
 *
 * - With the media notification controller connected, the notice updates only the platform session; no Media3
 *   controller (the notification controller included) gets `onError`.
 * - Without it, the broadcast fallback reaches every Media3 controller once, with the same code, message and empty
 *   extras, and changes no player state.
 * - The platform session is NOT observable here: Robolectric 4.18 shadows android.media.session.MediaController as a
 *   stub (ShadowMediaController) that is not connected to the session, so a platform client sees no playback state at
 *   all. What reaches the platform session is therefore proven through the Media3 side only (no controller gets
 *   onError when the notification controller is connected: source-only reading of Media3's MediaSessionImpl.sendError,
 *   observed here, not a documented guarantee).
 * - The two per-controller notices are fixed strings with empty extras, and no app code handles
 *   `MediaController.Listener.onError`, so the fallback cannot change any app screen.
 */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class NoticeRoutingBehaviourTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val notices = SessionNotices(context)

    private class TinyPlayer : SimpleBasePlayer(Looper.getMainLooper()) {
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

    private class Recorder : MediaController.Listener {
        val errors = mutableListOf<SessionError>()
        override fun onError(controller: MediaController, sessionError: SessionError) {
            errors += sessionError
        }
    }

    private val sessions = mutableListOf<MediaSession>()
    private val controllers = mutableListOf<ListenableFuture<MediaController>>()

    @After
    fun tearDown() {
        controllers.forEach { runCatching { it.get().release() } }
        sessions.forEach { runCatching { it.release() } }
    }

    private fun session(): MediaSession =
        MediaSession.Builder(context, TinyPlayer()).setId("notice-routing-${sessions.size}").build().also { sessions += it }

    private fun connect(session: MediaSession, listener: Recorder, notification: Boolean): MediaController {
        val builder = MediaController.Builder(context, session.token).setListener(listener)
        if (notification) {
            builder.setConnectionHints(Bundle().apply { putBoolean(MediaController.KEY_MEDIA_NOTIFICATION_CONTROLLER_FLAG, true) })
        }
        val future = builder.buildAsync()
        controllers += future
        val deadline = System.currentTimeMillis() + 10_000
        while (!future.isDone && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        ShadowLooper.idleMainLooper()
        return future.get()
    }

    private fun platformRequester() = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
        "pkg.platform", 1, 1, MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION, 0, false, Bundle.EMPTY, false
    )

    private fun settle() {
        repeat(5) { ShadowLooper.idleMainLooper(); Thread.sleep(10) }
        ShadowLooper.idleMainLooper()
    }

    private class Snapshot(c: MediaController) {
        val playbackState = c.playbackState
        val playWhenReady = c.playWhenReady
        val playerError = c.playerError
        val mediaId = c.currentMediaItem?.mediaId
        val timelineSize = c.currentTimeline.windowCount
    }

    private fun assertSame(before: Snapshot, c: MediaController) {
        val after = Snapshot(c)
        assertEquals(before.playbackState, after.playbackState)
        assertEquals(before.playWhenReady, after.playWhenReady)
        assertNull(after.playerError)
        assertNull(before.playerError)
        assertEquals(before.mediaId, after.mediaId)
        assertEquals(before.timelineSize, after.timelineSize)
    }

    // ---- 1. normal path ----

    @Test
    fun withTheNotificationControllerConnected_noMedia3ControllerGetsTheNotice() {
        val session = session()
        val ordinaryListener = Recorder()
        val notificationListener = Recorder()
        val ordinary = connect(session, ordinaryListener, notification = false)
        connect(session, notificationListener, notification = true)
        assertNotNull("the notification controller is connected", session.mediaNotificationControllerInfo)
        val before = Snapshot(ordinary)

        sendNotice(session, platformRequester(), notices.heartNotSaved(), "test")
        settle()

        assertEquals("ordinary controller", 0, ordinaryListener.errors.size)
        assertEquals("notification controller", 0, notificationListener.errors.size)
        assertSame(before, ordinary)
    }

    // ---- 2. fallback ----

    @Test
    fun withoutTheNotificationController_theMedia3ControllerGetsTheNoticeOnceAndNothingChanges() {
        val session = session()
        val listener = Recorder()
        val ordinary = connect(session, listener, notification = false)
        assertNull("no notification controller", session.mediaNotificationControllerInfo)
        val before = Snapshot(ordinary)
        val error = notices.heartNotSaved()

        sendNotice(session, platformRequester(), error, "test")
        settle()

        assertEquals(1, listener.errors.size)
        assertEquals(error.code, listener.errors[0].code)
        assertEquals(error.message, listener.errors[0].message)
        assertTrue("extras are empty", listener.errors[0].extras.isEmpty)
        assertSame(before, ordinary)
    }

    // ---- 3. no duplicates ----

    @Test
    fun eachControllerGetsExactlyOneErrorPerNoticeOnTheFallback() {
        val session = session()
        val first = Recorder()
        val second = Recorder()
        connect(session, first, notification = false)
        connect(session, second, notification = false)

        sendNotice(session, platformRequester(), notices.heartNotSaved(), "test")
        settle()
        assertEquals(1, first.errors.size)
        assertEquals(1, second.errors.size)

        sendNotice(session, platformRequester(), notices.trialEnded(), "test")
        settle()
        assertEquals(2, first.errors.size)
        assertEquals(2, second.errors.size)
    }

    @Test
    fun aMedia3RequesterGetsItsNoticeAloneAndOnce() {
        val session = session()
        val requesterListener = Recorder()
        val otherListener = Recorder()
        val requester = connect(session, requesterListener, notification = false)
        // Read while it is the only controller, so that it is the requester for certain.
        val info = session.connectedControllers.single { it.controllerVersion != MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION }
        connect(session, otherListener, notification = false)

        sendNotice(session, info, notices.heartNotSaved(), "test")
        settle()
        assertEquals(1, requesterListener.errors.size + otherListener.errors.size)
        assertNotNull(requester)
        assertEquals("the requester gets the notice", 1, requesterListener.errors.size)
        assertEquals("the other controller gets none", 0, otherListener.errors.size)
    }

    // ---- 4. nothing sensitive ----

    @Test
    fun theTwoPerControllerNoticesAreTheFixedSentenceWithEmptyExtras() {
        val heart = notices.heartNotSaved()
        assertEquals(context.getString(R.string.favorite_save_failure), heart.message)
        assertTrue(heart.extras.isEmpty)
        val trial = notices.trialEnded()
        assertEquals(context.getString(R.string.session_trial_ended), trial.message)
        assertTrue(trial.extras.isEmpty)
    }

    // ---- 5. nothing in the app handles MediaController.Listener.onError ----

    @Test
    fun noAppCodeHandlesAMediaControllerOnError() {
        val root = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
        val files = listOf("src/main/java", "src/full/java", "src/play/java", "src/libre/java").flatMap { dir ->
            File(root, dir).walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList()
        }
        assertTrue("the sources are found", files.size > 50)
        val kotlin = Regex("""\bfun\s+onError\s*\([^)]*\b(MediaController|SessionError)\b""")
        val java = Regex("""\bvoid\s+onError\s*\([^)]*\b(MediaController|SessionError)\b""")
        val found = files.flatMap { f ->
            val text = f.readText()
            (kotlin.findAll(text) + java.findAll(text)).map { "${f.name}: ${it.value.replace(Regex("\\s+"), " ")}" }.toList()
        }
        assertEquals(
            "App code handles MediaController.Listener.onError: $found. A new onError handler must be reviewed against " +
                "The broadcast fallback of sendNotice reaches every Media3 controller, so it could change an app screen.",
            0, found.size
        )
    }
}
