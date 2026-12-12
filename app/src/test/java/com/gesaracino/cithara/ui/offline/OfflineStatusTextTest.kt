package com.gesaracino.cithara.ui.offline

import com.gesaracino.cithara.R
import com.gesaracino.cithara.core.network.ConnectionStatus
import com.gesaracino.cithara.core.network.FailureCause
import com.gesaracino.cithara.core.network.NetworkSnapshot
import com.gesaracino.cithara.core.network.NetworkTransport
import com.gesaracino.cithara.core.network.ServerProblem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure status to text mapping of the offline sheet and chip. */
class OfflineStatusTextTest {
    private fun snapshot(
        transport: NetworkTransport = NetworkTransport.WIFI,
        validated: Boolean = true,
        captivePortal: Boolean = false,
    ) = NetworkSnapshot(1, transport, validated, captivePortal, metered = false)

    private fun unreachable(cause: FailureCause) = ConnectionStatus.Unreachable(cause)

    @Test
    fun noNetworkUsesTheNetworkTexts() {
        val t = OfflineStatusText.of(ConnectionStatus.NoNetwork, null, "Home")
        assertEquals(R.string.offline_sheet_network_title, t.title)
        assertFalse(t.titleTakesName)
        assertEquals(R.string.offline_sheet_network_body, t.body)
        assertEquals(R.string.offline_sheet_network_none, t.network)
    }

    @Test
    fun connectTimeoutRefusedNoRouteAndNoAnswerUseTheServerTexts() {
        for (cause in listOf(
            FailureCause.CONNECT_REFUSED, FailureCause.NO_ROUTE, FailureCause.CONNECT_TIMEOUT,
            FailureCause.NO_ANSWER, FailureCause.MID_EXCHANGE, FailureCause.CANCELLED, FailureCause.OTHER,
        )) {
            val t = OfflineStatusText.of(unreachable(cause), snapshot(), "Home")
            assertEquals("$cause", R.string.offline_sheet_server_title, t.title)
            assertTrue("$cause", t.titleTakesName)
            assertEquals("$cause", R.string.offline_sheet_server_body, t.body)
            assertNull("$cause", t.httpStatus)
        }
    }

    @Test
    fun hostNotFoundHasItsOwnTexts() {
        val t = OfflineStatusText.of(unreachable(FailureCause.HOST_NOT_FOUND), snapshot(), "Home")
        assertEquals(R.string.offline_sheet_host_title, t.title)
        assertEquals(R.string.offline_sheet_host_body, t.body)
    }

    @Test
    fun tlsHasItsOwnTexts() {
        val t = OfflineStatusText.of(unreachable(FailureCause.TLS), snapshot(), "Home")
        assertEquals(R.string.offline_sheet_tls_title, t.title)
        assertEquals(R.string.offline_sheet_tls_body, t.body)
    }

    @Test
    fun aGatewayErrorNamesTheHttpStatus() {
        val t = OfflineStatusText.of(ConnectionStatus.ServerProblem(ServerProblem.GatewayError(503)), snapshot(), "Home")
        assertEquals(R.string.offline_sheet_problem_title, t.title)
        assertEquals(R.string.offline_sheet_problem_body, t.body)
        assertEquals(503, t.httpStatus)
    }

    @Test
    fun notSubsonicHasItsOwnTexts() {
        val t = OfflineStatusText.of(ConnectionStatus.ServerProblem(ServerProblem.NotSubsonic), snapshot(), "Home")
        assertEquals(R.string.offline_sheet_not_subsonic_title, t.title)
        assertEquals(R.string.offline_sheet_not_subsonic_body, t.body)
        assertNull(t.httpStatus)
    }

