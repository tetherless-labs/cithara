package com.gesaracino.cithara.viewmodel

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Home's collaborators are constructed internally; check the deliberately narrow dispatch here. */
class HomeServerChangeSourceTest {
    @Test fun changeReloadsHomeOwnedSectionsAndLeavesPlaylistRevalidationToTheSharedRegistry() {
        val model = File("src/main/java/com/gesaracino/cithara/viewmodel/HomeViewModel.java").readText()
        val body = model.substringAfter("public boolean onServerChanges(").substringBefore("public void onReconnects(")
        listOf("discovery.refresh()", "refreshYearList(owner)",
            "refreshShares(owner)", "HOME_SECTOR_CONTINUE_LISTENING").forEach { assertTrue(it, body.contains(it)) }
        listOf("pinnedPlaylists", "topSongs", "refreshAll(", "getStarredRepository", "getAlbumRepository", "chronology")
            .forEach { assertFalse(it, body.contains(it)) }
        val graph = File("src/main/java/com/gesaracino/cithara/library/LibraryGraph.kt").readText()
        assertTrue("playlist catalogue uses the shared reconnect revalidator",
            graph.contains("SyncResource.PLAYLIST_CATALOGUE") && graph.contains("catalogueReconnect"))
        val fragment = File("src/main/java/com/gesaracino/cithara/ui/fragment/HomeTabMusicFragment.java").readText()
        val handler = Regex("""if \(homeViewModel\.onServerChanges\(getViewLifecycleOwner\(\), counts\)\) \{([^}]*)}""", RegexOption.DOT_MATCHES_ALL)
            .findAll(fragment).map { it.groupValues[1] }.toList()
        assertEquals("both active-server and epoch handlers", 2, handler.size)
        handler.forEach { block ->
            val reload = block.indexOf("homeViewModel.reloadContinueListening();")
            val sync = block.indexOf("syncBookmarks(true);")
            assertTrue("reload precedes bookmark sync", reload >= 0 && sync > reload)
        }
    }

}
