package com.gesaracino.cithara.widget

import com.gesaracino.cithara.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.pow

/** The widget shows shuffle and repeat as on with a filled pill, and the icon on it keeps at least 3:1 in light and dark. */
class WidgetToggleStyleTest {
    private val res: File = listOf("src/main/res", "app/src/main/res").map { File(it) }.first { it.isDirectory }

    private fun colorsOf(folder: String): Map<String, Int> =
        Regex("""<color name="(\w+)">#([0-9A-Fa-f]{6,8})</color>""")
            .findAll(File(res, "$folder/colors_widget.xml").readText())
            .associate { it.groupValues[1] to it.groupValues[2].takeLast(6).toInt(16) }

    private fun luminance(rgb: Int): Double {
        fun channel(shift: Int): Double {
            val c = ((rgb shr shift) and 0xFF) / 255.0
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    private fun contrast(a: Int, b: Int): Double {
        val (hi, lo) = listOf(luminance(a), luminance(b)).sortedDescending()
        return (hi + 0.05) / (lo + 0.05)
    }

    @Test
    fun onHasAPillBehindTheIconAndOffHasNone() {
        val on = WidgetToggleStyle.look(true)
        val off = WidgetToggleStyle.look(false)

        assertEquals(R.drawable.widget_toggle_on, on.background)
        assertEquals(0, off.background)
        assertNotEquals(on.icon, off.icon)
    }

    @Test
    fun theIconOnThePillKeepsThreeToOneInLightAndDark() {
        for (folder in listOf("values", "values-night")) {
            val colors = colorsOf(folder)
            val ratio = contrast(colors.getValue("widget_toggle_on_icon"), colors.getValue("widget_toggle_on_bg"))
            assertTrue("$folder: icon on pill is $ratio:1", ratio >= 3.0)
        }
    }

    @Test
    fun thePillStandsOutFromTheWidgetCardItselfInDarkMode() {
        val colors = colorsOf("values-night")
        val card = colors.getValue("widget_bg")
        assertTrue(contrast(colors.getValue("widget_toggle_on_bg"), card) >= 3.0)
    }

    @Test
    fun thePillStandsOutFromTheWidgetCardItselfInLightMode() {
        val colors = colorsOf("values")
        assertTrue(contrast(colors.getValue("widget_toggle_on_bg"), colors.getValue("widget_bg")) >= 3.0)
    }

    @Test
    fun theOffIconStillReadsOnTheCard() {
        for (folder in listOf("values", "values-night")) {
            val colors = colorsOf(folder)
            assertTrue(contrast(colors.getValue("widget_icon_tint"), colors.getValue("widget_bg")) >= 3.0)
        }
    }

    @Test
    fun theEmptyWidgetShowsTheLyreAndNotTheOldRecord() {
        val factory = File(res, "../java/com/gesaracino/cithara/widget/WidgetViewsFactory.java").readText()
        assertTrue(factory.contains("R.drawable.ic_toolbar_tempo"))
        assertTrue(!factory.contains("ic_splash_logo"))
    }
}
