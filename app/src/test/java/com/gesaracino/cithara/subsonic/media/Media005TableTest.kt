package com.gesaracino.cithara.subsonic.media

import com.gesaracino.cithara.testutil.subsonic.Fixture
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.gesaracino.cithara.testutil.subsonic.RecordingSwitch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * MEDIA-005: turns every `stream/measure-*.json` fixture (written by `MEDIA005StreamMeasurement` on the live servers)
 * into the Markdown table that MEDIA-006 and MEDIA-007 read, and checks that every one of them loads.
 *
 * Run it again after any measurement run, with the variant fixtures added or not:
 *
 * ```
 * ./gradlew testFullDebugUnitTest --tests '*Media005TableTest*'
 * ```
 *
 * The table is written to `app/build/media005/table.md` (and the first rows are printed). One row per fixture, so one
 * per server, variant, source, format, bitrate and mode; the columns are the answer's status, `Content-Type`,
 * `Content-Length`, `Transfer-Encoding`, `Accept-Ranges`, `Content-Range`, any duration header, the container of the
 * first bytes, the bytes received and the verdict the measurement wrote into `metadata.expected`
 * (`measured, not asserted | request header: ... | cap hit: ... | verdict: ...`). The fixtures are read from the source
 * tree, so the table is current without a copy of the resources.
 */
class Media005TableTest {

    private class Row(
        val order: List<Comparable<*>>,
        val cells: List<String>,
    )

    @Test
    fun everyMeasurementFixtureLoadsAndTheTableIsWritten() {
        val root = RecordingSwitch.defaultOutputRoot()
        val files = root.listFiles { f -> f.isDirectory && !f.name.startsWith("loader-test") && !f.name.startsWith("spec-") }.orEmpty()
            .sortedBy { it.name }
            .flatMap { server -> File(server, "stream").listFiles { f -> f.name.startsWith("measure-") && f.name.endsWith(".json") }.orEmpty().sortedBy { it.name } }

        val rows = ArrayList<Row>()
        for (file in files) {
            val origin = "${FixtureLoader.ROOT}/${file.parentFile.parentFile.name}/stream/${file.name}"
            val fixture = FixtureLoader.parse(file.readText(), origin)
            assertEquals("$origin is filed under another name than its metadata", "${fixture.id}.json", origin.removePrefix("${FixtureLoader.ROOT}/"))
            rows += rowOf(fixture, origin)
        }

        val table = buildString {
            appendLine("| Server | Variant | Source | Format | kbps | Mode | HTTP | Content-Type | Content-Length | Transfer-Encoding | Accept-Ranges | Content-Range | Duration header | Container | Bytes | Verdict |")
            appendLine("|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|")
            rows.sortedWith { a, b -> compareOrders(a.order, b.order) }.forEach { appendLine("| ${it.cells.joinToString(" | ")} |") }
        }
        val out = File(System.getProperty("user.dir"), "build/media005").apply { mkdirs() }
        File(out, "table.md").writeText(table)
        println("MEDIA-005 table: ${rows.size} fixtures from ${files.map { it.parentFile.parentFile.name }.distinct().size} servers written to build/media005/table.md")
        // After a measurement run there are rows; a tree with no measurement fixtures yet is a failure the caller should see.
        assertTrue("no stream/measure-*.json fixture under ${root.path}: run MEDIA005StreamMeasurement first", rows.isNotEmpty())
    }

