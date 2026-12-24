package com.gesaracino.cithara.testutil.network

import android.os.Looper
import androidx.lifecycle.Observer
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.core.network.NetworkGraph
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * [OfflineModeState] also gives a test a true `LiveData` of the offline state.
 *
 * `isOfflineLiveData()` is one per process and collects on the main looper. Robolectric empties that looper between
 * tests: a delivery still queued there is lost, the collector never runs again, and the `LiveData` keeps its last value
 * for every later test of the run.
 */
@RunWith(AndroidJUnit4::class)
class OfflineModeStateTest {
    private val state = OfflineModeState()

    @After
    fun restore() = state.restore()

    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000L
        while (!done()) {
            check(System.nanoTime() < end) { "timed out: $what" }
            Thread.sleep(5)
        }
    }

    @Test
    fun theLiveDataFollowsAgainAfterADeliveryToItWasLost() {
        val earlier = OfflineModeState().also { it.establish(online = true) }
        val mode = NetworkGraph.offlineMode
        val observer = Observer<Boolean> { }
        val looper = shadowOf(Looper.getMainLooper())
        mode.isOfflineLiveData().observeForever(observer)
        looper.idle()

        // As an earlier test can leave it: the state changes, and the looper is emptied before the delivery runs.
        NetworkGraph.serverReachability.recordUnreachable(FailureCause.OTHER)
        until("the delivery to be queued") { mode.isOffline.value && !looper.isIdle }
        val queue: Any = org.robolectric.shadow.api.Shadow.extract(Looper.getMainLooper().queue)
        queue.javaClass.getDeclaredMethod("reset").apply { isAccessible = true }.invoke(queue) // as between two tests
        earlier.restore()

        state.establish(online = true)
        val live = mode.isOfflineLiveData()
        val seen = mutableListOf<Boolean>()
        val later = Observer<Boolean> { seen += it }
        live.observeForever(later)
        NetworkGraph.serverReachability.recordUnreachable(FailureCause.OTHER)
        until("the state") { mode.isOffline.value }
        repeat(20) { looper.idle(); Thread.sleep(5) }
        live.removeObserver(later)

        assertEquals(listOf(false, true), seen)
    }
}
