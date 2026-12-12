package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import com.gesaracino.cithara.library.album.AlbumCatalogueSource
import com.gesaracino.cithara.library.album.AlbumCatalogueUiState
import com.gesaracino.cithara.library.album.CatalogueMode
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.Freshness
import com.gesaracino.cithara.library.sync.RefreshResult
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.subsonic.models.AlbumID3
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

class AlbumCatalogueViewModelTest {

    @get:Rule(order = 0)
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    @get:Rule(order = 1)
    val mainDispatcherRule = MainDispatcherRule()

    private class FakeSource(initial: AlbumCatalogueUiState) : AlbumCatalogueSource {
        val states = MutableStateFlow(initial)
        var reloadEmissions = 0
        val refreshCalls = mutableListOf<Boolean>()
        var refreshGate: CompletableDeferred<Unit>? = null
        var outcome: SyncOutcome = SyncOutcome.Success

        override fun observeCatalogue(reload: Flow<Unit>): Flow<AlbumCatalogueUiState> =
            combine(states, reload) { state, _ ->
                reloadEmissions++
                state
            }

        override suspend fun refreshCatalogue(force: Boolean): SyncOutcome {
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

    private fun album(id: String) = AlbumID3().apply { this.id = id }

    private fun state(
        albums: List<AlbumID3> = emptyList(),
        refreshing: Boolean = false,
        mode: CatalogueMode = CatalogueMode.CACHED,
    ) = AlbumCatalogueUiState(
        mode = mode,
        albums = albums,
        isRefreshing = refreshing,
        freshness = Freshness.FRESH,
        lastSuccessAt = 1_000L,
        lastErrorCode = null,
    )

    private val offline = MutableStateFlow(false)

    private fun viewModel(source: AlbumCatalogueSource) =
        // The server is reachable: the pull goes straight to the source (the probe has its own tests below).
        AlbumCatalogueViewModel(mock(Application::class.java), source, offline, "a", mapOf("a" to 3L), null, 0L) { true }

    // ---- the pull that reports (OUX-1.04): probes first, one result per pull

    private fun reportingViewModel(source: AlbumCatalogueSource, online: Boolean, prepared: MutableList<Unit> = mutableListOf()) =
        AlbumCatalogueViewModel(mock(Application::class.java), source, offline, "a", mapOf("a" to 3L), null, 0L) {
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
        assertEquals(true, vm.getSwipeRefreshing().value)
        assertEquals(1, source.refreshCalls.size)
        gate.complete(Unit)

        assertEquals(listOf(RefreshResult.DONE), first)
        assertEquals(listOf(RefreshResult.DONE), second)
        assertEquals(false, vm.getSwipeRefreshing().value)
    }

    // ---- the server is marked unreachable: offline at once, the check goes on in the background (PULL-1)

    private fun unreachableViewModel(source: AlbumCatalogueSource, backOnline: MutableList<() -> Unit>) =
        AlbumCatalogueViewModel(mock(Application::class.java), source, offline, "a", mapOf("a" to 3L), null, 0L) { callback ->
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
        })[AlbumCatalogueViewModel::class.java]
        vm.getUiState().record()
        vm.refresh { }

        store.clear()
        callbacks.single().invoke()

        assertEquals(emptyList<Boolean>(), source.refreshCalls)
    }

    // ---- the screen follows the one section rule (OFM-1): one test per row of the table

    private fun albumState(vm: AlbumCatalogueViewModel) = vm.getState().record()

    private fun never(s: AlbumCatalogueUiState) = s.copy(freshness = Freshness.NEVER, lastSuccessAt = null)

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
    fun screenState_savedListShowsTheListOnlineAndOffline() {
        val source = FakeSource(state(albums = listOf(album("a"))))
        val seen = albumState(viewModel(source))
        assertEquals(SectionState.DATA, seen.values.last())

        offline.value = true
        assertEquals(SectionState.DATA, seen.values.last())
    }

    @Test
    fun screenState_savedListWhoseRefreshFailedOnlineShowsTheListAndCouldntUpdate() {
        val saved = state(albums = listOf(album("a")))
        val source = FakeSource(saved.copy(lastErrorCode = "NETWORK"))
        val seen = albumState(viewModel(source))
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
        val seen = albumState(viewModel(source))

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, seen.values.last())

