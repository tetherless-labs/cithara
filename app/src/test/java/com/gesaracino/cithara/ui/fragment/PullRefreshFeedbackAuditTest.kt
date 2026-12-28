package com.gesaracino.cithara.ui.fragment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every pull to refresh of the app goes through the shared piece (ADR-005): the spinner and the message are drawn by
 * [PullBinding] from what the screen's controller says. The layouts and the sources are searched, not a list of screens,
 * so a new pull that is not connected fails here. The one exception is the login's server list, which refreshes what is
 * on the device.
 */
class PullRefreshFeedbackAuditTest {
    private val exceptions = setOf("fragment_login")

    private val sources = File("src").listFiles()!!
        // The app's own sources: not the tests of any variant.
        .filter { !it.name.startsWith("test") && !it.name.startsWith("androidTest") && it.name != "sharedTest" }
        .flatMap { it.walk().filter { file -> file.extension == "java" || file.extension == "kt" }.toList() }
        .associateWith { it.readText() }

    /** Layout name to the ids of its pull-to-refresh views, over every `layout*` folder of every source set. */
    private val pulls: Map<String, Set<String>> = File("src").walk()
        .filter { it.extension == "xml" && it.parentFile.name.startsWith("layout") }
        .flatMap { layout ->
            Regex("<[\\w.]*SwipeRefreshLayout\\b[^>]*>").findAll(layout.readText()).map { tag ->
                layout.nameWithoutExtension to
                    (Regex("android:id=\"@\\+id/(\\w+)\"").find(tag.value)?.groupValues?.get(1) ?: "(no id)")
            }
        }
        .groupBy({ it.first }, { it.second })
        .mapValues { it.value.toSet() }

    private fun camel(name: String) = name.split('_').joinToString("") { it.replaceFirstChar(Char::uppercase) }

    private fun screensOf(layout: String) = sources.filterValues { it.contains("${camel(layout)}Binding.inflate(") }

    @Test
    fun everyPullToRefreshViewIsBoundToTheSharedPiece() {
        assertEquals("pull-to-refresh layouts", 18, (pulls.keys - exceptions).size)
        val unbound = (pulls - exceptions).flatMap { (layout, ids) ->
            ids.filterNot { id ->
                val field = camel(id).replaceFirstChar(Char::lowercase)
                val bound = Regex("PullBinding\\.bind\\(\\s*this,\\s*bind\\.$field\\b")
                screensOf(layout).values.any { bound.containsMatchIn(it) }
            }.map { "$layout: $it" }
        }
        assertTrue("no PullBinding for $unbound", unbound.isEmpty())
    }

    @Test
    fun theSuiteOfTheAgreedBehaviourHasEveryScreenWithAPull() {
        val withAPull = (pulls.keys - exceptions).flatMap { layout -> screensOf(layout).keys.map { it.nameWithoutExtension } }.toSet()
        assertEquals(withAPull, PullAllScreensTest.screens().map { (it.single() as PulledScreen).fragment }.toSet())
    }

    /** The files whose code, not their comments, has [pattern]. */
    private fun sourcesWith(pattern: String) = sources.filterValues { text ->
        Regex(pattern).containsMatchIn(text.replace(Regex("(?s)/\\*.*?\\*/|//[^\\n]*"), ""))
    }.keys.map { it.name }.toSet()

    /**
     * A pull's message is put on screen in one place. The words of the bar, the report that it was shown and the words
     * that only a pull has stay with [PullBinding]; what else knows of a message decides it or puts it in the page.
     */
    @Test
    fun nothingButTheSharedPieceCanShowThePullsMessage() {
        assertEquals(setOf("PullBinding.kt"), sourcesWith("\\bbarText\\b"))
        assertEquals(
            setOf("PullBinding.kt"),
            sourcesWith("R\\.string\\.(pull_partial_title|pull_unreachable_title|pull_scanning_body)\\b"),
        )
        // The controller declares it; the list of waiting changes has a function of the same name, for its own messages.
        assertEquals(
            setOf("PullController.kt", "PullBinding.kt", "PendingChangesViewModel.kt", "PendingChangesFragment.kt"),
            sourcesWith("\\bmessageShown\\b"),
        )
        // The page of the Radio tab and of the empty places read which message it was, to say it in the page.
        assertEquals(
            setOf("PullController.kt", "PullBinding.kt", "RadioTabViews.kt"),
            sourcesWith("\\bPullMessage\\b"),
        )
    }

    @Test
    fun noScreenSetsARefreshListenerItself() {
        val listening = sources.filterValues { it.contains("OnRefreshListener") }.keys.map { it.name }.toSet()
        assertEquals(setOf("PullBinding.kt", "LoginFragment.java"), listening)
    }

    @Test
    fun noScreenSaysAResultOrDrivesTheSpinnerItself() {
        for (layout in pulls.keys - exceptions) {
            val screens = screensOf(layout)
            assertFalse("no source inflates $layout", screens.isEmpty())
            for ((file, source) in screens) {
                assertFalse("${file.name} reports a refresh itself", source.contains("RefreshFeedback."))
                assertFalse("${file.name} drives the spinner itself", source.contains(".setRefreshing("))
            }
        }
    }
}
