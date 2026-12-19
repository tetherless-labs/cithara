package com.gesaracino.cithara.e2e

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.Checkable
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.R
import com.gesaracino.cithara.ui.adapter.InternetRadioStationAdapter
import com.gesaracino.cithara.ui.dialog.RadioEditorDialog
import com.gesaracino.cithara.ui.fragment.bottomsheetdialog.SongBottomSheetDialog
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.e2e.screens.BottomBar
import com.gesaracino.cithara.e2e.screens.FaultProxy
import com.gesaracino.cithara.e2e.screens.HomeRobot
import com.gesaracino.cithara.e2e.screens.ProxyRule
import com.gesaracino.cithara.e2e.screens.RadioTabRobot
import com.gesaracino.cithara.e2e.screens.SearchRobot
import com.gesaracino.cithara.e2e.screens.Shell
import com.gesaracino.cithara.e2e.screens.SongMenu
import com.gesaracino.cithara.e2e.screens.Tab
import com.gesaracino.cithara.e2e.screens.Ui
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
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * REM-007, E-3 (REQ-001, AC-1 on the device): a local save does not wait for the network. With the fault proxy's `stall` on
 * `setRating` and a rating delivery in flight (its outbox row `sending`, the request accepted by the proxy and never
 * answered), a change of another kind is saved and shown without waiting for it:
 *
 * | Test | Asserted, with the rating delivery held and the change's own delivery held too |
 * |---|---|
 * | [aHeartIsSavedAndShownWhileARatingDeliveryIsHeld] | the `favorite` row is in Room, and the heart is filled, within [LIMIT_MS] of the tap |
 * | [aRadioStationAddedWhileARatingDeliveryIsHeldClosesTheDialogAndShows] | the outbox row of the station is in Room, the editor dialog has closed and the station is in the tab's adapter, within [LIMIT_MS] of Save |
 *
 * These are regression assertions, not measurements: the held requests are the deterministic barrier. The proxy stalls
 * `setRating` AND the change's own network operation (`star`/`unstar` for the heart, `createInternetRadioStation` for the
 * station), so a local row cannot be delivered and removed during the check; at the end the rating row is still `sending` and
 * the case's own row (`favorite`, `radio-write`) still exists, which proves the barrier held. The 500 ms bound is the latency
 * evidence of the maintainer's refinement of AC-1 (2026-12-19). Before the fix of REM-001 the save waited for the dispatch in
 * flight, so both cases fail with the correction removed.
 *
 * How each assertion measures (no UI Automator query is in the measured path):
 * - **Time zero** is the `ACTION_UP` of the tap on the app's own window (a `Window.Callback` observer put on the dialog's
 *   window before the tap, see [TouchClock]), not the moment the test asks UI Automator to tap: finding the button costs one
 *   query and is not the app's latency.
 * - **Room**: a background thread of the test process queries Room every [POLL_MS] ms from just before the tap and records
 *   the first time the row exists ([Watch]).
 * - **UI**: the same thread reads the state in-process on the main thread (`runOnMainSync`): the heart view of the song menu
 *   is checked, the editor dialog fragment is no longer showing, the station is an item of the tab's adapter. The resolution
 *   is [POLL_MS] ms plus one main-thread round trip, so [LIMIT_MS] applies to it unchanged.
 *
 * The stall is released and the fault proxy's rules and NAT rule are taken out in a `finally` and in [tearDown]; the second case
 * needs an account that may write radio stations (`--role ADMIN` on Navidrome, Gonic and Ampache) and a server that has
 * `createInternetRadioStation` (not LMS). Not tagged `@OfflineSuite`.
 *
 * Run: `tools/api-compat/run-e2e.sh navidrome emulator-5560 --fault-proxy --role ADMIN --class com.gesaracino.cithara.e2e.E2E022HeldDeliveryTest`.
 */
@RunWith(AndroidJUnit4::class)
class E2E022HeldDeliveryTest {
    @get:Rule
    val e2e = E2eRule()

    private val provisioning = Provisioner()
    private val api = HeldDeliveryApi()
    private var scenario: ActivityScenario<MainActivity>? = null
    private var proxy: FaultProxy? = null
    private val cleanups = ArrayList<Pair<String, () -> Unit>>()

    @Before
    fun forgetTheLikesOfEarlierCases() {
        FavoriteRegistry.clear()
    }

