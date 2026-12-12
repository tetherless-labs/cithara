package com.gesaracino.cithara.ui.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Source audit of OUX-2.02: every screen that depends on the server shows the connection status
 * chip. Each layout below includes `view_offline_status_chip`, and its fragment binds it with the
 * shared component, so no screen can lose the cue or grow a copy of it.
 */
class OfflineCueAuditTest {
    private val layouts = File("src/main/res/layout")
    private val fragments = File("src/main/java/com/gesaracino/cithara/ui/fragment")

    /** Layout, fragment. The toolbar layout is checked on its own below. */
    private val screens = listOf(
        "fragment_album_page.xml" to "AlbumPageFragment.java",
        "fragment_artist_page.xml" to "ArtistPageFragment.java",
        "fragment_playlist_page.xml" to "PlaylistPageFragment.java",
        "fragment_album_list_page.xml" to "AlbumListPageFragment.java",
        "fragment_song_list_page.xml" to "SongListPageFragment.java",
        "fragment_album_catalogue.xml" to "AlbumCatalogueFragment.java",
        "fragment_artist_catalogue.xml" to "ArtistCatalogueFragment.java",
        "fragment_genre_catalogue.xml" to "GenreCatalogueFragment.java",
        "fragment_playlist_catalogue.xml" to "PlaylistCatalogueFragment.java",
        "fragment_search.xml" to "SearchFragment.java",
        "fragment_index.xml" to "IndexFragment.java",
        "fragment_directory.xml" to "DirectoryFragment.java",
        "fragment_podcast_channel_catalogue.xml" to "PodcastChannelCatalogueFragment.java",
        "fragment_podcast_channel_page.xml" to "PodcastChannelPageFragment.java",
    )

    private val include = Regex("""<include\s[^>]*layout="@layout/view_offline_status_chip"[^>]*/>""")

    /** The screens whose chip sits in the top bar under the title (TopBarStatusChip), not in a header or a toolbar of its own. */
    private val topBarScreens = screens.map { it.second }.filter {
        it !in setOf("ArtistPageFragment.java", "SearchFragment.java")
    }

    @Test
    fun everyListedLayoutIncludesTheChipOnce() {
        for ((layout, _) in screens) {
            val xml = File(layouts, layout).readText()
            assertEquals("$layout includes the chip once", 1, include.findAll(xml).count())
            val tag = include.find(xml)!!.value
            assertTrue("$layout gives the chip its id", tag.contains("""android:id="@+id/offline_status_chip""""))
        }
    }

    @Test
    fun everyListedFragmentBindsItWithTheSharedComponent() {
        for ((_, fragment) in screens) {
            val src = File(fragments, fragment).readText()
            assertTrue(
                "$fragment binds bind.offlineStatusChip with OfflineStatusChip.bindPage",
                src.contains("OfflineStatusChip.bindPage(bind.offlineStatusChip.getRoot(), this)"),
            )
        }
    }

    @Test
    fun theTopBarScreensPlaceTheChipWithTheSharedHelper() {
        assertEquals("the artist and search screens are the only others", 2, screens.size - topBarScreens.size)
        for (fragment in topBarScreens) {
            val src = File(fragments, fragment).readText()
            assertTrue(
                "$fragment puts the chip in its top bar with TopBarStatusChip",
                src.contains("TopBarStatusChip.attach(") || src.contains("TopBarStatusChip.attachScrolled("),
            )
        }
    }

    @Test
    fun theArtistPagePlacesItsChipInTheHeaderOutsideTheToolbar() {
        val xml = File(layouts, "fragment_artist_page.xml").readText()
        val toolbar = xml.substringAfter("<com.google.android.material.appbar.MaterialToolbar")
            .substringBefore("</com.google.android.material.appbar.MaterialToolbar>")
        assertFalse("the chip is not in the toolbar: it would narrow the collapsed name", toolbar.contains("view_offline_status_chip"))
        assertTrue("the chip is a pinned child of the header", include.find(xml)!!.value.contains("""app:layout_collapseMode="pin""""))
        val src = File(fragments, "ArtistPageFragment.java").readText()
        assertTrue(src.contains("ArtistHeaderChip.attach("))
    }

    @Test
    fun theToolbarUsesTheSameComponent() {
        val xml = File(layouts, "fragment_toolbar.xml").readText()
        assertEquals(1, include.findAll(xml).count())
        assertTrue(xml.contains("""android:id="@+id/toolbar_offline_chip""""))
        assertFalse("no second copy of the chip", xml.contains("com.google.android.material.chip.Chip"))
        val src = File(fragments, "ToolbarFragment.java").readText()
        assertTrue(src.contains("OfflineStatusChip.bind("))
        assertTrue("the app bar expands when the status leaves Online", src.contains("setExpanded(true"))
    }

    @Test
    fun noScreenKeepsItsOwnCopyOfTheChipsTextsOrSheet() {
        val all = fragments.listFiles { f -> f.extension == "java" || f.extension == "kt" }!!
        for (file in all) {
            val src = file.readText()
            assertFalse("${file.name} opens the sheet itself", src.contains("OfflineDetailsSheet.newInstance"))
            assertFalse("${file.name} sets chip labels itself", src.contains("OfflineStatusText.INSTANCE.chip(") && file.name != "ToolbarFragment.java")
        }
    }

    @Test
    fun theMainActivityAnnouncesBackOnlineThroughTheAnnouncerAndHasNoMessageBarForIt() {
        val src = File("src/main/java/com/gesaracino/cithara/ui/activity/MainActivity.java").readText()
        assertTrue(src.contains("OfflineStatusAnnouncer.attach("))
        assertTrue(src.contains("announceForAccessibility"))
        assertFalse(src.contains("R.string.back_online"))
        assertFalse(src.contains("BackOnlineNotice"))
    }
}
