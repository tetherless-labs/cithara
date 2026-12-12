package com.gesaracino.cithara.ui.navigation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The navigation graph holds only what the code uses, and the settings code looks up only keys that exist. */
class NavigationGraphTest {
    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/res").isDirectory }
    private val res = File(root, "src/main/res")
    private val sources = File(root, "src/main/java")
    private val navGraph = File(res, "navigation/nav_graph.xml").readText()

    private fun codeFiles() = sources.walkTopDown().filter { it.isFile && (it.extension == "java" || it.extension == "kt") }.toList()

    @Test
    fun everyActionOfTheGraphIsNavigatedToFromCode() {
        val actions = Regex("""android:id="@\+id/(action_\w+)"""").findAll(navGraph).map { it.groupValues[1] }.toList()
        assertTrue("no actions found", actions.isNotEmpty())

        val code = codeFiles().joinToString("\n") { it.readText() }
        val unused = actions.filter { !Regex("""\bR\.id\.$it\b""").containsMatchIn(code) }

        assertTrue("actions in nav_graph.xml that no code uses: $unused", unused.isEmpty())
    }

    @Test
    fun thePlayerIsNotADestinationOfTheGraph() {
        // The player controller lives in the player sheet and is never navigated to.
        assertFalse(navGraph.contains("PlayerControllerFragment"))
        assertFalse(navGraph.contains("playerControllerFragment"))
    }

    @Test
    fun everyPreferenceTheSettingsCodeLooksUpByNameExists() {
        val keys = File(res, "xml").listFiles { f -> f.name.endsWith("preferences.xml") }!!
            .flatMap { Regex("""(?:android|app):key="([^"]+)"""").findAll(it.readText()).map { m -> m.groupValues[1] }.toList() }
            .toSet()
        val source = File(sources, "com/gesaracino/cithara/ui/fragment/SettingsContainerFragment.java").readText()
        val looked = Regex("""findPreference\w*\("([^"]+)"\)""").findAll(source).map { it.groupValues[1] }.toSet()
        assertTrue("no lookups found", looked.size > 10)

        val missing = looked - keys
        assertTrue("findPreference of keys that are not in the preference XML: $missing", missing.isEmpty())
    }
}
