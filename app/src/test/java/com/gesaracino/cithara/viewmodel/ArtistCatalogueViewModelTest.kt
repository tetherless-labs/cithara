package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.gesaracino.cithara.library.album.CatalogueMode
import com.gesaracino.cithara.library.artist.ArtistCatalogueSource
import com.gesaracino.cithara.library.artist.ArtistCatalogueUiState
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.Freshness
import com.gesaracino.cithara.library.sync.RefreshResult
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.testutil.MainDispatcherRule
import com.gesaracino.cithara.ui.section.SectionState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock

/** The artist catalogue screen state: reload, refresh, the swipe spinner, what the screen shows (the section rule) and the reconnect refresh. */
class ArtistCatalogueViewModelTest {

    @get:Rule(order = 0)
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    @get:Rule(order = 1)
    val mainDispatcherRule = MainDispatcherRule()

    private class FakeSource(initial: ArtistCatalogueUiState) : ArtistCatalogueSource {
        val states = MutableStateFlow(initial)
        var reloadEmissions = 0
        val refreshCalls = mutableListOf<Boolean>()
        var refreshGate: CompletableDeferred<Unit>? = null
        var outcome: SyncOutcome = SyncOutcome.Success

        override fun observeArtistIndex(reload: Flow<Unit>): Flow<ArtistCatalogueUiState> =
            combine(states, reload) { state, _ ->
                reloadEmissions++
                state
            }

        override suspend fun refreshArtistIndex(force: Boolean): SyncOutcome {
            refreshCalls += force
            refreshGate?.await()
            return outcome
        }
    }

    private class Recorder<T>(private val liveData: LiveData<T>) {
        val values = mutableListOf<T>()
        private val observer = Observer<T> { values += it }

        init {
            liveData.observeForever(observer)
        }

        fun close() = liveData.removeObserver(observer)
    }

    private val recorders = mutableListOf<Recorder<*>>()

    @After
    fun tearDown() {
        recorders.forEach { it.close() }
    }

    private fun <T> LiveData<T>.record(): Recorder<T> = Recorder(this).also { recorders += it }

    private fun artist(id: String) = ArtistID3().apply { this.id = id }

    private fun state(
        artists: List<ArtistID3> = emptyList(),
        refreshing: Boolean = false,
        mode: CatalogueMode = CatalogueMode.CACHED,
        errorCode: String? = null,
    ) = ArtistCatalogueUiState(
        mode = mode,
        artists = artists,
        isRefreshing = refreshing,
        freshness = Freshness.FRESH,
        lastSuccessAt = 1_000L,
        lastErrorCode = errorCode,
    )

    private val offline = MutableStateFlow(false)

    private fun viewModel(source: ArtistCatalogueSource) =
        // The server is reachable: the pull goes straight to the source (the probe has its own tests below).
        ArtistCatalogueViewModel(mock(Application::class.java), source, offline, 0L, "a", mapOf("a" to 3L), null) { true }

    // ---- the pull that reports (OUX-1.04): probes first, one result per pull

    private fun reportingViewModel(source: ArtistCatalogueSource, online: Boolean, prepared: MutableList<Unit> = mutableListOf()) =
        ArtistCatalogueViewModel(mock(Application::class.java), source, offline, 0L, "a", mapOf("a" to 3L), null) {
            prepared += Unit
            online
        }

    @Test
    fun aReportingPullPreparesThenForcesOnceAndReportsTheOutcome() {
        val source = FakeSource(state())
        val prepared = mutableListOf<Unit>()
        val vm = reportingViewModel(source, online = true, prepared)
        vm.getUiState().record()
        val results = mutableListOf<RefreshResult>()

        vm.refresh { results += it }
        assertEquals(listOf(RefreshResult.DONE), results)
        assertEquals(1, prepared.size)
        assertEquals(listOf(true), source.refreshCalls)

        source.outcome = SyncOutcome.Failed(RemoteError.Http(500))
        vm.refresh { results += it }
        source.outcome = SyncOutcome.Failed(RemoteError.UnsupportedOperation)
        vm.refresh { results += it }
        source.outcome = SyncOutcome.Skipped("offline")
        vm.refresh { results += it }
        assertEquals(listOf(RefreshResult.DONE, RefreshResult.FAILED, RefreshResult.DONE, RefreshResult.OFFLINE), results)
        assertEquals(false, vm.getSwipeRefreshing().value)
    }

