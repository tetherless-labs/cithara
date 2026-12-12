package com.gesaracino.cithara.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The exported log never names a server by its address, the default name of a server left unnamed. */
class ServerLogNamesTest {
    @Test
    fun aRealNameIsKept() {
        assertTrue(ServerLogNames.isSafe("Home", listOf("http://192.0.2.54:4533", null)))
        assertTrue(ServerLogNames.isSafe("Mr. Music", listOf("https://music.example.org")))
    }

    @Test
    fun aNameThatIsOrHoldsTheAddressIsNot() {
        val addresses = listOf("https://music.example.org:443/navidrome", "http://192.0.2.54:4533")
        assertFalse(ServerLogNames.isSafe("10.0.2.2:4533", listOf("http://10.0.2.2:4533")))
        assertFalse(ServerLogNames.isSafe("music.example.org", addresses))
        assertFalse(ServerLogNames.isSafe("My MUSIC.example.org server", addresses))
        assertFalse(ServerLogNames.isSafe("https://anything", addresses))
        assertFalse(ServerLogNames.isSafe("NAS at 192.168.1.20", addresses))
        assertFalse(ServerLogNames.isSafe("home.lan:4533", addresses))
        assertFalse(ServerLogNames.isSafe("[fe80::1]:4533", addresses))
        assertFalse(ServerLogNames.isSafe("", addresses))
    }

    @Test
    fun unsafeNamesAreNumberedInTheOrderOfTheServerList() {
        val labels = ServerLogNames.labels(listOf(
            NamedServer("a", "10.0.2.2:4533", listOf("http://10.0.2.2:4533")),
            NamedServer("b", "Home", listOf("http://192.0.2.54:4533")),
            NamedServer("c", null, listOf("https://music.example.org")),
        ))
        assertEquals(mapOf("a" to "Server 1", "b" to "Home", "c" to "Server 2"), labels)
    }
}
