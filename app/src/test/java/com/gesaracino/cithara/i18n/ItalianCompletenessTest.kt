package com.gesaracino.cithara.i18n

import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The checks that are specific to Italian, the language the maintainer reads: array item counts,
 * the "brano" wording and the format specifiers. That every language, Italian included, has every
 * user-visible string and no extra one is checked by TranslationCompletenessTest, which replaced
 * the completeness tests that were here.
 *
 * Skipped on purpose: entries marked `translatable="false"`, and string-arrays that carry no text
 * of their own (option values, numbers, or lists made only of `@string/` references, which follow
 * the strings they point to).
 */
class ItalianCompletenessTest {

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

    /** Every key that has to be translated: "string:name", "plurals:name", "string-array:name". */
    private fun translatableKeys(file: File): Map<String, Element> =
        parse(file).elements()
            .filter { it.tagName in setOf("string", "plurals", "string-array") }
            .filter { it.getAttribute("translatable") != "false" }
            .filter { it.tagName != "string-array" || isUserVisibleArray(it) }
            .associateBy { "${it.tagName}:${it.getAttribute("name")}" }

    private fun defaultFiles(): List<File> =
        File(resDir, "values").listFiles { f -> f.extension == "xml" }!!
            .filter { file ->
                parse(file).elements().any { it.tagName in setOf("string", "plurals", "string-array") }
            }
            .sortedBy { it.name }

    @Test
    fun italianArraysKeepTheDefaultItemCount() {
        val problems = mutableListOf<String>()
        for (file in defaultFiles()) {
            val italian = File(resDir, "values-it/${file.name}").takeIf { it.exists() } ?: continue
            val italianArrays = parse(italian).elements().filter { it.tagName == "string-array" }
                .associateBy { it.getAttribute("name") }
            for (array in parse(file).elements().filter { it.tagName == "string-array" }) {
                val translated = italianArrays[array.getAttribute("name")] ?: continue
                val expected = array.elements().count { it.tagName == "item" }
                val actual = translated.elements().count { it.tagName == "item" }
                if (expected != actual) {
                    problems += "${array.getAttribute("name")}: $expected items by default, $actual in Italian"
                }
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    /** The app's term for a song is "brano/brani"; "canzone/canzoni" crept in once (F-076). */
    @Test
    fun italianNeverSaysCanzone() {
        val problems = File(resDir, "values-it").listFiles { f -> f.extension == "xml" }!!.sortedBy { it.name }
            .flatMap { file ->
                parse(file).elements().filter { it.textContent.contains("canzon", ignoreCase = true) }
                    .map { "${file.name}: ${it.tagName}:${it.getAttribute("name")}" }
            }
        assertTrue("Use brano/brani, not canzone/canzoni:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    @Test
    fun italianKeepsTheFormatSpecifiersOfTheDefault() {
        val specifier = Regex("%(\\d+\\$)?[-#+0,(]*\\d*(\\.\\d+)?[a-zA-Z%]")
        fun specifiers(text: String): List<String> =
            specifier.findAll(text).map { it.value }.filter { it != "%%" }
                .map { it.replace(Regex("^%\\d+\\$"), "%") }.sorted().toList()

        val problems = mutableListOf<String>()
        for (file in defaultFiles()) {
            val italian = File(resDir, "values-it/${file.name}").takeIf { it.exists() } ?: continue
            val italianElements = parse(italian).elements().filter { it.hasAttribute("name") }
                .associateBy { "${it.tagName}:${it.getAttribute("name")}" }
            for ((key, english) in translatableKeys(file)) {
                if (english.tagName != "string") continue
                val translated = italianElements[key] ?: continue
                val wanted = specifiers(english.textContent)
                val got = specifiers(translated.textContent)
                if (wanted != got) problems += "$key: default $wanted, Italian $got"
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }
}
