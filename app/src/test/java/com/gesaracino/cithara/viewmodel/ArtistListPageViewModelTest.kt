package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.Observer
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.starred.StarredState
import com.gesaracino.cithara.library.sync.RefreshResult
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.util.Constants
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import java.util.function.Consumer

/**
 * The starred artists page on the shared screen code (OUX-2.01): the six states of the section
 * rule, the pull that reports one result, and the reload after a reconnect. The starred state and
 * the sync are scripted.
 */
class ArtistListPageViewModelTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val starred = MutableLiveData<StarredState<ArtistID3>>()
    private val offline = MutableLiveData(false)
    private var online = true
    private val forcedCallbacks = mutableListOf<Consumer<SyncOutcome>>()
    private var reloads = 0
    private val observers = mutableListOf<Pair<LiveData<*>, Observer<Any?>>>()

    private fun artist(id: String) = ArtistID3().apply { this.id = id }

    private fun starredState(items: List<ArtistID3>, failed: Boolean = false, settled: Boolean = true) =
        StarredState(items, failed, settled)

    private fun viewModel(reconnectsAtStart: Long = 0, title: String = Constants.ARTIST_STARRED) =
        ArtistListPageViewModel(
            mock(Application::class.java),
            { starred },
            { callback -> forcedCallbacks += callback },
            { reloads++ },
            offline,
            reconnectsAtStart,
            { done, backOnline -> backOnlines += backOnline; done.accept(online) },
        ).also { it.title = title }

    private val backOnlines = mutableListOf<Runnable>()

    @Test
    fun anOfflinePullEndsAtOnceAndForcesTheSyncQuietlyWhenTheServerAnswers() {
        online = false
        val vm = viewModel()
        vm.openList()
        val results = mutableListOf<RefreshResult>()

        vm.refresh { results += it }
        assertEquals(listOf(RefreshResult.OFFLINE), results)
        assertEquals(0, forcedCallbacks.size)

        backOnlines.single().run()
        assertEquals(1, forcedCallbacks.size)
        forcedCallbacks.single().accept(SyncOutcome.Failed(RemoteError.Network))
        assertEquals(listOf(RefreshResult.OFFLINE), results)
    }

    @Test
    fun aBackOnlineCallbackAfterTheModelIsClearedOrThePageChangedDoesNothing() {
        online = false
        val vm = viewModel()
        vm.openList()
        vm.refresh { }
        vm.title = Constants.ARTIST_DOWNLOADED
        vm.openList()
        backOnlines.removeAt(0).run()
        assertEquals(0, forcedCallbacks.size)

        vm.title = Constants.ARTIST_STARRED
        vm.openList()
        vm.refresh { }
        vm.onCleared()
        backOnlines.removeAt(0).run()
        assertEquals(0, forcedCallbacks.size)
    }

    private fun <T> LiveData<T>.record(): MutableList<T> {
        val seen = mutableListOf<T>()
        val observer = Observer<Any?> { @Suppress("UNCHECKED_CAST") seen += it as T }
        observeForever(observer)
        observers += this to observer
        return seen
    }

    @After
    fun tearDown() {
        observers.forEach { (live, observer) -> live.removeObserver(observer) }
    }

    // ---- the six states

    @Test
    fun loadingUntilTheStarredListIsSettled() {
        val vm = viewModel()
        val states = vm.artistsSectionState.record()
        vm.openList()

        assertEquals(SectionState.LOADING, states.last())
        starred.value = starredState(emptyList(), settled = false)
        assertEquals(SectionState.LOADING, states.last())
    }

    @Test
    fun theSavedArtistsAreData() {
        val vm = viewModel()
        val states = vm.artistsSectionState.record()
        val artists = vm.artistList.record()
        vm.openList()
        starred.value = starredState(listOf(artist("a"), artist("b")))

        assertEquals(SectionState.DATA, states.last())
        assertEquals(2, artists.last()!!.size)
    }

    @Test
    fun aFailedRefreshOverTheSavedArtistsOnlineAddsTheNotice() {
        val vm = viewModel()
        val states = vm.artistsSectionState.record()
        vm.openList()
        starred.value = starredState(listOf(artist("a")), failed = true)

        assertEquals(SectionState.DATA_WITH_NOTICE, states.last())
    }

    @Test
    fun noArtistsAndAFailedLoadOnlineIsTheNoticeOnly() {
        val vm = viewModel()
        val states = vm.artistsSectionState.record()
        vm.openList()
        starred.value = starredState(emptyList(), failed = true)

        assertEquals(SectionState.NOTICE_ONLY, states.last())
    }

    @Test
    fun aNeverLoadedListOfflineIsTheOfflineText() {
        offline.value = true
        val vm = viewModel()
        val states = vm.artistsSectionState.record()
        vm.openList()
        starred.value = starredState(emptyList(), failed = true)

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, states.last())
    }

    @Test
    fun anEmptyAnswerIsNoContentOnlineAndStillOffline() {
        val vm = viewModel()
        val states = vm.artistsSectionState.record()
        vm.openList()
        starred.value = starredState(emptyList())
        assertEquals(SectionState.EMPTY, states.last())

        offline.value = true
        assertEquals("a list known to be empty stays No content offline", SectionState.EMPTY, states.last())
    }

    @Test
    fun theDownloadedListIsLocalSoOfflineSaysNoContent() {
        offline.value = true
        val vm = viewModel(title = Constants.ARTIST_DOWNLOADED)
        val states = vm.artistsSectionState.record()
        vm.openList()

        assertEquals(SectionState.EMPTY, states.last())
    }

    @Test
    fun noListIsDeliveredBeforeTheStarredListIsSettled() {
        val vm = viewModel()
        val artists = vm.artistList.record()
        vm.openList()
        starred.value = starredState(listOf(artist("a")), settled = false)

        assertNull(artists.last())
    }

    // ---- the pull

    @Test
    fun aPullReportsOneResultWhenTheSyncEnds() {
        val vm = viewModel()
        vm.openList()
        val results = mutableListOf<RefreshResult>()

        vm.refresh { results += it }
        assertTrue("waits for the sync", results.isEmpty())
        assertEquals(1, forcedCallbacks.size)

        forcedCallbacks.single().accept(SyncOutcome.Success)
        assertEquals(listOf(RefreshResult.DONE), results)
    }

    @Test
    fun aFailedSyncIsReportedAsFailed() {
        val vm = viewModel()
        vm.openList()
        val results = mutableListOf<RefreshResult>()

        vm.refresh { results += it }
        forcedCallbacks.single().accept(SyncOutcome.Failed(RemoteError.Malformed))

        assertEquals(listOf(RefreshResult.FAILED), results)
    }

    @Test
    fun aPullWithoutAConnectionAsksNothingAndSaysOffline() {
        online = false
        val vm = viewModel()
        vm.openList()
        val results = mutableListOf<RefreshResult>()

        vm.refresh { results += it }

        assertEquals(listOf(RefreshResult.OFFLINE), results)
        assertTrue(forcedCallbacks.isEmpty())
    }

    @Test
    fun aPullThatArrivesWhileOneRunsJoinsIt() {
        val vm = viewModel()
        vm.openList()
        val results = mutableListOf<RefreshResult>()

        vm.refresh { results += it }
        vm.refresh { results += it }
        assertEquals("one sync for both", 1, forcedCallbacks.size)

        forcedCallbacks.single().accept(SyncOutcome.Success)
        assertEquals(listOf(RefreshResult.DONE, RefreshResult.DONE), results)
    }

    @Test
    fun theDownloadedListHasNothingToAsk() {
        val vm = viewModel(title = Constants.ARTIST_DOWNLOADED)
        vm.openList()
        val results = mutableListOf<RefreshResult>()

        vm.refresh { results += it }

        assertEquals(listOf(RefreshResult.DONE), results)
        assertTrue(forcedCallbacks.isEmpty())
    }

    // ---- the reconnect

    @Test
    fun backOnlineAfterAFailedLoadAsksAgain() {
        val vm = viewModel(reconnectsAtStart = 0)
        vm.artistsSectionState.record() // the page observes the state, which follows the starred list
        vm.openList()
        starred.value = starredState(emptyList(), failed = true)

        vm.onReconnects(1)
        assertEquals(1, reloads)

        vm.onReconnects(1)
        assertEquals("a rise counts once", 1, reloads)
    }

    @Test
    fun backOnlineAfterASuccessfulLoadLeavesItAlone() {
        val vm = viewModel(reconnectsAtStart = 0)
        vm.artistsSectionState.record()
        vm.openList()
        starred.value = starredState(listOf(artist("a")))

        vm.onReconnects(1)

        assertEquals(0, reloads)
    }
}
