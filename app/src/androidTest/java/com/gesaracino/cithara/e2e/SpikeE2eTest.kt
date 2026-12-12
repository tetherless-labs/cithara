package com.gesaracino.cithara.e2e

import android.os.Build
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.gesaracino.cithara.App
import com.gesaracino.cithara.e2e.support.E2eRule
import com.gesaracino.cithara.e2e.support.PlaybackProbe
import com.gesaracino.cithara.e2e.support.Provisioner
import com.gesaracino.cithara.e2e.support.reportE2e
import com.gesaracino.cithara.service.MediaManager
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.ui.activity.MainActivity
import java.util.regex.Pattern
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call

/**
 * E2E-001, the spike: the real app, a real server, real playback.
 *
 * Provisions a server without the sign-in screen ([Provisioner]), starts [MainActivity] and
 * checks that it skips the login, plays the first album of the server through `MediaManager` (the
 * path of the album screen's play button), and observes the playback through a second controller
 * on the exported `MediaService` ([PlaybackProbe]): the track plays for 5 s, a seek lands where it
 * was asked, a pause holds the position.
 *
 * Opt-in: skipped (with a reason, by [E2eRule]) unless the run has `serverIt` and the arguments of
 * `E2eArguments` (`e2e/support/E2eSupport.kt`). Run on a
 * throwaway emulator, with `ANDROID_SERIAL` set:
 *
 * ```
 * ANDROID_SERIAL=<serial> ./gradlew connectedFullDebugAndroidTest \
 *   -Pandroid.testInstrumentationRunnerArguments.class=com.gesaracino.cithara.e2e.SpikeE2eTest \
 *   -Pandroid.testInstrumentationRunnerArguments.serverIt=navidrome \
 *   -Pandroid.testInstrumentationRunnerArguments.e2eServerUrl=... (and e2eUser, e2eSecret, e2eAuth)
 * ```
 *
 * It never logs a credential, an address or a request line. Debug builds do log request lines in
 * the device log: do not save a raw `logcat`.
 */
@RunWith(AndroidJUnit4::class)
class SpikeE2eTest {
    // Skips the class without the opt-in, grants the permissions, applies @OpenFinding.
    @get:Rule
    val e2e = E2eRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val provisioning = Provisioner()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var probe: PlaybackProbe? = null

    @After
    fun tearDown() {
        // Order: playback first, then the screen, then the sign-in, so nothing reads a client that is gone.
        // The probe releases its controller on the main thread, so its close() does not throw; if it
        // ever does, the screen and the sign-in are still cleaned up and the failure is reported.
        try {
            probe?.close()
        } finally {
            runCatching { scenario?.close() }
            runCatching { provisioning.restore() }
        }
    }

