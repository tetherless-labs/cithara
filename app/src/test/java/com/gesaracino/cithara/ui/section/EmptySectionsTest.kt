package com.gesaracino.cithara.ui.section

import android.app.Application
import android.content.Context
import android.util.AttributeSet
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.databinding.FragmentHomeTabMusicBinding
import com.gesaracino.cithara.databinding.FragmentLibraryBinding
import com.gesaracino.cithara.model.HomeSector
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.Preferences
import com.gesaracino.cithara.viewmodel.HomeViewModel
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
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
import java.util.concurrent.CopyOnWriteArrayList

/**
 * UX-050 (product decision): users always see empty sections, the Playlists section of the Home and
 * the Library tabs included. An account with no playlist gets the section, its title row and "See
 * all", and the centred "No content" in place of the list, exactly like any other section.
 *
 * A deterministic shared catalogue snapshot drives `SectionViews` on the real layout. The
 * fragments themselves need `MainActivity` and are covered as source (the last tests).
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class EmptySectionsTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = "empty-sections-test-server")

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val context: Context = ContextThemeWrapper(application, R.style.AppTheme)

    // The Library layout holds a <fragment> (the toolbar), which needs MainActivity: it is inflated
    // as an empty frame with the same id, the sections are what is under test.
    private fun libraryLayout(): FragmentLibraryBinding {
        val inflater = LayoutInflater.from(context).cloneInContext(context)
        inflater.factory2 = object : LayoutInflater.Factory2 {
            override fun onCreateView(parent: View?, name: String, context: Context, attrs: AttributeSet): View? {
                if (name != "fragment") return null
                return FrameLayout(context).apply {
                    id = attrs.getAttributeResourceValue("http://schemas.android.com/apk/res/android", "id", View.NO_ID)
                }
            }

            override fun onCreateView(name: String, context: Context, attrs: AttributeSet): View? = null
        }
        return FragmentLibraryBinding.inflate(inflater, FrameLayout(context), false)
    }
    private val requests = CopyOnWriteArrayList<RecordedRequest>()

    @Before
    fun startServer() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return MockResponse.Builder().addHeader("Content-Type", "application/json").body(EMPTY_PLAYLISTS).build()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }

    /** The same coherent catalogue state observed by the screens, with no server answer yet. */
    private fun playlistState(): Pair<MutableLiveData<com.gesaracino.cithara.library.catalogue.CatalogueState<com.gesaracino.cithara.subsonic.models.Playlist>>, MutableList<SectionState>> {
        val snapshot = MutableLiveData(com.gesaracino.cithara.library.catalogue.CatalogueState<com.gesaracino.cithara.subsonic.models.Playlist>(
            "s", emptyList(), false, false, false, null, null))
        val states = mutableListOf<SectionState>()
        SectionStateLiveData.catalogue(snapshot, MutableLiveData(false)).observeForever { states += it }
        return snapshot to states
    }

    // ---- Library

    @Test
    fun libraryShowsThePlaylistsSectionWithNoContentWhenTheAccountHasNoPlaylist() {
        val (snapshot, states) = playlistState()
        assertEquals(SectionState.LOADING, states.last())
        snapshot.value = snapshot.value!!.copy(settled = true, lastSuccessAt = 1L)
        assertEquals(SectionState.EMPTY, states.last())

        val bind = libraryLayout()
        SectionViews.apply(states.last(), bind.libraryPlaylistSector, bind.playlistRecyclerView, bind.playlistNotice)

        assertEquals(View.VISIBLE, bind.libraryPlaylistSector.visibility)
        assertEquals(View.VISIBLE, bind.playlistTitle.visibility)
        assertEquals("No content", bind.playlistNotice.text.toString())
        assertEquals(View.VISIBLE, bind.playlistNotice.visibility)
        assertEquals(View.GONE, bind.playlistRecyclerView.visibility)
        // "See all" is the only way to the catalogue in portrait.
        assertEquals(View.VISIBLE, bind.playlistCatalogueTextViewClickable.visibility)
        assertTrue(bind.playlistCatalogueTextViewClickable.isEnabled)
        assertTrue(bind.playlistCatalogueTextViewClickable.isClickable)
    }

    @Test
    fun libraryPlaylistsLoadingIsAlsoShownAndOfflineAndFailedBehaveLikeTheOtherSections() {
        val bind = libraryLayout()
        val expected = mapOf(
            SectionState.LOADING to R.string.section_loading,
            SectionState.UNAVAILABLE_OFFLINE to R.string.section_offline_nothing_saved,
            SectionState.NOTICE_ONLY to R.string.section_update_failed,
            SectionState.EMPTY to R.string.section_empty,
        )
        for ((state, text) in expected) {
            SectionViews.apply(state, bind.libraryPlaylistSector, bind.playlistRecyclerView, bind.playlistNotice)
            assertEquals("$state", View.VISIBLE, bind.libraryPlaylistSector.visibility)
            assertEquals("$state", context.getString(text), bind.playlistNotice.text.toString())
        }
    }

    // ---- Home

    @Test
    fun homeShowsThePlaylistsSectionWithNoContentWhenThereIsNoPlaylist() {
        val (snapshot, states) = playlistState()
        assertEquals(SectionState.LOADING, states.last())
        snapshot.value = snapshot.value!!.copy(settled = true, lastSuccessAt = 1L)
        assertEquals(SectionState.EMPTY, states.last())
        val bind = FragmentHomeTabMusicBinding.inflate(LayoutInflater.from(context), FrameLayout(context), false)
        SectionViews.apply(states.last(), bind.pinnedPlaylistsSector, bind.pinnedPlaylistsRecyclerView, bind.pinnedPlaylistsNotice)

        assertEquals(View.VISIBLE, bind.pinnedPlaylistsSector.visibility)
        assertEquals(View.VISIBLE, bind.pinnedPlaylistsTextView.visibility)
        assertEquals("No content", bind.pinnedPlaylistsNotice.text.toString())
        assertEquals(View.GONE, bind.pinnedPlaylistsRecyclerView.visibility)
        assertEquals(View.VISIBLE, bind.playlistCatalogueTextViewClickable.visibility)
        assertTrue(bind.playlistCatalogueTextViewClickable.isClickable)
    }

    @Test
    fun homeKeepsThePlaylistsSectionHiddenWhenTheUserSwitchedItOff() {
        subsonic.signIn()
        Preferences.setHomeSectorList(
            listOf(
                HomeSector(Constants.HOME_SECTOR_DISCOVERY, "Discovery", true, 1),
                HomeSector(Constants.HOME_SECTOR_PINNED_PLAYLISTS, "Playlists", false, 14),
            )
        )
        val model = HomeViewModel(application)
        assertFalse(model.isHomeSectorEnabled(Constants.HOME_SECTOR_PINNED_PLAYLISTS))
        assertTrue(model.isHomeSectorEnabled(Constants.HOME_SECTOR_DISCOVERY))

        // The layout starts hidden and the fragment does not set the section up (source, below).
        val bind = FragmentHomeTabMusicBinding.inflate(LayoutInflater.from(context), FrameLayout(context), false)
        assertEquals(View.GONE, bind.pinnedPlaylistsSector.visibility)
    }

    // ---- The fragments, as source

    private val root: File = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
    private val fragments = File(root, "src/main/java/com/gesaracino/cithara/ui/fragment")

    private fun source(name: String) = File(fragments, name).readText()

    /** A section view whose visibility a fragment sets itself, not through SectionViews. */
    private val ownVisibility = Regex("""(\w+Sector)\.setVisibility\(""")

    @Test
    fun noSectionOfHomeLibraryOrNewestPodcastsIsHiddenByAFragmentForBeingEmpty() {
        // The only sector a fragment hides itself is a setting: the Library's music folders.
        val allowed = mapOf("LibraryFragment.java" to setOf("libraryMusicFolderSector"))
        for (name in listOf("LibraryFragment.java", "HomeTabMusicFragment.java", "HomeTabPodcastFragment.java")) {
            val own = ownVisibility.findAll(source(name)).map { it.groupValues[1] }.toSet()
            val extra = own - (allowed[name] ?: emptySet())
            // The podcast channels sector is replaced by the tab's own empty state, see HomeTabPodcastFragment.
            val unexpected = if (name == "HomeTabPodcastFragment.java") extra - "homePodcastChannelsSector" else extra
            assertTrue("$name hides $unexpected itself", unexpected.isEmpty())
        }
    }

    @Test
    fun libraryAppliesThePlaylistStateAndOpensTheCatalogueFromSeeAll() {
        val text = source("LibraryFragment.java")
        // The five sections are drawn together, by LibraryViews, on every change of one of their states.
        assertTrue(text.contains("getPlaylistState().observe(getViewLifecycleOwner(), state -> showSections())"))
        assertTrue(text.contains("libraryViewModel.getPlaylistState().getValue()"))
        assertTrue(source("LibraryViews.kt").contains(
            "Section(playlists, bind.libraryPlaylistSector, bind.playlistRecyclerView, bind.playlistNotice)",
        ))
        assertTrue(text.contains("bind.playlistCatalogueTextViewClickable.setOnClickListener"))
        assertTrue(text.contains("R.id.action_libraryFragment_to_playlistCatalogueFragment"))
    }

    @Test
    fun homeAppliesThePinnedPlaylistsStateOnlyWhenTheSectorIsOn() {
        val text = source("HomeTabMusicFragment.java")
        val body = text.substringAfter("private void initPinnedPlaylistsView()").substringBefore("private void initSharesView()")
        assertTrue(body.trimStart().startsWith("{\n        if (!homeViewModel.isHomeSectorEnabled(Constants.HOME_SECTOR_PINNED_PLAYLISTS)) return;"))
        assertTrue(body.contains("observeSectionState(homeViewModel.getPinnedPlaylistsState(), bind.pinnedPlaylistsSector, bind.pinnedPlaylistsRecyclerView, bind.pinnedPlaylistsNotice)"))
        assertTrue(text.contains("bind.playlistCatalogueTextViewClickable.setOnClickListener"))
    }

    private companion object {
        const val EMPTY_PLAYLISTS =
            """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome","serverVersion":"0.64.2","openSubsonic":true,"playlists":{}}}"""
    }
}