    @Test
    fun anAddressThatRedirectsNamesTheOriginAndOffersToEditTheServer() {
        val status = ConnectionStatus.ServerProblem(ServerProblem.AddressRedirects("https://music.example.test"))
        val t = OfflineStatusText.of(status, snapshot(), "Home")
        assertEquals(R.string.offline_sheet_redirect_title, t.title)
        assertEquals(R.string.offline_sheet_redirect_body, t.body)
        assertEquals("https://music.example.test", t.bodyArgument)
        assertNull(t.httpStatus)
        assertTrue(t.showEditServer)
        assertFalse("a read cannot show that the redirect is gone", t.showTryAgain)
        assertFalse(t.showSignIn)
        assertEquals(R.string.offline_sheet_redirect_title_no_server, OfflineStatusText.of(status, snapshot(), null).title)
        val others = listOf(
            ConnectionStatus.NoNetwork, unreachable(FailureCause.TLS), ConnectionStatus.SignInNeeded,
            ConnectionStatus.ServerProblem(ServerProblem.GatewayError(502)), ConnectionStatus.ServerProblem(ServerProblem.NotSubsonic),
        )
        for (other in others) assertFalse("$other", OfflineStatusText.of(other, snapshot(), "Home").showEditServer)
        // The chip is the generic problem chip.
        assertEquals(R.string.problem_chip_label, OfflineStatusText.chip(status)!!.label)
    }

    @Test
    fun signInNeededHasItsOwnTextsAndTheSignInAction() {
        val t = OfflineStatusText.of(ConnectionStatus.SignInNeeded, snapshot(), "Home")
        assertEquals(R.string.offline_sheet_sign_in_title, t.title)
        assertTrue(t.titleTakesName)
        assertEquals(R.string.offline_sheet_sign_in_body, t.body)
        assertNull(t.httpStatus)
        assertTrue(t.showSignIn)
        assertTrue(t.showTryAgain)
        assertTrue(t.showSwitchServer)
        val unnamed = OfflineStatusText.of(ConnectionStatus.SignInNeeded, snapshot(), null)
        assertEquals(R.string.offline_sheet_sign_in_title_no_server, unnamed.title)
        assertFalse(unnamed.titleTakesName)
    }

    @Test
    fun onlyTheSignInStatusOffersToSignIn() {
        val others = listOf(
            ConnectionStatus.NoNetwork, unreachable(FailureCause.TLS),
            ConnectionStatus.ServerProblem(ServerProblem.NotSubsonic), ConnectionStatus.Online,
        )
        for (status in others) assertFalse("$status", OfflineStatusText.of(status, snapshot(), "Home").showSignIn)
    }

    @Test
    fun withoutAServerNameTheTitleDoesNotTakeOne() {
        val cases = mapOf(
            unreachable(FailureCause.CONNECT_TIMEOUT) to R.string.offline_sheet_server_title_no_server,
            unreachable(FailureCause.HOST_NOT_FOUND) to R.string.offline_sheet_host_title_no_server,
            unreachable(FailureCause.TLS) to R.string.offline_sheet_tls_title_no_server,
            ConnectionStatus.ServerProblem(ServerProblem.GatewayError(502)) to R.string.offline_sheet_problem_title_no_server,
            ConnectionStatus.ServerProblem(ServerProblem.NotSubsonic) to R.string.offline_sheet_not_subsonic_title_no_server,
        )
        for ((status, title) in cases) {
            val t = OfflineStatusText.of(status, snapshot(), null)
            assertEquals("$status", title, t.title)
            assertFalse("$status", t.titleTakesName)
        }
    }

    @Test
    fun tryAgainIsVisibleExceptWithoutANetwork() {
        assertFalse(OfflineStatusText.of(ConnectionStatus.NoNetwork, null, "Home").showTryAgain)
        assertTrue(OfflineStatusText.of(unreachable(FailureCause.TLS), snapshot(), "Home").showTryAgain)
        assertTrue(OfflineStatusText.of(ConnectionStatus.ServerProblem(ServerProblem.NotSubsonic), snapshot(), "Home").showTryAgain)
    }

    @Test
    fun switchingServerIsOfferedOnlyWithANetwork() {
        assertFalse(OfflineStatusText.of(ConnectionStatus.NoNetwork, null, "Home").showSwitchServer)
        assertTrue(OfflineStatusText.of(unreachable(FailureCause.TLS), snapshot(), "Home").showSwitchServer)
    }