    @Test
    fun playsTheFirstAlbumSeeksAndPauses() {
        val device = UiDevice.getInstance(instrumentation)
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")

        // 1. Provision, then start the app: it has to skip the login.
        provisioning.signIn(e2e.config)
        scenario = ActivityScenario.launch(MainActivity::class.java)
        val bottomBar = By.res(Pattern.compile("[^:]+:id/bottom_navigation"))
        assertTrue(
            "MainActivity did not reach the main screen (bottom navigation not shown) within $SCREEN_TIMEOUT_MS ms",
            device.wait(Until.hasObject(bottomBar), SCREEN_TIMEOUT_MS),
        )
        assertFalse(
            "the sign-in screen is shown although the app is signed in",
            device.hasObject(By.res(Pattern.compile("[^:]+:id/login_title"))),
        )

        // 2. The first album of the server, and its tracks, through the app's own client.
        val songs = firstAlbumSongs()
        val first = songs.first()
        val trackSeconds = first.duration ?: 0
        assertTrue("the first track of the first album is too short to seek in ($trackSeconds s)", trackSeconds >= MIN_TRACK_SECONDS)

        // 3. Start playback the way the album screen does, and watch it from a controller of our own.
        val player = PlaybackProbe(instrumentation).also { probe = it }
        player.connect()
        val startRequested = SystemClock.elapsedRealtime()
        MediaManager.startQueue(player.future, songs, 0)

        val playing = player.waitFor("the first track to play", START_TIMEOUT_MS) {
            it.state == Player.STATE_READY && it.isPlaying && it.mediaId == first.id
        }
        val startLatencyMs = SystemClock.elapsedRealtime() - startRequested
        // The provisioner turns continuous play off (FU-45), so the queue is the album and nothing more.
        assertEquals("the queue is not the album: ${playing.describe()}", songs.size, playing.itemCount)

        // 4. The position advances 5 s.
        val playingSince = SystemClock.elapsedRealtime()
        val advanced = player.waitFor("the position to reach 5 s", ADVANCE_TIMEOUT_MS) { it.isPlaying && it.positionMs >= ADVANCE_MS }
        val advanceWallMs = SystemClock.elapsedRealtime() - playingSince

        // 5. Seek forward, and keep playing from there.
        val durationMs = advanced.durationMs.takeIf { it > 0 } ?: (trackSeconds * 1000L)
        val seekTarget = (durationMs * SEEK_FRACTION).toLong().coerceAtLeast(ADVANCE_MS + 3_000)
        player.seekTo(seekTarget)
        val afterSeek = player.waitFor("the position to land near the seek target", SEEK_TIMEOUT_MS) {
            it.positionMs in (seekTarget - 500)..(seekTarget + 4_000) && it.state == Player.STATE_READY
        }
        player.waitFor("playback to continue 1.5 s past the seek target", ADVANCE_TIMEOUT_MS) {
            it.isPlaying && it.positionMs >= seekTarget + 1_500
        }

        // 6. Pause. After a pause the controller shows the position the session itself reported, not an
        // extrapolation, so this is what the real player reached: at least 1 s past the seek target.
        val paused = player.pauseAndSettle()
        val held = player.assertHeld(HOLD_MS)

        reportE2e(
            "spike",
            "sdk=${Build.VERSION.SDK_INT} startLatencyMs=$startLatencyMs advanceWallMs=$advanceWallMs " +
                "durationMs=$durationMs seekTarget=$seekTarget positionAfterSeek=${afterSeek.positionMs} " +
                "positionPaused=${paused.positionMs} positionHeld=${held.positionMs} events=${player.events()}",
        )

        assertTrue(
            "the real player did not advance after the seek: paused at ${paused.positionMs} ms, seek target $seekTarget ms " +
                "(a device without audio output stalls here); events: ${player.events()}",
            paused.positionMs >= seekTarget + 1_000,
        )
        assertTrue("the position passed the end of the track: ${paused.describe()}", paused.positionMs <= durationMs + 500)
        assertFalse("still playing after the pause: ${held.describe()}", held.isPlaying)
        assertTrue(
            "the position moved while paused: ${paused.positionMs} ms then ${held.positionMs} ms",
            held.positionMs - paused.positionMs in -100L..100L,
        )
        assertEquals("the paused track is still the first one", first.id, held.mediaId)
        assertEquals("the player reported an error", null, held.errorName)
    }

    /** The tracks of the first album of `getAlbumList2` (alphabetical), as `Child` rows the player takes. */
    private fun firstAlbumSongs(): List<Child> {
        val client = App.getSubsonicClientInstance(false)
        val albums = answer(client.albumSongListClient.getAlbumList2("alphabeticalByName", 1, 0, null, null), "getAlbumList2")
            .subsonicResponse.albumList2?.albums.orEmpty()
        val albumId = albums.firstOrNull()?.id ?: throw AssertionError("the server has no album")
        val songs = answer(client.browsingClient.getAlbum(albumId), "getAlbum").subsonicResponse.album?.songs.orEmpty()
        assertTrue("the first album has no tracks", songs.isNotEmpty())
        return songs
    }

    /** Runs [call] and returns its body, failing with the operation name and the HTTP or Subsonic status (no address, no query). */
    private fun answer(call: Call<ApiResponse>, operation: String): ApiResponse {
        val response = call.execute()
        val body = response.body() ?: throw AssertionError("$operation answered HTTP ${response.code()} without a body")
        val status = body.subsonicResponse.status
        val error = body.subsonicResponse.error
        assertEquals("$operation answered status $status, error code ${error?.code}", ResponseStatus.OK, status)
        return body
    }

    private companion object {
        const val SCREEN_TIMEOUT_MS = 30_000L
        const val START_TIMEOUT_MS = 45_000L
        const val ADVANCE_TIMEOUT_MS = 20_000L
        const val SEEK_TIMEOUT_MS = 10_000L
        const val ADVANCE_MS = 5_000L
        const val SEEK_FRACTION = 0.6
        const val MIN_TRACK_SECONDS = 15
        const val HOLD_MS = 1_500L
    }
}
