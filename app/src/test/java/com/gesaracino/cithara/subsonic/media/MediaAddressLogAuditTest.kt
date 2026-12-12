package com.gesaracino.cithara.subsonic.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * MEDIA-001b (F-31): a source audit behind `MediaAddressDeviceLogTest` (which runs the code). A
 * stream or cover address carries the credentials of the request, and the streaming cache's key is
 * the whole stream address (FU-38): no `Log` call names one, directly or through a cache key, a
 * `DataSpec`, or an exception's text where the exception can carry it. The UPnP classes log the
 * address of a renderer on the local network, which is not a Subsonic address.
 */
class MediaAddressLogAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    private val sources: List<File> = listOf("main", "full", "libre", "play")
        .map { File(root, "src/$it/java") }
        .filter { it.isDirectory }
        .flatMap { dir -> dir.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList() }

    /** A name that holds an address, a cache key or a request, written into a log message. */
    private val addressNames = listOf("uri", "url", "urlString", "mediaUri", "artworkUri", "cacheKey", "dataSpec")
    private val interpolation = Regex("""(\$\{?|\+\s*)(${addressNames.joinToString("|")})\b""")

    /** Log calls (also the lines that continue one) of every main and flavour source. */
    private fun logLines(file: File): List<Pair<Int, String>> {
        val lines = file.readLines()
        val result = mutableListOf<Pair<Int, String>>()
        var open = 0
        for ((index, line) in lines.withIndex()) {
            val starts = Regex("""\b(android\.util\.)?Log\.[a-z]\(""").containsMatchIn(line) || line.contains("printStackTrace")
            if (starts || open > 0) {
                result += (index + 1) to line
                open += line.count { it == '(' } - line.count { it == ')' }
                if (open < 0) open = 0
            }
        }
        return result
    }

    @Test
    fun noLogCallNamesAnAddressOrACacheKey() {
        assertTrue("Harness check: the sources must be found", sources.size > 200)
        val allowed = setOf("UpnpControlPoint.kt", "UpnpDevice.kt")
        val hits = sources
            .filter { it.name !in allowed }
            .flatMap { file -> logLines(file).filter { (_, line) -> interpolation.containsMatchIn(line) }.map { (number, _) -> "${file.name}:$number" } }
        assertEquals("a Log call writes an address, a cache key or a request: $hits", emptyList<String>(), hits)
    }

    @Test
    fun theAppsGlideDoesNotLogAFailedLoad() {
        val module = File(root, "src/main/java/com/gesaracino/cithara/glide/CustomGlideModule.java").readText()
        assertTrue("Glide logs a failed load at WARN with the cover address: the module sets the level to ERROR", module.contains("builder.setLogLevel(Log.ERROR);"))
    }
}
