package com.gesaracino.cithara.ui.offline

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.databinding.FragmentAlbumPageBinding
import com.gesaracino.cithara.databinding.FragmentPlaylistPageBinding
import com.gesaracino.cithara.databinding.FragmentToolbarBinding
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File

/**
 * COR-01: the fragments bind the connection chip unconditionally, so every alternative layout
 * (landscape, tablet) of a screen that binds it has to carry it too, or the screen crashes there.
 */
@RunWith(AndroidJUnit4::class)
class OfflineChipLayoutVariantsTest {
    private val context: Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme)
    private val inflater = LayoutInflater.from(context)

    private val chipLayouts = listOf(
        "fragment_album_page.xml", "fragment_artist_page.xml", "fragment_playlist_page.xml",
        "fragment_album_list_page.xml", "fragment_song_list_page.xml", "fragment_album_catalogue.xml",
        "fragment_artist_catalogue.xml", "fragment_genre_catalogue.xml", "fragment_playlist_catalogue.xml",
        "fragment_search.xml", "fragment_index.xml", "fragment_directory.xml",
        "fragment_podcast_channel_catalogue.xml", "fragment_podcast_channel_page.xml",
    )

    @Test
    fun everyVariantOfEveryChipLayoutContainsTheChip() {
        val res = File("src/main/res")
        val variants = res.listFiles { f -> f.isDirectory && f.name.startsWith("layout-") }!!
        var checked = 0
        for (dir in variants) {
            for (name in chipLayouts) {
                val file = File(dir, name)
                if (!file.exists()) continue
                checked++
                assertTrue("${dir.name}/$name has the chip", file.readText().contains("@layout/view_offline_status_chip"))
                assertTrue("${dir.name}/$name gives it its id", file.readText().contains("@+id/offline_status_chip"))
            }
        }
        assertTrue("the audit found the known variants", checked >= 2)
        for (dir in variants) {
            val file = File(dir, "fragment_toolbar.xml")
            if (!file.exists()) continue
            assertTrue("${dir.name}/fragment_toolbar.xml has the toolbar chip", file.readText().contains("@+id/toolbar_offline_chip"))
        }
    }

    @Test
    @Config(qualifiers = "land")
    fun theAlbumPageInLandscapeHasTheChip() {
        assertNotNull(FragmentAlbumPageBinding.inflate(inflater).offlineStatusChip)
    }

    @Test
    @Config(qualifiers = "land")
    fun thePlaylistPageInLandscapeHasTheChip() {
        assertNotNull(FragmentPlaylistPageBinding.inflate(inflater).offlineStatusChip)
    }

    @Test
    @Config(qualifiers = "sw600dp")
    fun theToolbarOnATabletHasTheChip() {
        val bind = FragmentToolbarBinding.inflate(inflater)
        assertNotNull(bind.toolbarOfflineChip)
        assertNotNull(bind.toolbarOfflineChip.root)
    }
}
