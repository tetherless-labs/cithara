package com.gesaracino.cithara.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Long titles end with an ellipsis; nothing scrolls sideways on its own. A marquee hides the start
 * of the text while it moves, shifts the rows all the time and ignores reduced motion.
 */
class NoMarqueeTest {
    private val moduleDir = File(System.getProperty("user.dir"))
    private val resDir = File(moduleDir, "src/main/res")

    private fun files(dir: File, extensions: Set<String>): List<File> =
        dir.walkTopDown().filter { it.isFile && it.extension in extensions }.toList()

    @Test
    fun noLayoutOrResourceUsesAMarquee() {
        val xmlFiles = files(resDir, setOf("xml"))
        assertTrue("res directory not found at $resDir", xmlFiles.isNotEmpty())

        val offenders = xmlFiles.filter { file ->
            val text = file.readText()
            MARQUEE_ELLIPSIZE.containsMatchIn(text) || "marqueeRepeatLimit" in text
        }.map { it.relativeTo(moduleDir).path }

        assertTrue("Marquee in: $offenders", offenders.isEmpty())
    }

    @Test
    fun layoutsAreFoundInEveryLayoutDirectory() {
        val layouts = resDir.listFiles { f -> f.isDirectory && f.name.startsWith("layout") }.orEmpty()
        assertTrue("expected layout directories under $resDir", layouts.isNotEmpty())
        assertTrue(layouts.any { dir -> files(dir, setOf("xml")).any { it.name.startsWith("widget_layout") } })
    }

    @Test
    fun noCodeStartsAMarquee() {
        val sources = files(File(moduleDir, "src"), setOf("java", "kt"))
            .filter { !it.path.contains("/src/test") && !it.path.contains("/src/androidTest") }
        val offenders = sources.filter { file ->
            val text = file.readText()
            "TruncateAt.MARQUEE" in text || "setMarqueeRepeatLimit" in text
        }.map { it.relativeTo(moduleDir).path }

        assertTrue("Marquee in code: $offenders", offenders.isEmpty())
    }

    private companion object {
        val MARQUEE_ELLIPSIZE = Regex("""ellipsize\s*=\s*"marquee"""")
    }
}
