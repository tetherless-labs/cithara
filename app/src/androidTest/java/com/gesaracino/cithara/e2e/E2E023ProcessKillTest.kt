package com.gesaracino.cithara.e2e

import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.e2e.screens.BottomBar
import com.gesaracino.cithara.e2e.screens.FaultProxy
import com.gesaracino.cithara.e2e.screens.HomeRobot
import com.gesaracino.cithara.e2e.screens.SearchRobot
import com.gesaracino.cithara.e2e.screens.Shell
import com.gesaracino.cithara.e2e.screens.SongMenu
import com.gesaracino.cithara.e2e.screens.ProxyRule
import com.gesaracino.cithara.e2e.screens.openSongMenu
import com.gesaracino.cithara.e2e.screens.setStarsAfterLoad
import com.gesaracino.cithara.e2e.screens.submit
import com.gesaracino.cithara.e2e.support.E2eRule
import com.gesaracino.cithara.e2e.support.E2eSkipCategory
import com.gesaracino.cithara.e2e.support.HeldDeliveryApi
import com.gesaracino.cithara.e2e.support.HeldDeliverySongs
import com.gesaracino.cithara.e2e.support.Provisioner
import com.gesaracino.cithara.e2e.support.StateReset
import com.gesaracino.cithara.e2e.support.awaitHeld
import com.gesaracino.cithara.e2e.support.reportE2e
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.util.FavoriteRegistry
import com.gesaracino.cithara.util.Preferences
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * REM-007, AC-4 on the device: process termination during a held delivery loses nothing and sends nothing twice (REQ-001,
 * REQ-006). The maintainer's rule: terminate the app with `run-as <applicationId> kill <pid>` (a debug build; not `force-stop`,
 * which also cancels the app's scheduled work and hides what the app does after a real process death), then restart.
 *
 * **An instrumented test cannot kill its own process and continue** (the test runs in the app's process), so the check is three
 * instrumentation runs driven by `tools/api-compat/e2e-process-kill.sh`, which does the kill and the counting on the host, the
 * app's data kept between them (no reinstall, no `connected...AndroidTest` task, which uninstalls the app at its end):
 *
 * | Phase (`e2eProcessKill`) | Test | What it does and asserts |
 * |---|---|---|
 * | `step1` | [step1MakeTheChangesWhileTheDeliveryIsHeldThenWaitForTheKill] | stalls `setRating`, `star` and `unstar` on the fault proxy, rates a song (its row is `sending`: the delivery is in flight) and likes another (its `favorite` row is in Room), logs `ac4-ready-to-kill` and waits; the host kills the process |
 * | `step2` | [step2AfterTheRestartTheChangesAreInRoomAndAreDeliveredOnce] | in the new process, with the stall still in place: the `favorite` row and the `rating` row are in Room; then the stall is lifted: the server holds the star and the rating, no row is left |
 * | `cleanup` | [cleanUp] | puts the server's star and rating back, resets the app, takes the fault rules out; safe to run at any point and twice |
 *
 * The host counts, in the fault proxy's log (endpoint names and outcomes only), the requests of `star` and `setRating` that were
 * forwarded to the server: exactly one each (a stalled request is logged as `STALL` and never reaches the server; the process
 * death closes it). That is the "no duplicate request" criterion; the test cannot read that log.
 *
 * Opt-in like every end-to-end class, and only through the script: without `e2eProcessKill` the three tests skip (`not
 * applicable`). Not tagged `@OfflineSuite`.
 */
@RunWith(AndroidJUnit4::class)
class E2E023ProcessKillTest {
    @get:Rule
    val e2e = E2eRule()

    private val provisioning = Provisioner()
    private val api = HeldDeliveryApi()
    private var scenario: ActivityScenario<MainActivity>? = null

    /** Phase 1: the changes are made while the delivery is held, then the test waits for the host to terminate this process. */
    @Test
    fun step1MakeTheChangesWhileTheDeliveryIsHeldThenWaitForTheKill() {
        requirePhase("step1")
        requireProxyAndOperations()
        FavoriteRegistry.clear()
        val fault = FaultProxy(e2e.config.server.port)
        provisioning.signIn(e2e.config)
        val sid = provisioning.server!!.serverId

        val rated = api.song(HeldDeliverySongs.RATED)
        val ratedBefore = api.songRating(rated.id) ?: 0
        val wanted = if (ratedBefore == 4) 3 else 4
        val liked = api.song(HeldDeliverySongs.LIKED)
        api.setStarred(liked.id, false)
        stateFile().writeText(JSONObject().put("rated", rated.id).put("ratedBefore", ratedBefore).put("wanted", wanted).put("liked", liked.id).toString())

        scenario = ActivityScenario.launch(MainActivity::class.java)
        BottomBar.waitForShown()
        HomeRobot().waitForLoaded()
        SearchRobot().open().submit(HeldDeliverySongs.RATED).waitForTrack(HeldDeliverySongs.RATED)
        fault.begin(ProxyRule(match = "^(setRating|star|unstar)$", stall = true))
        openSongMenu(HeldDeliverySongs.RATED)
        SongMenu.rate().setStarsAfterLoad(scenario!!, ratedBefore, wanted).save()
        awaitHeld("the rating delivery to be in flight (outbox row sending)", 15) {
            runBlocking { AppDatabase.getInstance().outboxDao().forServer(sid) }.any { it.kind == "rating" && it.state == "sending" }
        }
        SearchRobot().open().submit(HeldDeliverySongs.LIKED).waitForTrack(HeldDeliverySongs.LIKED)
        openSongMenu(HeldDeliverySongs.LIKED)
        SongMenu.toggleHeart()
        awaitHeld("the favorite row in Room", 15) {
            runBlocking { AppDatabase.getInstance().favoriteDao().getForServer(sid) }.any { it.songId == liked.id && it.toStar }
        }

        reportE2e("ac4", "ac4-ready-to-kill")
        // The host terminates this process now; the instrumentation run ends with it. Reaching the end of the wait is a failure.
        val deadline = SystemClock.elapsedRealtime() + KILL_WAIT_MS
        while (SystemClock.elapsedRealtime() < deadline) Thread.sleep(500)
        throw AssertionError("the host did not terminate the process within $KILL_WAIT_MS ms: run this phase through tools/api-compat/e2e-process-kill.sh")
    }

    /** Phase 2: a new process, the stall still in place. */
    @Test
    fun step2AfterTheRestartTheChangesAreInRoomAndAreDeliveredOnce() {
        requirePhase("step2")
        requireProxyAndOperations()
        FavoriteRegistry.clear()
        val state = JSONObject(stateFile().readText())
        val ratedId = state.getString("rated")
        val likedId = state.getString("liked")
        val wanted = state.getInt("wanted")
        val sid = provisioning.adopt().serverId
        val fault = FaultProxy(e2e.config.server.port)
        check(fault.isRouted()) { "the fault proxy's NAT rule did not survive the process death: the stall is not in place" }

        scenario = ActivityScenario.launch(MainActivity::class.java)
        BottomBar.waitForShown()
        // The changes are in Room after the restart, while the stall still holds every delivery.
        awaitHeld("the favorite row in Room after the restart", 30) {
            runBlocking { AppDatabase.getInstance().favoriteDao().getForServer(sid) }.any { it.songId == likedId && it.toStar }
        }
        awaitHeld("the rating row in Room after the restart", 30) {
            runBlocking { AppDatabase.getInstance().outboxDao().forServer(sid) }.any { it.kind == "rating" }
        }
        assertTrue("the like reached the server although the stall holds it", !api.isStarred(likedId))
        assertTrue("the rating reached the server although the stall holds it", (api.songRating(ratedId) ?: 0) != wanted)
        reportE2e("ac4", "ac4-restart-rows-present")

        // The stall is lifted: the plain forwarding applies and the pending deliveries go through.
        fault.change()
        awaitHeld("the like on the server", 180) { api.isStarred(likedId) }
        awaitHeld("the rating on the server", 180) { api.songRating(ratedId) == wanted }
        awaitHeld("no favorite row and no rating row to be left", 60) {
            runBlocking {
                AppDatabase.getInstance().favoriteDao().getForServer(sid).none { it.songId == likedId } &&
                    AppDatabase.getInstance().outboxDao().forServer(sid).none { it.kind == "rating" }
            }
        }
        // A quiet window, so that a late resend would be in the proxy's log when the host counts.
        Thread.sleep(QUIET_MS)
        reportE2e("ac4", "ac4-delivered")
    }

    /** Phase 3: puts everything back; also run by the script when an earlier phase failed. */
    @Test
    fun cleanUp() {
        requirePhase("cleanup")
        val failures = ArrayList<String>()
        runCatching { scenario?.close() }
        runCatching { FaultProxy(e2e.config.server.port).end() }
        if (Preferences.getServerId() != null) {
            runCatching { provisioning.adopt() }
            val file = stateFile()
            if (file.exists()) {
                val state = JSONObject(file.readText())
                runCatching { api.setStarred(state.getString("liked"), false) }.onFailure { failures += "the star (${it.javaClass.simpleName})" }
                runCatching { api.setRating(state.getString("rated"), state.getInt("ratedBefore")) }.onFailure { failures += "the rating (${it.javaClass.simpleName})" }
            }
            if (provisioning.server != null) {
                runCatching { StateReset(provisioning).reset() }
                runCatching { provisioning.restore() }
            }
        }
        stateFile().delete()
        FavoriteRegistry.clear()
        check(failures.isEmpty()) { "the check could not put back: ${failures.joinToString()}" }
    }

    // ---- support --------------------------------------------------------------------------------------------------------------

    private fun requirePhase(phase: String) {
        val given = InstrumentationRegistry.getArguments().getString(PHASE_ARGUMENT)
        if (given != phase) {
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "the process-termination check runs through tools/api-compat/e2e-process-kill.sh ($PHASE_ARGUMENT=$phase)")
        }
    }

    private fun requireProxyAndOperations() {
        for (operation in listOf("setRating", "getSong", "star", "unstar")) e2e.config.assumeOperationSupported(operation)
        if (!Shell.hasRoot()) E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "no root for the NAT rule of the fault proxy: use an emulator image of a userdebug build")
        val fault = FaultProxy(e2e.config.server.port)
        if (!fault.isRunning()) E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "the fault proxy does not answer on its control port: the script starts it")
        val upstream = fault.upstream()
        check(upstream != null && !upstream.endsWith(":4533")) { "the fault proxy does not report a safe upstream" }
    }

    /** What the phases share through the app's own data (kept by the process death): the song ids and the rating before. Ids only. */
    private fun stateFile() = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "ac4-state.json")

    private companion object {
        const val PHASE_ARGUMENT = "e2eProcessKill"
        const val KILL_WAIT_MS = 120_000L
        const val QUIET_MS = 6_000L
    }
}