    @After
    fun tearDown() {
        // The stall first: the app's change deliveries in flight must be able to end before the state is reset.
        runCatching { proxy?.end() }
        runCatching { scenario?.close() }
        scenario = null
        if (provisioning.server != null) runCatching { StateReset(provisioning).reset() }
        FavoriteRegistry.clear()
        val failures = ArrayList<String>()
        for ((what, undo) in cleanups.asReversed()) {
            try {
                undo()
            } catch (e: Throwable) {
                failures += "$what (${e.javaClass.simpleName})"
            }
        }
        cleanups.clear()
        runCatching { provisioning.restore() }
        check(failures.isEmpty()) { "the case could not put back: ${failures.joinToString()}" }
    }

    /** E-3 (a): the heart of another song while a rating delivery is held in flight (and the like's own `star` is held too). */
    @Test
    fun aHeartIsSavedAndShownWhileARatingDeliveryIsHeld() {
        val liked = startWithARatingDeliveryHeld(setOf("star", "unstar"))
        SearchRobot().open().submit(HeldDeliverySongs.LIKED).waitForTrack(HeldDeliverySongs.LIKED)
        openSongMenu(HeldDeliverySongs.LIKED)
        val clock = TouchClock()
        onMain { clock.watch(fragmentsOf(activity()).filterIsInstance<SongBottomSheetDialog>().first().dialog!!.window!!) }
        val watch = Watch(
            "room" to { AppDatabase.getInstance().favoriteDao().getForServer(serverId()).any { it.songId == liked && it.toStar } },
            "heart" to { onMain { heartChecked() } },
        )
        watch.start()
        SongMenu.toggleHeart()
        try {
            watch.awaitAll(WATCH_MS)
            val roomMs = watch.msSince("room", clock.upAt)
            val heartMs = watch.msSince("heart", clock.upAt)
            reportE2e("e022", "heart with the rating delivery held: favorite row after $roomMs ms, heart filled after $heartMs ms from the touch (limit $LIMIT_MS ms)")
            assertTrue("the tap never reached the heart (no ACTION_UP seen)", clock.upAt != 0L)
            assertNotNull("no favorite row in Room within $WATCH_MS ms of the tap while setRating and star are held (the save waited for the network)", roomMs)
            assertTrue("the favorite row was in Room only after $roomMs ms (limit $LIMIT_MS ms)", roomMs!! <= LIMIT_MS)
            assertNotNull("the heart was not filled within $WATCH_MS ms of the tap while setRating and star are held", heartMs)
            assertTrue("the heart was filled only after $heartMs ms (limit $LIMIT_MS ms)", heartMs!! <= LIMIT_MS)
            // The barrier held through the check: nothing was delivered, so nothing was waited for.
            check(rowSending()) { "the rating delivery was not held in flight through the check: the proof of the barrier is gone" }
            assertTrue("the favorite row was removed during the check: the star was delivered, so the barrier proves nothing",
                AppDatabase.getInstance().favoriteDao().getForServer(serverId()).any { it.songId == liked && it.toStar })
        } finally {
            watch.stop()
            proxy?.end()
        }
        awaitHeld("the heart to reach the server once the stall is released", 90) { api.isStarred(liked) }
    }

