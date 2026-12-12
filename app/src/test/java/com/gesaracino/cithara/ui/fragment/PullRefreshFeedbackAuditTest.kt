package com.gesaracino.cithara.ui.fragment

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Source audit of OUX-1.05: every pull-to-refresh listener of the screens below hands its view
 * model a callback, keeps the spinner until that callback runs, and reports through
 * `RefreshFeedback.report`. Nothing stops the spinner before the callback.
 */
class PullRefreshFeedbackAuditTest {
    private val dir = File("src/main/java/com/gesaracino/cithara/ui/fragment")

    // The Music tab's listener hands the pull to MusicPullRefresh (checked in the last test).
    private val fragments = listOf(
        "LibraryFragment.java",
        "AlbumCatalogueFragment.java",
        "ArtistCatalogueFragment.java",
        "GenreCatalogueFragment.java",
        "PlaylistCatalogueFragment.java",
        "HomeTabRadioFragment.java",
        "AlbumListPageFragment.java",
        "ArtistListPageFragment.java",
        "HomeTabPodcastFragment.java",
    )

    /** The text between the braces of the lambda that starts at [open] (the index of its `{`). */
    private fun block(src: String, open: Int): String {
        var depth = 0
        var i = open
        while (i < src.length) {
            when (src[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return src.substring(open + 1, i)
            }
            i++
        }
        error("unbalanced braces")
    }

    /** The body of every `setOnRefreshListener(() -> { ... })` of [src]. */
    private fun listeners(src: String): List<String> =
        Regex("""setOnRefreshListener\(\s*\(\)\s*->\s*\{""").findAll(src).map { block(src, it.range.last) }.toList()

    @Test
    fun everyListedFragmentHasOneRefreshListener() {
        for (name in fragments) {
            val src = File(dir, name).readText()
            assertEquals("$name has exactly one refresh listener", 1, listeners(src).size)
        }
    }

    @Test
    fun everyRefreshListenerPassesACallbackThatReports() {
        for (name in fragments) {
            val body = listeners(File(dir, name).readText()).single()
            assertTrue("$name: the listener passes a callback taking the result", Regex("""\bresult\s*->""").containsMatchIn(body))
            assertTrue("$name: the callback reports", body.contains("RefreshFeedback.report("))
            assertTrue("$name: the callback guards the view before stopping the spinner",
                Regex("""if\s*\(bind\s*!=\s*null\)\s*bind\.\w+\.setRefreshing\(false\)""").containsMatchIn(body))
        }
    }

    @Test
    fun noRefreshListenerStopsTheSpinnerBeforeTheCallback() {
        for (name in fragments) {
            val body = listeners(File(dir, name).readText()).single()
            val callback = Regex("""\bresult\s*->""").find(body)?.range?.first ?: Int.MAX_VALUE
            val stops = Regex("""setRefreshing\(""").findAll(body).map { it.range.first }.toList()
            assertTrue("$name: the listener stops the spinner", stops.isNotEmpty())
            assertTrue("$name: the spinner is stopped only inside the callback", stops.all { it > callback })
        }
    }

    @Test
    fun theListenersUseTheViewModelsReportingMethods() {
        val expected = mapOf(
            "LibraryFragment.java" to "libraryViewModel.refreshAll(getViewLifecycleOwner(), result ->",
            "AlbumCatalogueFragment.java" to "albumCatalogueViewModel.refresh(result ->",
            "ArtistCatalogueFragment.java" to "artistCatalogueViewModel.refresh(result ->",
            "GenreCatalogueFragment.java" to "genreCatalogueViewModel.refresh(result ->",
            "PlaylistCatalogueFragment.java" to "playlistCatalogueViewModel.refresh(result ->",
            "HomeTabRadioFragment.java" to "radioViewModel.refreshInternetRadioStations(result ->",
            "AlbumListPageFragment.java" to "albumListPageViewModel.refresh(result ->",
            "ArtistListPageFragment.java" to "artistListPageViewModel.refresh(result ->",
            "HomeTabPodcastFragment.java" to "podcastViewModel.refresh(result ->",
        )
        for ((name, call) in expected) {
            val body = listeners(File(dir, name).readText()).single()
            assertTrue("$name calls $call", body.contains(call))
        }
    }

    @Test
    fun theMusicTabHandsItsPullToTheControllerThatReportsAndGuardsTheView() {
        val src = File(dir, "HomeTabMusicFragment.java").readText()
        val body = listeners(src).single()
        assertTrue("the listener starts the pull through MusicPullRefresh", body.contains("musicPull.onRefresh()"))
        assertTrue("the result is reported through RefreshFeedback", src.contains("RefreshFeedback.report(host, result)"))
        assertTrue("the spinner is stopped only with the view guarded",
            Regex("""if\s*\(bind\s*!=\s*null\)\s*bind\.homeMusicSwipeRefresh\.setRefreshing\(false\)""").containsMatchIn(src))
        assertTrue("the controller is told when the view is destroyed", src.contains("musicPull.onViewDestroyed()"))
        assertTrue("the pull goes through the view model's reporting method",
            src.contains("homeViewModel.refreshAll(getViewLifecycleOwner(), waitMillis, onForcing, onResult)"))
    }
}
