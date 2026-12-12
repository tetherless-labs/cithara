package com.gesaracino.cithara.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Rules that must not regress (BAT-02): no cover request without a widget, one place that draws a
 * widget in full, and a per-second tick that only sends the times.
 */
class WidgetUpdateAuditTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val base = File(root, "src/main/java/com/gesaracino/cithara")
    private val manager = File(base, "widget/WidgetUpdateManager.java").readText()

    private fun sources(): List<File> =
        listOf("src/main/java", "src/full/java", "src/libre/java", "src/play/java")
            .map { File(root, it) }
            .filter { it.isDirectory }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && (it.extension == "java" || it.extension == "kt") }.toList() }

    private fun count(text: String, needle: String): Int = Regex(Regex.escape(needle)).findAll(text).count()

    @Test
    fun theCoverIsRequestedOnceAndOnlyAfterTheEmptyIdsReturn() {
        val inWidget = File(base, "widget").walkTopDown().filter { it.isFile }.sumOf { count(it.readText(), "loadAlbumArtBitmap(") }
        assertEquals("loadAlbumArtBitmap( in widget/", 1, inWidget)

        val empty = manager.indexOf("if (ids.length == 0) return;")
        assertTrue("the empty ids return is missing", empty >= 0)
        assertTrue("the update reads the ids first", manager.indexOf("getAppWidgetIds(") in 0 until empty)
        assertTrue("the cover is requested before the empty ids return", manager.indexOf("coverLoader.load(") > empty)
        assertTrue("the Glide call is before the empty ids return", manager.indexOf("loadAlbumArtBitmap(") > empty)
    }

    @Test
    fun aWidgetIsDrawnInFullOnlyInTheOnePushMethod() {
        val hits = sources().associateWith { count(it.readText(), "updateAppWidget(") }.filterValues { it > 0 }
            .mapKeys { (file, _) -> file.name }
        assertEquals(mapOf("WidgetUpdateManager.java" to 1), hits)

        val start = manager.indexOf("static void pushFull(")
        val end = manager.indexOf("\n    }\n", start)
        assertTrue("pushFull is missing", start >= 0 && end > start)
        assertTrue("updateAppWidget( is outside pushFull", manager.indexOf("updateAppWidget(") in start until end)
    }

    @Test
    fun theTickRunnableSendsOnlyTheTick() {
        val service = File(base, "service/BaseMediaService.kt").readText()
        val start = service.indexOf("private val widgetTickRunnable = object : Runnable {")
        assertTrue("the tick runnable is missing", start >= 0)
        val end = service.indexOf("\n    }\n", start)
        val body = service.substring(start, end)

        assertTrue(body.contains("WidgetUpdateManager.tick("))
        assertFalse("the tick must not build a full update", body.contains("updateWidget("))
        assertFalse("the tick must not build a full update", body.contains("updateFromState("))
    }
}
