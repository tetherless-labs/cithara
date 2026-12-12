package com.gesaracino.cithara.viewmodel

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.databinding.FragmentHomeTabMusicBinding
import com.gesaracino.cithara.model.HomeSector
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.Preferences
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress

/**
 * The Radio stations section of Home was removed (AOS-12). A layout saved before then still names
 * it, and must load: the section is ignored, in Home, in the rearrange dialog and when the user
 * saves the layout again. The settings backup never held the layout.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class HomeRadioStationsRemovedTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private val application: Application = ApplicationProvider.getApplicationContext()

    @Before
    fun startServer() {
        mock.enqueue(MockResponse.Builder().code(500).build())
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        // No customised layout, as on a first run.
        Preferences.setHomeSectorList(null)
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }

    private val retired = Constants.HOME_SECTOR_RADIO_STATION

    /** The layout as the app wrote it before: Radio stations between Best of and Your top songs. */
    private val oldLayout = """[{"id":"HOME_SECTOR_DISCOVERY","sectorTitle":"Discovery","isVisible":true,"order":1},""" +
        """{"id":"HOME_SECTOR_BEST_OF","sectorTitle":"Best of","isVisible":true,"order":3},""" +
        """{"id":"HOME_SECTOR_RADIO_STATION","sectorTitle":"Radio stations","isVisible":true,"order":4},""" +
        """{"id":"HOME_SECTOR_TOP_SONGS","sectorTitle":"Your top songs","isVisible":false,"order":5},""" +
        """{"id":"HOME_SECTOR_CONTINUE_LISTENING","sectorTitle":"Continue listening","isVisible":true,"order":2}]"""

    private fun saveOldLayout() {
        App.getInstance().preferences.edit().putString("home_sector_list", oldLayout).commit()
    }

    // ---- Home

    @Test
    fun homeLoadsASavedLayoutThatNamesTheSectionAndIgnoresIt() {
        saveOldLayout()

        val home = HomeViewModel(application)

        assertEquals(
            listOf("HOME_SECTOR_DISCOVERY", "HOME_SECTOR_BEST_OF", "HOME_SECTOR_TOP_SONGS", "HOME_SECTOR_CONTINUE_LISTENING"),
            home.homeSectorList.map { it.id },
        )
        assertFalse(home.isHomeSectorEnabled(retired))
        // The others are as the user left them.
        assertTrue(home.isHomeSectorEnabled(Constants.HOME_SECTOR_BEST_OF))
        assertFalse(home.isHomeSectorEnabled(Constants.HOME_SECTOR_TOP_SONGS))
    }

    @Test
    fun homeWithoutASavedLayoutHasNoSavedList() {
        assertNull(HomeViewModel(application).homeSectorList)
    }

    @Test
    fun homeBuildsWithoutTheSectionsViews() {
        val themed = ContextThemeWrapper(application, R.style.AppTheme)
        val bind = FragmentHomeTabMusicBinding.inflate(LayoutInflater.from(themed), FrameLayout(themed), false)

        assertNotNull(bind.homeBestOfArtistSector)
        for (name in listOf("home_radio_artist_sector", "radio_artist_title_text_view", "radio_artist_notice", "radio_artist_recycler_view")) {
            assertEquals(name, 0, application.resources.getIdentifier(name, "id", application.packageName))
        }
    }

    // ---- The rearrange dialog

    @Test
    fun theRearrangeDialogDoesNotListTheSectionWithTheStandardLayout() {
        val dialog = HomeRearrangementViewModel(application)

        val ids = dialog.homeSectorList.map { it.id }

        assertFalse(retired in ids)
        assertEquals(15, ids.size)
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun theRearrangeDialogDoesNotListTheSectionWithASavedLayoutThatNamesIt() {
        saveOldLayout()

        val dialog = HomeRearrangementViewModel(application)

        assertEquals(
            listOf("HOME_SECTOR_DISCOVERY", "HOME_SECTOR_BEST_OF", "HOME_SECTOR_TOP_SONGS", "HOME_SECTOR_CONTINUE_LISTENING"),
            dialog.homeSectorList.map { it.id },
        )
    }

    @Test
    fun savingFromTheDialogWritesTheLayoutWithoutTheSection() {
        saveOldLayout()
        val dialog = HomeRearrangementViewModel(application)

        dialog.saveHomeSectorList(dialog.homeSectorList)

        val written = Preferences.getHomeSectorList()!!
        assertFalse(written, written.contains(retired))
        assertTrue(written.contains("HOME_SECTOR_TOP_SONGS"))
    }

    @Test
    fun aLayoutTheUserSavedIsKeptAsSavedWhenItNeverNamedTheSection() {
        val layout = listOf(
            HomeSector(Constants.HOME_SECTOR_SHARED, "Shares", true, 1),
            HomeSector(Constants.HOME_SECTOR_DISCOVERY, "Discovery", false, 2),
            HomeSector(Constants.HOME_SECTOR_CONTINUE_LISTENING, "Continue listening", true, 3),
        )
        Preferences.setHomeSectorList(layout)

        assertEquals(layout, HomeViewModel(application).homeSectorList)
        assertEquals(layout, HomeRearrangementViewModel(application).homeSectorList)
    }

    // ---- The source

    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }

    @Test
    fun noCodeOfHomeNamesTheSectionAnyMore() {
        val sources = mapOf(
            "HomeViewModel.java" to "src/main/java/com/gesaracino/cithara/viewmodel/HomeViewModel.java",
            "HomeTabMusicFragment.java" to "src/main/java/com/gesaracino/cithara/ui/fragment/HomeTabMusicFragment.java",
            "HomeRearrangementViewModel.java" to "src/main/java/com/gesaracino/cithara/viewmodel/HomeRearrangementViewModel.java",
        )
        for ((name, path) in sources) {
            val text = File(root, path).readText()
            assertFalse("$name still names the section", text.contains("HOME_SECTOR_RADIO_STATION"))
            assertFalse("$name still has the radio artists", text.contains("radioArtist") || text.contains("RadioArtists"))
        }
    }
}
