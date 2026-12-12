package com.gesaracino.cithara.e2e.support

import android.os.Build
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.gesaracino.cithara.App
import com.gesaracino.cithara.service.MediaManager
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.util.PlaybackFailureReason
import com.google.common.collect.ImmutableList
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call

/**
 * The self-test of the playback probe (E2E-003), part 1: the rules that need no server and no
 * player, with made-up samples, tracks and errors. It runs in every connected run.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackProbeRuleSelfTest {
    /** [seconds] of samples every 100 ms; the position at wall time `t` is `position(t)`. */
    private fun trace(seconds: Int, position: (Long) -> Long): List<PositionSample> =
        (0..seconds * 10).map { i -> val t = i * 100L; PositionSample(1_000_000 + t, position(t)) }

    @Test
    fun aWorkingPlayerAdvancesAboutTheWallTime() {
        val samples = trace(6) { t -> 20_000 + t }
        assertEquals(Progress(advancedMs = 6_000, wallMs = 6_000), ProgressRule.progress(samples))
        assertFalse(ProgressRule.stuck(samples))
    }

    @Test
    fun aSlightlySlowPlayerIsNotStuck() {
        // 85 % of the wall time, for instance a seek in the middle of the window.
        assertFalse(ProgressRule.stuck(trace(6) { t -> 20_000 + t * 85 / 100 }))
    }

    @Test
    fun aPausedPlayerIsStuck() {
        assertTrue(ProgressRule.stuck(trace(6) { 20_000 }))
    }

    @Test
    fun theSawToothOfAStuckPlayerIsStuckWhateverThePhaseOfTheWindow() {
        // The controller extrapolates up to 3 s, then the session's report puts it back where the player is.
        for (phase in 0L until ProgressRule.SESSION_UPDATE_MS step 100L) {
            val samples = trace(6) { t -> 20_000 + (t + phase) % ProgressRule.SESSION_UPDATE_MS }
            assertTrue("phase $phase: ${ProgressRule.progress(samples)}", ProgressRule.stuck(samples))
        }
        // The worst case: the window opens right after a report and closes right before the next one.
        val worst = trace(6) { t -> 20_000 + if (t < 3_000) t else if (t < 5_999) t - 3_000 else 2_999 }
        assertTrue(ProgressRule.stuck(worst))
    }

    @Test
    fun aWindowTooShortToTellStuckFromWorkingIsRefused() {
        ProgressRule.requireDistinguishing(ProgressRule.DEFAULT_WINDOW_MS, ProgressRule.DEFAULT_MIN_ADVANCE_FRACTION)
        ProgressRule.requireDistinguishing(ProgressRule.MAX_WINDOW_MS, 0.5)
        assertTrue(runCatching { ProgressRule.requireDistinguishing(5_000, 0.5) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { ProgressRule.requireDistinguishing(10_001, 0.6) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching { ProgressRule.requireDistinguishing(6_000, 1.5) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun theCauseOfAStallIsNamedFromTheState() {
        fun snapshot(state: Int, playWhenReady: Boolean, isPlaying: Boolean) =
            PlayerSnapshot(state, playWhenReady, isPlaying, 0, 0, "id", 0, 1)
        assertEquals(StallCause.PAUSED, StallCause.of(snapshot(Player.STATE_READY, false, false)))
        assertEquals(StallCause.BUFFERING, StallCause.of(snapshot(Player.STATE_BUFFERING, true, false)))
        assertEquals(StallCause.ENDED, StallCause.of(snapshot(Player.STATE_ENDED, true, false)))
        assertEquals(StallCause.IDLE, StallCause.of(snapshot(Player.STATE_IDLE, true, false)))
        assertEquals(StallCause.PLAYING_BUT_NOT_ADVANCING, StallCause.of(snapshot(Player.STATE_READY, true, true)))
    }

    @Test
    fun theDecodedFormatIsTheSelectedAudioTrackAndUnknownFieldsAreNull() {
        val selected = Format.Builder().setSampleMimeType("audio/mpeg").setContainerMimeType("audio/mpeg")
            .setSampleRate(44_100).setChannelCount(2).setAverageBitrate(192_000).build()
        val other = Format.Builder().setSampleMimeType("audio/flac").setSampleRate(96_000).setChannelCount(2).build()
        val unknown = Format.Builder().setSampleMimeType("audio/opus").build()
        fun group(format: Format, selectedTrack: Boolean) =
            Tracks.Group(TrackGroup(format), false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(selectedTrack))
        val tracks = Tracks(ImmutableList.of(group(other, false), group(selected, true)))
        assertEquals(
            DecodedFormat("audio/mpeg", "audio/mpeg", 44_100, 2, 192_000),
            DecodedFormat.of(tracks),
        )
        assertEquals(DecodedFormat("audio/opus", null, null, null, null), DecodedFormat.of(Tracks(ImmutableList.of(group(unknown, true)))))
        assertNull("no selected track, no format", DecodedFormat.of(Tracks(ImmutableList.of(group(other, false)))))
        assertNull(DecodedFormat.of(Tracks.EMPTY))
    }

    @Test
    fun aPlayerErrorIsReportedWithItsCodeAndReasonAndNeverItsText() {
        val secret = "tok3n-5ecret"
        val notFound = PlaybackException(
            "Response code: 404 for https://host.invalid/rest/stream?t=$secret",
            null,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        )
        val failure = PlayerFailure.of(notFound, deviceOnline = true)
        assertEquals("ERROR_CODE_IO_BAD_HTTP_STATUS", failure.codeName)
        assertEquals(PlaybackFailureReason.NOT_ON_SERVER, failure.reason)
        assertEquals(404, failure.httpStatus)
        assertFalse("the text of the error leaked: ${failure.describe()}", failure.describe().contains(secret) || failure.describe().contains("host.invalid"))

        val subsonic = PlayerFailure.of(PlaybackException("Subsonic error 50", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED), deviceOnline = true)
        assertEquals(PlaybackFailureReason.ACCESS_REFUSED, subsonic.reason)
        assertEquals(50, subsonic.subsonicCode)
        assertTrue(subsonic.describe(), subsonic.describe().contains("subsonic=50"))

        val offline = PlayerFailure.of(PlaybackException("x", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED), deviceOnline = false)
        assertEquals(PlaybackFailureReason.NO_CONNECTION, offline.reason)
        val stopped = PlayerFailure.of(PlaybackException("x", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED), deviceOnline = true)
        assertEquals(PlaybackFailureReason.SERVER_STOPPED, stopped.reason)
    }

    @Test
    fun aSnapshotDescribesTheBufferAheadAndNoMediaItem() {
        val snapshot = PlayerSnapshot(Player.STATE_READY, true, true, 1_000, 200_000, "song-1", 0, 3, bufferedPositionMs = 31_000)
        assertEquals(30_000, snapshot.bufferedAheadMs)
        assertTrue(snapshot.describe(), snapshot.describe().contains("bufferedAheadMs=30000"))
        assertEquals(0, snapshot.copy(bufferedPositionMs = 500).bufferedAheadMs)
    }
}

/**
 * The self-test of the playback probe (E2E-003), part 2: against a live server, with the real app
 * and real playback. Opt-in like every end-to-end class ([E2eRule]); run on a throwaway emulator
 * with `ANDROID_SERIAL` set:
 *
 * ```
 * ANDROID_SERIAL=<serial> ./gradlew connectedFullDebugAndroidTest \
 *   -Pandroid.testInstrumentationRunnerArguments.class=com.gesaracino.cithara.e2e.support.PlaybackProbeSelfTest \
 *   -Pandroid.testInstrumentationRunnerArguments.serverIt=<server> (and e2eServerUrl, e2eUser, e2eSecret, e2eAuth)
 * ```
 *
 * No message carries an address, a media item, a user name or a secret.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackProbeSelfTest {
    @get:Rule
    val e2e = E2eRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val provisioner = Provisioner()
    private var probe: PlaybackProbe? = null

    @After
    fun tearDown() {
        try {
            probe?.close()
        } finally {
            runCatching { provisioner.restore() }
        }
    }

    private fun start(): Pair<PlaybackProbe, List<Child>> {
        val device = UiDevice.getInstance(instrumentation)
        device.wakeUp()
        device.executeShellCommand("wm dismiss-keyguard")
        provisioner.signIn(e2e.config)
        val songs = firstAlbumSongs()
        val player = PlaybackProbe(instrumentation).also { probe = it }
        player.connect()
        MediaManager.startQueue(player.future, songs, 0)
        player.waitForPlaying(songs.first().id)
        return player to songs
    }

    @Test
    fun waitsForPlaybackSeeksPausesAndReportsTheDecodedFormat() {
        val (player, songs) = start()
        val first = songs.first()
        val trackMs = (first.duration ?: 0) * 1000L
        assertTrue("the first track is too short to seek in (${first.duration} s)", trackMs >= 15_000)

        val playing = player.waitForPosition(3_000)
        val format = player.awaitAudioFormat()
        val advance = player.assertAdvancing()
        val buffered = player.waitForBuffered(2_000)
        val seekTarget = (trackMs * 0.6).toLong()
        val seek = player.seek(seekTarget)
        val paused = player.pauseAndSettle()
        val held = player.assertHeld()
        player.assertNoError()
        reportE2e(
            "probe_self_test",
            "server=${e2e.config.server.name} sdk=${Build.VERSION.SDK_INT} format=[${format.describe()}] " +
                "advance=${advance.endPositionMs - advance.startPositionMs}/${advance.wallMs}ms bufferedAheadMs=${buffered.bufferedAheadMs} " +
                "seekTarget=$seekTarget resumedAfterMs=${seek.resumedAfterMs} afterSeek=${seek.positionAfterMs} " +
                "seekAdvance=${seek.advance?.let { it.endPositionMs - it.startPositionMs }} pausedAt=${paused.positionMs} heldAt=${held.positionMs}",
        )

        assertTrue("not playing the first track: ${playing.describe()}", playing.mediaId == first.id)
        assertNotNull("the player selected no audio mime type: ${format.describe()}", format.sampleMimeType)
        assertTrue("the sample rate is unknown or not positive: ${format.describe()}", (format.sampleRateHz ?: 0) > 0)
        assertTrue("the channel count is unknown or not positive: ${format.describe()}", (format.channelCount ?: 0) > 0)
        assertTrue("the position did not advance: $advance", advance.endPositionMs - advance.startPositionMs >= 3_600)
        assertTrue("seek did not move forward: $seek", seek.advance!!.endPositionMs > seekTarget)
        assertTrue("the paused position is before the seek target: ${paused.describe()}", paused.positionMs >= seekTarget)
        assertFalse(held.isPlaying)
    }

    @Test
    fun aPausedPlayerIsReportedAsStuckWithItsCauseWithinTenSeconds() {
        val (player, _) = start()
        player.waitForPosition(2_000)
        // Not the probe's own wait: something else (here, a bare pause) stops the playback during the check.
        player.pause()
        val begin = SystemClock.elapsedRealtime()
        val failure = runCatching { player.assertAdvancing() }.exceptionOrNull()
        val tookMs = SystemClock.elapsedRealtime() - begin
        reportE2e("probe_self_test_stuck", "server=${e2e.config.server.name} detectedAfterMs=$tookMs message=${failure?.message}")

        assertTrue("a paused player was not reported (took $tookMs ms): $failure", failure is AssertionError)
        assertTrue("reported after $tookMs ms, more than 10 s", tookMs <= ProgressRule.MAX_WINDOW_MS)
        val message = failure!!.message.orEmpty()
        assertTrue(message, message.contains("position stuck at"))
        assertTrue(message, message.contains("cause=PAUSED"))
        assertFalse("the message holds an address: $message", message.contains("http", ignoreCase = true) || message.contains("://"))
        // And waiting for a position on the paused player says the same, at its stuck window, not at its timeout.
        val waiting = runCatching { player.waitForPosition(10_000_000, timeoutMs = 20_000) }.exceptionOrNull()
        assertTrue("waiting on a paused player did not report it as stuck: $waiting", waiting?.message.orEmpty().contains("position stuck at"))
    }

    /**
     * A stream that stops arriving is reported as a stuck position. Needs a host that makes the
     * server's port drop packets while the test runs (an emulator with `adb root` and an `iptables`
     * DROP rule on the server's port), so it is opt-in with `e2eStallHandshake=1`, and skipped with a
     * reason otherwise. The handshake: the test reports `stall_handshake ready`, waits until the
     * server's port no longer answers, starts a song that is not in the cache, and checks the
     * report; it then reports `stall_handshake done` and waits for the port to answer again.
     */
    @Test
    fun aStreamThatStopsArrivingIsReportedAsStuckWithinTenSeconds() {
        if (InstrumentationRegistry.getArguments().getString("e2eStallHandshake") != "1") {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "needs e2eStallHandshake=1 and a host that drops the server's port (see the test's KDoc)")
        }
        val (player, _) = start()
        player.waitForPosition(2_000)
        val other = albumSongs(offset = 1)
        val url = e2e.config.serverUrl.toHttpUrl()

        reportE2e("stall_handshake", "ready")
        waitUntil("the server's port to stop answering", 120_000) { !reachable(url.host, url.port) }
        MediaManager.startQueue(player.future, other, 0)
        val begin = SystemClock.elapsedRealtime()
        val failure = runCatching { player.assertAdvancing() }.exceptionOrNull()
        val tookMs = SystemClock.elapsedRealtime() - begin
        val message = failure?.message.orEmpty()
        reportE2e("stall_handshake", "done detectedAfterMs=$tookMs message=$message")
        waitUntil("the server's port to answer again", 120_000) { reachable(url.host, url.port) }

        assertTrue("a stalled stream was not reported (took $tookMs ms): $failure", failure is AssertionError)
        assertTrue("reported after $tookMs ms, more than 10 s", tookMs <= ProgressRule.MAX_WINDOW_MS + 2_000)
        assertTrue(message, message.contains("position stuck at") || message.contains("player error"))
        assertFalse("the message holds an address: $message", message.contains("://"))
    }

    @Test
    fun aSongTheServerDoesNotKnowIsReportedWithItsCodeAndReason() {
        val (player, songs) = start()
        val template = songs.first()
        val unknown = Child(id = "e2e-unknown-song", title = "e2e unknown song", suffix = template.suffix, duration = template.duration)
        MediaManager.startQueue(player.future, listOf(unknown), 0)
        val failure = player.waitForError()
        reportE2e("probe_self_test_error", "server=${e2e.config.server.name} error=${failure.describe()}")

        assertTrue("an error without a code name: $failure", failure.codeName.isNotBlank())
        assertTrue("an unknown song is not a sign-in or a connection problem: $failure", failure.reason != PlaybackFailureReason.NO_CONNECTION)
        val readable = runCatching { player.assertNoError() }.exceptionOrNull()?.message.orEmpty()
        assertTrue("the readable failure holds an address: $readable", !readable.contains("://"))
    }

    @Test
    fun closeReleasesTheControllerOnTheMainThreadAndCanBeCalledTwice() {
        val (player, _) = start()
        player.close()
        assertTrue("the controller was not released", player.future.isDone)
        player.close()
        probe = null
    }

    private fun firstAlbumSongs(): List<Child> = albumSongs(offset = 0)

    /** The tracks of the album at [offset] of `getAlbumList2` (alphabetical). */
    private fun albumSongs(offset: Int): List<Child> {
        val client = App.getSubsonicClientInstance(false)
        val albums = answer(client.albumSongListClient.getAlbumList2("alphabeticalByName", 1, offset, null, null), "getAlbumList2")
            .subsonicResponse.albumList2?.albums.orEmpty()
        val albumId = albums.firstOrNull()?.id ?: throw AssertionError("the server has no album at offset $offset")
        val songs = answer(client.browsingClient.getAlbum(albumId), "getAlbum").subsonicResponse.album?.songs.orEmpty()
        if (songs.isEmpty()) fail("the first album has no tracks")
        return songs
    }

    private fun reachable(host: String, port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(host, port), 1_500) }
        true
    } catch (_: IOException) {
        false
    }

    private fun waitUntil(what: String, timeoutMs: Long, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition()) {
            if (SystemClock.elapsedRealtime() > deadline) throw AssertionError("timed out after $timeoutMs ms waiting for $what")
            Thread.sleep(500)
        }
    }

    private fun answer(call: Call<ApiResponse>, operation: String): ApiResponse {
        val response = call.execute()
        val body = response.body() ?: throw AssertionError("$operation answered HTTP ${response.code()} without a body")
        val status = body.subsonicResponse.status
        assertEquals("$operation answered status $status, error code ${body.subsonicResponse.error?.code}", ResponseStatus.OK, status)
        return body
    }
}
