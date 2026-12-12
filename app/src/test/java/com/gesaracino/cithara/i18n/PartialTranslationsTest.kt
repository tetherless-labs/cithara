package com.gesaracino.cithara.i18n

import com.gesaracino.cithara.util.PartialTranslations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Q-3 / F-031: a language that translates less than [THRESHOLD] of the app's text is labelled
 * "(partial)" in the language list. The label comes from [PartialTranslations.LANGUAGE_TAGS], a
 * constant, so this test recomputes every language's coverage from the resource files and checks
 * the constant says the same. When a translation is added or removed, this test tells which tags
 * to move.
 *
 * Coverage = user-visible names (string, plurals, string-array) a locale folder defines, over the
 * ones the default `values/` folder defines. Entries marked `translatable="false"` and arrays that
 * carry no text of their own (values, numbers, `@string/` references) are not counted, as in
 * ItalianCompletenessTest. The JVM test working directory is the app module.
 */
class PartialTranslationsTest {

    private val resDir = File("src/main/res")

    private fun parse(file: File): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement

    private fun Element.elements(): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>()

    private fun isUserVisibleArray(array: Element): Boolean {
        if (array.getAttribute("name").endsWith("_values")) return false
        val items = array.elements().filter { it.tagName == "item" }.map { it.textContent.trim() }
        return items.any { !it.startsWith("@") && !it.matches(Regex("[\\d.\"\\s]*")) }
    }

    /** "string:name", "plurals:name" and "string-array:name" of every xml file in a values folder. */
    private fun names(dir: File, countOnlyVisible: Boolean): Set<String> =
        dir.listFiles { f -> f.extension == "xml" }!!
            .flatMap { parse(it).elements() }
            .filter { it.tagName in setOf("string", "plurals", "string-array") }
            .filter { it.getAttribute("translatable") != "false" }
            .filter { !countOnlyVisible || it.tagName != "string-array" || isUserVisibleArray(it) }
            .map { "${it.tagName}:${it.getAttribute("name")}" }
            .toSet()

    /** The tags of res/xml/locale_config.xml, which are the entries of the language list. */
    private fun configuredTags(): List<String> {
        val doc = parse(File(resDir, "xml/locale_config.xml"))
        return doc.elements().filter { it.tagName == "locale" }
            .map { it.getAttributeNS("http://schemas.android.com/apk/res/android", "name")
                .ifEmpty { it.getAttribute("android:name") } }
    }

    /** The resource folder Android picks for a tag: region-specific first, then the language. */
    private fun folderFor(tag: String): File? {
        val parts = tag.split("-")
        val language = parts[0]
        val region = parts.getOrNull(1)
        val candidates = buildList {
            if (region != null && region.all { it.isDigit() }) add("values-b+$language+$region")
            if (region != null) add("values-$language-r$region")
            add("values-$language")
        }
        return candidates.map { File(resDir, it) }.firstOrNull { it.isDirectory }
    }

    private fun coverage(): Map<String, Double> {
        val base = names(File(resDir, "values"), countOnlyVisible = true)
        return configuredTags().associateWith { tag ->
            if (tag == "en") return@associateWith 1.0
            val folder = folderFor(tag) ?: return@associateWith 0.0
            val translated = names(folder, countOnlyVisible = false)
            base.count { it in translated }.toDouble() / base.size
        }
    }

    @Test
    fun theConstantListsExactlyTheLanguagesBelowTheThreshold() {
        val computed = coverage()
        val report = computed.entries.sortedBy { it.value }
            .joinToString("\n") { "  ${it.key}: ${"%.1f".format(it.value * 100)} %" }
        println("Translation coverage per language:\n$report")
        val partial = computed.filterValues { it < THRESHOLD }.keys
        assertEquals(
            "PartialTranslations.LANGUAGE_TAGS must be the languages below ${(THRESHOLD * 100).toInt()} %. Coverage:\n$report",
            partial,
            PartialTranslations.LANGUAGE_TAGS,
        )
    }

    @Test
    fun everyListedTagIsAConfiguredLanguage() {
        val configured = configuredTags().toSet()
        assertTrue(
            "tags that are not in locale_config.xml: ${PartialTranslations.LANGUAGE_TAGS - configured}",
            configured.containsAll(PartialTranslations.LANGUAGE_TAGS),
        )
    }

    @Test
    fun englishAndItalianAreNeverPartial() {
        assertTrue("en" !in PartialTranslations.LANGUAGE_TAGS)
        assertTrue("it-IT" !in PartialTranslations.LANGUAGE_TAGS)
        assertTrue("it-IT should be complete", coverage().getValue("it-IT") >= 0.999)
    }

    private companion object {
        const val THRESHOLD = 0.8
    }
}
