package com.gesaracino.cithara.ui.server

import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.UnknownHostException
import java.util.function.BiConsumer

/**
 * OUX-3.11: a failing sign-in with a saved library offers "Open offline" and the entry keeps the
 * preferences; without a saved library, or without a secret, nothing is offered.
 */
class ServerListOfflineEntryTest {
    private val dispatchers = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.Unconfined
        override val default: CoroutineDispatcher = Dispatchers.Unconfined
        override val io: CoroutineDispatcher = Dispatchers.Unconfined
    }

    private fun server(password: String = "pw") = Server(
        serverId = "s1", serverName = "Home", username = "alice", password = password,
        address = "https://music.example.org", timestamp = 0,
        isLowSecurity = false, clientCert = "", customHeaders = null,
    )

    private val lookedUp = mutableListOf<String>()

    private fun entry(savedLibrary: Boolean) = OfflineEntry({ id ->
        lookedUp += id
        savedLibrary
    }, dispatchers)

    /** The status a sign-in that failed on the network gives, through the real callback. */
    private fun failedStatus(error: Exception, connected: Boolean): ServerStatus {
        var status: ServerStatus? = null
        SignInCallback(
            "s1", LastUsedServer(FakeSharedPreferences()), { }, BiConsumer { _, s -> status = s }, { connected },
        ).onNetworkFailure(error)
        return status!!
    }

    @Test
    fun aFailedSignInWithASavedLibraryOffersTheEntry() = runBlocking {
        val status = failedStatus(UnknownHostException("no host"), connected = true)
        assertTrue(status is ServerStatus.Unreachable)
        assertEquals(true, entry(savedLibrary = true).offered(server(), status))
        assertEquals(listOf("s1"), lookedUp)
    }

    @Test
    fun aSignInWithNoNetworkAtAllOffersTheEntryToo() = runBlocking {
        val status = failedStatus(UnknownHostException("no host"), connected = false)
        assertEquals(ServerStatus.DeviceOffline, status)
        assertEquals(true, entry(savedLibrary = true).offered(server(), status))
    }

    @Test
    fun withoutASavedLibraryTheEntryIsNotOffered() = runBlocking {
        val status = failedStatus(UnknownHostException("no host"), connected = true)
        assertEquals(false, entry(savedLibrary = false).offered(server(), status))
        assertEquals(listOf("s1"), lookedUp)
    }

    @Test
    fun withoutASecretTheEntryIsNotOfferedAndTheLibraryIsNotLookedUp() = runBlocking {
        assertEquals(false, entry(savedLibrary = true).offered(server(password = ""), ServerStatus.DeviceOffline))
        assertEquals(emptyList<String>(), lookedUp)
    }

    @Test
    fun aRefusalOfTheCredentialsIsNotOfferedAndTheLibraryIsNotLookedUp() = runBlocking {
        assertEquals(false, entry(savedLibrary = true).offered(server(), ServerStatus.WrongCredentials()))
        assertEquals(false, entry(savedLibrary = true).offered(server(), ServerStatus.CertificateRefused))
        assertEquals(emptyList<String>(), lookedUp)
    }

    // ---- what the entry writes

    private class Session(val lastUsed: LastUsedServer) {
        val calls = mutableListOf<String>()
        var unverified = false
        val session = OfflineSession(
            saveServer = { calls += "save ${it.serverId}" },
            markUnverified = { calls += "unverified"; unverified = true },
            lastUsed = lastUsed,
        )
    }

    @Test
    fun theEntrySavesTheServerMarksTheSessionAndNeverResets() {
        val lastUsed = LastUsedServer(FakeSharedPreferences())
        val s = Session(lastUsed)

        s.session.enter(server())

        assertEquals(listOf("save s1", "unverified"), s.calls)
        assertTrue(s.unverified)
        assertEquals("s1", lastUsed.get())
    }
}
