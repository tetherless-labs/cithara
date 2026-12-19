package com.gesaracino.cithara.media3contract

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.service.CarErrorTextPlayer
import com.gesaracino.cithara.service.handOverSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Observed Media3 behaviour (recorded on Media3 1.9.2 and 1.11.1), not a documented contract. A failure after a Media3
 * upgrade means: re-read the documentation and the accepted differences in docs/architecture/ANDROID_AUTO_MESSAGES.md,
 * not that the app is wrong.
 *
 * Each test records something the Media3 source or a run shows (timing of the wrapper's updates, merging of
 * transitions) so that a change in Media3 is noticed. Nothing in Cithara relies on any of
 * it: the functional tests assert only the eventual, documented state.
 */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class Media3ObservedBehaviourTest : CarErrorTextHarness() {
    /** Observed: two transitions inside one message reach a controller as the final one only (accepted difference b). */
    @Test
    fun twoTransitionsInOneMessage_onlyTheFinalStateIsDelivered_acceptedDifferenceB() {
        val rig = Rig()
        rig.running()
        rig.raw.stop()
        rig.raw.prepare()
        settle()
        assertEquals(
            "the player itself went through IDLE and BUFFERING",
            listOf("state:${Player.STATE_IDLE}", "state:${Player.STATE_BUFFERING}"),
            rig.rawArrivals.log.filter { it.startsWith("state:") },
        )
        assertEquals(listOf("state:${Player.STATE_BUFFERING}"), rig.arrivals.log.filter { it.startsWith("state:") })
    }

    /**
     * Observed: the wrapper follows the wrapped player one main looper message later, and refresh() reads it at once.
     * (The functional test only asserts that, after the looper has run, the wrapper reflects the wrapped player.)
     */
    @Test
    fun theWrapperLagsTheWrappedPlayerByOneMessage_andRefreshReadsItAtOnce() {
        val live = LivePlayer()
        val wrapper = CarErrorTextPlayer(live, text = ::sentence)
        assertNull(wrapper.playerError)
        live.commit { error = http(404) }
        assertNull("the wrapper has not followed yet", wrapper.playerError)
        wrapper.refresh()
        assertEquals("sentence 404", wrapper.playerError!!.message)
    }

    /**
     * Observed: right after handOverSession, in the same message, the session's player already shows the new player's
     * error (both wrappers are refreshed before the swap). The functional test asserts the state after the looper has run.
     */
    @Test
    fun afterAHandOverTheSessionShowsTheNewPlayersStateAtOnce() {
        val oldLive = LivePlayer()
        val newLive = LivePlayer()
        val oldWrapper = CarErrorTextPlayer(oldLive, text = ::sentence)
        val newWrapper = CarErrorTextPlayer(newLive, text = ::sentence)
        val session = MediaLibrarySession.Builder(context, oldWrapper, object : MediaLibrarySession.Callback {})
            .setId("observed-handover").build().also { sessions += it }
        newLive.commit { error = http(404) }

        handOverSession(session, oldWrapper, newWrapper) { _, _ -> }

        assertEquals("sentence 404", session.player.playerError!!.message)
    }
}
