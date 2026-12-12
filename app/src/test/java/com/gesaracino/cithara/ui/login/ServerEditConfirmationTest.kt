package com.gesaracino.cithara.ui.login

import com.gesaracino.cithara.model.Server
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerEditConfirmationTest {
    private fun server(address: String = "https://music.example.org", user: String = "ann", name: String = "Home") =
        Server(
            serverId = "id", serverName = name, username = user, password = "pw", address = address,
            timestamp = 1L, isLowSecurity = false, clientCert = null,
        )

    private val stored = server()

    @Test
    fun changedAddressWithUnsentChangesAsks() {
        assertTrue(ServerEditConfirmation.needed(stored, server(address = "https://other.example.org"), 1))
    }

    @Test
    fun changedUserWithUnsentChangesAsks() {
        assertTrue(ServerEditConfirmation.needed(stored, server(user = "bob"), 3))
    }

    @Test
    fun changedIdentityWithNothingUnsentDoesNotAsk() {
        assertFalse(ServerEditConfirmation.needed(stored, server(address = "https://other.example.org"), 0))
        assertFalse(ServerEditConfirmation.needed(stored, server(user = "bob"), 0))
    }

    @Test
    fun anEditToTheRedirectOriginOrOnlyTheSchemeKeepsTheChangesWithoutAsking() {
        val http = server(address = "http://music.example.org:4533")
        assertFalse(ServerEditConfirmation.needed(http, server(address = "https://music.example.org"), 4, "https://music.example.org"))
        assertFalse(ServerEditConfirmation.needed(server(address = "http://music.example.org"), server(address = "https://music.example.org"), 4))
    }

    @Test
    fun anyOtherAddressChangeStillAsksEvenFromTheRedirectSheet() {
        val http = server(address = "http://music.example.org:4533")
        assertTrue(ServerEditConfirmation.needed(http, server(address = "https://other.example.org"), 4, "https://music.example.org"))
        assertTrue(ServerEditConfirmation.needed(http, server(address = "https://music.example.org/navidrome"), 4, "https://music.example.org"))
        assertTrue(ServerEditConfirmation.needed(http, server(address = "https://music.example.org:8443"), 4))
    }

    @Test
    fun sameIdentityNeverAsks() {
        assertFalse(ServerEditConfirmation.needed(stored, server(name = "Renamed"), 5))
        // Trailing slash and host case do not change the library.
        assertFalse(ServerEditConfirmation.needed(stored, server(address = "https://Music.Example.org/"), 5))
    }
}
