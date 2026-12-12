package com.gesaracino.cithara.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * F-007 / F-002: a list setting stores its entry value and the code compares that value, so a
 * translation may only translate the titles. For every list in the preference screens, in the base
 * and in every locale folder:
 *  - a locale's copy of the values array equals the base one (Turkish and Polish once translated
 *    the ReplayGain values, so no mode worked);
 *  - the titles and the values that are in effect have the same length (German lacked one equalizer
 *    title, and the Android Auto tab list had 18 values for 15 titles).
 *
 * It reads the XML files directly; the JVM test working directory is the app module.
 */
class SettingsArraysTest {
    private val res = File("src/main/res")

    private class Lists(val entries: String, val values: String, val where: String)

    private fun parse(file: File): Element =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(file).documentElement

    private fun Element.attr(name: String): String? =
        (0 until attributes.length).map { attributes.item(it) }
            .firstOrNull { (it.localName ?: it.nodeName) == name }?.nodeValue

    private fun Element.descendants(): List<Element> {
        val nodes = getElementsByTagName("*")
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }

    /** The lists a preferences file declares, from every element that names both arrays. */
    private fun lists(xml: String): List<Lists> = parse(File(res, "xml/$xml")).descendants().mapNotNull { el ->
        val entries = el.attr("entries")?.takeIf { it.startsWith("@array/") } ?: return@mapNotNull null
        val values = el.attr("entryValues")?.takeIf { it.startsWith("@array/") } ?: return@mapNotNull null
        Lists(entries.removePrefix("@array/"), values.removePrefix("@array/"), "$xml key=${el.attr("key")}")
    }

    /** Every array of one values folder, by name; empty when the folder has none. */
    private fun arraysOf(folder: File): Map<String, List<String>> {
        val result = mutableMapOf<String, List<String>>()
        for (file in folder.listFiles { f -> f.extension == "xml" }.orEmpty()) {
            for (array in parse(file).descendants().filter { it.tagName.endsWith("-array") }) {
                result[array.attr("name")!!] = array.descendants().filter { it.tagName == "item" }.map { it.textContent.trim() }
            }
        }
        return result
    }

    private val base: Map<String, List<String>> by lazy { arraysOf(File(res, "values")) }

    private val locales: Map<String, Map<String, List<String>>> by lazy {
        res.listFiles { f -> f.isDirectory && f.name.startsWith("values-") }.orEmpty().sortedBy { it.name }
            .associate { it.name to arraysOf(it) }
    }

    private val declared: List<Lists> by lazy {
        listOf("global_preferences.xml", "lan_preferences.xml").filter { File(res, "xml/$it").exists() }.flatMap { lists(it) }
    }

    @Test
    fun theScreensDeclareLists() {
        assertTrue("no list preference found, the parser is wrong", declared.size > 10)
    }

    @Test
    fun everyBaseListHasAsManyTitlesAsValues() {
        for (list in declared) {
            val entries = base[list.entries]
            val values = base[list.values]
            assertTrue("${list.where}: ${list.entries} or ${list.values} is missing from values/", entries != null && values != null)
            assertEquals("${list.where}: ${list.entries} vs ${list.values}", values!!.size, entries!!.size)
        }
    }

    @Test
    fun aLocaleNeverTranslatesTheValues() {
        for (list in declared) {
            for ((folder, arrays) in locales) {
                val values = arrays[list.values] ?: continue
                assertEquals("$folder overrides ${list.values}; only the titles may be translated", base[list.values], values)
            }
        }
    }

    @Test
    fun everyLocaleHasAsManyTitlesAsTheValuesInEffect() {
        for (list in declared) {
            for ((folder, arrays) in locales) {
                if (list.entries !in arrays && list.values !in arrays) continue
                val entries = arrays[list.entries] ?: base.getValue(list.entries)
                val values = arrays[list.values] ?: base.getValue(list.values)
                assertEquals("$folder: ${list.entries} vs ${list.values} (${list.where})", values.size, entries.size)
            }
        }
    }
}
