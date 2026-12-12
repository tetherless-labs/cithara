package com.gesaracino.cithara.ui.adapter

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.pow

/**
 * The Discovery text sits on the cover art, so the scrim behind it must keep the small album line
 * at WCAG AA contrast (4.5:1) even on a white cover.
 */
class DiscoverScrimTest {
    private val res = File(System.getProperty("user.dir"), "src/main/res")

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

    private fun color(name: String): Int =
        Regex("""<color name="$name">#([0-9A-Fa-f]{6})</color>""")
            .find(File(res, "values/colors.xml").readText())!!.groupValues[1].toInt(16)

    private fun scrimAlpha(attr: String): Int {
        val xml = File(res, "drawable/gradient_discover_background_image.xml").readText()
        val argb = Regex("""android:$attr="#([0-9A-Fa-f]{8})"""").find(xml)!!.groupValues[1]
        return argb.substring(0, 2).toInt(16)
    }

    /** The white cover darkened by a black scrim of the given alpha (0-255). */
    private fun whiteUnder(alpha: Int): Int {
        val v = Math.round(255 * (1 - alpha / 255.0)).toInt()
        return (v shl 16) or (v shl 8) or v
    }

    @Test
    fun theTextBandIsDarkEnoughForTheSubtitleOnAWhiteCover() {
        val alpha = minOf(scrimAlpha("startColor"), scrimAlpha("centerColor"))
        val ratio = contrast(color("gradientSubtitleColor"), whiteUnder(alpha))
        assertTrue("subtitle contrast $ratio", ratio >= 4.5)
    }

    @Test
    fun theTitleIsReadableToo() {
        val alpha = minOf(scrimAlpha("startColor"), scrimAlpha("centerColor"))
        val ratio = contrast(color("gradientTitleColor"), whiteUnder(alpha))
        assertTrue("title contrast $ratio", ratio >= 4.5)
    }

    @Test
    fun theScrimFadesOutAtTheBottom() {
        assertTrue(scrimAlpha("endColor") == 0)
    }
}
