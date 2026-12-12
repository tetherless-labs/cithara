package com.gesaracino.cithara.diagnostics

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** What the exported file says about where it comes from. */
data class ServerLogHeader(
    val exportedAt: Long,
    val zone: TimeZone,
    /** "Cithara 4.32.1-dev (53), cithara debug build". */
    val app: String,
    /** "Samsung SM-A546B, Android 16 (API 36)". */
    val device: String,
    /** The names of the servers, by id, as the server list shows them. */
    val serverNames: Map<String, String>,
)

/**
 * The text of an exported server log: a header, then one line per entry, oldest first. Pure. It is
 * in English whatever the app's language, as a log meant to be shared for troubleshooting. Nothing
 * in it comes from an address or a password: entries hold only what [ServerErrors] keeps.
 */
object ServerLogReport {
    // java.text, not java.time: the app runs from Android 7 (API 24) without desugaring.
    private fun formatter(pattern: String, zone: TimeZone) = SimpleDateFormat(pattern, Locale.ROOT).apply { timeZone = zone }

    /** "cithara_server_log_2026-11-24_1452.txt", in the phone's time. */
    @JvmStatic
    fun fileName(at: Long, zone: TimeZone): String = "cithara_server_log_${formatter("yyyy-MM-dd_HHmm", zone).format(Date(at))}.txt"

    // The grouping flag needs a locale with grouping data: on Android 7 (API 24) Locale.ROOT has
    // none and "%,d" under it throws ArithmeticException (FU-80). Locale.US, as the report is English.
    @JvmStatic
    fun render(header: ServerLogHeader, entries: List<ServerLogEntry>): String {
        val zone = header.zone
        val timeFormat = formatter("yyyy-MM-dd HH:mm:ss", zone)
        val minuteFormat = formatter("yyyy-MM-dd HH:mm", zone)
        val clockFormat = formatter("HH:mm:ss", zone)
        fun time(at: Long) = timeFormat.format(Date(at))
        fun minute(at: Long) = minuteFormat.format(Date(at))
        fun server(id: String?) = id?.let { header.serverNames[it] ?: "(removed server)" } ?: "-"

        val sorted = entries.sortedBy { it.firstAt }
        val servers = sorted.map { it.serverId }.distinct().map(::server)
        val out = StringBuilder()
        out.append("Cithara server log\n")
        out.append("Exported:  ${minute(header.exportedAt)} (${zone.id})\n")
        out.append("App:       ${header.app}\n")
        out.append("Device:    ${header.device}\n")
        out.append("Servers:   ${if (servers.isEmpty()) "-" else servers.joinToString(", ")}\n")
        out.append("Kept:      the last 7 days, at most ${String.format(Locale.US, "%,d", ServerLogStore.MAX_ENTRIES)} entries; the same error within a minute is one entry\n")
        if (sorted.isEmpty()) {
            out.append("Entries:   none\n")
            return out.toString()
        }
        out.append("Entries:   ${sorted.size}, from ${minute(sorted.first().firstAt)} to ${minute(sorted.maxOf { it.lastAt })}\n\n")

        val rows = sorted.map { e ->
            val repeats = if (e.count > 1) "  x${e.count} until ${clockFormat.format(Date(e.lastAt))}" else ""
            listOf(time(e.firstAt), server(e.serverId), e.address, e.request, e.result + repeats, took(e.tookMs))
        }
        val titles = listOf("Time", "Server", "Address", "Request", "Result", "Took")
        val widths = titles.indices.map { col -> maxOf(titles[col].length, rows.maxOf { it[col].length }) }
        fun line(cells: List<String>) = cells.mapIndexed { col, cell ->
            when (col) {
                cells.lastIndex -> cell.padStart(widths[col])
                else -> cell.padEnd(widths[col])
            }
        }.joinToString("  ").trimEnd()
        out.append(line(titles)).append('\n')
        rows.forEach { out.append(line(it)).append('\n') }
        return out.toString()
    }

    /** "120 ms" below a second, "20.0 s" from a second. */
    @JvmStatic
    fun took(ms: Long): String = if (ms < 1000) "$ms ms" else String.format(Locale.ROOT, "%.1f s", ms / 1000.0)

    /** One line of the device log: "getAlbum · remote · Subsonic error 70: Album not found · 85 ms". */
    @JvmStatic
    fun deviceLogLine(event: ServerEvent): String = "${event.request} · ${event.address} · ${event.result} · ${took(event.tookMs)}"
}
