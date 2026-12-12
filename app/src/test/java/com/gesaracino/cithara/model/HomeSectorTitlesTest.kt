package com.gesaracino.cithara.model

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.util.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** REM-074: the Home layout dialog names sections from their ids, not from the titles saved with the layout. */
@RunWith(AndroidJUnit4::class)
class HomeSectorTitlesTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    // A layout saved while English was active, in the stored format (titles included).
    private val englishLayout = """
        [{"id":"HOME_SECTOR_DISCOVERY","sectorTitle":"Discover","isVisible":true,"order":1},
         {"id":"HOME_SECTOR_BEST_OF","sectorTitle":"Best of","isVisible":false,"order":3},
         {"id":"HOME_SECTOR_UNKNOWN","sectorTitle":"Old name","isVisible":true,"order":4}]
    """.trimIndent()

    @Test
    @Config(qualifiers = "it")
    fun storedEnglishTitlesShowInItalian() {
        val layout = HomeSectorLayout.parse(englishLayout)!!

        assertEquals(context.getString(R.string.home_title_discovery), HomeSectorTitles.title(context, layout[0]))
        assertEquals("Scopri", HomeSectorTitles.title(context, layout[0]))
        assertEquals("Il meglio di", HomeSectorTitles.title(context, layout[1]))
    }

    @Test
    @Config(qualifiers = "en")
    fun theSameLayoutShowsEnglishInEnglish() {
        val layout = HomeSectorLayout.parse(englishLayout)!!

        assertEquals(context.getString(R.string.home_title_discovery), HomeSectorTitles.title(context, layout[0]))
    }

    @Test
    @Config(qualifiers = "it")
    fun anUnknownIdKeepsItsStoredTitle() {
        val layout = HomeSectorLayout.parse(englishLayout)!!

        assertNull(HomeSectorTitles.titleRes("HOME_SECTOR_UNKNOWN"))
        assertEquals("Old name", HomeSectorTitles.title(context, layout[2]))
    }

    @Test
    fun oldLayoutsStillLoadWithTheirVisibilityAndOrder() {
        val layout = HomeSectorLayout.parse(englishLayout)!!

        assertEquals(3, layout.size)
        assertEquals(false, layout[1].isVisible)
        assertEquals(3, layout[1].order)
    }

    @Test
    fun everyCurrentSectionHasATitle() {
        val ids = listOf(
            Constants.HOME_SECTOR_DISCOVERY, Constants.HOME_SECTOR_CONTINUE_LISTENING,
            Constants.HOME_SECTOR_MADE_FOR_YOU, Constants.HOME_SECTOR_BEST_OF,
            Constants.HOME_SECTOR_TOP_SONGS, Constants.HOME_SECTOR_STARRED_TRACKS,
            Constants.HOME_SECTOR_STARRED_ALBUMS, Constants.HOME_SECTOR_STARRED_ARTISTS,
            Constants.HOME_SECTOR_NEW_RELEASES, Constants.HOME_SECTOR_FLASHBACK,
            Constants.HOME_SECTOR_MOST_PLAYED, Constants.HOME_SECTOR_LAST_PLAYED,
            Constants.HOME_SECTOR_RECENTLY_ADDED, Constants.HOME_SECTOR_PINNED_PLAYLISTS,
            Constants.HOME_SECTOR_SHARED,
        )
        ids.forEach { assertEquals(it, true, HomeSectorTitles.titleRes(it) != null) }
    }
}
