package com.gesaracino.cithara.diagnostics

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * FU-80: on Android 7 (API 24) a format with the grouping flag ("%,d") under Locale.ROOT throws
 * ArithmeticException (the locale has no grouping data), which the JVM does not reproduce. So the
 * sources are checked: no String.format(Locale.ROOT, ...) with a "," flag, and no grouping number
 * format built on Locale.ROOT.
 */
class GroupingFlagAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    private fun sources(): List<File> = listOf("main", "full", "libre")
        .map { File(root, "src/$it") }
        .filter { it.isDirectory }
        .flatMap { dir -> dir.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList() }

    // String.format(Locale.ROOT, "...%,d...") or ...formatted/format with a flags group holding a comma.
    private val rootWithGrouping = Regex("""Locale\.ROOT\s*,\s*"(?:[^"\\]|\\.)*%[-#+ 0(]*,""")
    private val groupingOnRoot = Regex("""(NumberFormat|DecimalFormat)[^;\n]*Locale\.ROOT""")

    @Test
    fun noFormatUsesTheGroupingFlagUnderLocaleRoot() {
        val files = sources()
        assertTrue("sources found", files.size > 100)
        val bad = files.filter { f -> f.readText().let { rootWithGrouping.containsMatchIn(it) || groupingOnRoot.containsMatchIn(it) } }
        assertTrue("grouping under Locale.ROOT in: ${bad.map { it.name }}", bad.isEmpty())
    }

    @Test
    fun theAuditSeesTheOldCode() {
        assertTrue(rootWithGrouping.containsMatchIn("""String.format(Locale.ROOT, "%,d", n)"""))
        assertTrue(rootWithGrouping.containsMatchIn("""String.format(Locale.ROOT, "%-,10d", n)"""))
        assertTrue(!rootWithGrouping.containsMatchIn("""String.format(Locale.ROOT, "%.1f s", x)"""))
        assertTrue(!rootWithGrouping.containsMatchIn("""String.format(Locale.US, "%,d", n)"""))
    }
}
