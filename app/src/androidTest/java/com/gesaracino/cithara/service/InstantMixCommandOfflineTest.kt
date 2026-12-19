package com.gesaracino.cithara.service

import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.util.Preferences
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.util.Constants
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * OUX-3.03: the instant-mix button (notification and car) pressed offline leaves the queue as it is and sends one
 * session error with the offline sentence.
 *
 * A real [MediaSession] over a real player with queue [current, a, b], and the app's [BaseSessionCallback] receiving the
 * command (as it does from the notification controller, which a plain test controller is not, so the callback is called
 * as the session would call it). A [MediaController] on the session listens for the error. The app is offline because
 * the server is marked unreachable, which `OfflineMode` reports. Before OUX-3.03 the upcoming songs were removed first
 * and nothing was said when the mix then could not be fetched.
 *
 * It needs no server. Run it on the test AVD:
 * `ANDROID_SERIAL=emulator-5560 ./gradlew connectedFullDebugAndroidTest
 *  -Pandroid.testInstrumentationRunnerArguments.class=com.gesaracino.cithara.service.InstantMixCommandOfflineTest`
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class InstantMixCommandOfflineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private var player: ExoPlayer? = null
    private var session: MediaSession? = null
    private var callback: BaseSessionCallback? = null
    private var controller: MediaController? = null
    private val errors = CopyOnWriteArrayList<SessionError>()

    @Before
    fun setUp() {
        onMain {
            val exo = ExoPlayer.Builder(context).setLooper(Looper.getMainLooper()).build()
            player = exo
            val service = object : BaseMediaService() {}
            val sessionCallback = object : BaseSessionCallback(context, service) {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo
                ): MediaSession.ConnectionResult = MediaSession.ConnectionResult.AcceptedResultBuilder(session).build()
            }
            callback = sessionCallback
            session = MediaSession.Builder(context, exo).setId("oux-303-" + System.nanoTime()).setCallback(sessionCallback).build()
            exo.setMediaItems(listOf(item("current"), item("a"), item("b")), 0, 0L)
        }
        controller = MediaController.Builder(context, session!!.token)
            .setApplicationLooper(Looper.getMainLooper())
            .setListener(object : MediaController.Listener {
                override fun onError(controller: MediaController, sessionError: SessionError) {
                    errors.add(sessionError)
                }
            })
            .buildAsync()
            .get(15, TimeUnit.SECONDS)
    }

    @After
    fun tearDown() {
        NetworkGraph.serverReachability.recordReachable()
        onMain {
            controller?.release()
            session?.release()
            player?.release()
        }
    }

    @Test
    fun theInstantMixButtonOfflineLeavesTheQueueAndSendsOneOfflineError() {
        NetworkGraph.serverReachability.recordUnreachable()
        assertTrue("Harness check: the app must be offline", NetworkGraph.offlineMode.current())

        val result = onMain { pressInstantMix() }.get(10, TimeUnit.SECONDS)
        assertEquals(SessionResult.RESULT_SUCCESS, result.resultCode)

        val end = System.currentTimeMillis() + 10_000
        while (errors.isEmpty() && System.currentTimeMillis() < end) Thread.sleep(100)
        Thread.sleep(500) // a second error, if one were sent, arrives about now
        assertEquals("one session error", 1, errors.size)
        assertEquals(expectedNotice().message, errors[0].message)
        assertEquals(expectedNotice().code, errors[0].code)

        assertEquals(listOf("current", "a", "b"), onMain { (0 until player!!.mediaItemCount).map { player!!.getMediaItemAt(it).mediaId } })
        assertEquals(0, onMain { player!!.currentMediaItemIndex })
    }

    /**
     * The notice the catalogue gives for the harness's state: the device network, the active server's name (from the
     * database, as the callback reads it) and the connection status the server being unreachable gives.
     */
    private fun expectedNotice(): SessionError {
        val noNetwork = !NetworkGraph.offlineMode.isDeviceConnected()
        val name = Preferences.getServerId()?.let { AppDatabase.getInstance().serverDao().getById(it)?.serverName }
        return SessionNotices(context).mixOffline(noNetwork, name, NetworkGraph.offlineMode.currentStatus())
    }

    private fun pressInstantMix(): ListenableFuture<SessionResult> {
        val s = session!!
        val info = s.connectedControllers.first()
        val command = SessionCommand(Constants.CUSTOM_COMMAND_INSTANT_MIX_ON, Bundle.EMPTY)
        return callback!!.onCustomCommand(s, info, command, Bundle.EMPTY)
    }

    private fun item(id: String): MediaItem {
        val extras = Bundle().apply {
            putString("id", id)
            putString("title", "Song $id")
            putString("artist", "Artist")
            putString("album", "Album")
        }
        val uri = Uri.parse("http://127.0.0.1:9/rest/stream?id=$id&oux=303")
        return MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(MediaMetadata.Builder().setTitle("Song $id").setExtras(extras).build())
            .setUri(uri)
            .setMimeType(MimeTypes.BASE_TYPE_AUDIO)
            .build()
    }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }
}
