package com.gesaracino.cithara.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Protects that what the car is told (Android Auto messages) is said through the notice catalogue:
 * - no `Toast` in the service packages (a toast is not drawn by the car and is not a car message);
 * - a `SessionError` is constructed only in `SessionNotices.kt` and in the two command results of
 *   `BaseSessionCallback` (the failed rating and the unknown custom command). `repository/ResponseClassifier.java`
 *   is left out by name: it classifies a server answer into a result, which is not a notice shown to the driver.
 */
class CarNoticeSourceAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    private fun sources(dir: String): List<File> =
        File(root, dir).walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList()

    /** The code lines of [file], without comments, with their 1-based numbers. */
    private fun code(file: File): List<Pair<Int, String>> =
        file.readLines().withIndex()
            .map { (i, line) -> (i + 1) to line.trim() }
            .filter { (_, line) -> !(line.startsWith("//") || line.startsWith("*") || line.startsWith("/*")) }

    @Test
    fun noToastInTheServicePackages() {
        val files = sources("src/main/java/com/gesaracino/cithara/service") + sources("src/full/java/com/gesaracino/cithara/service")
        assertTrue("the service sources are found", files.size > 5)
        val toasts = files.flatMap { f -> code(f).filter { Regex("""\bToast\b""").containsMatchIn(it.second) }.map { "${f.name}:${it.first}" } }
        assertEquals("Toast in the service packages: $toasts", 0, toasts.size)
    }

    @Test
    fun sessionErrorsAreConstructedOnlyInTheCatalogueAndTwoCommandResults() {
        val all = listOf("src/main/java", "src/full/java", "src/libre/java").flatMap(::sources)
            .filter { it.name != "ResponseClassifier.java" } // classifies server answers; not a driver notice
        val constructions = all.flatMap { f ->
            code(f).filter { Regex("""\bSessionError\(""").containsMatchIn(it.second) }.map { Triple(f.name, it.first, it.second) }
        }
        val outsideTheCatalogue = constructions.filter { it.first != "SessionNotices.kt" }
        assertEquals(
            "SessionError( built outside SessionNotices: ${outsideTheCatalogue.map { "${it.first}:${it.second}" }}",
            listOf("BaseSessionCallback.kt", "BaseSessionCallback.kt"), outsideTheCatalogue.map { it.first }
        )
        assertTrue("the failed rating result", outsideTheCatalogue.any { it.third.contains("session_error_generic") })
        assertTrue("the unknown custom command result", outsideTheCatalogue.any { it.third.contains("customCommand.customAction") })
        assertTrue("the catalogue builds notices", constructions.any { it.first == "SessionNotices.kt" })
    }
}
