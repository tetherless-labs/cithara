package com.gesaracino.cithara.ui.offline

import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/** The text of a tap whose request is still unanswered and nothing on the phone can do the job. */
class ServerWaitTextTest {
    @Test
    fun noNetworkKeepsTheOfflineText() {
        assertEquals(
            ServerWaitText.Text(R.string.action_needs_server_offline, false),
            ServerWaitText.of(ConnectionStatus.NoNetwork, "Home"),
        )
    }

    @Test
    fun aNetworkAndASilentServerNamesTheServer() {
        assertEquals(
            ServerWaitText.Text(R.string.server_not_answering_yet, true),
            ServerWaitText.of(ConnectionStatus.Online, "Home"),
        )
    }

    @Test
    fun withoutANameTheTextSaysTheServer() {
        assertEquals(
            ServerWaitText.Text(R.string.server_not_answering_yet_no_name, false),
            ServerWaitText.of(ConnectionStatus.Online, null),
        )
    }
}
