package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.model.HomeSector
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.Preferences
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * `HomeViewModel` wires [TopSongsSection] (whose queries and windows are in `TopSongsSectionTest`):
 * the pull to refresh moves the window only when the section is on, and the chosen period is kept
 * by the view model, not by the view.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class HomeViewModelTopSongsTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private val application: Application = ApplicationProvider.getApplicationContext()

    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Before
    fun startServer() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        owner.registry.currentState = Lifecycle.State.STARTED
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }

    private fun home(topSongsOn: Boolean): HomeViewModel {
        subsonic.signIn()
        Preferences.setHomeSectorList(listOf(HomeSector(Constants.HOME_SECTOR_TOP_SONGS, "Top songs", topSongsOn, 5)))
        return HomeViewModel(application)
    }

    @Test
    fun aPullToRefreshMovesTheWindowWhenTheSectionIsOn() {
        val model = home(topSongsOn = true)
        val before = model.topSongsSince

        Thread.sleep(30)
        model.refreshAll(owner) { }

        assertTrue("the window moved on from $before to ${model.topSongsSince}", model.topSongsSince > before)
    }

    @Test
    fun aPullToRefreshLeavesTheWindowAloneWhenTheSectionIsOff() {
        val model = home(topSongsOn = false)
        val before = model.topSongsSince

        Thread.sleep(30)
        model.refreshAll(owner) { }

        assertEquals(before, model.topSongsSince)
    }

    @Test
    fun theChosenPeriodSurvivesAViewMadeAgain() {
        val model = home(topSongsOn = true)
        assertEquals(TopSongsSection.PERIOD_WEEK, model.topSongsPeriod.value)

        model.changeChronologyPeriod(TopSongsSection.PERIOD_YEAR)
        // The fragment asks for the list again when its view is made again.
        model.getChronologySample(owner)

        assertEquals(TopSongsSection.PERIOD_YEAR, model.topSongsPeriod.value)
        val age = System.currentTimeMillis() - model.topSongsSince
        assertTrue("a window of a year, not $age ms", age in TimeUnit.DAYS.toMillis(365)..TimeUnit.DAYS.toMillis(365) + 60_000)
    }

    @Test
    fun theListAndTheStateComeFromTheSectionNotFromObserversInTheViewModel() {
        val root = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
        val text = File(root, "src/main/java/com/gesaracino/cithara/viewmodel/HomeViewModel.java").readText()

        assertTrue(text.contains("SectionStateLiveData.local(topSongs.getItems())"))
        assertFalse(text.contains("thisGridTopSong"))
        assertFalse(text.contains("chronologyRepository.getChronology(server"))
        assertFalse(text.contains(".observe(owner, thisGrid"))
    }
}