    /** E-3 (b): a radio station added from the editor dialog while a rating delivery is held in flight (and the create is held too). */
    @Test
    fun aRadioStationAddedWhileARatingDeliveryIsHeldClosesTheDialogAndShows() {
        e2e.config.assumeOperationSupported("createInternetRadioStation")
        if (!e2e.config.server.mayWriteRadio(e2e.config.role)) {
            E2eRule.skip(E2eSkipCategory.NOT_APPLICABLE, "the role of the run may not write radio stations on ${e2e.config.server.displayName}: use --role ADMIN")
        }
        startWithARatingDeliveryHeld(setOf("createInternetRadioStation"))
        val name = "e2e-e022-" + UUID.randomUUID().toString().replace("-", "").take(8)
        cleanups += "the radio station" to { api.deleteStationsNamed(name) }
        BottomBar.select(Tab.HOME)
        val tab = RadioTabRobot().open()
        val editor = tab.openAddDialog()
        editor.fill(name, "http://127.0.0.1:4632/test.ogg", "http://127.0.0.1:4632/")
        val clock = TouchClock()
        onMain { clock.watch(fragmentsOf(activity()).filterIsInstance<RadioEditorDialog>().first().dialog!!.window!!) }
        val watch = Watch(
            "room" to { radioWriteRows() },
            "closed" to { onMain { fragmentsOf(activity()).none { it is RadioEditorDialog && it.dialog?.isShowing == true } } },
            "station" to { onMain { stationInAdapter(name) } },
        )
        watch.start()
        editor.save()
        try {
            watch.awaitAll(WATCH_MS)
            val roomMs = watch.msSince("room", clock.upAt)
            val closedMs = watch.msSince("closed", clock.upAt)
            val shownMs = watch.msSince("station", clock.upAt)
            reportE2e("e022", "radio add with the rating delivery held: outbox row after $roomMs ms, dialog closed after $closedMs ms, station in the adapter after $shownMs ms from the touch (limit $LIMIT_MS ms)")
            assertTrue("the tap never reached Save (no ACTION_UP seen)", clock.upAt != 0L)
            assertNotNull("no radio-write row in Room within $WATCH_MS ms of Save while setRating and the create are held", roomMs)
            assertTrue("the radio-write row was in Room only after $roomMs ms (limit $LIMIT_MS ms)", roomMs!! <= LIMIT_MS)
            assertNotNull("the editor dialog did not close within $WATCH_MS ms of Save while setRating and the create are held", closedMs)
            assertTrue("the editor dialog closed only after $closedMs ms (limit $LIMIT_MS ms)", closedMs!! <= LIMIT_MS)
            assertNotNull("the station was not in the tab's adapter within $WATCH_MS ms of Save while setRating and the create are held", shownMs)
            assertTrue("the station was in the tab's adapter only after $shownMs ms (limit $LIMIT_MS ms)", shownMs!! <= LIMIT_MS)
            check(rowSending()) { "the rating delivery was not held in flight through the check: the proof of the barrier is gone" }
            assertTrue("the radio-write row was removed during the check: the create was delivered, so the barrier proves nothing", radioWriteRows())
        } finally {
            watch.stop()
            proxy?.end()
        }
    }

    // ---- measuring ----------------------------------------------------------------------------------------------------------

    private var activityRef: FragmentActivity? = null