    private fun rowOf(fixture: Fixture, origin: String): Row {
        val parts = fixture.metadata.scenario.removePrefix("measure-").split('-')
        // measure-<variant>-<source>-<format>-<bitrate>[-repeat|-range|-offset]
        require(parts.size in 4..5) { "$origin: the scenario name is not measure-<variant>-<source>-<format>-<bitrate>[-mode]" }
        val (variant, source, format, bitrate) = parts
        val mode = parts.getOrNull(4)?.let { if (it == "repeat") "plain-repeat" else it } ?: "plain"
        val expected = fixture.metadata.expected
        val fields = expected.split(" | ").mapNotNull { part -> part.indexOf(": ").takeIf { it > 0 }?.let { part.substring(0, it) to part.substring(it + 2) } }.toMap()
        require(expected.startsWith("measured, not asserted") && "verdict" in fields) { "$origin: metadata.expected is not in the form written by the measurement" }
        val headers = fixture.response.headers
        fun header(name: String) = headers.filter { it.first.equals(name, ignoreCase = true) }.joinToString(", ") { it.second }
        val duration = headers.filter { it.first.contains("duration", ignoreCase = true) }.joinToString("; ") { "${it.first}: ${it.second}" }
        val binary = fixture.response.binary
        // A 206 answer starts inside the file: its first bytes name no container.
        val container = if (fixture.response.status == 206) "slice" else binary?.let { containerOf(it.firstBytes.toByteArray()) } ?: "empty"
        val bytes = (binary?.length ?: 0L).toString() + if (fields["cap hit"] == "yes") " (cap hit)" else ""
        val server = fixture.metadata.server
        val range = fields["request header"]?.takeIf { it != "none" }?.let { " ($it)" }.orEmpty()
        val cells = listOf(
            "$server ${fixture.metadata.serverVersion}", variant, source, format, bitrate, "$mode$range", fixture.response.status.toString(),
            header("Content-Type"), header("Content-Length").ifEmpty { "-" }, header("Transfer-Encoding").ifEmpty { "-" },
            header("Accept-Ranges").ifEmpty { "-" }, header("Content-Range").ifEmpty { "-" }, duration.ifEmpty { "-" }, container, bytes,
            fields.getValue("verdict"),
        ).map { it.replace("|", "/") }
        val order = listOf<Comparable<*>>(
            SERVERS.indexOf(server).let { if (it < 0) SERVERS.size else it }, server, VARIANTS.indexOf(variant).let { if (it < 0) VARIANTS.size else it },
            SOURCES.indexOf(source).let { if (it < 0) SOURCES.size else it }, FORMATS.indexOf(format).let { if (it < 0) FORMATS.size else it },
            bitrate.toIntOrNull() ?: 0, MODES.indexOf(mode).let { if (it < 0) MODES.size else it },
        )
        return Row(order, cells)
    }

    @Suppress("UNCHECKED_CAST")
    private fun compareOrders(a: List<Comparable<*>>, b: List<Comparable<*>>): Int {
        for (i in a.indices) {
            val c = (a[i] as Comparable<Any>).compareTo(b[i] as Any)
            if (c != 0) return c
        }
        return 0
    }

    private companion object {
        val SERVERS = listOf("navidrome", "gonic", "lms", "ampache", "nextcloud-music")
        val VARIANTS = listOf("default", "transcode", "ffmpeg")
        val SOURCES = listOf("flac", "mp3")
        val FORMATS = listOf("none", "raw", "mp3", "opus", "aac", "flac")
        val MODES = listOf("plain", "plain-repeat", "range", "offset")

        /** The container of the first bytes of an answer (the 40 bytes a fixture keeps are enough). */
        fun containerOf(b: ByteArray): String {
            fun at(i: Int) = if (i < b.size) b[i].toInt() and 0xff else -1
            fun text(from: Int, s: String) = s.indices.all { at(from + it) == s[it].code }
            return when {
                b.isEmpty() -> "empty"
                text(0, "fLaC") -> "flac"
                text(0, "OggS") -> if (String(b, 0, minOf(b.size, 200), Charsets.ISO_8859_1).contains("OpusHead")) "ogg-opus" else "ogg-vorbis"
                text(0, "ID3") -> "mp3"
                at(0) == 0xff && (at(1) and 0xf0) == 0xf0 -> if ((at(1) and 0x06) == 0) "aac-adts" else "mp3"
                text(0, "RIFF") && text(8, "WAVE") -> "wav"
                text(4, "ftyp") -> "mp4"
                at(0) == 0x30 && at(1) == 0x26 && at(2) == 0xb2 -> "wma"
                text(0, "<!DOCTYPE") || text(0, "<html") -> "html"
                at(0) == '<'.code -> "xml"
                at(0) == '{'.code -> "json"
                else -> "unknown"
            }
        }
    }
}
