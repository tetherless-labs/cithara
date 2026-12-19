package com.gesaracino.cithara.e2e

import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.exoplayer.offline.Download
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.e2e.screens.AlbumRobot
import com.gesaracino.cithara.e2e.screens.BottomBar
import com.gesaracino.cithara.e2e.screens.DeviceRoot
import com.gesaracino.cithara.e2e.screens.DownloadProbe
import com.gesaracino.cithara.e2e.screens.DownloadsRobot
import com.gesaracino.cithara.repository.DownloadRepository
import com.gesaracino.cithara.e2e.screens.ErrorWatch
import com.gesaracino.cithara.e2e.screens.HomeRobot
import com.gesaracino.cithara.e2e.screens.OutageKind
import com.gesaracino.cithara.e2e.screens.PlayerRobot
import com.gesaracino.cithara.e2e.screens.SearchRobot
import com.gesaracino.cithara.e2e.screens.FirewallOutage
import com.gesaracino.cithara.e2e.screens.Ui
import com.gesaracino.cithara.e2e.screens.emptyStreamingCache
import com.gesaracino.cithara.e2e.screens.isPopupRetryShown
import com.gesaracino.cithara.e2e.screens.isPopupShown
import com.gesaracino.cithara.e2e.screens.openSongMenu
import com.gesaracino.cithara.e2e.screens.startSongs
import com.gesaracino.cithara.e2e.screens.submit
import com.gesaracino.cithara.e2e.screens.tapMenuEntry
import com.gesaracino.cithara.e2e.screens.tapPopupRetry
import com.gesaracino.cithara.e2e.screens.terminalNotificationTitle
import com.gesaracino.cithara.e2e.screens.waitForPopup
import com.gesaracino.cithara.e2e.support.E2eRule
import com.gesaracino.cithara.e2e.support.E2eSkipCategory
import com.gesaracino.cithara.e2e.support.PlaybackProbe
import com.gesaracino.cithara.e2e.support.PlayerSnapshot
import com.gesaracino.cithara.e2e.support.Provisioner
import com.gesaracino.cithara.e2e.support.OfflineSuite
import com.gesaracino.cithara.e2e.support.StateReset
import com.gesaracino.cithara.e2e.support.reportE2e
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.service.PlaybackFailureNotices
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.ui.feedback.PlaybackFailureText
import com.gesaracino.cithara.util.DownloadUtil
import com.gesaracino.cithara.util.PlaybackFailureReason
import com.gesaracino.cithara.util.PlaybackRecoveryPolicy
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * E2E-018: the end-to-end suite for network interruption and recovery, areas PLAY and DL of the feature
 * inventory. The real app, driven through UI Automator on the emulator, against the live test server of the run,
 * with real playback through Media3 checked by the [PlaybackProbe]. The server is made unreachable from inside the
 * emulator by a firewall rule ([FirewallOutage], put in through `su`), for a few seconds, for longer than the player's
 * reconnect budget, when a song starts, and during a download.
 *
 * | Test | Feature |
 * |---|---|
 * | [playbackResumesByItselfAfterABlockShorterThanTheBudget] | FEAT-PLAY-32 (automatic recovery, short interruption, no popup) |
 * | [playbackKeepsBufferingWhileTheServerStallsAndGoesOnWithoutAnError] | FEAT-PLAY-31 (buffering), FEAT-PLAY-32 |
 * | [playbackGivesUpAfterTheReconnectBudgetStaysPausedAndPlayPlaysAgain] | FEAT-PLAY-32 (gives up after the budget, pauses, no attempt when the network returns), FEAT-PLAY-31 (popup) |
 * | [retryOnThePopupPlaysAgainFromThePlaceAskedFor] | FEAT-PLAY-31 (popup with Retry, Retry plays again) |
 * | [thePopupShowsOverTheMiniPlayerAndNextStillMoves] | FEAT-PLAY-31 (popup over the collapsed player, no error line, Next) |
 * | [aSongStartedWhileTheServerIsDownFailsWithinTheConnectBudget] | FEAT-PLAY-31, FEAT-PLAY-32 (connect budget) |
 * | [aDownloadRidesOutAShortBlockAndPlaysOffline] | FEAT-DL-01 (a download that meets a blocked server resumes), FEAT-DL-15 |
 * | [aDownloadFailsAfterALongBlockAndWorksAgainWhenTheServerIsBack] | FEAT-DL-01, FEAT-DL-16 (failure notice), FU-42 |
 * | [aDownloadCutInTheMiddleResumesFromWhatItHas] | FEAT-DL-01 (ranges for resume) |
 *
 * **What the app does** (`PlaybackRecoveryPolicy`, `PlaybackRecovery`): a wait opens when playback is wanted and the player is
 * buffering or idle with a recoverable error. Its budget is [PlaybackRecoveryPolicy.CONNECT_BUDGET_MS] (8 s) for a song that
 * never played since it became current, [PlaybackRecoveryPolicy.RECONNECT_BUDGET_MS] (12 s) for one that did, counted from the
 * latest of the wait's start and the last data received. Inside the wait, a recoverable error re-prepares the player after
 * 0, 1, 2, 4 and 4 s (at most [PlaybackRecoveryPolicy.MAX_RETRIES] retries). At the deadline the service pauses and stops the
 * player (queue and position kept), publishes the failure (the popup "You're offline. Couldn't play this song." with Retry,
 * about 5 s on screen) and prepares nothing more until the user does (Retry or Play), even when the network is back. No song is
 * skipped to another. A download is the download manager's: Media3 retries a failing transfer, with a pause of 0, 1, 2, 3
 * and 4 s, five times in a row without any progress, then the download fails; progress resets the count (FU-42: the same
 * budget is spent on a refused download).
 *
 * **How the interruption is felt.** A firewall rule alone does not cut a stream that is being read (its data is already
 * in the socket's buffer), so a playback test seeks past what the player has buffered: the new request meets the block.
 * Every case removes its rule in a `finally` and again in [tearDown]; a device that does not allow `su` skips the case
 * (`needs configuration`). The popup is waited for from the moment the give-up is seen (it lasts about 5 s); Retry is tapped
 * as soon as the rule is out.
 *
 * **State.** Every test provisions the account of the run (no sign-in screen), and [tearDown] puts the app back (screens
 * closed, playback stopped, the firewall rule taken out, downloads deleted, state reset, sign-in removed). The tests create
 * nothing on the server and change no state there.
 *
 * Not automated here: FEAT-PLAY-32's switch of the address by a Wi-Fi to mobile change and the loss of the device's own
 * connection ("No connection."): the emulator's radio is not driven from the test (the manual sheets), and FEAT-DL-10
 * and FEAT-DL-16's notification shade (manual sheets MAN-DL; the closing notice is read from the notification manager).
 *
 * Nothing here prints an address, a user name, a secret or a media item: the probe's and the robots' messages carry names
 * and numbers only.
 *
 * Opt-in like every end-to-end class ([E2eRule]). Run it through `tools/api-compat/run-e2e.sh`.
 */
@OfflineSuite
@RunWith(AndroidJUnit4::class)
class E2E018Test {
    @get:Rule
    val e2e = E2eRule()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val config get() = e2e.config
    private val server get() = config.server.name

    private val provisioning = Provisioner()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var probe: PlaybackProbe? = null
    private val cleanups = ArrayList<Pair<String, () -> Unit>>()

    @After
    fun tearDown() {
        // The order matters: the screens first (nothing then reads what is taken away), the watchers and the playback, what
        // the test changed (the firewall), the state of the app, the sign-in.
        runCatching { scenario?.close() }
        scenario = null
        val failures = ArrayList<String>()
        for ((what, undo) in cleanups.asReversed()) {
            try {
                undo()
            } catch (e: Throwable) {
                failures += "$what (${e.javaClass.simpleName})"
            }
        }
        cleanups.clear()
        runCatching { probe?.close() }
        probe = null
        if (provisioning.server != null) {
            runCatching { StateReset(provisioning).reset() }
            runCatching { provisioning.restore() }
        }
        check(failures.isEmpty()) { "the test could not put back: ${failures.joinToString()}" }
    }

    // ---- FEAT-PLAY-32: recovery

    @Test
    fun playbackResumesByItselfAfterABlockShorterThanTheBudget() {
        val outage = outageOrSkip(OutageKind.RESET)
        startSignedIn()
        val song = songNamed(TRACK_LONG)
        val probe = connectProbe()
        startSongs(probe, listOf(song))
        val player = PlayerRobot().waitForMiniPlayer().waitForTitle(song.title!!).waitForPlaying()
        probe.waitForPlaying(song.id)
        probe.assertAdvancing()
        val errors = watchErrors(probe)

        // A stream that is being read is not cut by the rule alone (its data is in the socket's buffer), so the block comes
        // with a seek past the buffer: the new request meets it. The block is half the reconnect budget: the player is still
        // inside its wait when the server is back.
        // Proof that the block was felt, from two signals, neither of them an error event. (1) The rule's packet counter
        // (`iptables -L OUTPUT -n -v -x`, a documented tool signal) proves the player's own request met the block: the seek
        // opens a new connection and the REJECT rule matches its packets; without the block the counter stays at 0. It is read
        // before the rule is taken out (a removed rule has no counter). (2) The player's persistent state (documented Player
        // API through the probe's MediaController: playbackState, isPlaying, currentPosition) proves the player did not play
        // at the requested place while blocked. The state alone cannot tell the block from a slow seek (a far seek buffers for
        // seconds by itself), which is why the counter is needed. Fatal errors are not a reliable signal here: the
        // recovery clears the first one at once and Media3 (1.9.2 to 1.11.1) does not deliver an error cleared before
        // the session's coalesced dispatch to controllers (known upstream defect UD-1). A multi-second stall is a
        // state that lasts, so sampling every SAMPLE_MS during the block sees it. If the block were not felt the
        // player would play at the requested place (FAR_MS) while the rule is in; that is what is detected. The
        // samples are taken inside the block itself, so no clock needs to be aligned with the probe's timed events.
        val playedAtFarDuringBlock = ArrayList<String>()
        var samples = 0
        var lastDuringBlock: PlayerSnapshot? = null
        var ruleHits = 0L
        try {
            outage.begin()
            probe.seekTo(FAR_MS)
            val blockStart = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - blockStart < SHORT_BLOCK_MS) {
                val now = probe.snapshot()
                samples++
                lastDuringBlock = now
                if (now.isPlaying && now.positionMs >= FAR_MS) playedAtFarDuringBlock += now.describe()
                Thread.sleep(SAMPLE_MS)
            }
            ruleHits = outage.hits()
        } finally {
            outage.end()
        }
        assertFalse("the firewall rule is still in", outage.isActive())
        val unblockedAt = SystemClock.elapsedRealtime()
        assertTrue("the block was not felt: the rule matched $ruleHits packets, the player's request never met it", ruleHits > 0)
        assertTrue("the block was not felt: the player played at the requested place while the server was blocked " +
            "(${playedAtFarDuringBlock.size} of $samples samples, first: ${playedAtFarDuringBlock.firstOrNull()})", playedAtFarDuringBlock.isEmpty())
        assertFalse("the block was not felt: the player was still playing at its end (${lastDuringBlock?.describe()})", lastDuringBlock!!.isPlaying)
        step("blocked ${SHORT_BLOCK_MS / 1000} s, server accepted connections ${outage.recoveredAfterMs} ms after the rule was taken out; the rule matched $ruleHits packets; ${errors.count} errors so far")

        // No tap: the player mends the stream by itself, at the place that was asked for. The next retry after the block comes
        // at most the longest pause of the policy later.
        val back = probe.waitFor("the player to play again by itself after the block", RECOVERY_LIMIT_MS, failOnError = false) {
            it.state == Player.STATE_READY && it.isPlaying && it.error == null && it.positionMs >= FAR_MS
        }
        val recoveredAfter = SystemClock.elapsedRealtime() - unblockedAt
        probe.assertAdvancing()
        probe.assertNoError()
        step("recovered ${recoveredAfter} ms after the block ended, at ${back.positionMs} ms, after ${errors.count} errors at ${errors.timesMs()} ms; events: ${probe.events()}")
        assertNull("a failure was published although the player recovered by itself", PlaybackFailureNotices.currentValue())
        assertFalse("a popup is up although the player recovered by itself", player.isPopupShown())
        player.waitForPlaying()
    }

    @Test
    fun playbackKeepsBufferingWhileTheServerStallsAndGoesOnWithoutAnError() {
        val outage = outageOrSkip(OutageKind.STALL)
        startSignedIn()
        val song = songNamed(TRACK_LONG)
        val probe = connectProbe()
        startSongs(probe, listOf(song))
        val player = PlayerRobot().waitForMiniPlayer().waitForTitle(song.title!!).waitForPlaying()
        probe.waitForPlaying(song.id)
        probe.assertAdvancing()
        val errors = watchErrors(probe)

        // The packets are dropped, not refused: the new request waits for a server that never answers. The player shows the
        // ring around the play button while it buffers (the ring itself is not visible to UI Automator: the player's state is).
        try {
            outage.begin()
            probe.seekTo(FAR_MS)
            val buffering = probe.waitFor("the player to buffer at the far place", 10_000, failOnError = false) {
                it.state == Player.STATE_BUFFERING
            }
            val begin = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - begin < STALL_MS) {
                val now = probe.snapshot()
                assertFalse("the player played while the server stalls: ${now.describe()}", now.isPlaying)
                Thread.sleep(250)
            }
            val during = probe.snapshot()
            step("stalled ${STALL_MS / 1000} s: state ${during.describe()}, started buffering at ${buffering.positionMs} ms")
            assertEquals("the player stopped buffering while the server stalls", Player.STATE_BUFFERING, during.state)
            assertNull("a stalled server was already an error (${errors.count} so far)", during.error)
        } finally {
            outage.end()
        }
        assertFalse("the firewall rule is still in", outage.isActive())

        // The connection attempt that was waiting goes on (a dropped packet is sent again); if the player's own timeout was
        // spent it retries as for any error. Either way playback is back, at the place that was asked for.
        probe.waitFor("the player to play again after the stall", RECOVERY_LIMIT_MS, failOnError = false) {
            it.state == Player.STATE_READY && it.isPlaying && it.error == null && it.positionMs >= FAR_MS
        }
        probe.assertAdvancing()
        probe.assertNoError()
        step("recovered after the stall with ${errors.count} errors at ${errors.timesMs()} ms; events: ${probe.events()}")
        assertNull("a failure was published although the player recovered", PlaybackFailureNotices.currentValue())
        assertFalse("a popup is up although the player recovered", player.isPopupShown())
    }

    @Test
    fun playbackGivesUpAfterTheReconnectBudgetStaysPausedAndPlayPlaysAgain() {
        val outage = outageOrSkip(OutageKind.RESET)
        startSignedIn()
        val song = songNamed(TRACK_LONG)
        val probe = connectProbe()
        startSongs(probe, listOf(song))
        val player = PlayerRobot().waitForMiniPlayer().waitForTitle(song.title!!).waitForPlaying()
        probe.waitForPlaying(song.id)
        probe.assertAdvancing()
        val errors = watchErrors(probe)

        var errorsAtGiveUp = 0
        try {
            outage.begin()
            val begin = SystemClock.elapsedRealtime()
            probe.seekTo(FAR_MS)

            // The wait is 12 s from the seek (the song played before, so it is the reconnect budget; no data arrives meanwhile);
            // then the player is paused and stopped: the queue and the place stay.
            val gaveUp = probe.waitFor("the player to give up", BUDGET_MS + GIVE_UP_TOLERANCE_MS, failOnError = false) { !it.playWhenReady }
            val gaveUpAfter = SystemClock.elapsedRealtime() - begin
            errorsAtGiveUp = errors.count
            // The player's own clock (the probe's): from the seek event to playWhenReady turning false.
            val seekAt = probe.lastEventAt("seekTo")
            val gaveUpAt = seekAt?.let { probe.firstEventAfter("playWhenReady false", it) }
            val playerClock = if (seekAt != null && gaveUpAt != null) "${gaveUpAt - seekAt} ms" else "not seen"
            step(
                "gave up after $gaveUpAfter ms with $errorsAtGiveUp errors at ${errors.timesMs()} ms: ${gaveUp.describe()}; " +
                    "player clock: seek at ${seekAt ?: "not seen"} ms, playWhenReady false at ${gaveUpAt ?: "not seen"} ms, " +
                    "seek to give-up $playerClock",
            )
            assertTrue(
                "the player gave up after $gaveUpAfter ms, before the budget ($BUDGET_MS ms)",
                gaveUpAfter >= BUDGET_MS - EARLY_TOLERANCE_MS,
            )
            assertTrue(
                "the player gave up after $gaveUpAfter ms, past the budget ($BUDGET_MS ms) and the margin",
                gaveUpAfter <= BUDGET_MS + GIVE_UP_TOLERANCE_MS,
            )
            assertTrue(
                "the player failed $errorsAtGiveUp times, more than the first error and ${PlaybackRecoveryPolicy.MAX_RETRIES} retries",
                errorsAtGiveUp <= 1 + PlaybackRecoveryPolicy.MAX_RETRIES,
            )

            // What the user sees: the popup, in the words of a server that cannot be reached, with Retry.
            assertEquals("the popup says another thing", expectedOfflineText(), player.waitForPopup())
            assertTrue("the popup has no Retry", player.isPopupRetryShown())
            assertEquals("the failure is not the unreachable server", PlaybackFailureReason.SERVER_STOPPED, PlaybackFailureNotices.currentValue()?.reason)

            // It stays paused, and tries nothing more, while the block goes on.
            val until = SystemClock.elapsedRealtime() + HOLD_BLOCKED_MS
            while (SystemClock.elapsedRealtime() < until) {
                val now = probe.snapshot()
                assertFalse("the player plays while the server is blocked: ${now.describe()}", now.isPlaying)
                assertFalse("the player was told to play again by itself after it gave up: ${now.describe()}", now.playWhenReady)
                assertEquals("the player tried again after it gave up", errorsAtGiveUp, errors.count)
                Thread.sleep(500)
            }
        } finally {
            outage.end()
        }
        assertFalse("the firewall rule is still in", outage.isActive())
        step("server accepted connections ${outage.recoveredAfterMs} ms after the rule was taken out")

        // The server is back and nothing happens by itself: the player gave up for good until the user acts.
        probe.assertHeld(AFTER_GIVE_UP_MS)
        assertFalse("the player was told to play again by itself after the server came back", probe.snapshot().playWhenReady)
        assertEquals("the player tried again by itself after the server came back", errorsAtGiveUp, errors.count)

        // Play (the popup is gone by now) plays again from the place that was asked for.
        player.resume()
        probe.waitFor("the player to play after Play", 45_000, failOnError = false) {
            it.state == Player.STATE_READY && it.isPlaying && it.error == null && it.positionMs >= FAR_MS - 5_000
        }
        probe.assertAdvancing()
        step("Play played again at ${probe.snapshot().positionMs} ms")
    }

    // ---- FEAT-PLAY-31: the failure popup

    @Test
    fun retryOnThePopupPlaysAgainFromThePlaceAskedFor() {
        val outage = outageOrSkip(OutageKind.RESET)
        startSignedIn()
        val song = songNamed(TRACK_LONG)
        val probe = connectProbe()
        startSongs(probe, listOf(song))
        val player = PlayerRobot().waitForMiniPlayer().waitForTitle(song.title!!).waitForPlaying()
        probe.waitForPlaying(song.id)
        probe.assertAdvancing()

        try {
            outage.begin()
            probe.seekTo(FAR_MS)
            probe.waitFor("the player to give up", BUDGET_MS + GIVE_UP_TOLERANCE_MS, failOnError = false) { !it.playWhenReady }
            assertEquals("the popup says another thing", expectedOfflineText(), player.waitForPopup())
            assertTrue("the popup has no Retry", player.isPopupRetryShown())
        } finally {
            // At once: the bar lasts about 5 s and Retry needs the server back.
            outage.end()
        }
        assertFalse("the firewall rule is still in", outage.isActive())

        player.tapPopupRetry()
        probe.waitFor("the player to play after Retry", 45_000, failOnError = false) {
            it.state == Player.STATE_READY && it.isPlaying && it.error == null && it.positionMs >= FAR_MS - 5_000
        }
        probe.assertAdvancing()
        Ui.until("the popup to go", Ui.ACTION_TIMEOUT_MS) { !player.isPopupShown() }
        step("Retry played again at ${probe.snapshot().positionMs} ms")
    }

    @Test
    fun thePopupShowsOverTheMiniPlayerAndNextStillMoves() {
        val outage = outageOrSkip(OutageKind.RESET)
        startSignedIn()
        val songs = songsOf(ALBUM_LONG)
        val long = songs.first { it.title == TRACK_LONG }
        val next = songs.first { it.title == TRACK_SHORT }
        val probe = connectProbe()
        startSongs(probe, listOf(long, next))
        val player = PlayerRobot().waitForMiniPlayer().waitForTitle(long.title!!).waitForPlaying()
        probe.waitForPlaying(long.id)
        probe.assertAdvancing()
        val artistBefore = player.artist()

        try {
            outage.begin()
            probe.seekTo(FAR_MS)
            probe.waitFor("the player to give up", BUDGET_MS + GIVE_UP_TOLERANCE_MS, failOnError = false) { !it.playWhenReady }
            // The popup shows while the mini player is what is on screen; the mini player has no error line of its own.
            assertEquals("the popup says another thing", expectedOfflineText(), player.waitForPopup())
            assertTrue("the player is not the mini player", player.isMiniPlayerShown() && !player.isExpanded())
            assertEquals("the mini player's artist line changed", artistBefore, player.artist())
            assertEquals("the mini player shows another song", long.title, player.title())
            step("the popup showed over the mini player")
        } finally {
            outage.end()
        }
        assertFalse("the firewall rule is still in", outage.isActive())

        // Next moves to the next song of the queue (nothing else is skipped or replaced), which plays once asked to.
        player.next()
        probe.waitFor("the next song to become current", 45_000, failOnError = false) { it.mediaId == next.id }
        player.waitForTitle(next.title!!)
        player.resume()
        probe.waitFor("the next song to play", 45_000, failOnError = false) {
            it.mediaId == next.id && it.state == Player.STATE_READY && it.isPlaying && it.error == null
        }
        probe.assertAdvancing()
        step("Next moved to the next song")
    }

    @Test
    fun aSongStartedWhileTheServerIsDownFailsWithinTheConnectBudget() {
        val outage = outageOrSkip(OutageKind.RESET)
        startSignedIn()
        val song = songNamed(TRACK_LONG)
        // Precondition: nothing of the song is on the phone, so there is nothing to play without the server.
        removeSongFromThePhone(song)
        val probe = connectProbe()
        val player = PlayerRobot()

        try {
            outage.begin()
            val begin = SystemClock.elapsedRealtime()
            val probeBegin = probe.nowMs()
            startSongs(probe, listOf(song))
            val text = player.waitForPopup(CONNECT_BUDGET_MS + GIVE_UP_TOLERANCE_MS)
            val failedAfter = SystemClock.elapsedRealtime() - begin
            // The player's own clock (the probe's): from playWhenReady turning true (playback really asked for, after the app
            // mapped the queue) to it turning false (the give-up). Null when the probe saw no such change.
            val askedAt = probe.firstEventAfter("playWhenReady true", probeBegin)
            val gaveUpAt = askedAt?.let { probe.firstEventAfter("playWhenReady false", it) }
            val playerClock = if (askedAt != null && gaveUpAt != null) "${gaveUpAt - askedAt} ms" else "not seen"
            step(
                "the popup came $failedAfter ms after the start (connect budget $CONNECT_BUDGET_MS ms); player clock: " +
                    "playWhenReady true at ${askedAt ?: "not seen"} ms, false at ${gaveUpAt ?: "not seen"} ms, " +
                    "play to give-up $playerClock",
            )
            assertTrue(
                "the song failed after $failedAfter ms, past the connect budget ($CONNECT_BUDGET_MS ms) and the margin",
                failedAfter <= CONNECT_BUDGET_MS + GIVE_UP_TOLERANCE_MS,
            )
            assertEquals("the popup says another thing", expectedOfflineText(), text)
            assertTrue("the popup has no Retry", player.isPopupRetryShown())
            val now = probe.snapshot()
            assertFalse("the player is still set to play after the failure: ${now.describe()}", now.playWhenReady)
            assertFalse("the player plays although the server is down: ${now.describe()}", now.isPlaying)
        } finally {
            outage.end()
        }
        assertFalse("the firewall rule is still in", outage.isActive())
    }

    // ---- FEAT-DL-01: downloads

    @Test
    fun aDownloadRidesOutAShortBlockAndPlaysOffline() {
        val outage = outageOrSkip(OutageKind.RESET)
        startSignedIn()
        val song = songNamed(TRACK_LONG)
        openAlbumFromSearch(ALBUM_LONG)
        openSongMenu(song.title!!)
        assertTrue("the song menu does not offer Download", Ui.isShown(Ui.id("download_text_view")))

        // The download starts into a blocked server: it fails, and Media3 tries again after 0, 1, 2, 3 and 4 s. A block shorter
        // than that is ridden out.
        var elapsed = 0L
        try {
            outage.begin()
            tapMenuEntry("download_text_view")
            val begin = SystemClock.elapsedRealtime()
            Thread.sleep(DOWNLOAD_BLOCK_MS)
            outage.end()
            DownloadProbe.waitForState(song.id, Download.STATE_COMPLETED, DOWNLOAD_LIMIT_MS)
            elapsed = SystemClock.elapsedRealtime() - begin
        } finally {
            outage.end()
        }
        assertFalse("the firewall rule is still in", outage.isActive())
        val bytes = DownloadProbe.bytesOf(song.id)
        step("blocked ${DOWNLOAD_BLOCK_MS / 1000} s at the start; completed with $bytes bytes ($elapsed ms after the tap); ${DownloadProbe.describe(song.id)}")
        assertTrue("the download is not whole: ${DownloadProbe.describe(song.id)}", bytes > 0 && bytes == DownloadProbe.lengthOf(song.id))
        song.size?.let { assertEquals("the stored file is not the size the server lists", it, bytes) }
        assertTrue("the download table has no row for the song", DownloadProbe.hasRow(song.id))

        // It shows in the Downloads tab, and plays with the server down: the file is whole.
        BottomBar.waitForShown()
        DownloadsRobot().open().waitForItem(song.title!!)
        val probe = connectProbe()
        try {
            outage.begin()
            startSongs(probe, listOf(song))
            probe.waitForPlaying(song.id)
            probe.assertAdvancing()
            step("played the downloaded file with the server blocked, at ${probe.snapshot().positionMs} ms")
        } finally {
            outage.end()
        }
        assertFalse("the firewall rule is still in", outage.isActive())
    }

    @Test
    fun aDownloadFailsAfterALongBlockAndWorksAgainWhenTheServerIsBack() {
        val outage = outageOrSkip(OutageKind.RESET)
        startSignedIn()
        val song = songNamed(TRACK_LONG)
        openAlbumFromSearch(ALBUM_LONG)
        openSongMenu(song.title!!)

        // The server stays down: with no progress, Media3 spends its five retries (pauses of 0, 1, 2, 3 and 4 s) and fails the
        // download (FU-42 is that a refused download spends the same budget). The app drops the failed row and says so.
        val failedAfter: Long
        try {
            outage.begin()
            tapMenuEntry("download_text_view")
            failedAfter = DownloadProbe.waitForState(song.id, Download.STATE_FAILED, DOWNLOAD_LIMIT_MS)
        } finally {
            outage.end()
        }
        assertFalse("the firewall rule is still in", outage.isActive())
        step("failed ${failedAfter} ms after the tap: ${DownloadProbe.describe(song.id)}")
        assertTrue(
            "the download failed after $failedAfter ms: the retries of the download manager were not spent (its pauses add up to ${DOWNLOAD_PAUSES_MS} ms)",
            failedAfter >= DOWNLOAD_PAUSES_MS - DOWNLOAD_TOLERANCE_MS,
        )
        // OUX-3.10: the failed download keeps its row ("Couldn't download · will retry", download_state 0); it never counts as
        // downloaded while the server is away.
        Ui.until("the failed download's row to stay in the download table, not completed", Ui.ACTION_TIMEOUT_MS) {
            DownloadProbe.hasRow(song.id)
        }
        assertEquals(
            "the failed download counts as downloaded: ${DownloadProbe.describe(song.id)}",
            0, DownloadRepository().getDownload(song.id)?.downloadState,
        )
        Ui.until("the closing notice to say the download failed", Ui.ACTION_TIMEOUT_MS) {
            terminalNotificationTitle() == Ui.string(R.string.notification_download_failed)
        }

        // The server is back and the person does nothing: the bounded `download-retry` work (COR-32, first run after about
        // 45 s) sends the failed row again and it completes by itself.
        val ok = DownloadProbe.waitForState(song.id, Download.STATE_COMPLETED, RETRY_LIMIT_MS)
        val bytes = DownloadProbe.bytesOf(song.id)
        step("downloaded again $ok ms after the tap, $bytes bytes")
        assertTrue("the download is not whole: ${DownloadProbe.describe(song.id)}", bytes > 0 && bytes == DownloadProbe.lengthOf(song.id))
        song.size?.let { assertEquals("the stored file is not the size the server lists", it, bytes) }
        Ui.until("the table to hold the song", Ui.ACTION_TIMEOUT_MS) { DownloadProbe.hasRow(song.id) }
        BottomBar.waitForShown()
        DownloadsRobot().open().waitForItem(song.title!!)
    }

    @Test
    fun aDownloadCutInTheMiddleResumesFromWhatItHas() {
        val outage = outageOrSkip(OutageKind.CUT_AFTER_BYTES)
        startSignedIn()
        val song = songNamed(TRACK_LONG)
        val size = song.size ?: E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "${config.server.displayName} does not list the size of the long song")
        assertTrue("the dataset's long song is smaller than the cut ($size bytes)", size > 2 * CUT_BYTES)
        // Precondition: nothing of the song is on the phone (an earlier case may have downloaded or streamed it).
        removeSongFromThePhone(song)
        openAlbumFromSearch(ALBUM_LONG)
        openSongMenu(song.title!!)
        // The download must open a new connection, which the rule below can see: old keep-alive connections are reset.
        resetConnectionsToTheServer()

        // Every connection to the server is reset once the server's answer has carried about a megabyte: the download is cut in
        // the middle several times. It makes progress each time, so the retries are not spent, and it must go on from the
        // bytes it already has (a range request), not from the start.
        val elapsed: Long
        val cuts: Long
        try {
            outage.begin()
            tapMenuEntry("download_text_view")
            elapsed = DownloadProbe.waitForState(song.id, Download.STATE_COMPLETED, DOWNLOAD_LIMIT_MS)
            cuts = outage.hits()
        } finally {
            outage.end()
        }
        assertFalse("the firewall rule is still in", outage.isActive())
        val bytes = DownloadProbe.bytesOf(song.id)
        step("completed $elapsed ms after the tap with $bytes bytes; the rule matched $cuts packets; ${DownloadProbe.describe(song.id)}")
        assertTrue("the connection was never cut (the rule matched $cuts packets): nothing was tested", cuts > 0)
        assertTrue("the download is not whole: ${DownloadProbe.describe(song.id)}", bytes == DownloadProbe.lengthOf(song.id))
        assertEquals("the stored file is not the size the server lists", size, bytes)
        assertTrue("the download table has no row for the song", DownloadProbe.hasRow(song.id))
        assertNotNull("no closing notice", terminalNotificationTitle())
    }

    // ---- helpers: the app

    private fun startSignedIn() {
        signIn()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        BottomBar.waitForShown()
        HomeRobot().waitForLoaded()
    }

    /**
     * Provisions the account of the run. The account is shared with the other suites, and a server that has seen a few wrong
     * passwords (Navidrome: five in 20 s, LMS: five) refuses the valid ones for a while: the sign-in ping is then tried again
     * every half minute, for a few minutes, before the case fails. The refused attempts leave nothing behind.
     */
    private fun signIn() {
        var attempt = 0
        while (true) {
            try {
                provisioning.signIn(config)
                return
            } catch (e: IllegalStateException) {
                val refused = e.message.orEmpty().contains("refused the sign-in ping")
                runCatching { provisioning.restore() }
                if (!refused || ++attempt >= SIGN_IN_ATTEMPTS) throw e
                step("the sign-in ping was refused (attempt $attempt of $SIGN_IN_ATTEMPTS): the account may be locked after the wrong passwords of another suite; waiting ${SIGN_IN_PAUSE_MS / 1000} s")
                Thread.sleep(SIGN_IN_PAUSE_MS)
            }
        }
    }

    private fun connectProbe(): PlaybackProbe {
        probe?.let { return it }
        return PlaybackProbe(instrumentation).also {
            probe = it
            it.connect()
        }
    }

    /** An error counter on the probe's controller, stopped at the end of the test. */
    private fun watchErrors(probe: PlaybackProbe): ErrorWatch = ErrorWatch(probe).also { watch ->
        watch.start()
        cleanups += "the error counter" to { watch.stop() }
    }

    /**
     * Opens the page of an album through Search, which asks the server (the Library tab shows random albums). The query is
     * submitted by tapping "See all results", never with the Enter key (FU-64).
     */
    private fun openAlbumFromSearch(title: String): AlbumRobot = SearchRobot().open().submit(title).openAlbum(title)

    private fun songMenuOffers(): Boolean = Ui.appears(Ui.id("download_text_view"))

    // ---- helpers: the firewall

    /** The firewall rule of the run's server, or a skip when the emulator does not let the shell change the firewall. */
    private fun outageOrSkip(kind: OutageKind, cutBytes: Long = CUT_BYTES): FirewallOutage {
        if (!DeviceRoot.canChangeTheFirewall()) {
            E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "the emulator does not let the shell change its firewall (su and iptables): the connection to the server cannot be cut")
        }
        if (kind == OutageKind.CUT_AFTER_BYTES && !DeviceRoot.canMatchConnectionBytes()) {
            E2eRule.skip(
                E2eSkipCategory.NOT_APPLICABLE,
                "the kernel of this Android version (API ${android.os.Build.VERSION.SDK_INT}) has no iptables connbytes match: a connection cannot be reset after some bytes",
            )
        }
        val url = config.serverUrl.toHttpUrl()
        return FirewallOutage(url.host, url.port, kind, cutBytes).also { outage ->
            cleanups += "the firewall rule" to { outage.end() }
        }
    }

    /**
     * Removes the song's download and waits until Media3's download index and the download table have nothing for it, then
     * empties the streaming cache. The download cache has no public accessor: Media3 drops the song's cached spans when it
     * removes the download, so an empty index entry means an empty download cache for it.
     */
    private fun removeSongFromThePhone(song: Child) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        if (DownloadProbe.record(song.id) != null || DownloadProbe.hasRow(song.id)) {
            DownloadUtil.removeDownloads(context, listOf(song))
        }
        Ui.until("the song's download to be removed from the download index and table", Ui.SCREEN_TIMEOUT_MS) {
            DownloadProbe.record(song.id) == null && !DownloadProbe.hasRow(song.id)
        }
        emptyStreamingCache()
        assertTrue("the song is still downloaded after its removal: ${DownloadProbe.describe(song.id)}", DownloadProbe.record(song.id) == null)
    }

    /**
     * Resets the connections the app already holds to the server (a short REJECT of connections to its port, then removed), so
     * the next request opens a new connection, as [com.gesaracino.cithara.e2e.screens.ProxyRoute] does for old direct connections.
     */
    private fun resetConnectionsToTheServer() {
        val url = config.serverUrl.toHttpUrl()
        val spec = "-p tcp -d ${url.host} --dport ${url.port} -j REJECT --reject-with tcp-reset"
        try {
            DeviceRoot.run("iptables -w -I OUTPUT $spec")
            Thread.sleep(1_000)
        } finally {
            var guard = 0
            while (guard++ < 5 && DeviceRoot.run("iptables -S OUTPUT").lineSequence().any {
                    it.contains("--dport ${url.port}") && it.contains("-j REJECT") && it.contains(url.host) && !it.contains("connbytes")
                }
            ) {
                DeviceRoot.run("iptables -w -D OUTPUT $spec")
            }
        }
    }

    // ---- helpers: the server, through the app's own client

    private fun api() = App.getSubsonicClientInstance(false)

    private fun albumNamed(name: String): AlbumID3 {
        val found = api().searchingClient.search3(name, 0, 0, 20, 0, 0, 0).execute().body()?.subsonicResponse?.searchResult3?.albums
        return found?.firstOrNull { it.name == name } ?: throw AssertionError("the dataset album is not on the server")
    }

    private fun songsOf(album: String): List<Child> {
        val id = albumNamed(album).id ?: throw AssertionError("the album has no id")
        val songs = api().browsingClient.getAlbum(id).execute().body()?.subsonicResponse?.album?.songs
        return songs?.sortedWith(compareBy({ it.discNumber ?: 1 }, { it.track ?: 0 })) ?: throw AssertionError("the album has no songs")
    }

    private fun songNamed(title: String): Child {
        val found = api().searchingClient.search3(title, 20, 0, 0, 0, 0, 0).execute().body()?.subsonicResponse?.searchResult3?.songs
        return found?.firstOrNull { it.title == title } ?: throw AssertionError("the dataset song \"$title\" is not found on the server")
    }

    /** The popup's text for an unreachable server ("You're offline. Couldn't play this song."), built as the app builds it. */
    private fun expectedOfflineText(): String =
        PlaybackFailureText.text(instrumentation.targetContext, PlaybackFailureReason.SERVER_STOPPED, null)

    private fun step(text: String) = reportE2e("e018", "$server $text (sdk ${android.os.Build.VERSION.SDK_INT})")

    private companion object {
        const val SIGN_IN_ATTEMPTS = 10
        const val SIGN_IN_PAUSE_MS = 30_000L

        /** A place in the 12-minute song that is far beyond what the player has buffered. */
        const val FAR_MS = 480_000L

        /** The reconnect budget: how long the player waits for data it had before it gives up. */
        const val BUDGET_MS = PlaybackRecoveryPolicy.RECONNECT_BUDGET_MS

        /** The connect budget: the same for a song that never played. */
        const val CONNECT_BUDGET_MS = PlaybackRecoveryPolicy.CONNECT_BUDGET_MS

        /** The short block of the recovery test: half the reconnect budget, so the player is still inside its wait. */
        const val SHORT_BLOCK_MS = BUDGET_MS / 2

        /** How often the player's state is looked at while the server is blocked. */
        const val SAMPLE_MS = 250L

        /** How long the block goes on after the player gave up, to see that it tries nothing. */
        const val HOLD_BLOCKED_MS = 4_000L

        /** The give-up is not earlier than the budget less this (the test's clock starts a little before the player's). */
        const val EARLY_TOLERANCE_MS = 2_000L

        /** After a block the next retry of the player is at most the longest pause of the policy away; this adds the time to play. */
        val RECOVERY_LIMIT_MS = PlaybackRecoveryPolicy.RETRY_DELAYS_MS.max() + 30_000L

        /** How long a silent server is waited on: shorter than the player's connection timeout (8 s) plus the first resend of a packet. */
        const val STALL_MS = 4_000L

        /** The player is watched this long after the server is back, to see that it does not start by itself. */
        const val AFTER_GIVE_UP_MS = 15_000L

        /** The clock of a retry is the device's, the checks the test's: a margin for both. */
        const val GIVE_UP_TOLERANCE_MS = 8_000L

        /** The same margin for the download manager's pauses. */
        const val DOWNLOAD_TOLERANCE_MS = 15_000L

        /** Media3's download manager: no progress, five retries after pauses of 0, 1, 2, 3 and 4 s. */
        const val DOWNLOAD_PAUSES_MS = 10_000L

        /** The block at the start of a download that its retries ride out (their pauses add up to 10 s). */
        const val DOWNLOAD_BLOCK_MS = 3_000L

        /** A download of the 5.7 MB song, with its retries, in the worst case. */
        const val DOWNLOAD_LIMIT_MS = 90_000L

        /** A failed download is sent again by the bounded `download-retry` work: first run after about 45 s (COR-32). */
        const val RETRY_LIMIT_MS = 180_000L

        /** A connection is reset once the server's answer has carried this many bytes. */
        const val CUT_BYTES = 1_000_000L

        /** `al-long`: holds the 12-minute MP3 and a 30 s one. */
        const val ALBUM_LONG = "Long Road Home"
        const val TRACK_LONG = "Long Road Home"
        const val TRACK_SHORT = "Short Way Home"
    }
}