        // Also after the load failed.
        source.states.value = never(state()).copy(lastErrorCode = "NETWORK")
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, seen.values.last())
    }

    @Test
    fun screenState_nothingSavedOnlineWhoseLoadFailedIsCouldntUpdate() {
        for (code in listOf("NETWORK", "AUTH", "HTTP_500")) {
            val source = FakeSource(never(state()).copy(lastErrorCode = code))
            val seen = albumState(viewModel(source))
            assertEquals(code, SectionState.NOTICE_ONLY, seen.values.last())
        }
    }

    @Test
    fun screenState_nothingSavedOnlineWhoseLoadFailedInTheNetworkOnlyModeIsCouldntUpdate() {
        val source = FakeSource(never(state(mode = CatalogueMode.NETWORK_ONLY)).copy(lastErrorCode = "NETWORK"))
        assertEquals(SectionState.NOTICE_ONLY, albumState(viewModel(source)).values.last())
    }

    @Test
    fun screenState_theServerAnsweringWithNoneIsNoContent() {
        val source = FakeSource(state(albums = emptyList()))
        val seen = albumState(viewModel(source))

        assertEquals(SectionState.EMPTY, seen.values.last())
    }

    @Test
    fun screenState_loadingWithNothingSavedIsLoadingNotNoContent() {
        val source = FakeSource(never(state(refreshing = true)))
        val seen = albumState(viewModel(source))
        assertEquals(SectionState.LOADING, seen.values.last())

        // A retry after a failure is loading too: the old error is stale while a sync runs.
        source.states.value = never(state(refreshing = true)).copy(lastErrorCode = "NETWORK")
        assertEquals(SectionState.LOADING, seen.values.last())

        source.states.value = state(albums = listOf(album("a")))
        assertEquals(SectionState.DATA, seen.values.last())
    }

    @Test
    fun screenState_theFirstStateBeforeTheRepositoryAnswersIsLoading() {
        val source = FakeSource(AlbumCatalogueUiState.Initial)
        assertEquals(SectionState.LOADING, albumState(viewModel(source)).values.last())
    }

    @Test
    fun screenState_leavesTheOfflineMessageWhenTheAppIsBackOnlineAndTheLoadAnswers() {
        offline.value = true
        val source = FakeSource(never(state()).copy(lastErrorCode = "NETWORK"))
        val seen = albumState(viewModel(source))
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, seen.values.last())

        offline.value = false
        assertEquals("online with the last load failed", SectionState.NOTICE_ONLY, seen.values.last())

        source.states.value = state(albums = listOf(album("a")))
        assertEquals(SectionState.DATA, seen.values.last())
    }

    @Test
    fun loadingStatus_isTrueOnlyWhileRefreshingWithAnEmptyList() {
        val source = FakeSource(state(refreshing = true))
        val loading = viewModel(source).getLoadingStatus().record()
        assertEquals(true, loading.values.last())

        source.states.value = state(albums = listOf(album("a")), refreshing = true)
        assertEquals(false, loading.values.last())

        source.states.value = state(albums = emptyList(), refreshing = false)
        assertEquals(false, loading.values.last())

        source.states.value = state(albums = emptyList(), refreshing = true)
        assertEquals(true, loading.values.last())
    }

    @Test
    fun loadAlbums_emitsTheReloadTriggerAgain() {
        val source = FakeSource(state(albums = listOf(album("a"))))
        val vm = viewModel(source)
        vm.getUiState().record()
        assertEquals(1, source.reloadEmissions)

        vm.loadAlbums()

        assertEquals(2, source.reloadEmissions)
    }

    @Test
    fun refresh_forcesTheCatalogueSyncOnce() {
        val source = FakeSource(state(albums = listOf(album("a"))))
        val vm = viewModel(source)
        vm.getUiState().record()

        vm.refresh { }

        assertEquals(listOf(true), source.refreshCalls)
    }

    @Test
    fun applicationConstructorExistsForViewModelProvider() {
        val constructor = AlbumCatalogueViewModel::class.java.getConstructor(Application::class.java)
        assertNotNull(constructor)
    }

    @Test
    fun swipeRefreshing_returnsToFalseAfterRefreshEvenWhenTheStateNeverChanges() {
        val source = FakeSource(state(albums = listOf(album("a"))))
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
        val source = FakeSource(state(albums = listOf(album("a"))))
        val vm = viewModel(source)
        val swipe = vm.getSwipeRefreshing().record()

        vm.refresh { }

        // The last value written is false, so SwipeRefreshLayout, which sets itself refreshing
        // on the gesture, is always told to stop.
        assertEquals(false, swipe.values.last())
        assertEquals(listOf(true), source.refreshCalls)
    }

    @Test
    fun swipeRefreshing_followsABackgroundSyncOnlyWhenAlbumsAreShown() {
        val source = FakeSource(state(refreshing = true))
        val swipe = viewModel(source).getSwipeRefreshing().record()
        assertEquals(false, swipe.values.last())

        source.states.value = state(albums = listOf(album("a")), refreshing = true)
        assertEquals(true, swipe.values.last())

        source.states.value = state(albums = listOf(album("a")), refreshing = false)
        assertEquals(false, swipe.values.last())
    }

    @Test
    fun refresh_inNetworkOnlyModeReloadsAndDoesNotCallRefreshCatalogue() {
        val source = FakeSource(state(albums = listOf(album("a")), mode = CatalogueMode.NETWORK_ONLY))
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
    fun albumList_doesNotEmitAgainForAStateOnlyChange() {
        val albums = listOf(album("a"), album("b"))
        val source = FakeSource(state(albums = albums, refreshing = true))
        val list = viewModel(source).getAlbumList().record()
        // The view model starts from Initial (empty list), then the repository's first state arrives.
        assertEquals(albums, list.values.last())
        val baseline = list.values.size

        source.states.value = state(albums = albums, refreshing = false)
        assertEquals(baseline, list.values.size)

        source.states.value = state(albums = albums + album("c"), refreshing = false)
        assertEquals(baseline + 1, list.values.size)
        assertEquals(3, list.values.last().size)
    }
}
