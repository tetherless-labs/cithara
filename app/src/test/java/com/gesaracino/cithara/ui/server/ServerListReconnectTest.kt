package com.gesaracino.cithara.ui.server

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.model.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** OUX-2.08: the server list checks nothing with no network, and checks every card again after a reconnect. */
class ServerListReconnectTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private class FakeChecker : ServerConnectionChecker {
        val checked = mutableListOf<String>()
        override fun check(server: Server, onResult: (ServerStatus) -> Unit) {
            checked += server.serverId
            onResult(ServerStatus.Online(null))
        }
    }

    private var connected = true
    private val checker = FakeChecker()
    private val viewModel = ServerListViewModel(checker, { connected }, 5L)

    private fun server(id: String) = Server(
        serverId = id, serverName = id, username = "user", password = "pw", address = "http://$id.example.com",
        timestamp = 0, isLowSecurity = false, clientCert = "", customHeaders = null,
    )

    private val servers = listOf(server("a"), server("b"))

    @Test
    fun aReconnectRiseChecksEveryServerOnce() {
        viewModel.ensureChecked(servers)
        checker.checked.clear()

        viewModel.onReconnects(6L, servers)

        assertEquals(listOf("a", "b"), checker.checked)
    }

    @Test
    fun theCurrentCountChecksNothing() {
        viewModel.onReconnects(5L, servers)
        assertTrue(checker.checked.isEmpty())
    }

    @Test
    fun risesThatArriveTogetherCountOnce() {
        viewModel.onReconnects(7L, servers)
        viewModel.onReconnects(7L, servers)
        assertEquals(listOf("a", "b"), checker.checked)
    }

    @Test
    fun withNoNetworkNothingIsSentAndNoCardIsUnreachable() {
        connected = false

        viewModel.ensureChecked(servers)

        assertTrue(checker.checked.isEmpty())
        assertEquals(mapOf("a" to ServerStatus.DeviceOffline, "b" to ServerStatus.DeviceOffline), viewModel.statuses.value)
    }

    @Test
    fun theCardsOfAnOfflinePhoneAreCheckedAfterTheReconnect() {
        connected = false
        viewModel.ensureChecked(servers)
        connected = true

        viewModel.onReconnects(6L, servers)

        assertEquals(listOf("a", "b"), checker.checked)
        assertEquals(ServerStatus.Online(null), viewModel.statuses.value!!["a"])
    }
}
