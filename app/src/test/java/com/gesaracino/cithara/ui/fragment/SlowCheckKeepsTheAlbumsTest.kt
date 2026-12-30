package com.gesaracino.cithara.ui.fragment

import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.util.ConnectionUtil
import com.gesaracino.cithara.util.Preferences
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * BS-001-012 on the screen: the check at the return to the app runs out of time, and the saved albums stay on the page.
 * What the check does to the app's state is asserted apart, where the check is.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class SlowCheckKeepsTheAlbumsTest : RealScreenTest() {
    @After
    fun defaultWait() = Preferences.setNetworkPingTimeout(null)

    private val pingsInFlight
        get() = (ConnectionUtil::class.java.getDeclaredField("pingsInFlight").apply { isAccessible = true }
            .get(null) as AtomicInteger).get()

    private fun albums() = views(all(activity.supportFragmentManager)
        .single { it.javaClass.simpleName == "AlbumCatalogueFragment" }.requireView())
        .filterIsInstance<TextView>().filter { it.isShown }.map { it.text.toString() }

    private fun assertAlbumShown(case: String) {
        runCatching { server.await("the album") { after(100); ALBUM in albums() } }
        assertTrue("$case: the saved album is shown: ${albums()}", ALBUM in albums())
    }

    @Test
    fun aCheckThatOnlyRunsOutOfTimeAtTheReturnLeavesTheSavedAlbumsShown() {
        // The shortest "Server response wait" of the settings: the app's own check then waits two seconds.
        Preferences.setNetworkPingTimeout("1")
        server.mark = "Saved "
        start()
        activity.navController.navigate(R.id.albumCatalogueFragment)
        quiet()
        assertAlbumShown("before")
        assertEquals("no check is out", 0, pingsInFlight)

        val answer = CountDownLatch(1).also { latches += it }
        server.otherwise = {
            if (it == "ping") answer.await(30, TimeUnit.SECONDS)
            null
        }
        server.forget()
        val since = System.nanoTime()
        controller!!.pause().stop()
        controller!!.start().resume()
        server.await("the check at the return ends") { "ping" in server.requests() && pingsInFlight == 0 }
        val waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - since)
        after(400)

        assertTrue("the check used its whole wait, not $waited ms", waited >= 2_000)
        val cause = NetworkGraph.serverReachability.condition.value.cause
        assertTrue("the check failed for another reason: $cause", cause == null || cause == FailureCause.NO_ANSWER)
        assertAlbumShown("after the check")
    }

    private companion object {
        const val ALBUM = "Saved Album"
    }
}
