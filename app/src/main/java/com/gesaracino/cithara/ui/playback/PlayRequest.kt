package com.gesaracino.cithara.ui.playback

import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.session.MediaController
import com.gesaracino.cithara.core.network.NetworkGraph
import java.util.function.Consumer

/**
 * What the person's own Play (the player's button) and Retry (the playback failure popup) do: the
 * server is checked first when it is marked unreachable, so a server that came back is not still
 * treated as offline (the service fails a play request at once when the app is known offline).
 *
 * - The device is not connected, or the server is not marked unreachable: the play request goes at once.
 * - Otherwise `ManualRefresh` starts (or joins) one user probe and answers within its grace (1.5 s); then
 *   the play request is sent once, whatever the answer. Online: the service connects. Still offline: the
 *   service fails at once and the failure popup shows again. Nothing plays later by itself, so a failure
 *   is never followed by music the person did not just ask for.
 *
 * Main thread only. When the step is not available (the network graph is not built), the request goes at once.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class PlayRequest internal constructor(
    private val willProbeFirst: () -> Boolean,
    private val checkServer: (Consumer<Boolean>) -> Unit,
    private val sendPlay: (Player) -> Unit,
) {
    /** Sends one play request for [player], after the server check when it is needed. */
    fun play(player: Player) {
        val probes = try {
            willProbeFirst()
        } catch (_: Throwable) {
            false
        }
        if (!probes) {
            sendPlay(player)
            return
        }
        checkServer(Consumer { _ -> if (isUsable(player)) sendPlay(player) })
    }

    private fun isUsable(player: Player): Boolean = (player as? MediaController)?.isConnected ?: true

    companion object {
        private val default = PlayRequest(
            willProbeFirst = { NetworkGraph.manualRefresh.willProbeFirst() },
            checkServer = { onReady -> NetworkGraph.manualRefresh.prepareThen(onReady, null) },
            sendPlay = { Util.handlePlayButtonAction(it) },
        )

        /** [play] on the app's own network state. */
        @JvmStatic
        fun request(player: Player) = default.play(player)
    }
}