    @Test
    fun aReportingPullThatIsNotOnlineSendsNothingAndReportsOffline() {
        val source = FakeSource(state())
        val vm = reportingViewModel(source, online = false)
        vm.getUiState().record()
        val results = mutableListOf<RefreshResult>()

        vm.refresh { results += it }

        assertEquals(listOf(RefreshResult.OFFLINE), results)
        assertEquals(emptyList<Boolean>(), source.refreshCalls)
    }

    @Test
    fun aReportingPullDuringAPullJoinsItAndEachCallerGetsOneResult() {
        val source = FakeSource(state())
        val gate = CompletableDeferred<Unit>()
        source.refreshGate = gate
        val vm = reportingViewModel(source, online = true)
        vm.getUiState().record()
        val first = mutableListOf<RefreshResult>()
        val second = mutableListOf<RefreshResult>()

        vm.refresh { first += it }
        vm.refresh { second += it }
        assertEquals(1, source.refreshCalls.size)
        gate.complete(Unit)

        assertEquals(listOf(RefreshResult.DONE), first)
        assertEquals(listOf(RefreshResult.DONE), second)
        assertEquals(false, vm.getSwipeRefreshing().value)
    }

    // ---- the server is marked unreachable: offline at once, the check goes on in the background (PULL-1)

    private fun unreachableViewModel(source: ArtistCatalogueSource, backOnline: MutableList<() -> Unit>) =
        ArtistCatalogueViewModel(mock(Application::class.java), source, offline, 0L, "a", mapOf("a" to 3L), null) { callback ->
            backOnline += callback
            false
        }

    @Test
    fun anUnreachablePullEndsOfflineAtOnceThenRefreshesQuietlyWhenTheServerAnswers() {
        val source = FakeSource(state())
        val callbacks = mutableListOf<() -> Unit>()
        val vm = unreachableViewModel(source, callbacks)
        vm.getUiState().record()
        val swipe = vm.getSwipeRefreshing().record()
        val results = mutableListOf<RefreshResult>()

        vm.refresh { results += it }

        assertEquals(listOf(RefreshResult.OFFLINE), results)
        assertEquals(false, vm.getSwipeRefreshing().value)
        assertEquals(emptyList<Boolean>(), source.refreshCalls)

        val swipeBefore = swipe.values.size
        callbacks.single().invoke()

        assertEquals(listOf(true), source.refreshCalls)
        assertEquals(listOf(RefreshResult.OFFLINE), results)
        assertEquals(swipeBefore, swipe.values.size)
        assertEquals(false, vm.getSwipeRefreshing().value)
    }

    @Test
    fun aBackOnlineCallbackAfterTheModelIsClearedDoesNothing() {
        val source = FakeSource(state())
        val callbacks = mutableListOf<() -> Unit>()
        val store = ViewModelStore()
        val vm = ViewModelProvider(store, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = unreachableViewModel(source, callbacks) as T
        })[ArtistCatalogueViewModel::class.java]
        vm.getUiState().record()
        vm.refresh { }

        store.clear()
        callbacks.single().invoke()

