package com.gesaracino.cithara.viewmodel

import android.app.Application
import android.os.Looper
import com.gesaracino.cithara.App
import com.gesaracino.cithara.ui.section.SectionState
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.library.catalogue.CatalogueState
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.RefreshResult
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.model.HomeSector
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.Preferences
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import java.net.InetAddress
import java.util.function.Consumer

/**
 * The pull on Home that reports (OUX-1.04) and the Continue listening bookmark request: its
 * request is timed by the bookmark synchronizer, not here; a reconnect asks exactly once.
 * The steps that reach the network are scripted by the test.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class HomeViewModelManualRefreshTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = "home-manual-refresh")

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val prepares = mutableListOf<Consumer<Boolean>>()
    private val backOnlines = mutableListOf<Runnable>()
    private val playlistPasses = mutableListOf<Consumer<SyncOutcome>?>()
    private val bookmarkRequests = mutableListOf<Consumer<SyncOutcome>>()
    private val bookmarkForced = mutableListOf<Boolean>()
    private val playlistRepository = mock(PlaylistRepository::class.java).also {
        whenever(it.getSortedPlaylistsPreview(any(), any())).thenReturn(MutableLiveData(emptyList<Playlist>()))
    }
    private val snapshot = MutableLiveData(CatalogueState<Playlist>("home-test", emptyList(), false, false, false, null, null))

    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    // The offline-mode state is process-wide: each test states it (online, server not known to be down) and puts it back.
    private val offlineMode = OfflineModeState()

    @Before
    fun online() {
        offlineMode.establish(online = true)
    }

    @After
    fun stopServer() {
        offlineMode.restore()
        mock.shutdown()
    }

    private fun home(vararg enabled: String): HomeViewModel {
        mock.enqueue(MockResponse.Builder().build())
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        owner.registry.currentState = Lifecycle.State.STARTED
        subsonic.signIn()
        val sectors = listOf(Constants.HOME_SECTOR_PINNED_PLAYLISTS, Constants.HOME_SECTOR_CONTINUE_LISTENING, Constants.HOME_SECTOR_SHARED)
            .map { HomeSector(it, it, it in enabled, 1) }
        Preferences.setHomeSectorList(sectors)
        return HomeViewModel(
            application, playlistRepository, snapshot,
            { playlistPasses += it },
            { done, backOnline -> prepares += done; backOnlines += backOnline },
            { force, done -> bookmarkForced += force; bookmarkRequests += done },
        )
    }

    // ---- the pull that reports

    @Test
    fun aPullProbesFirstThenReportsTheOutcomeOfEachEnabledSectionOnce() {
        val model = home(Constants.HOME_SECTOR_PINNED_PLAYLISTS)
        val results = mutableListOf<RefreshResult>()

        model.refreshAll(owner) { results += it }
        assertEquals(0, playlistPasses.size)
        prepares.removeAt(0).accept(true)
        assertEquals(1, playlistPasses.size)
        assertTrue(results.isEmpty())
        playlistPasses.single()!!.accept(SyncOutcome.Failed(RemoteError.Http(500)))
        assertEquals(listOf(RefreshResult.FAILED), results)

        model.refreshAll(owner) { results += it }
        prepares.removeAt(0).accept(true)
        playlistPasses.last()!!.accept(SyncOutcome.Success)
        assertEquals(listOf(RefreshResult.FAILED, RefreshResult.DONE), results)
    }

    @Test
    fun theCallersWaitReachesTheStepBeforeAndOnForcingRunsOnlyWhenOnline() {
        mock.enqueue(MockResponse.Builder().build())
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        owner.registry.currentState = Lifecycle.State.STARTED
        subsonic.signIn()
        Preferences.setHomeSectorList(listOf(HomeSector(Constants.HOME_SECTOR_PINNED_PLAYLISTS, "p", true, 1)))
        val waits = mutableListOf<Long>()
        val answers = mutableListOf<Consumer<Boolean>>()
        val model = HomeViewModel(
            application, playlistRepository, snapshot,
            { playlistPasses += it },
            HomeViewModel.Prepare { done, _, waitMillis -> answers += done; waits += waitMillis },
            { force, done -> bookmarkForced += force; bookmarkRequests += done },
        )
        var forcing = 0

        model.refreshAll(owner, 2_650L, { forcing++ }) { }
        answers.removeAt(0).accept(false)
        assertEquals(0, forcing)
        model.refreshAll(owner, 1_000L, { forcing++ }) { }
        answers.removeAt(0).accept(true)

        assertEquals(listOf(2_650L, 1_000L), waits)
        assertEquals(1, forcing)
    }

    @Test
    fun aPullWithoutANetworkAsksNothingAndReportsOffline() {
        val model = home(Constants.HOME_SECTOR_PINNED_PLAYLISTS)
        val results = mutableListOf<RefreshResult>()

        model.refreshAll(owner) { results += it }
        prepares.removeAt(0).accept(false)

        assertEquals(listOf(RefreshResult.OFFLINE), results)
        assertEquals(0, playlistPasses.size)
    }

    @Test
    fun anOfflinePullEndsAtOnceThenTheEnabledSectionsAreForcedQuietlyWhenTheServerAnswers() {
        val model = home(Constants.HOME_SECTOR_PINNED_PLAYLISTS)
        val results = mutableListOf<RefreshResult>()

        model.refreshAll(owner) { results += it }
        prepares.removeAt(0).accept(false)
        assertEquals(listOf(RefreshResult.OFFLINE), results)
        assertEquals(0, playlistPasses.size)

        backOnlines.single().run()
        assertEquals(1, playlistPasses.size)
        playlistPasses.single()!!.accept(SyncOutcome.Failed(RemoteError.Http(500)))
        assertEquals(listOf(RefreshResult.OFFLINE), results)
    }

    @Test
    fun aBackOnlineCallbackAfterTheModelIsClearedDoesNothing() {
        val model = home(Constants.HOME_SECTOR_PINNED_PLAYLISTS)
        model.refreshAll(owner) { }
        prepares.removeAt(0).accept(false)
        model.onCleared()

        backOnlines.single().run()

        assertEquals(0, playlistPasses.size)
    }

    @Test
    fun anOfflineSkipOfASectionIsOfflineAndFailedBeatsOffline() {
        val model = home(Constants.HOME_SECTOR_PINNED_PLAYLISTS)
        val results = mutableListOf<RefreshResult>()

        model.refreshAll(owner) { results += it }
        prepares.removeAt(0).accept(true)
        playlistPasses.single()!!.accept(SyncOutcome.Skipped("offline"))

        assertEquals(listOf(RefreshResult.OFFLINE), results)
    }

    @Test
    fun withNothingEnabledThePullIsDoneAtOnce() {
        val model = home()
        val results = mutableListOf<RefreshResult>()

        model.refreshAll(owner) { results += it }
        prepares.removeAt(0).accept(true)

        assertEquals(listOf(RefreshResult.DONE), results)
    }

    // ---- the shares part

    private fun pullSharesPart(answer: MockResponse): Triple<List<RefreshResult>, HomeViewModel, List<SectionState>> {
        // Queued before home() adds its own empty answer, so it is the one the shares request gets.
        mock.enqueue(answer)
        val model = home(Constants.HOME_SECTOR_SHARED)
        App.getInstance().preferences.edit().putBoolean("share", true).commit()
        val states = mutableListOf<SectionState>()
        model.sharesState.observeForever { states += it }
        val results = mutableListOf<RefreshResult>()
        model.refreshAll(owner) { results += it }
        prepares.removeAt(0).accept(true)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (results.isEmpty() && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
        return Triple(results, model, states)
    }

    /** A pull of the shares part that the server answered without a list: said by the section, never as "No content". */
    private fun assertPullSaysNoList(answer: MockResponse) {
        val (results, model, states) = pullSharesPart(answer)

        assertEquals(listOf(RefreshResult.NO_LIST), results)
        assertTrue(states.toString(), states.last() != SectionState.EMPTY)
        var noList: Boolean? = null
        model.sharesAnsweredWithoutList.observeForever { noList = it }
        assertEquals(true, noList)
    }

    @Test
    fun aSharesLoadAnsweredAsMissingMakesThePullSayNoListAndTheSectionNotEmpty() =
        assertPullSaysNoList(MockResponse.Builder().code(501).build())

    @Test
    fun aSharesLoadAnsweredWithoutItsContainerMakesThePullSayNoListAndTheSectionNotEmpty() =
        assertPullSaysNoList(MockResponse.Builder().addHeader("Content-Type", "application/json")
            .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""").build())

    @Test
    fun anEmptyShareListMakesThePullDoneAndTheSectionEmpty() {
        val (results, _, states) = pullSharesPart(
            MockResponse.Builder().addHeader("Content-Type", "application/json").body("""{"subsonic-response":{"status":"ok","version":"1.16.1","shares":{}}}""").build())

        assertEquals(listOf(RefreshResult.DONE), results)
        assertEquals(SectionState.EMPTY, states.last())
    }

    @Test
    fun aSharesLoadAnsweredWithAServerErrorMakesThePullSayNoList() =
        assertPullSaysNoList(MockResponse.Builder().code(500).build())

    @Test
    fun aSharesLoadWithNoAnswerMakesThePullFailedAndTheSectionFailed() {
        try {
            val (results, _, states) = pullSharesPart(
                MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build())

            assertEquals(listOf(RefreshResult.FAILED), results)
            assertTrue(states.toString(), states.last() != SectionState.EMPTY)
        } finally {
            // The cut connection marks the server unreachable for the process.
            OfflineModeState().forgetServer()
        }
    }

    // ---- the bookmarks (SCR-15)

    // The freshness window, the failure cool-down and the single flight of the bookmark read are
    // the synchronizer's (BookmarkSynchronizerTest); the ViewModel holds nothing back, it passes force on.
    @Test
    fun everyCallPassesItsForceFlagOnAndTheViewModelHoldsNothingBack() {
        val model = home(Constants.HOME_SECTOR_CONTINUE_LISTENING)

        model.syncBookmarks(false, null)
        model.syncBookmarks(false, null)
        model.syncBookmarks(true, null)
        bookmarkRequests.forEach { it.accept(SyncOutcome.Success) }
        model.syncBookmarks(false, null)
        model.syncBookmarks(true, null)

        assertEquals(listOf(false, false, true, false, true), bookmarkForced)
    }

    // The known-empty input of the row is private; online an empty row is "No content" whatever the
    // flag says, so the flag itself is read (no production accessor only for this test).
    private fun bookmarksAnswered(model: HomeViewModel): Boolean {
        val field = HomeViewModel::class.java.getDeclaredField("bookmarksAnswered").apply { isAccessible = true }
        return (field.get(model) as androidx.lifecycle.LiveData<*>).value == true
    }

    @Test
    fun anAnsweredRequestSetsTheKnownEmptyInputAndAFailedOneDoesNot() {
        val model = home(Constants.HOME_SECTOR_CONTINUE_LISTENING)
        assertEquals(false, bookmarksAnswered(model))

        model.syncBookmarks(false, null)
        bookmarkRequests.removeAt(0).accept(SyncOutcome.Failed(RemoteError.Network))
        assertEquals(false, bookmarksAnswered(model))

        var synced = 0
        model.syncBookmarks(false) { synced++ }
        bookmarkRequests.removeAt(0).accept(SyncOutcome.Success)
        assertEquals(1, synced)
        assertEquals(true, bookmarksAnswered(model))
    }

    @Test
    fun aFreshSkipSetsTheKnownEmptyInputButOtherSkipsAndFailuresDoNot() {
        val model = home(Constants.HOME_SECTOR_CONTINUE_LISTENING)
        for (outcome in listOf(SyncOutcome.Skipped("offline"), SyncOutcome.Skipped("cooldown"),
            SyncOutcome.Skipped("server-changed"), SyncOutcome.Failed(RemoteError.Http(501)))) {
            model.syncBookmarks(false, null)
            bookmarkRequests.removeAt(0).accept(outcome)
            assertEquals(outcome.toString(), false, bookmarksAnswered(model))
        }
        model.syncBookmarks(false, null)
        bookmarkRequests.removeAt(0).accept(SyncOutcome.Skipped("fresh"))
        assertEquals(true, bookmarksAnswered(model))
    }

    // ---- the bookmarks part of the pull

    @Test
    fun anOfflinePullWithContinueListeningMakesNoBookmarkRequest() {
        val model = home(Constants.HOME_SECTOR_CONTINUE_LISTENING)
        val results = mutableListOf<RefreshResult>()

        model.refreshAll(owner) { results += it }
        prepares.removeAt(0).accept(false)

        assertEquals(listOf(RefreshResult.OFFLINE), results)
        assertEquals(0, bookmarkRequests.size)
    }

    @Test
    fun anOnlinePullMakesExactlyOneForcedBookmarkRequestAndItsAnswerCountsDone() {
        val model = home(Constants.HOME_SECTOR_CONTINUE_LISTENING)
        val results = mutableListOf<RefreshResult>()

        model.refreshAll(owner) { results += it }
        prepares.removeAt(0).accept(true)
        assertEquals(1, bookmarkRequests.size)
        assertEquals(listOf(true), bookmarkForced)
        assertTrue(results.isEmpty())
        bookmarkRequests.removeAt(0).accept(SyncOutcome.Success)

        assertEquals(listOf(RefreshResult.DONE), results)
    }

    private fun pullBookmarkPart(outcome: SyncOutcome): RefreshResult {
        val model = home(Constants.HOME_SECTOR_CONTINUE_LISTENING)
        val results = mutableListOf<RefreshResult>()
        model.refreshAll(owner) { results += it }
        prepares.removeAt(0).accept(true)
        bookmarkRequests.removeAt(0).accept(outcome)
        return results.single()
    }

    @Test
    fun theBookmarksPartOfThePullReportsTheClassifiedOutcome() {
        assertEquals(RefreshResult.FAILED, pullBookmarkPart(SyncOutcome.Failed(RemoteError.Http(501))))
        assertEquals(RefreshResult.DONE, pullBookmarkPart(SyncOutcome.Skipped("server-changed")))
        assertEquals(RefreshResult.FAILED, pullBookmarkPart(SyncOutcome.Failed(RemoteError.Network)))
        assertEquals(RefreshResult.OFFLINE, pullBookmarkPart(SyncOutcome.Skipped(RefreshResult.OFFLINE_REASON)))
    }

    @Test
    fun aBookmarkRequestThatWasNotAnsweredMakesThePullFailed() {
        val model = home(Constants.HOME_SECTOR_CONTINUE_LISTENING)
        val results = mutableListOf<RefreshResult>()

        model.refreshAll(owner) { results += it }
        prepares.removeAt(0).accept(true)
        bookmarkRequests.removeAt(0).accept(SyncOutcome.Failed(RemoteError.Network))

        assertEquals(listOf(RefreshResult.FAILED), results)
    }

    @Test
    fun aPullWithContinueListeningOffMakesNoBookmarkRequest() {
        val model = home(Constants.HOME_SECTOR_PINNED_PLAYLISTS)

        model.refreshAll(owner) { }
        prepares.removeAt(0).accept(true)

        assertEquals(0, bookmarkRequests.size)
    }

    @Test
    fun homeOpenedOfflineThenAReconnectSendsExactlyOneBookmarkRequest() {
        val model = home(Constants.HOME_SECTOR_CONTINUE_LISTENING)
        // Opened offline: the request at set-up failed.
        model.syncBookmarks(false, null)
        bookmarkRequests.removeAt(0).accept(SyncOutcome.Failed(RemoteError.Network))

        val reconnects = NetworkGraph.offlineMode.currentReconnects() + 1
        model.onReconnects(owner, reconnects)
        assertEquals(1, bookmarkRequests.size)
        bookmarkRequests.removeAt(0).accept(SyncOutcome.Success)

        // The same count again is not a new reconnect.
        model.onReconnects(owner, reconnects)
        assertEquals(0, bookmarkRequests.size)
    }

    @Test
    fun aReconnectAsksNoBookmarksWhenContinueListeningIsOff() {
        val model = home(Constants.HOME_SECTOR_PINNED_PLAYLISTS)

        model.onReconnects(owner, NetworkGraph.offlineMode.currentReconnects() + 1)

        assertEquals(0, bookmarkRequests.size)
    }
}
