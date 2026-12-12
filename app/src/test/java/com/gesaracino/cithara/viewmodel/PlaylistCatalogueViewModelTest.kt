package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.catalogue.CatalogueState
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.RefreshResult
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.Preferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import java.util.function.BiConsumer
import java.util.function.Consumer

/** Playlist catalogue UI observes coherent saved state; pull refresh has its own force callback. */
class PlaylistCatalogueViewModelTest {
    @get:Rule val instantTaskExecutorRule = InstantTaskExecutorRule()

    private class PendingRefresh(val callback: Consumer<SyncOutcome>) {
        fun succeed() = callback.accept(SyncOutcome.Success)
        fun fail() = callback.accept(SyncOutcome.Failed(RemoteError.Network))
    }

    private val snapshot = MutableLiveData(initial())
    private val table = MutableLiveData<List<Playlist>>(emptyList())
    private val sortedReads = mutableListOf<String>()
    private val repository = mock(PlaylistRepository::class.java).also { repo ->
        whenever(repo.getSortedPlaylists(any())).thenAnswer {
            sortedReads += it.getArgument<String>(0)
            table
        }
    }
    private val offline = MutableLiveData(false)
    private val refreshes = mutableListOf<PendingRefresh>()
    private val delay = Consumer<Consumer<SyncOutcome>> { refreshes += PendingRefresh(it) }
    private val viewModel: PlaylistCatalogueViewModel by lazy {
        mockStatic(Preferences::class.java).use { prefs ->
            prefs.`when`<String> { Preferences.getHomeSortPlaylists() }.thenReturn(Constants.PLAYLIST_ORDER_BY_NAME)
            PlaylistCatalogueViewModel(mock(Application::class.java), repository, snapshot, offline, delay)
        }
    }

    @Before
    fun observeSortedRows() { viewModel.sortedPlaylistList.observeForever { } }

    private fun playlist(id: String, server: String = "a") = Playlist(id).also { it.serverId = server }
    private fun initial() = CatalogueState<Playlist>("a", emptyList(), false, false, false, null, null)
    private fun answered(rows: List<Playlist>, failed: Boolean = false) = CatalogueState(
        "a", rows, false, true, failed, if (failed) "NETWORK" else null, if (failed) null else 1L,
    )

    private fun state(): SectionState {
        var current: SectionState? = null
        viewModel.state.observeForever { current = it }
        return current!!
    }

    @Test
    fun anUnansweredEmptySnapshotShowsLoadingAndAnAnsweredEmptySnapshotShowsEmpty() {
        assertEquals(SectionState.LOADING, state())
        snapshot.value = answered(emptyList())
        assertEquals(SectionState.EMPTY, state())
    }

