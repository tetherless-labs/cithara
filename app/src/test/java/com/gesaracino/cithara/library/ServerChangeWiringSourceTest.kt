package com.gesaracino.cithara.library

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Foreground, fresh skips and manual pulls do not trigger library fingerprint requests. */
class ServerChangeWiringSourceTest {
    private val sourceRoot = File("src/main/java/com/gesaracino/cithara")

    @Test fun noAutomaticDetectorOrPullHookRemains() {
        val sources = sourceRoot.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.toList()
        for (source in sources) {
            val text = source.readText()
            assertFalse(source.path, text.contains("checkActiveServerChangeOnPull"))
            assertFalse(source.path, text.contains("checkServerChangeAsync"))
            assertFalse(source.path, text.contains("onFreshCandidate"))
            assertFalse(source.path, text.contains("ServerChangeDetector"))
        }
        val runtime = File(sourceRoot, "library/LibraryRuntime.kt").readText()
        assertFalse(runtime.contains("startForegroundChecks"))
    }

    @Test fun manualPullListenersRemainWired() {
        val handlers = listOf(
            "ui/fragment/HomeTabMusicFragment.java" to "homeMusicSwipeRefresh",
            "ui/fragment/LibraryFragment.java" to "swipeLibraryToRefresh",
            "ui/fragment/HomeTabRadioFragment.java" to "homeRadioSwipeRefresh",
            "ui/fragment/AlbumCatalogueFragment.java" to "albumCatalogueSwipeRefresh",
            "ui/fragment/ArtistCatalogueFragment.java" to "artistCatalogueSwipeRefresh",
            "ui/fragment/AlbumPageFragment.java" to "albumPageSwipeRefresh",
            "ui/fragment/ArtistPageFragment.java" to "artistPageSwipeRefresh",
            "ui/fragment/PlaylistPageFragment.java" to "playlistPageSwipeRefresh",
            "ui/fragment/SongListPageFragment.java" to "swipeSongListToRefresh",
            "ui/fragment/GenreCatalogueFragment.java" to "genreCatalogueSwipeRefresh",
            "ui/fragment/PlaylistCatalogueFragment.java" to "playlistCatalogueSwipeRefresh",
        )
        handlers.forEach { (path, view) ->
            val source = File(sourceRoot, path).readText()
            assertTrue(path, source.contains("PullBinding.bind(this, bind.$view,"))
        }
    }
}