    private fun activity(): FragmentActivity = checkNotNull(activityRef) { "no activity" }

    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync { result = runCatching(block) }
        return result!!.getOrThrow()
    }

    private fun fragmentsOf(host: FragmentActivity): List<Fragment> {
        val all = ArrayList<Fragment>()
        fun walk(list: List<Fragment>) {
            for (fragment in list) {
                all += fragment
                walk(fragment.childFragmentManager.fragments)
            }
        }
        walk(host.supportFragmentManager.fragments)
        return all
    }

    /** The heart of the open song menu (the fragment's own view, read on the main thread). */
    private fun heartChecked(): Boolean =
        (fragmentsOf(activity()).filterIsInstance<SongBottomSheetDialog>().firstOrNull()?.dialog?.findViewById<View>(R.id.button_favorite) as? Checkable)?.isChecked == true

    private fun stationInAdapter(name: String): Boolean {
        fun find(view: View): RecyclerView? {
            if (view.id == R.id.internet_radio_station_recycler_view && view is RecyclerView) return view
            if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
            return null
        }
        val adapter = find(activity().window.decorView)?.adapter as? InternetRadioStationAdapter ?: return false
        return (0 until adapter.itemCount).any { adapter.getItem(it).name == name }
    }

    private fun radioWriteRows(): Boolean = AppDatabase.getInstance().outboxDao().forKindSync(serverId(), "radio-write").isNotEmpty()

    /** The moment a tap reached the app: the `ACTION_UP` that the observed window dispatched (the click follows it at once). */
    private class TouchClock {
        @Volatile var upAt = 0L

        fun watch(window: Window) {
            val original = window.callback
            window.callback = Proxy.newProxyInstance(Window.Callback::class.java.classLoader, arrayOf(Window.Callback::class.java)) { _, method, args ->
                val event = args?.firstOrNull() as? MotionEvent
                if (method.name == "dispatchTouchEvent" && event?.actionMasked == MotionEvent.ACTION_UP && upAt == 0L) upAt = SystemClock.elapsedRealtime()
                try {
                    method.invoke(original, *(args ?: emptyArray()))
                } catch (e: InvocationTargetException) {
                    throw e.targetException
                }
            } as Window.Callback
        }
    }

    /** Named conditions polled every [POLL_MS] ms on a background thread; the first time each was true is kept. */
    private class Watch(vararg conditions: Pair<String, () -> Boolean>) {
        private val checks = conditions.toList()
        private val seen = java.util.concurrent.ConcurrentHashMap<String, Long>()

        @Volatile private var running = true
        private val thread = Thread {
            while (running) {
                for ((name, test) in checks) {
                    if (!seen.containsKey(name) && runCatching(test).getOrDefault(false)) seen[name] = SystemClock.elapsedRealtime()
                }
                Thread.sleep(POLL_MS)
            }
        }.apply { isDaemon = true }

        fun start() = thread.start()

        fun stop() {
            running = false
            thread.join(2_000)
        }

        /** Waits until every condition was seen, or [timeoutMs] after the start of the wait. */
        fun awaitAll(timeoutMs: Long) {
            val end = SystemClock.elapsedRealtime() + timeoutMs
            while (SystemClock.elapsedRealtime() < end && seen.size < checks.size) Thread.sleep(POLL_MS)
        }

        /** Milliseconds from [zero] to the first time [name] was true, or null; never negative. */
        fun msSince(name: String, zero: Long): Long? = seen[name]?.let { maxOf(0L, it - zero) }
    }

    // ---- the held rating delivery -------------------------------------------------------------------------------------------

    /**
     * Signs in, stalls `setRating` and the operations of [alsoHeld] (the case's own deliveries) on the fault proxy, rates a song and waits until its delivery is in flight (the outbox row is
     * `sending`). Returns the id of the song the case will like (starred off on the server first; put back in the cleanups).
     */
    private fun startWithARatingDeliveryHeld(alsoHeld: Set<String>): String {
        for (operation in listOf("setRating", "getSong", "star", "unstar")) e2e.config.assumeOperationSupported(operation)
        if (!Shell.hasRoot()) E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "no root for the NAT rule of the fault proxy: use an emulator image of a userdebug build")
        val fault = FaultProxy(e2e.config.server.port)
        if (!fault.isRunning()) E2eRule.skip(E2eSkipCategory.NEEDS_CONFIGURATION, "the fault proxy does not answer on its control port: start the run with run-e2e.sh --fault-proxy")
        val upstream = fault.upstream()
        check(upstream != null && !upstream.endsWith(":4533")) { "the fault proxy does not report a safe upstream" }
        provisioning.signIn(e2e.config)

        val rated = api.song(HeldDeliverySongs.RATED)
        val ratedBefore = api.songRating(rated.id) ?: 0
        cleanups += "the rating of the song" to { api.setRating(rated.id, ratedBefore) }
        val liked = api.song(HeldDeliverySongs.LIKED)
        api.setStarred(liked.id, false)
        cleanups += "the star of the song" to { api.setStarred(liked.id, false) }

        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario!!.onActivity { activityRef = it }
        BottomBar.waitForShown()
        HomeRobot().waitForLoaded()
        SearchRobot().open().submit(HeldDeliverySongs.RATED).waitForTrack(HeldDeliverySongs.RATED)
        fault.begin(ProxyRule(match = "^(${(setOf("setRating") + alsoHeld).joinToString("|")})$", stall = true))
        proxy = fault
        openSongMenu(HeldDeliverySongs.RATED)
        SongMenu.rate().setStarsAfterLoad(scenario!!, ratedBefore, if (ratedBefore == 4) 3 else 4).save()
        awaitHeld("the rating delivery to be in flight (outbox row sending)", 15) { rowSending() }
        return liked.id
    }

    private fun serverId() = provisioning.server!!.serverId

    private fun rowSending(): Boolean =
        runBlocking { AppDatabase.getInstance().outboxDao().forServer(serverId()) }.any { it.kind == "rating" && it.state == "sending" }

    private companion object {
        /** The additional latency evidence of AC-1 on the device (the maintainer's refinement of 2026-12-19). */
        const val LIMIT_MS = 500L
        const val WATCH_MS = 20_000L
        const val POLL_MS = 10L
    }
}