    @Test
    fun failedAndOfflineEmptySnapshotsUseTheirSharedSectionStates() {
        snapshot.value = answered(emptyList(), failed = true)
        assertEquals(SectionState.NOTICE_ONLY, state())
        offline.value = true
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state())
    }

    @Test
    fun savedRowsStayVisibleOfflineAndOnlineFailureAddsANotice() {
        val rows = listOf(playlist("p1"), playlist("p2"))
        snapshot.value = answered(rows, failed = true)
        assertEquals(SectionState.DATA_WITH_NOTICE, state())
        assertEquals(rows, viewModel.sortedPlaylistList.value)

        offline.value = true
        assertEquals(SectionState.DATA, state())
    }

    @Test
    fun daoSortIsAppliedToTheCatalogueRowsAndSortChangesRemainLocal() {
        val rows = listOf(playlist("p1"), playlist("p2"), playlist("p3"))
        snapshot.value = answered(rows)
        table.value = listOf(playlist("p3"), playlist("foreign", "b"), playlist("p1"))

        assertEquals(listOf("p3", "p1", "p2"), viewModel.sortedPlaylistList.value!!.map { it.id })
        mockStatic(Preferences::class.java).use { prefs ->
            viewModel.setSortOrder("recent")
            prefs.verify { Preferences.setHomeSortPlaylists("recent") }
        }
        assertEquals("recent", sortedReads.last())
        assertEquals(listOf("p3", "p1", "p2"), viewModel.sortedPlaylistList.value!!.map { it.id })
        assertTrue(refreshes.isEmpty())
    }

    @Test
    fun serverSwitchWithTheSamePlaylistIdUsesTheNewServerSnapshot() {
        val old = playlist("same", "a")
        val fresh = playlist("same", "b")
        snapshot.value = answered(listOf(old))
        table.value = listOf(old)
        assertEquals(old, viewModel.sortedPlaylistList.value!!.single())

        snapshot.value = CatalogueState("b", listOf(fresh), false, true, false, null, 2L)

        assertEquals(listOf(fresh), viewModel.sortedPlaylistList.value)
    }

    @Test
    fun pullRefreshUsesTheSeparateForcedRefreshCallbackAndKeepsSavedRowsUntilStateChanges() {
        val rows = listOf(playlist("p1"))
        snapshot.value = answered(rows)
        reporting.sortedPlaylistList.observeForever { }
        reporting.refresh { }
        prepares.removeAt(0).accept(true)

        assertEquals(1, refreshes.size)
        assertEquals(true, reporting.refreshing.value)
        refreshes.single().succeed()
        assertEquals(false, reporting.refreshing.value)
        assertEquals(rows, reporting.sortedPlaylistList.value)
        assertEquals(SectionState.DATA, state())
    }

    @Test
    fun failedRefreshStopsTheSpinnerAndRetainsRows() {
        val rows = listOf(playlist("p1"), playlist("p2"))
        snapshot.value = answered(rows)
        val results = mutableListOf<RefreshResult>()
        reporting.sortedPlaylistList.observeForever { }
        reporting.refresh { results += it }
        prepares.removeAt(0).accept(true)
        refreshes.single().fail()

        assertEquals(listOf(RefreshResult.FAILED), results)
        assertEquals(false, reporting.refreshing.value)
        assertEquals(rows, reporting.sortedPlaylistList.value)
    }

    private val prepares = mutableListOf<Consumer<Boolean>>()
    private val backOnlines = mutableListOf<Runnable>()
    private val reporting: PlaylistCatalogueViewModel by lazy {
        mockStatic(Preferences::class.java).use { prefs ->
            prefs.`when`<String> { Preferences.getHomeSortPlaylists() }.thenReturn(Constants.PLAYLIST_ORDER_BY_NAME)
            PlaylistCatalogueViewModel(
                mock(Application::class.java), repository, snapshot, offline, delay,
                BiConsumer { done, backOnline -> prepares += done; backOnlines += backOnline },
            )
        }
    }

    @Test
    fun anOfflinePullEndsAtOnceAndRefreshesQuietlyWhenTheServerAnswers() {
        val results = mutableListOf<RefreshResult>()
        reporting.refresh { results += it }
        prepares.removeAt(0).accept(false)
        assertEquals(listOf(RefreshResult.OFFLINE), results)
        assertEquals(false, reporting.refreshing.value)
        assertTrue(refreshes.isEmpty())

        backOnlines.single().run()
        assertEquals(1, refreshes.size)
        assertEquals(false, reporting.refreshing.value)
        refreshes.removeAt(0).fail()
        assertEquals(listOf(RefreshResult.OFFLINE), results)
        assertEquals(false, reporting.refreshing.value)
    }

    @Test
    fun aBackOnlineCallbackAfterTheModelIsClearedDoesNothing() {
        reporting.refresh { }
        prepares.removeAt(0).accept(false)
        reporting.onCleared()
        backOnlines.single().run()
        assertTrue(refreshes.isEmpty())
    }

    @Test
    fun aReportingPullProbesFirstAndReportsOneResultPerPull() {
        val results = mutableListOf<RefreshResult>()
        reporting.refresh { results += it }
        assertEquals(true, reporting.refreshing.value)
        assertTrue(refreshes.isEmpty())
        prepares.removeAt(0).accept(true)
        refreshes.removeAt(0).fail()
        assertEquals(listOf(RefreshResult.FAILED), results)
        assertEquals(false, reporting.refreshing.value)

        reporting.refresh { results += it }
        prepares.removeAt(0).accept(true)
        refreshes.removeAt(0).succeed()
        assertEquals(listOf(RefreshResult.FAILED, RefreshResult.DONE), results)
    }

    @Test
    fun anOfflineSkipOrNoNetworkIsOfflineAndAServerChangeSkipIsDone() {
        val results = mutableListOf<RefreshResult>()
        reporting.refresh { results += it }
        prepares.removeAt(0).accept(false)
        assertTrue(refreshes.isEmpty())

        reporting.refresh { results += it }
        prepares.removeAt(0).accept(true)
        refreshes.removeAt(0).callback.accept(SyncOutcome.Skipped("offline"))

        reporting.refresh { results += it }
        prepares.removeAt(0).accept(true)
        refreshes.removeAt(0).callback.accept(SyncOutcome.Skipped("server-changed"))
        assertEquals(listOf(RefreshResult.OFFLINE, RefreshResult.OFFLINE, RefreshResult.DONE), results)
    }

    @Test
    fun aPullDuringAPullJoinsItAndEveryCallerGetsTheSameResultOnce() {
        val first = mutableListOf<RefreshResult>()
        val second = mutableListOf<RefreshResult>()
        reporting.refresh { first += it }
        reporting.refresh { second += it }
        assertEquals(1, prepares.size)
        prepares.removeAt(0).accept(true)
        assertEquals(1, refreshes.size)
        refreshes.removeAt(0).succeed()
        assertEquals(listOf(RefreshResult.DONE), first)
        assertEquals(listOf(RefreshResult.DONE), second)
    }

    @Test
    fun anEmptyCatalogueShowsOfflineWhenNoRowsAreSaved() {
        offline.value = true
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state())
    }
}
