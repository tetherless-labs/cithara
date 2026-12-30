@file:kotlin.OptIn(okhttp3.ExperimentalOkHttpApi::class)

package com.gesaracino.cithara.core.network

import android.os.Looper
import androidx.lifecycle.Observer
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.repository.SystemRepository
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.testutil.network.AppClientHarness
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit

/**
 * BS-001-012, BS-001-010 and BS-006-004: a check that only runs out of time leaves the state as it was. A check that
 * finds no connection, or whose connection breaks, still means "not reachable".
 *
 * The checks are the app's own, with the shortest "Server response wait" the settings allow (1 s, so a check waits 2 s):
 * the time that runs out here is the client's own.
 */
@RunWith(AndroidJUnit4::class)
class SlowServerCheckTest {
    @get:Rule(order = 0)
    val specification = SpecificationRule()

    @get:Rule(order = 1)
    val app = AppClientHarness()

    @Before
    fun shortestWait() = Preferences.setNetworkPingTimeout("1")

    @After
    fun defaultWait() = Preferences.setNetworkPingTimeout(null)

    @Test
    @KnownDeviation("BS-001-012", "the check at the return to the app only ran out of time and the app went offline")
    fun theCheckAtTheReturnToTheAppThatOnlyRunsOutOfTimeLeavesTheAppOnline() {
        anAnsweredRequest()
        app.ping = { app.held() } // the server needs longer than the check waits

        val answers = ArrayList<SubsonicResponse?>()
        val observer = Observer<SubsonicResponse?> { answers.add(it) }
        val check = SystemRepository().ping() // what the screen calls at each return
        check.observeForever(observer)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (answers.isEmpty()) {
            check(System.nanoTime() < deadline) { "the check did not end" }
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        check.removeObserver(observer)

        assertNull("the check got no answer within its wait", answers.single())
        assertOnlyRanOutOfTime()
        assertFalse("the check at the return to the app only ran out of time and the app went offline", app.isOffline)
    }

    @Test
    @KnownDeviation("BS-001-010", "the check after one request only ran out of time and the app went offline")
    fun theCheckAfterOneRequestThatOnlyRunsOutOfTimeLeavesTheAppOnline() {
        anAnsweredRequest()
        app.answer = { silent() }
        app.ping = { app.held() }

        app.failureOf(app.client { readTimeout(300, TimeUnit.MILLISECONDS) }, app.request("getAlbum"))
        assertFalse("the failed request alone changes nothing", app.isOffline)
        app.awaitCheck()

        assertOnlyRanOutOfTime()
        assertFalse("the check after one request only ran out of time and the app went offline", app.isOffline)
    }

    @Test
    @KnownDeviation("BS-006-004", "a check that only ran out of time changed the reachability")
    fun aCheckThatOnlyRunsOutOfTimeChangesNothing() {
        anAnsweredRequest()
        app.ping = { app.held() }

        check()

        assertOnlyRanOutOfTime()
        assertEquals("a check that only ran out of time changed the reachability", Reachability.REACHABLE, app.state)
    }

    @Test
    @KnownDeviation("BS-006-004", "a check that used up its whole time changed the reachability")
    fun aCheckThatUsesUpItsWholeTimeChangesNothing() {
        anAnsweredRequest()
        app.ping = { app.held() }
        // Marked as a check the way the app marks its own; here the whole call is the limit that ends first.
        val ping = app.request("ping").newBuilder().tag(ReachabilityProbe::class.java, ReachabilityProbe).build()

        val error = app.failureOf(app.client { callTimeout(300, TimeUnit.MILLISECONDS) }, ping)

        assertTrue("$error", FailureCause.isCallTimeout(error))
        assertOnlyRanOutOfTime()
        assertEquals("a check that used up its whole time changed the reachability", Reachability.REACHABLE, app.state)
    }

    @Test
    fun aCheckThatOnlyRunsOutOfTimeLeavesAnOfflineAppOffline() {
        NetworkGraph.serverReachability.recordUnreachable(FailureCause.CONNECT_REFUSED)
        app.ping = { app.held() }

        check()

        assertEquals(1, app.pings.get())
        assertEquals(Reachability.UNREACHABLE, app.state)
        assertTrue(app.isOffline)
    }

    @Test
    fun aCheckThatCannotConnectInTimeMakesTheAppOffline() {
        anAnsweredRequest()
        app.signIn(app.unansweringAddress())

        check()

        assertEquals(FailureCause.CONNECT_TIMEOUT, app.cause)
        assertTrue(app.isOffline)
    }

    @Test
    fun aCheckWhoseConnectionBreaksMakesTheAppOffline() {
        anAnsweredRequest()
        app.ping = { MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build() }

        check()

        assertEquals(Reachability.UNREACHABLE, app.state)
        assertTrue(app.isOffline)
    }

    private fun anAnsweredRequest() {
        app.client().newCall(app.request("getAlbum")).execute().close()
        assertEquals(Reachability.REACHABLE, app.state)
    }

    /** A check as the app sends it by itself; it returns when the check has ended. */
    private fun check() = runBlocking { NetworkGraph.serverReachability.probeNow(ProbeProfile.BACKGROUND) }

    /** The one check reached the server, and nothing but the end of its wait can have ended it. */
    private fun assertOnlyRanOutOfTime() {
        assertEquals("one check", 1, app.pings.get())
        assertTrue("the check failed for another reason: ${app.cause}", app.cause == null || app.cause == FailureCause.NO_ANSWER)
    }

    private fun silent() = MockResponse.Builder().socketPolicy(SocketPolicy.NoResponse).build()
}
