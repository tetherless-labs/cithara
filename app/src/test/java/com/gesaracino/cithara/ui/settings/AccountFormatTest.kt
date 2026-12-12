package com.gesaracino.cithara.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class AccountFormatTest {
    private val join = { name: String, host: String -> "$name · $host" }

    @Test
    fun theInitialIsTheFirstLetterInUpperCase() {
        assertEquals("T", AccountFormat.initial("test"))
        assertEquals("A", AccountFormat.initial("  anna"))
        assertEquals("É", AccountFormat.initial("élodie"))
    }

    @Test
    fun theInitialKeepsAWholeCharacterOutsideTheBasicPlane() {
        assertEquals("🎵", AccountFormat.initial("🎵 music"))
    }

    @Test
    fun theInitialOfNoNameIsAQuestionMark() {
        assertEquals("?", AccountFormat.initial(null))
        assertEquals("?", AccountFormat.initial("   "))
    }

    @Test
    fun theHostAndPortAreWhatIsLeftOfAnAddress() {
        assertEquals("10.0.2.2:4533", AccountFormat.hostPort("http://10.0.2.2:4533"))
        assertEquals("music.example.com", AccountFormat.hostPort("https://music.example.com/"))
        assertEquals("music.example.com:8443", AccountFormat.hostPort("https://music.example.com:8443/navidrome/rest?x=1"))
        assertEquals("host", AccountFormat.hostPort("https://user:secret@host/path"))
        assertEquals("host:4533", AccountFormat.hostPort("host:4533"))
        assertEquals("[::1]:4533", AccountFormat.hostPort("http://[::1]:4533/"))
        assertEquals("", AccountFormat.hostPort(null))
        assertEquals("", AccountFormat.hostPort(""))
    }

    @Test
    fun theServerLineJoinsTheNameAndTheHost() {
        assertEquals("LocalA · 10.0.2.2:4533", AccountFormat.serverLine("LocalA", "http://10.0.2.2:4533", join))
        assertEquals("10.0.2.2:4533", AccountFormat.serverLine(null, "http://10.0.2.2:4533", join))
        assertEquals("10.0.2.2:4533", AccountFormat.serverLine("  ", "http://10.0.2.2:4533", join))
        assertEquals("LocalA", AccountFormat.serverLine("LocalA", null, join))
        assertEquals("", AccountFormat.serverLine(null, null, join))
    }

    @Test
    fun aNameThatIsTheAddressIsShownOnce() {
        assertEquals("10.0.2.2:4533", AccountFormat.serverLine("10.0.2.2:4533", "http://10.0.2.2:4533", join))
        assertEquals("10.0.2.2:4533", AccountFormat.serverLine("http://10.0.2.2:4533/", "http://10.0.2.2:4533", join))
        assertEquals("Music.Example.com", AccountFormat.serverLine("music.example.com", "https://Music.Example.com/", join))
    }
}
