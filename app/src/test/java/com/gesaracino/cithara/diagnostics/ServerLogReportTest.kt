package com.gesaracino.cithara.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone

/** The exported file: a header that says where it comes from, then one aligned line per entry. */
class ServerLogReportTest {
    private val zone: ZoneId = ZoneId.of("Europe/Rome")

    private fun at(text: String): Long = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    private val header = ServerLogHeader(
        exportedAt = at("2026-11-24T14:52:10"),
        zone = TimeZone.getTimeZone(zone),
        app = "Cithara 4.32.1-dev (53), cithara debug build",
        device = "Samsung SM-A546B, Android 16 (API 36)",
        serverNames = mapOf("s1" to "Home"),
    )

    @Test
    fun theFileSaysWhereItComesFromAndListsTheEntriesOldestFirst() {
        val entries = listOf(
            ServerLogEntry(at("2026-11-24T13:29:59"), at("2026-11-24T13:31:40"), "s1", "remote", "getCoverArt", "No answer: connection timed out", 20_000, 38),
            ServerLogEntry(at("2026-11-23T22:15:31"), at("2026-11-23T22:15:31"), "s1", "remote", "getPlaylists", "HTTP 502 Bad Gateway", 120, 1),
            ServerLogEntry(at("2026-11-24T11:02:13"), at("2026-11-24T11:02:13"), "gone", "local", "getAlbum", "Subsonic error 70: Album not found", 85, 1),
        )
        val text = ServerLogReport.render(header, entries)
        val lines = text.lines()

        assertEquals("Cithara server log", lines[0])
        assertEquals("Exported:  2026-11-24 14:52 (Europe/Rome)", lines[1])
        assertEquals("App:       Cithara 4.32.1-dev (53), cithara debug build", lines[2])
        assertEquals("Device:    Samsung SM-A546B, Android 16 (API 36)", lines[3])
        assertEquals("Servers:   Home, (removed server)", lines[4])
        assertEquals("Kept:      the last 7 days, at most 1,000 entries; the same error within a minute is one entry", lines[5])
        assertEquals("Entries:   3, from 2026-11-23 22:15 to 2026-11-24 13:31", lines[6])
        assertEquals("", lines[7])
        assertTrue(lines[8].startsWith("Time"))
        assertTrue(lines[9].startsWith("2026-11-23 22:15:31  Home"))
        assertTrue(lines[9].contains("getPlaylists") && lines[9].endsWith("120 ms"))
        assertTrue(lines[10].contains("(removed server)") && lines[10].contains("Subsonic error 70: Album not found"))
        assertTrue(lines[11].contains("No answer: connection timed out  x38 until 13:31:40") && lines[11].endsWith("20.0 s"))
        // The columns line up: every row is as long as the title row or the longest row.
        assertEquals(lines[8].indexOf("Request"), lines[9].indexOf("getPlaylists"))
    }

    @Test
    fun anEmptyLogSaysSo() {
        val text = ServerLogReport.render(header, emptyList())
        assertTrue(text.contains("Servers:   -"))
        assertTrue(text.trimEnd().endsWith("Entries:   none"))
    }

    @Test
    fun theFileNameAndTimesUseThePhonesClock() {
        assertEquals("cithara_server_log_2026-11-24_1452.txt", ServerLogReport.fileName(header.exportedAt, TimeZone.getTimeZone(zone)))
        assertEquals("120 ms", ServerLogReport.took(120))
        assertEquals("20.0 s", ServerLogReport.took(20_003))
        assertEquals(
            "getAlbum · local · HTTP 404 Not Found · 41 ms",
            ServerLogReport.deviceLogLine(ServerEvent(0, "s1", "local", "getAlbum", "HTTP 404 Not Found", 41)),
        )
    }
}
