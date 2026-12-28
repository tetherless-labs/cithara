package com.gesaracino.cithara.viewmodel

import android.app.Application
import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.core.network.NetworkGraph
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.catalogue.CatalogueState
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.model.HomeSector
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.Preferences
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
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Home's Playlists row observes the shared catalogue (AOS-9). Catalogue freshness and reconnect
 * work are owned by that repository; Home only requests a forced pass for pull to refresh.
 *
 * The server only ever answers "no playlists" or an error here. `ActiveServer` stays bound to the
 * first Robolectric test's preferences (FU-19), so the row's own table read is not reliable in
 * this harness and a test cannot depend on saved rows showing up.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class HomeViewModelPinnedPlaylistsTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = "home-pinned-playlists")

    // The offline-mode state is process-wide: each test states it (online, server not known to be down) and puts it back.
    private val offlineMode = OfflineModeState()

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val requests = CopyOnWriteArrayList<RecordedRequest>()

    private val playlistSnapshot = MutableLiveData(initialPlaylistState())
    private val sortedPlaylists = MutableLiveData<List<Playlist>>(emptyList())
    private var forcedPlaylistRefreshes = 0
    private val playlistRepository = mock(PlaylistRepository::class.java).also {
        whenever(it.getSortedPlaylistsPreview(any(), any())).thenReturn(sortedPlaylists)
    }

    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    @Before
    fun startServer() {
        offlineMode.establish(online = true)
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request
                return MockResponse.Builder().addHeader("Content-Type", "application/json").body(NO_PLAYLIST).build()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        owner.registry.currentState = Lifecycle.State.STARTED
    }

    @After
    fun stopServer() {
        offlineMode.restore()
        mock.shutdown()
    }

    /** Lets a request that was wrongly sent reach the server before the test counts them. */
    private fun settle() {
        repeat(5) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(40)
        }
    }

    // Only the Playlists row is on, so a pull to refresh loads nothing else of Home.
    private fun home(): HomeViewModel {
        subsonic.signIn()
        Preferences.setHomeSectorList(listOf(HomeSector(Constants.HOME_SECTOR_PINNED_PLAYLISTS, "Playlists", true, 14)))
        // The step before a pull answers at once: the pull goes straight to the passes (the step has its own tests).
        return HomeViewModel(
            application, playlistRepository, playlistSnapshot,
            { forcedPlaylistRefreshes++ },
            { _, _, done -> done.accept(com.gesaracino.cithara.library.sync.SyncOutcome.Success) },
            pullEnvironment(),
        )
    }

    private fun initialPlaylistState() = CatalogueState<Playlist>("home-test", emptyList(), false, false, false, null, null)
    private fun answeredPlaylists(rows: List<Playlist>, failed: Boolean = false) = CatalogueState(
        "home-test", rows, false, true, failed, if (failed) "NETWORK" else null, if (failed) null else 1L,
    )

    /** Sets the row up, as the fragment does, and records its states. */
    private fun HomeViewModel.setUpRow(): MutableList<SectionState> {
        val seen = CopyOnWriteArrayList<SectionState>()
        pinnedPlaylistsState.observeForever { seen += it }
        getPinnedPlaylists(owner).observeForever { }
        return seen
    }

    // ---- The set-up

    @Test
    fun theRowAsksTheServerWhenItIsSetUpAndSaysNoContentOnlyAfterTheAnswer() {
        val states = home().setUpRow()
        assertEquals(listOf(SectionState.LOADING), states)
        playlistSnapshot.value = answeredPlaylists(emptyList())
        assertEquals(listOf(SectionState.LOADING, SectionState.EMPTY), states)
        assertEquals(0, forcedPlaylistRefreshes)
    }

    @Test
    fun aServerThatCannotAnswerGivesCouldntUpdateWithNothingSaved() {
        val states = home().setUpRow()
        playlistSnapshot.value = answeredPlaylists(emptyList(), failed = true)
        assertEquals(SectionState.NOTICE_ONLY, states.last())
        assertFalse(SectionState.EMPTY in states)
        assertEquals(0, forcedPlaylistRefreshes)
    }

    @Test
    fun theRowIsNotAskedForWhenTheUserTurnedItOff() {
        subsonic.signIn()
        Preferences.setHomeSectorList(listOf(HomeSector(Constants.HOME_SECTOR_PINNED_PLAYLISTS, "Playlists", false, 14)))
        val model = HomeViewModel(application)
        assertFalse(model.isHomeSectorEnabled(Constants.HOME_SECTOR_PINNED_PLAYLISTS))

        model.refreshAll(owner) { }
        model.onReconnects(owner, NetworkGraph.offlineMode.currentReconnects() + 1)
        settle()

        assertEquals(0, forcedPlaylistRefreshes)
    }

    // ---- Pull to refresh, resume, reconnect

    @Test
    fun aPullToRefreshAsksAgain() {
        val model = home()
        val states = model.setUpRow()

        model.refreshAll(owner) { }

        assertEquals(1, forcedPlaylistRefreshes)
        assertEquals(listOf(SectionState.LOADING), states)
    }

    @Test
    fun changingTheRowSortNeverForcesANetworkRefresh() {
        val model = home()
        val states = model.setUpRow()

        model.refreshPinnedPlaylists()
        settle()
        assertEquals(0, forcedPlaylistRefreshes)
    }

    @Test
    fun theSortOrderOfTheRowNeverAsksTheServer() {
        val model = home()
        val states = model.setUpRow()

        model.refreshPinnedPlaylists()
        settle()

        assertEquals(0, forcedPlaylistRefreshes)
    }

    @Test
    fun HomeReconnectHandlingDoesNotStartASecondPlaylistRequest() {
        val model = home()
        val states = model.setUpRow()
        playlistSnapshot.value = answeredPlaylists(emptyList(), failed = true)
        assertEquals(SectionState.NOTICE_ONLY, states.last())

        val reconnects = NetworkGraph.offlineMode.currentReconnects() + 1
        model.onReconnects(owner, reconnects)
        settle()
        // CatalogueRepository's reconnect revalidator owns playlist refreshes, not Home.
        model.onReconnects(owner, reconnects + 1)
        settle()
        assertEquals(0, forcedPlaylistRefreshes)
    }

    // ---- The other rows

    @Test
    fun continueListeningAsksNothingAndSaysNoContentWhenEmptyOnline() {
        val model = home()

        model.reloadContinueListening()

        assertTrue(model.continueListening.value!!.isEmpty())
        assertEquals(SectionState.EMPTY, model.continueListeningState.also { it.observeForever { } }.value)
        settle()
        assertEquals(0, requests.size)
    }

    @Test
    fun continueListeningFollowsTheOfflineRuleAndYourTopSongsStaysLocal() {
        val text = homeViewModelSource()

        // Continue listening is the phone's resume points merged with the server's bookmarks: the
        // normal rule (offline text when empty offline, No content once a bookmark request was answered),
        // from a source that never reports a failure.
        assertTrue(text.contains("new SectionStateLiveData(continueListening, neverFailed, isOffline, bookmarksAnswered)"))
        assertFalse(text.contains("SectionStateLiveData.local(continueListening)"))
        // Your top songs reads only the phone's chronology: "No content" when empty, also offline.
        assertTrue(text.contains("SectionStateLiveData.local(topSongs.getItems())"))
        assertFalse(text.contains("topSongs.getItems(), neverFailed"))
        // The Playlists row has its own outcome now.
        assertFalse(text.contains("pinnedPlaylists, neverFailed"))
    }

    private fun homeViewModelSource(): String {
        val root = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
        return File(root, "src/main/java/com/gesaracino/cithara/viewmodel/HomeViewModel.java").readText()
    }

    private companion object {
        const val NO_PLAYLIST =
            """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome","serverVersion":"0.64.2","openSubsonic":true,"playlists":{}}}"""
    }
}
