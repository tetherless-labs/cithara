package com.gesaracino.cithara.ui.fragment

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** View observers must only be registered after the fragment's view lifecycle exists. */
class AlbumCatalogueLifecycleTest {
    private val source = File("src/main/java/com/gesaracino/cithara/ui/fragment/AlbumCatalogueFragment.java").readText()

    @Test fun viewObserversAreInstalledAfterViewCreationAndReinstalledPerView() {
        val create = source.substringAfter("public void onCreate(").substringBefore("public void onResume(")
        val data = source.substringAfter("private void initData()").substringBefore("private void observeCatalogueEvents()")
        val createView = source.substringAfter("public View onCreateView(").substringBefore("public void onViewCreated(")
        val created = source.substringAfter("public void onViewCreated(").substringBefore("public void onDestroyView(")
        assertTrue(create.contains("initData();"))
        assertTrue(data.contains("albumCatalogueViewModel.loadAlbums();"))
        assertFalse(data.contains("getViewLifecycleOwner()"))
        assertFalse(createView.contains("getViewLifecycleOwner()"))
        listOf("initAlbumCatalogueView();", "initProgressLoader();", "initCatalogueState();",
            "initSwipeRefresh();", "observeCatalogueEvents();").forEach { assertTrue(it, created.contains(it)) }
        val events = source.substringAfter("private void observeCatalogueEvents()").substringBefore("private void initAppBar()")
        assertTrue(events.contains("reconnectsLiveData().observe(getViewLifecycleOwner()"))
        assertTrue(events.contains("getActiveMusicFolderId().observe(getViewLifecycleOwner()"))
        assertTrue(events.contains("serverIdLiveData().observe(getViewLifecycleOwner()"))
        assertTrue(events.contains("countsLiveData().observe(getViewLifecycleOwner()"))
    }

    @Test fun artistViewObserversAreInstalledAfterViewCreationAndReinstalledPerView() {
        val artists = File("src/main/java/com/gesaracino/cithara/ui/fragment/ArtistCatalogueFragment.java").readText()
        val create = artists.substringAfter("public void onCreate(").substringBefore("public View onCreateView(")
        val data = artists.substringAfter("private void initData()").substringBefore("private void observeCatalogueEvents()")
        val createView = artists.substringAfter("public View onCreateView(").substringBefore("public void onViewCreated(")
        val created = artists.substringAfter("public void onViewCreated(").substringBefore("public void onDestroyView(")
        assertTrue(create.contains("initData();"))
        assertTrue(data.contains("artistCatalogueViewModel.loadArtists();"))
        assertFalse(data.contains("getViewLifecycleOwner()"))
        assertFalse(createView.contains("getViewLifecycleOwner()"))
        assertFalse(createView.contains("initArtistCatalogueView();"))
        listOf("initArtistCatalogueView();", "observeCatalogueEvents();").forEach { assertTrue(it, created.contains(it)) }
        val events = artists.substringAfter("private void observeCatalogueEvents()").substringBefore("private void initAppBar()")
        assertTrue(events.contains("getActiveMusicFolderId().observe(getViewLifecycleOwner()"))
        assertTrue(events.contains("serverIdLiveData().observe(getViewLifecycleOwner()"))
        assertTrue(events.contains("countsLiveData().observe(getViewLifecycleOwner()"))
    }
}
