package com.gesaracino.cithara.ui.playback

import androidx.media3.common.Player
import androidx.media3.session.MediaController
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import java.util.function.Consumer

/** The person's own Play: at once when no probe is needed, after the server check otherwise, exactly one request per tap. */
class PlayRequestTest {
    private val player = mock(Player::class.java)
    private val sent = mutableListOf<Player>()
    private var pending: Consumer<Boolean>? = null
    private var checks = 0

    private fun request(probes: Boolean) = PlayRequest(
        willProbeFirst = { probes },
        checkServer = { checks++; pending = it },
        sendPlay = { sent += it },
    )

    @Test
    fun noProbeSendsAtOnce() {
        request(false).play(player)
        assertEquals(listOf(player), sent)
        assertEquals(0, checks)
    }

    @Test
    fun probeWaitsThenSendsWhenOnline() {
        request(true).play(player)
        assertEquals(0, sent.size)
        pending!!.accept(true)
        assertEquals(listOf(player), sent)
    }

    @Test
    fun probeWaitsThenSendsWhenStillOffline() {
        request(true).play(player)
        assertEquals(0, sent.size)
        pending!!.accept(false)
        assertEquals(listOf(player), sent)
    }

    @Test
    fun unavailableNetworkStateSendsAtOnce() {
        PlayRequest({ error("no graph") }, { checks++ }, { sent += it }).play(player)
        assertEquals(listOf(player), sent)
        assertEquals(0, checks)
    }

    @Test
    fun oneTapSendsOneRequest() {
        request(true).play(player)
        pending!!.accept(true)
        assertEquals(1, sent.size)
        assertEquals(1, checks)
    }

    @Test
    fun aControllerThatDisconnectedDuringTheCheckIsNotPlayed() {
        val controller = mock(MediaController::class.java)
        `when`(controller.isConnected).thenReturn(true)
        request(true).play(controller)
        `when`(controller.isConnected).thenReturn(false)
        pending!!.accept(true)
        assertEquals(0, sent.size)
    }

    @Test
    fun aConnectedControllerIsPlayed() {
        val controller = mock(MediaController::class.java)
        `when`(controller.isConnected).thenReturn(true)
        request(true).play(controller)
        pending!!.accept(false)
        assertEquals(1, sent.size)
    }
}