        assertEquals(emptyList<Boolean>(), source.refreshCalls)
    }

    @Test
    fun folderSwitchReloadsOnceAndForcesOnlyOnline() {
        val source = FakeSource(state())
        val vm = viewModel(source)
        vm.getUiState().record()
        vm.onMusicFolderChanged(null)
        assertEquals(1, source.reloadEmissions)
        vm.onMusicFolderChanged("one")
        assertEquals(2, source.reloadEmissions)
        assertEquals(listOf(true), source.refreshCalls)
        vm.onMusicFolderChanged("one")
        assertEquals(2, source.reloadEmissions)
        offline.value = true
        vm.onMusicFolderChanged("two")
        assertEquals(3, source.reloadEmissions)
        assertEquals(listOf(true), source.refreshCalls)
        offline.value = false
        vm.onReconnects(1L)
        assertEquals(3, source.reloadEmissions)
        assertEquals(listOf(true, true), source.refreshCalls)
    }

    @Test
    fun serverChangeReloadsOnlyNetworkModeWithoutReplayingCounts() {
        val source = FakeSource(state(mode = CatalogueMode.NETWORK_ONLY))
        val vm = viewModel(source)
        vm.getUiState().record()
        vm.onServerChanges("a", mapOf("a" to 3L))
        assertEquals(1, source.reloadEmissions)
        vm.onServerChanges("a", mapOf("a" to 4L))
        assertEquals(2, source.reloadEmissions)
        vm.onServerChanges("a", mapOf("a" to 4L))
        vm.onServerChanges("b", mapOf("b" to 9L))
        assertEquals(2, source.reloadEmissions)
        source.states.value = state(mode = CatalogueMode.CACHED)
        val before = source.reloadEmissions
        vm.onServerChanges("b", mapOf("b" to 10L))
        assertEquals(before, source.reloadEmissions)
    }

    @Test
    fun loadArtists_emitsTheReloadTriggerAgain() {
        val source = FakeSource(state(artists = listOf(artist("a"))))
        val vm = viewModel(source)
        vm.getUiState().record()
        assertEquals(1, source.reloadEmissions)

        vm.loadArtists()

        assertEquals(2, source.reloadEmissions)
    }

    @Test
    fun refresh_forcesTheIndexSyncOnce() {
        val source = FakeSource(state(artists = listOf(artist("a"))))
        val vm = viewModel(source)
        vm.getUiState().record()

        vm.refresh { }

        assertEquals(listOf(true), source.refreshCalls)
    }

    @Test
    fun refresh_inNetworkOnlyModeReloadsAndDoesNotCallRefreshArtistIndex() {
        val source = FakeSource(state(artists = listOf(artist("a")), mode = CatalogueMode.NETWORK_ONLY))
        val vm = viewModel(source)
        vm.getUiState().record()
        val swipe = vm.getSwipeRefreshing().record()
        assertEquals(1, source.reloadEmissions)

        vm.refresh { }

        assertEquals(2, source.reloadEmissions)
        assertTrue(source.refreshCalls.isEmpty())
        assertEquals(false, swipe.values.last())
    }

    @Test
    fun refresh_withoutSessionOnlyStopsTheSpinner() {
        val source = FakeSource(state(mode = CatalogueMode.NO_SESSION))
        val vm = viewModel(source)
        vm.getUiState().record()
        val swipe = vm.getSwipeRefreshing().record()

        vm.refresh { }

        assertEquals(1, source.reloadEmissions)
        assertTrue(source.refreshCalls.isEmpty())
        assertEquals(false, swipe.values.last())
    }

    @Test
    fun refresh_whileOneRunsIsIgnored() {
        val source = FakeSource(state(artists = listOf(artist("a"))))
        val vm = viewModel(source)
        vm.getUiState().record()
        val gate = CompletableDeferred<Unit>()
        source.refreshGate = gate

        vm.refresh { }
        vm.refresh { }

        assertEquals(listOf(true), source.refreshCalls)
        gate.complete(Unit)
    }

    @Test
    fun applicationConstructorExistsForViewModelProvider() {
        val constructor = ArtistCatalogueViewModel::class.java.getConstructor(Application::class.java)
        assertNotNull(constructor)
    }

    @Test
    fun swipeRefreshing_returnsToFalseAfterRefreshEvenWhenTheStateNeverChanges() {
        val source = FakeSource(state(artists = listOf(artist("a"))))
        val vm = viewModel(source)
        val swipe = vm.getSwipeRefreshing().record()
        assertEquals(false, swipe.values.last())

        val gate = CompletableDeferred<Unit>()
        source.refreshGate = gate
        vm.refresh { }
        assertEquals(true, swipe.values.last())

        gate.complete(Unit)
        assertEquals(false, swipe.values.last())
        assertTrue(swipe.values.contains(true))
    }

    @Test
    fun swipeRefreshing_stopsEvenWhenTheRefreshCompletesWithoutSuspending() {
        val source = FakeSource(state(artists = listOf(artist("a"))))
        val vm = viewModel(source)
        val swipe = vm.getSwipeRefreshing().record()

        vm.refresh { }

        // The last value written is false, so SwipeRefreshLayout, which sets itself refreshing
        // on the gesture, is always told to stop.
        assertEquals(false, swipe.values.last())
        assertEquals(listOf(true), source.refreshCalls)
    }

    @Test
    fun swipeRefreshing_isTheLoadingIndicatorEvenWithAnEmptyList() {
        val source = FakeSource(state(refreshing = true))
        val swipe = viewModel(source).getSwipeRefreshing().record()
        assertEquals(true, swipe.values.last())

        source.states.value = state(artists = listOf(artist("a")), refreshing = true)
        assertEquals(true, swipe.values.last())

        source.states.value = state(artists = listOf(artist("a")), refreshing = false)
        assertEquals(false, swipe.values.last())

        source.states.value = state(artists = emptyList(), refreshing = true)
        assertEquals(true, swipe.values.last())
    }

    @Test
    fun artistList_followsTheStateAndDoesNotEmitAgainForAStateOnlyChange() {
        val artists = listOf(artist("a"), artist("b"))
        val source = FakeSource(state(artists = artists, refreshing = true))
        val list = viewModel(source).getArtistList().record()
        assertEquals(artists, list.values.last())
        val baseline = list.values.size

        source.states.value = state(artists = artists, refreshing = false)
        assertEquals(baseline, list.values.size)

        source.states.value = state(artists = artists + artist("c"), refreshing = false)
        assertEquals(baseline + 1, list.values.size)
        assertEquals(3, list.values.last().size)
    }

    // ---- the screen follows the one section rule (OFM-1): one test per row of the table

    private fun artistState(vm: ArtistCatalogueViewModel) = vm.getState().record()

    private fun never(s: ArtistCatalogueUiState) = s.copy(freshness = Freshness.NEVER, lastSuccessAt = null)

    @Test
    fun screenState_savedListShowsTheListOnlineAndOffline() {
        val source = FakeSource(state(artists = listOf(artist("a"))))
        val seen = artistState(viewModel(source))
        assertEquals(SectionState.DATA, seen.values.last())

        offline.value = true
        assertEquals(SectionState.DATA, seen.values.last())
    }

    @Test
    fun screenState_savedListWhoseRefreshFailedOnlineShowsTheListAndCouldntUpdate() {
        val saved = state(artists = listOf(artist("a")))
        val source = FakeSource(saved.copy(lastErrorCode = "NETWORK"))
        val seen = artistState(viewModel(source))
        assertEquals(SectionState.DATA_WITH_NOTICE, seen.values.last())

        // A sign-in failure says the same, not a line of its own.
        source.states.value = saved.copy(lastErrorCode = "AUTH")
        assertEquals(SectionState.DATA_WITH_NOTICE, seen.values.last())

        // Offline the toolbar chip already says it: the list, no notice.
        offline.value = true
        assertEquals(SectionState.DATA, seen.values.last())
    }

    @Test
    fun screenState_nothingSavedOfflineIsTheOfflineMessageAtOnceWithoutWaitingForTheRequest() {
        offline.value = true
        // The first load is still running: nothing is waited for.
        val source = FakeSource(never(state(refreshing = true)))
        val seen = artistState(viewModel(source))

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, seen.values.last())

        // Also after the load failed.
        source.states.value = never(state()).copy(lastErrorCode = "NETWORK")
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, seen.values.last())
    }

    @Test
    fun screenState_nothingSavedOnlineWhoseLoadFailedIsCouldntUpdate() {
        for (code in listOf("NETWORK", "AUTH", "HTTP_500")) {
            val source = FakeSource(never(state()).copy(lastErrorCode = code))
            val seen = artistState(viewModel(source))
            assertEquals(code, SectionState.NOTICE_ONLY, seen.values.last())
        }
    }

    @Test
    fun screenState_nothingSavedOnlineWhoseLoadFailedInTheNetworkOnlyModeIsCouldntUpdate() {
        val source = FakeSource(never(state(mode = CatalogueMode.NETWORK_ONLY)).copy(lastErrorCode = "NETWORK"))
        assertEquals(SectionState.NOTICE_ONLY, artistState(viewModel(source)).values.last())
    }

    @Test
    fun screenState_theServerAnsweringWithNoneIsNoContent() {
        val source = FakeSource(state(artists = emptyList()))
        val seen = artistState(viewModel(source))

        assertEquals(SectionState.EMPTY, seen.values.last())
    }

    @Test
    fun screenState_loadingWithNothingSavedIsLoadingNotNoContent() {
        val source = FakeSource(never(state(refreshing = true)))
        val seen = artistState(viewModel(source))
        assertEquals(SectionState.LOADING, seen.values.last())

        // A retry after a failure is loading too: the old error is stale while a sync runs.
        source.states.value = never(state(refreshing = true)).copy(lastErrorCode = "NETWORK")
        assertEquals(SectionState.LOADING, seen.values.last())

        source.states.value = state(artists = listOf(artist("a")))
        assertEquals(SectionState.DATA, seen.values.last())
    }

    @Test
    fun screenState_theFirstStateBeforeTheRepositoryAnswersIsLoading() {
        val source = FakeSource(ArtistCatalogueUiState.Initial)
        assertEquals(SectionState.LOADING, artistState(viewModel(source)).values.last())
    }

    @Test
    fun screenState_leavesTheOfflineMessageWhenTheAppIsBackOnlineAndTheLoadAnswers() {
        offline.value = true
        val source = FakeSource(never(state()).copy(lastErrorCode = "NETWORK"))
        val seen = artistState(viewModel(source))
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, seen.values.last())

        offline.value = false
        assertEquals("online with the last load failed", SectionState.NOTICE_ONLY, seen.values.last())

        source.states.value = state(artists = listOf(artist("a")))
        assertEquals(SectionState.DATA, seen.values.last())
    }

    @Test
    fun onReconnects_refreshesOnceWhenBackOnlineAfterAnError() {
        val source = FakeSource(state(artists = listOf(artist("a")), errorCode = "NETWORK"))
        val vm = viewModel(source)
        vm.getUiState().record()
        val swipe = vm.getSwipeRefreshing().record()

        vm.onReconnects(0)
        assertTrue(source.refreshCalls.isEmpty())

        vm.onReconnects(1)
        assertEquals(listOf(true), source.refreshCalls)
        assertEquals(false, swipe.values.last())

        // Same count: not a new reconnect.
        vm.onReconnects(1)
        assertEquals(listOf(true), source.refreshCalls)
    }

    @Test
    fun onReconnects_inNetworkOnlyModeReloads() {
        val source = FakeSource(state(mode = CatalogueMode.NETWORK_ONLY, errorCode = "NETWORK"))
        val vm = viewModel(source)
        vm.getUiState().record()
        assertEquals(1, source.reloadEmissions)

        vm.onReconnects(0)
        vm.onReconnects(1)

        assertEquals(2, source.reloadEmissions)
        assertTrue(source.refreshCalls.isEmpty())
    }

    @Test
    fun onReconnects_doesNothingWhenThereWasNoError() {
        val source = FakeSource(state(artists = listOf(artist("a"))))
        val vm = viewModel(source)
        vm.getUiState().record()

        vm.onReconnects(0)
        vm.onReconnects(1)

        assertTrue(source.refreshCalls.isEmpty())
    }

    @Test
    fun onReconnects_doesNothingWhileItStaysOffline() {
        val source = FakeSource(state(artists = listOf(artist("a")), errorCode = "NETWORK"))
        val vm = viewModel(source)
        vm.getUiState().record()

        vm.onReconnects(0)
        vm.onReconnects(0)

        assertTrue(source.refreshCalls.isEmpty())
    }

    @Test
    fun onReconnects_doesNotTouchTheManualRefreshFlag() {
        val source = FakeSource(state(artists = listOf(artist("a")), errorCode = "NETWORK"))
        val vm = viewModel(source)
        vm.getUiState().record()
        val gate = CompletableDeferred<Unit>()
        source.refreshGate = gate
        vm.onReconnects(0)
        vm.onReconnects(1)
        assertEquals(listOf(true), source.refreshCalls)

        // A pull-to-refresh is not blocked by the reconnect refresh that is still running.
        vm.refresh { }
        assertEquals(listOf(true, true), source.refreshCalls)
        gate.complete(Unit)
    }

    @Test
    fun onReconnects_seesAReconnectThatHappenedBeforeTheViewObserved() {
        val source = FakeSource(state(artists = listOf(artist("a")), errorCode = "NETWORK"))
        val vm = viewModel(source)
        vm.getUiState().record()

        // The offline period began and ended before the view fed anything: only the count rose.
        vm.onReconnects(1)
        vm.onReconnects(1)

        assertEquals(listOf(true), source.refreshCalls)
    }
}
