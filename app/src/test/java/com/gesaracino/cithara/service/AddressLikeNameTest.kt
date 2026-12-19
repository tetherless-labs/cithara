package com.gesaracino.cithara.service

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/** The car does not show a server name that is or contains a network address; this covers which server display names are, or contain, a recognizable network address (pure text rules). */
@RunWith(Parameterized::class)
class AddressLikeNameTest(private val name: String, private val addressLike: Boolean) {

    companion object {
        private val POSITIVE = listOf(
            // IPv4, with and without a port
            "192.0.2.10", "192.0.2.10:4533", "198.51.100.7", "300.1.1.1", "0.0.0.0:1",
            // IPv6 forms
            "::1", "::", "fe80::1", "2001:db8::1", "2001:db8:0:0:0:0:0:1", "::ffff:192.0.2.1", "fe80::1%wlan0", "FE80::A%eth0",
            "[2001:db8::1]", "[2001:db8::1]:4533", "[::1]:80", "[fe80::1%wlan0]:4533",
            // host names with a domain suffix, any case
            "music.example.com", "Music.Example.COM", "nas.local", "nas.lan", "server.home", "a.b.c.example.org",
            "xn--bcher-kva.example", "example.xn--p1ai", "музыка.рф",
            // host with a port
            "music.example.com:4533", "nas:4533", "NAS:8080", "localhost:4533", "my-server_1:443",
            // URLs
            "http://nas", "https://music.example.com", "https://music.example.invalid:4533/rest/",
            "http://192.0.2.10:4533/rest?u=a&p=b", "ftp://files.example.com/x", "https://user:secret@music.example.invalid/rest",
            "https://[2001:db8::1]:4533/app", "Https://MUSIC.example.com",
            // without scheme: host with path, credentials
            "music.example.com/rest", "nas:4533/music", "user:pw@nas.local", "user:pw@nas:4533", "me@example.com",
            // contains an address
            "Music (nas.local)", "Home music at 192.0.2.10", "My music: nas:4533", "\"music.example.com\"", "<192.0.2.10>",
            "music.example.com.", "music.example.com..", "  music.example.com  ", "Music, nas.local, home",
            "Home music nas.local", "Home\tmusic\nnas.local",
            // boundary: long names
            "x".repeat(5000) + " nas.local", "word ".repeat(2000) + "192.0.2.10",
            "a".repeat(300) + ".com",
        )

        private val NEGATIVE = listOf(
            "Home music", "NAS", "music", "Music v1.2", "1.2.3", "1.2", "Mr. Smith's music", "Living room", "v1.2.3.4",
            "音楽", "Музыка", "🎵 Music 🎶", "Mama's music.", "Music...", "3.14", "12:30", "Room 12:30", "Track 1: Intro",
            "Kopia: Home music", "Copy of Home music", "Copy of Copy of Home music", "Home music (v2)", "AC/DC", "a/b",
            "Rock & Roll.", "e.g.", "i.e. music", "nas:", ":4533", "nas:0", "nas:65536", "nas:123456", "-.com", "a..com",
            "music.com-", "music.c", "music.123", "music.mp3", "Vol.2", "1.2.3.4.5", "1.2.3.", "a:b", "12:30:45",
            "1:2:3:4:5:6:7:8:9", "1::2::3", "fe80::1%", "[2001:db8::1", "http://", "Home", "@", "()", "-", "_",
            "word ".repeat(2000) + "music",
        )

        @JvmStatic
        @Parameterized.Parameters(name = "{index}: address-like={1}")
        fun cases(): List<Array<Any>> =
            POSITIVE.map { arrayOf<Any>(it, true) } + NEGATIVE.map { arrayOf<Any>(it, false) }
    }

    @Test
    fun theNameIsOrIsNotAddressLike() {
        assertEquals("'${name.take(80)}'", addressLike, AddressLikeName.isOrContainsAddress(name))
    }
}
