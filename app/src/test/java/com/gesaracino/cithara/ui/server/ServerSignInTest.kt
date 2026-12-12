package com.gesaracino.cithara.ui.server

import com.gesaracino.cithara.model.Server
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerSignInTest {
    private fun server(password: String) =
        Server("id", "Home", "alice", password, "https://music.example.org", 0L, false, "", null)

    @Test
    fun aServerWithNoPasswordAsksForIt() {
        assertTrue(ServerSignIn.needsPassword(server("")))
    }

    @Test
    fun aServerWithAPasswordSignsIn() {
        assertFalse(ServerSignIn.needsPassword(server("fake-password-123")))
        assertFalse(ServerSignIn.needsPassword(server(" ")))
    }
}
