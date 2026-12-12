package com.gesaracino.cithara.i18n

import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Every language of the language list (res/xml/locale_config.xml, English apart) translates every
 * user-visible string of the default locale, and has no entry the default lacks. Lint's
 * MissingTranslation is disabled in app/build.gradle, so this test is the guard and says which
 * language lacks what.
 *
 * The check is per folder, not per file: Android merges every xml file of a values folder, and a
 * translator may put a string in another file than the default does (es-ES keeps the lan_ strings
 * in strings.xml).
 *
 * Skipped on purpose: entries marked `translatable="false"`, and string-array entries that carry no
 * text of their own (option values, numbers, or lists made only of `@string/` references, which
 * follow the strings they point to).
 *
 * Tags map to folders as PartialTranslationsTest.folderFor does: `zh-CN` to `values-zh` through
 * the `values-zh-rCN` symlink, `pt-BR` to `values-pt`, `es-419` to `values-b+es+419`. Italian is
 * checked here too; ItalianCompletenessTest keeps only the checks that are specific to Italian.
 * The JVM test working directory is the app module.
 */
class TranslationCompletenessTest {

    private val resDir: File = listOf("src/main/res", "app/src/main/res")
        .map { File(it) }.first { it.isDirectory }

    private fun Element.elements(): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>()

    private fun parse(file: File): Element =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement

    private fun isUserVisibleArray(array: Element): Boolean {
        if (array.getAttribute("name").endsWith("_values")) return false
        val items = array.elements().filter { it.tagName == "item" }.map { it.textContent.trim() }
        return items.any { !it.startsWith("@") && !it.matches(Regex("[\\d.\"\\s]*")) }
    }

    private fun elementsOf(folder: File): List<Element> =
        folder.listFiles { f -> f.extension == "xml" }!!.sortedBy { it.name }.flatMap { parse(it).elements() }

    /** Every key that has to be translated: "string:name", "plurals:name", "string-array:name". */
    private fun translatableKeys(folder: File): Set<String> =
        elementsOf(folder)
            .filter { it.tagName in setOf("string", "plurals", "string-array") }
            .filter { it.getAttribute("translatable") != "false" }
            .filter { it.tagName != "string-array" || isUserVisibleArray(it) }
            .map { "${it.tagName}:${it.getAttribute("name")}" }.toSet()

    private fun allKeys(folder: File): Set<String> =
        elementsOf(folder)
            .filter { it.hasAttribute("name") }
            .map { "${it.tagName}:${it.getAttribute("name")}" }.toSet()

    private val defaultFolder = File(resDir, "values")

    /** The tags of res/xml/locale_config.xml, which are the entries of the language list. */
    private fun configuredTags(): List<String> =
        parse(File(resDir, "xml/locale_config.xml")).elements().filter { it.tagName == "locale" }
            .map {
                it.getAttributeNS("http://schemas.android.com/apk/res/android", "name")
                    .ifEmpty { it.getAttribute("android:name") }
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

    /** Tag to folder for every configured language but English; a tag with no folder maps to null. */
    private fun translations(): Map<String, File?> =
        configuredTags().filter { it != "en" }.associateWith { folderFor(it) }

    @Test
    fun everyConfiguredLanguageHasAFolder() {
        val tags = translations()
        assertTrue("locale_config.xml lists too few languages: ${tags.keys}", tags.size >= 18)
        val missing = tags.filterValues { it == null }.keys
        assertTrue("languages of locale_config.xml with no values folder: $missing", missing.isEmpty())
    }

    @Test
    fun everyUserVisibleDefaultStringIsTranslatedInEveryLanguage() {
        val wanted = translatableKeys(defaultFolder)
        val problems = mutableListOf<String>()
        for ((tag, folder) in translations()) {
            folder ?: continue
            val missing = wanted - allKeys(folder)
            if (missing.isNotEmpty()) {
                problems += "$tag: ${folder.name} is missing ${missing.size}:\n  " + missing.sorted().joinToString("\n  ")
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun noLanguageHasAnEntryTheDefaultDoesNotHave() {
        val known = allKeys(defaultFolder)
        val problems = mutableListOf<String>()
        for ((tag, folder) in translations()) {
            folder ?: continue
            val extra = allKeys(folder) - known
            if (extra.isNotEmpty()) problems += "$tag: ${folder.name} has no default for: ${extra.sorted()}"
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }
}
