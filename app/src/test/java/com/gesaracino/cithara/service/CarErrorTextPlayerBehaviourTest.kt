package com.gesaracino.cithara.service

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.gesaracino.cithara.media3contract.Arrivals
import com.gesaracino.cithara.media3contract.CarErrorTextHarness
import com.gesaracino.cithara.util.PlaybackFailure
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.shadows.ShadowLooper

/**
 * Behaviour of the session's player being a [CarErrorTextPlayer] (a ForwardingSimpleBasePlayer), checked against what
 * Media3 documents: the tests drive a real session and a public [MediaController] and record, in arrival order, what the
 * controller is told, to show that a fatal error reaches it with the sentence and that separate transitions arrive in
 * order. Checks that rest on Media3 timing or merging, which Media3 does not document, are in
 * [com.gesaracino.cithara.media3contract.Media3ObservedBehaviourTest].
 */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class CarErrorTextPlayerBehaviourTest : CarErrorTextHarness() {
    /** 2. A non-recoverable error followed by pause() from the error callback: one error with the sentence, paused. */
    @Test
    fun nonRecoverableErrorAndPauseInTheSameMessage_oneErrorWithTheSentenceAndPaused() {
        val rig = Rig()
        rig.raw.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) = rig.raw.pause()
        })
        rig.running()

        val failure = http(404)
        rig.raw.commit { state = Player.STATE_IDLE; error = failure }
        settle()

        val log = rig.arrivals.log
        assertEquals("exactly one error event: $log", listOf("error:sentence 404/${failure.errorCode}"), rig.arrivals.errors())
        assertTrue("it ends paused: $log", log.contains("play:false"))
        assertFalse(rig.controller.playWhenReady)
        assertEquals(Player.STATE_IDLE, rig.controller.playbackState)
        assertEquals("sentence 404", rig.controller.playerError!!.message)
    }

    /** 4a. Every transition of a normal start, each in its own message, reaches the controller in order. */
    @Test
    fun aNormalStartInSeparateMessages_everyTransitionIsDeliveredInOrder() {
        val rig = Rig()
        for (next in listOf(Player.STATE_BUFFERING, Player.STATE_READY, Player.STATE_ENDED)) {
            rig.raw.commit { state = next }
            settle()
        }
        assertEquals(
            listOf("state:${Player.STATE_BUFFERING}", "state:${Player.STATE_READY}", "state:${Player.STATE_ENDED}"),
            rig.arrivals.log,
        )
    }
}
