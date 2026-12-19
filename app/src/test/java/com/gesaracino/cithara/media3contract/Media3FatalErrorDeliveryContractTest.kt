package com.gesaracino.cithara.media3contract

import android.os.Handler
import android.os.SystemClock
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.service.PlaybackRecovery
import com.gesaracino.cithara.util.PlaybackDiagnostics
import com.gesaracino.cithara.util.PlaybackRecoveryPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLooper

/**
 * Media3 contract: what the control-playback guide says of fatal errors ("Fatal errors are reported to the controller
 * automatically when they occur") and Cithara relies on, run against the real [PlaybackRecovery] and a real session
 * whose player is the [com.gesaracino.cithara.service.CarErrorTextPlayer], with public [MediaController]s and no
 * workaround. Tests without [KnownUpstreamDefect] are blocking. The two annotated ones keep their original driving
 * code and assertions: they fail on the Media3 versions the annotation lists (UD-1) and [Media3ContractRule] reports
 * that as a skip naming the defect. Cithara does not depend on a controller seeing a transient error: its screens and
 * notices work from the raw player and its eventual state.
 */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class Media3FatalErrorDeliveryContractTest : CarErrorTextHarness() {
    @get:Rule
    val contract = Media3ContractRule()

    /**
     * 1. The real [PlaybackRecovery] mends a recoverable error: its first retry is posted, so it runs in a later
     * message than the error. The controller is told the error, with the sentence, before any BUFFERING that follows it;
     * then the cleared error, BUFFERING and READY: nothing is missing and the order is the player's.
     */
    @KnownUpstreamDefect(
        id = "UD-1",
        issue = "androidx/media issue not yet filed",
        affectedMedia3Versions = ["1.9.2", "1.11.1"],
        summary = "fatal error not reported to MediaControllers when cleared before the session's coalesced dispatch",
        // at(): the controller's log lacks the error entry (the defect); other at() failures and other assertions block.
        expectedFailureMessage = "^error:sentence \\d+/\\d+ is missing after -1 in ",
    )
    @Test
    fun recoverableErrorThenTheRealRecoveryRetryThenReady_theControllerSeesTheErrorFirstAndEverythingAfter() {
        val rig = Rig()
        val recovery = PlaybackRecovery(Handler(main), { true })
        rig.raw.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) = recovery.onPlayerError(rig.raw, error)
            override fun onPlaybackStateChanged(playbackState: Int) = recovery.onPlaybackStateChanged(rig.raw, playbackState)
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = recovery.onPlayWhenReadyChanged(rig.raw)
        })
        rig.running()

        val failure = http(503)
        rig.raw.commit { state = Player.STATE_IDLE; error = failure }
        ShadowLooper.idleMainLooper() // the wrapper's update and the posted retry (prepare): their order is Media3's (observed, not documented)
        settle()
        post { rig.raw.commit { state = Player.STATE_READY } }
        settle()

        val log = rig.arrivals.log
        val errorAt = at(log, "error:sentence 503/${failure.errorCode}")
        val idleAt = at(log, "state:${Player.STATE_IDLE}")
        val clearedAt = at(log, "error:null", errorAt)
        val bufferingAt = at(log, "state:${Player.STATE_BUFFERING}", errorAt)
        val readyAt = at(log, "state:${Player.STATE_READY}", bufferingAt)
        assertTrue("the error is told before the retry's states: $log", errorAt < clearedAt && errorAt < bufferingAt)
        assertTrue("IDLE comes with the error, before the retry's BUFFERING: $log", idleAt < bufferingAt)
        assertTrue("BUFFERING comes before READY: $log", bufferingAt < readyAt)
        assertEquals("one error was told: $log", 1, rig.arrivals.errors().size)
        assertEquals(Player.STATE_READY, rig.controller.playbackState)
        assertEquals(null, rig.controller.playerError)
    }

    /** 3. Stored-copy recovery: the error is in one message, the copy's address and prepare() in a later one. */
    @KnownUpstreamDefect(
        id = "UD-1",
        issue = "androidx/media issue not yet filed",
        affectedMedia3Versions = ["1.9.2", "1.11.1"],
        summary = "fatal error not reported to MediaControllers when cleared before the session's coalesced dispatch",
        // at(): the controller's log lacks the error entry (the defect); other at() failures and other assertions block.
        expectedFailureMessage = "^error:sentence \\d+/\\d+ is missing after -1 in ",
    )
    @Test
    fun storedCopyStyleRecovery_theControllerSeesTheErrorThenTheRecoveryStates() {
        val rig = Rig()
        rig.running()

        val failure = http(404)
        rig.raw.commit { state = Player.STATE_IDLE; error = failure }
        post {
            rig.raw.commit { uri = "file:///copy/a.mp3" }
            rig.raw.prepare()
        }
        post { rig.raw.commit { state = Player.STATE_READY } }
        settle()

        val log = rig.arrivals.log
        val errorAt = at(log, "error:sentence 404/${failure.errorCode}")
        val clearedAt = at(log, "error:null", errorAt)
        val bufferingAt = at(log, "state:${Player.STATE_BUFFERING}", errorAt)
        val readyAt = at(log, "state:${Player.STATE_READY}", bufferingAt)
        assertTrue(log.toString(), errorAt < clearedAt && errorAt < bufferingAt && bufferingAt < readyAt)
        assertEquals("file:///copy/a.mp3", rig.controller.currentMediaItem!!.localConfiguration!!.uri.toString())
    }


    /** A second public controller of [rig]'s session, with its own arrival log. */
    private fun secondController(rig: Rig): Pair<MediaController, Arrivals> {
        val future = MediaController.Builder(context, rig.session.token).buildAsync()
        controllers += future
        val deadline = System.currentTimeMillis() + 10_000
        while (!future.isDone && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(10)
        }
        settle()
        val controller = future.get()
        val arrivals = Arrivals()
        controller.addListener(arrivals)
        return controller to arrivals
    }

    private fun Rig.recoveryOf(recovery: PlaybackRecovery) = raw.addListener(object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) = recovery.onPlayerError(raw, error)
        override fun onPlaybackStateChanged(playbackState: Int) = recovery.onPlaybackStateChanged(raw, playbackState)
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = recovery.onPlayWhenReadyChanged(raw)
    })

    /** What every controller must hold for a fatal error: the sentence, the code, the cause, the timestamp, the diagnostics. */
    private fun assertTold(who: String, controller: MediaController, arrivals: Arrivals, failure: PlaybackException) {
        assertEquals("$who: one error event: ${arrivals.log}", listOf("error:sentence ${com.gesaracino.cithara.util.PlaybackFailure.httpStatusOf(failure)}/${failure.errorCode}"), arrivals.errors())
        val told = controller.playerError
        assertNotNull("$who: the error is held", told)
        told!!
        assertEquals("$who: sentence", "sentence ${com.gesaracino.cithara.util.PlaybackFailure.httpStatusOf(failure)}", told.message)
        assertEquals("$who: code", failure.errorCode, told.errorCode)
        assertEquals("$who: timestamp", failure.timestampMs, told.timestampMs)
        // data minimization: no cause and no original message cross the boundary; the structured classification fields do.
        assertNull("$who: no cause", told.cause)
        assertEquals("$who: structured http status", com.gesaracino.cithara.util.PlaybackFailure.httpStatusOf(failure), told.extras.getInt(PlaybackDiagnostics.HTTP_STATUS))
        assertEquals("$who: classified marker", true, told.extras.getBoolean(PlaybackDiagnostics.CLASSIFIED))
    }

    /**
     * A fatal error that persists reaches every connected controller once. The real [PlaybackRecovery]'s first retry
     * is spent, so this error gets a delayed retry (RetryAfter): the error stays in the player until the retry runs.
     */
    @Test
    fun aPersistentRecoverableError_withTheDelayedRetry_reachesEveryControllerOnceWithItsDetails() {
        val rig = Rig()
        val (second, secondArrivals) = secondController(rig)
        val policy = PlaybackRecoveryPolicy(SystemClock::elapsedRealtime).also {
            assertTrue("the first retry is immediate", it.nextRetry() is PlaybackRecoveryPolicy.Verdict.RetryNow)
        }
        rig.recoveryOf(PlaybackRecovery(Handler(main), { true }, policy = policy))
        rig.running()
        secondArrivals.log.clear()

        val failure = http(503)
        rig.raw.commit { state = Player.STATE_IDLE; error = failure }
        settle()

        assertEquals("the retry has not run yet", Player.STATE_IDLE, rig.raw.playbackState)
        assertTold("controller 1", rig.controller, rig.arrivals, failure)
        assertTold("controller 2", second, secondArrivals, failure)

        ShadowLooper.idleMainLooper(1_500, java.util.concurrent.TimeUnit.MILLISECONDS)
        settle()
        rig.raw.commit { state = Player.STATE_READY }
        settle()

        for ((who, c, a) in listOf(Triple("controller 1", rig.controller, rig.arrivals), Triple("controller 2", second, secondArrivals))) {
            assertEquals("$who: still one error event after the retry: ${a.log}", 1, a.errors().size)
            assertNull("$who: the error is cleared", c.playerError)
            assertEquals("$who: ready", Player.STATE_READY, c.playbackState)
            val log = a.log
            assertTrue("$who: error, then cleared, then BUFFERING then READY: $log",
                log.indexOf("error:sentence 503/${failure.errorCode}") < log.indexOf("error:null") &&
                    log.indexOf("error:null") <= log.indexOf("state:${Player.STATE_BUFFERING}") &&
                    log.indexOf("state:${Player.STATE_BUFFERING}") < log.lastIndexOf("state:${Player.STATE_READY}"))
        }
    }

    /** A non-recoverable error with no recovery at all stays in the player and reaches every controller once. */
    @Test
    fun aNonRecoverableError_withNoRecovery_reachesEveryControllerOnceWithItsDetails() {
        val rig = Rig()
        val (second, secondArrivals) = secondController(rig)
        rig.recoveryOf(PlaybackRecovery(Handler(main), { true }))
        rig.running()
        secondArrivals.log.clear()

        val failure = http(404)
        rig.raw.commit { state = Player.STATE_IDLE; error = failure }
        settle()
        ShadowLooper.idleMainLooper(10, java.util.concurrent.TimeUnit.SECONDS)
        settle()

        assertEquals("nothing prepared it again", Player.STATE_IDLE, rig.raw.playbackState)
        assertTold("controller 1", rig.controller, rig.arrivals, failure)
        assertTold("controller 2", second, secondArrivals, failure)
        assertTrue("no state follows the error: ${rig.arrivals.log}", rig.arrivals.log.none { it == "state:${Player.STATE_BUFFERING}" })
    }
}
