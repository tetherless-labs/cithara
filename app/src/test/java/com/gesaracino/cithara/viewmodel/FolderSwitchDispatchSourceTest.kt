package com.gesaracino.cithara.viewmodel

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The view models construct their repository collaborators internally. */
class FolderSwitchDispatchSourceTest {
    private fun source(name: String) = File("src/main/java/com/gesaracino/cithara/viewmodel/$name.java").readText()

    @Test fun homeDispatchesOnlyEnabledFolderSectionsAndDefersOffline() {
        val model = source("HomeViewModel")
        val change = model.substringAfter("public boolean clearCacheIfMusicFolderChanged()").substringBefore("/** Asks the server")
        assertTrue(change.contains("if (Objects.equals(activeMusicFolderId, cachedMusicFolderId)) return false"))
        assertTrue(change.contains("if (!clearCacheIfMusicFolderChanged()) return"))
        assertTrue(change.contains("if (Boolean.TRUE.equals(isOffline.getValue()))"))
        assertTrue(change.contains("folderRefreshPending = true"))
        assertTrue(change.contains("if (isHomeSectorEnabled(Constants.HOME_SECTOR_DISCOVERY)) discovery.loadForFolderSwitch()"))
        listOf("MOST_PLAYED" to "ALBUM_LIST_MOST_PLAYED", "LAST_PLAYED" to "ALBUM_LIST_RECENTLY_PLAYED",
            "RECENTLY_ADDED" to "ALBUM_LIST_RECENTLY_ADDED", "NEW_RELEASES" to "ALBUM_LIST_NEW_RELEASES").forEach { (sector, refresh) ->
            assertTrue(change.contains("if (isHomeSectorEnabled(Constants.HOME_SECTOR_$sector)) LibraryGraph.getAlbumRepository().refreshAlbumListCachedAsync($refresh)"))
        }
        assertTrue(change.contains("if (isHomeSectorEnabled(Constants.HOME_SECTOR_FLASHBACK)) refreshYearList(owner)"))
        assertFalse(change.contains("refreshAll("))
        val methods = model.substringAfter("public void refreshMostPlayedAlbums(").substringBefore("public void refreshYearList(")
        assertTrue(methods.split("refreshAlbumListAsync(").size - 1 == 4)
        assertTrue(methods.split(", true)").size - 1 == 4)
        assertTrue(model.contains("if (refreshedFolder) refreshFolderSections(owner)"))
    }

    @Test fun libraryForcesBothSamplesOnlyOnChangeAndDefersOffline() {
        val model = source("LibraryViewModel")
        val change = model.substringAfter("public boolean clearCacheIfMusicFolderChanged()").substringBefore("Feed it every value")
        assertTrue(change.contains("if (Objects.equals(activeMusicFolderId, cachedMusicFolderId)) return false"))
        assertTrue(change.contains("if (!clearCacheIfMusicFolderChanged()) return"))
        assertTrue(change.contains("if (Boolean.TRUE.equals(isOffline.getValue()))"))
        assertTrue(change.contains("folderRefreshPending = true"))
        assertTrue(change.contains("refreshCatalogueAsync(true)"))
        assertTrue(change.contains("refreshArtistIndexAsync(true)"))
        assertTrue(model.contains("if (refreshedFolder) refreshFolderSections()"))
    }
}
