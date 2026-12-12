package com.gesaracino.cithara.ui.section

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * One text for "offline and nothing saved", for a section notice and a screen message alike
 * (OFM-1). Source and resource checks: the two old strings are gone from every locale, no layout
 * or class names them, and the new string says the new thing in English and Italian.
 */
class OfflineMessageTest {
    private val root = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val main = File(root, "src/main")

    private fun files(dir: String, extension: String): List<File> =
        File(main, dir).walkTopDown().filter { it.isFile && it.extension == extension }.toList()

    private fun stringsOf(valuesDir: String): String = File(main, "res/$valuesDir/strings.xml").readText()

    private val oldNames = listOf("section_not_available_offline", "section_offline")

    @Test
    fun theTwoOldStringsAreInNoLocale() {
        val locales = File(main, "res").listFiles { f -> f.name.startsWith("values") && File(f, "strings.xml").exists() }!!
        assertTrue(locales.size > 10)
        for (locale in locales) {
            val text = File(locale, "strings.xml").readText()
            for (name in oldNames) {
                assertFalse("${locale.name} still defines $name", text.contains("name=\"$name\""))
            }
        }
    }

    @Test
    fun noLayoutOrClassReferencesAnOldString() {
        val users = files("res/layout", "xml") + files("res/layout-land", "xml") + files("res/xml", "xml") +
            files("java", "kt") + files("java", "java")
        for (file in users) {
            val text = file.readText()
            for (name in oldNames) {
                assertFalse("${file.name} references $name", Regex("""[@.]string[/.]$name\b""").containsMatchIn(text))
            }
        }
    }

    @Test
    fun theNewTextIsTheOneTheUserAsked() {
        assertTrue(stringsOf("values").contains(">You\\'re offline, and nothing is saved on your device yet</string>"))
        assertTrue(stringsOf("values-it").contains(">Sei offline e sul dispositivo non è ancora salvato nulla</string>"))
    }

    @Test
    fun bothKindsOfViewUseTheNewString() {
        val sectionViews = File(main, "java/com/gesaracino/cithara/ui/section/SectionViews.kt").readText()
        val screenViews = File(main, "java/com/gesaracino/cithara/ui/section/ScreenViews.kt").readText()
        assertTrue(sectionViews.contains("R.string.section_offline_nothing_saved"))
        assertTrue(screenViews.contains("R.string.section_offline_nothing_saved"))
        assertEquals(1, Regex("name=\"section_offline_nothing_saved\"").findAll(stringsOf("values")).count())
    }
}
