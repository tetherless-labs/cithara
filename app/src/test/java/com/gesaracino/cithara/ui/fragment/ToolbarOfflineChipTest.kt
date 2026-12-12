package com.gesaracino.cithara.ui.fragment

import android.content.Context
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.core.network.ServerProblem
import com.gesaracino.cithara.ui.offline.OfflineStatusText
import com.google.android.material.chip.Chip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/**
 * The toolbar chip. `ToolbarFragment` needs a `MainActivity`, view models and the server table, so
 * it is not hosted here: the chip's timing is the extracted `OfflineChipDebounce` fed by the
 * process-wide `OfflineChipFeed` every toolbar observes, its texts are
 * `OfflineStatusText.chip`, and the row it fills is the real `fragment_toolbar` layout.
 */
@RunWith(AndroidJUnit4::class)
class ToolbarOfflineChipTest {
    private val events = mutableListOf<ConnectionStatus?>()
    private val debounce = OfflineChipDebounce(Consumer { events += it })

    private val unreachable = ConnectionStatus.Unreachable(FailureCause.CONNECT_TIMEOUT)
    private val problem = ConnectionStatus.ServerProblem(ServerProblem.GatewayError(503))

    private fun advance(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(millis, TimeUnit.MILLISECONDS)

    @Test
    fun aNonOnlineStatusShowsTheChipOnlyAfterOneAndAHalfSeconds() {
        debounce.onStatus(unreachable)
        advance(1_499)
        assertTrue("not yet", events.isEmpty())
        advance(1)
        assertEquals(listOf<ConnectionStatus?>(unreachable), events)
    }

    @Test
    fun anOutageOfOneSecondShowsNoChip() {
        debounce.onStatus(unreachable)
        advance(1_000)
        debounce.onStatus(ConnectionStatus.Online)
        advance(5_000)
        assertTrue(events.isEmpty())
    }

    @Test
    fun aBlipDuringTheWaitRestartsTheWait() {
        debounce.onStatus(unreachable)
        advance(1_000)
        debounce.onStatus(ConnectionStatus.Online)
        advance(100)
        debounce.onStatus(unreachable)
        advance(1_400)
        assertTrue(events.isEmpty())
        advance(100)
        assertEquals(listOf<ConnectionStatus?>(unreachable), events)
    }

    @Test
    fun aChangeOfCauseDuringTheWaitKeepsTheWaitAndShowsTheLatest() {
        debounce.onStatus(ConnectionStatus.NoNetwork)
        advance(1_000)
        debounce.onStatus(unreachable)
        advance(500)
        assertEquals(listOf<ConnectionStatus?>(unreachable), events)
    }

    @Test
    fun onlineHidesTheShownChipAtOnce() {
        debounce.onStatus(unreachable)
        advance(1_500)
        debounce.onStatus(ConnectionStatus.Online)
        assertEquals(listOf(unreachable, null), events)
    }

    @Test
    fun aChangeWhileShownUpdatesAtOnce() {
        debounce.onStatus(unreachable)
        advance(1_500)
        debounce.onStatus(problem)
        assertEquals(listOf(unreachable, problem), events)
    }

    @Test
    fun aServerProblemShowsAChipAlthoughNothingIsOffline() {
        debounce.onStatus(problem)
        advance(1_500)
        assertEquals(listOf<ConnectionStatus?>(problem), events)
    }

    @Test
    fun signInNeededShowsItsChipAfterTheSameWaitAndGoesWhenOnline() {
        debounce.onStatus(ConnectionStatus.SignInNeeded)
        advance(1_499)
        assertTrue("not yet", events.isEmpty())
        advance(1)
        assertEquals(listOf<ConnectionStatus?>(ConnectionStatus.SignInNeeded), events)
        debounce.onStatus(ConnectionStatus.Online)
        assertEquals(listOf(ConnectionStatus.SignInNeeded, null), events)
    }

    @Test
    fun aSignInNeededChipTurnsIntoAnOfflineChipAtOnce() {
        debounce.onStatus(ConnectionStatus.SignInNeeded)
        advance(1_500)
        debounce.onStatus(unreachable)
        assertEquals(listOf(ConnectionStatus.SignInNeeded, unreachable), events)
    }

    @Test
    fun cancelDropsAPendingReveal() {
        debounce.onStatus(unreachable)
        advance(1_000)
        debounce.cancel()
        advance(5_000)
        assertTrue(events.isEmpty())
    }

    // ---- the process-wide feed that every toolbar view observes

    private val source = MutableLiveData<ConnectionStatus>(ConnectionStatus.Online)
    private fun feed() = OfflineChipFeed(source)

    private fun subscribe(feed: OfflineChipFeed): MutableList<ConnectionStatus?> {
        val seen = mutableListOf<ConnectionStatus?>()
        feed.chip().observeForever { seen += it }
        return seen
    }

    @Test
    fun aLateSubscriberAfterTheDelaySeesTheChipAtOnce() {
        val feed = feed()
        source.value = unreachable
        advance(1_500)
        val late = subscribe(feed)
        assertEquals(listOf<ConnectionStatus?>(unreachable), late)
    }

    @Test
    fun aLateSubscriberDuringTheDelayWaitsOnlyTheRemainder() {
        val feed = feed()
        source.value = unreachable
        advance(1_000)
        val late = subscribe(feed)
        assertEquals(listOf<ConnectionStatus?>(null), late)
        advance(499)
        assertEquals(listOf<ConnectionStatus?>(null), late)
        advance(1)
        assertEquals(listOf(null, unreachable), late)
    }

    @Test
    fun theFeedHidesTheChipAtOnceOnOnline() {
        val feed = feed()
        source.value = problem
        advance(1_500)
        val seen = subscribe(feed)
        source.value = ConnectionStatus.Online
        assertEquals(listOf(problem, null), seen)
    }

    // ---- labels and description, on the real chip

    private fun context(): Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)

    private fun chipView(): Chip =
        LayoutInflater.from(context()).inflate(R.layout.fragment_toolbar, null).findViewById(R.id.toolbar_offline_chip)

    @Test
    fun labelsPutTheStateWordFirst() {
        val context = context()
        val offline = OfflineStatusText.chip(unreachable)!!
        val server = OfflineStatusText.chip(problem)!!
        assertEquals("Offline · Home", context.getString(offline.label, "Home"))
        assertEquals("Offline", context.getString(offline.labelNoServer))
        assertEquals("Server problem · Home", context.getString(server.label, "Home"))
        assertEquals("Server problem", context.getString(server.labelNoServer))
        assertEquals("Offline. Show details", context.getString(offline.description))
        assertEquals("Server problem. Show details", context.getString(server.description))
    }

    @Test
    fun aVeryLongServerNameKeepsTheStateWordAndTheChipWithinItsWidth() {
        val chip = chipView()
        val name = "x".repeat(60)
        chip.text = context().getString(OfflineStatusText.chip(unreachable)!!.label, name)
        chip.measure(
            View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        assertTrue(chip.text.toString().startsWith("Offline · "))
        assertTrue("chip ${chip.measuredWidth}px within 240dp", chip.measuredWidth <= 240 * chip.resources.displayMetrics.density + 1)
        assertEquals(android.text.TextUtils.TruncateAt.END, chip.ellipsize)
    }

    @Test
    fun theChipStartsWithADescription() {
        assertEquals("Offline. Show details", chipView().contentDescription.toString())
        assertNull(OfflineStatusText.chip(ConnectionStatus.Online))
    }
}