    @Test
    fun theNetworkRowVariants() {
        val status = unreachable(FailureCause.CONNECT_TIMEOUT)
        assertEquals(R.string.offline_sheet_network_wifi, OfflineStatusText.networkRow(status, snapshot()))
        assertEquals(R.string.offline_sheet_network_mobile, OfflineStatusText.networkRow(status, snapshot(NetworkTransport.CELLULAR)))
        assertEquals(R.string.offline_sheet_network_ethernet, OfflineStatusText.networkRow(status, snapshot(NetworkTransport.ETHERNET)))
        assertEquals(R.string.offline_sheet_network_other, OfflineStatusText.networkRow(status, snapshot(NetworkTransport.OTHER)))
        assertEquals(R.string.offline_sheet_network_other, OfflineStatusText.networkRow(status, null))

        assertEquals(R.string.offline_sheet_network_wifi_no_internet, OfflineStatusText.networkRow(status, snapshot(validated = false)))
        assertEquals(
            R.string.offline_sheet_network_mobile_no_internet,
            OfflineStatusText.networkRow(status, snapshot(NetworkTransport.CELLULAR, validated = false)),
        )
        assertEquals(
            R.string.offline_sheet_network_ethernet_no_internet,
            OfflineStatusText.networkRow(status, snapshot(NetworkTransport.ETHERNET, validated = false)),
        )
        assertEquals(
            R.string.offline_sheet_network_other_no_internet,
            OfflineStatusText.networkRow(status, snapshot(NetworkTransport.OTHER, validated = false)),
        )

        assertEquals(R.string.offline_sheet_network_wifi_portal, OfflineStatusText.networkRow(status, snapshot(validated = false, captivePortal = true)))
        assertEquals(
            R.string.offline_sheet_network_mobile_portal,
            OfflineStatusText.networkRow(status, snapshot(NetworkTransport.CELLULAR, validated = false, captivePortal = true)),
        )
        assertEquals(
            R.string.offline_sheet_network_ethernet_portal,
            OfflineStatusText.networkRow(status, snapshot(NetworkTransport.ETHERNET, validated = false, captivePortal = true)),
        )
        assertEquals(
            R.string.offline_sheet_network_other_portal,
            OfflineStatusText.networkRow(status, snapshot(NetworkTransport.OTHER, validated = false, captivePortal = true)),
        )
    }

    @Test
    fun noNetworkIsNotConnectedWhateverTheSnapshotSays() {
        assertEquals(R.string.offline_sheet_network_none, OfflineStatusText.networkRow(ConnectionStatus.NoNetwork, snapshot()))
    }

    @Test
    fun chipTextPerStatus() {
        assertNull(OfflineStatusText.chip(ConnectionStatus.Online))
        val signIn = OfflineStatusText.chip(ConnectionStatus.SignInNeeded)!!
        assertEquals(R.string.sign_in_chip_label, signIn.label)
        assertEquals(R.string.sign_in_chip_label_no_server, signIn.labelNoServer)
        assertEquals(R.string.sign_in_chip_description, signIn.description)

        val offline = listOf(ConnectionStatus.NoNetwork, unreachable(FailureCause.TLS), unreachable(FailureCause.CONNECT_TIMEOUT))
        for (status in offline) {
            val chip = OfflineStatusText.chip(status)
            assertNotNull("$status", chip)
            assertEquals(R.string.offline_chip_label, chip!!.label)
            assertEquals(R.string.offline_chip_label_no_server, chip.labelNoServer)
            assertEquals(R.string.offline_chip_description, chip.description)
        }
        for (problem in listOf(ServerProblem.GatewayError(503), ServerProblem.NotSubsonic)) {
            val chip = OfflineStatusText.chip(ConnectionStatus.ServerProblem(problem))!!
            assertEquals(R.string.problem_chip_label, chip.label)
            assertEquals(R.string.problem_chip_label_no_server, chip.labelNoServer)
            assertEquals(R.string.problem_chip_description, chip.description)
        }
    }
}
