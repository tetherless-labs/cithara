package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.catalogue.CatalogueState
import com.gesaracino.cithara.library.remote.RemoteError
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
        reporting.pull.pull()

        assertEquals(1, refreshes.size)
        assertEquals(true, reporting.pull.state.value!!.running)
        refreshes.single().succeed()
        assertEquals(false, reporting.pull.state.value!!.running)
        assertEquals(rows, reporting.sortedPlaylistList.value)
        assertEquals(SectionState.DATA, state())
    }

    @Test
    fun failedRefreshStopsTheSpinnerAndRetainsRows() {
        val rows = listOf(playlist("p1"), playlist("p2"))
        snapshot.value = answered(rows)
        val results = mutableListOf<PullResult>()
        reporting.sortedPlaylistList.observeForever { }
        reporting.pull.pullAndReport { results += it }
        refreshes.single().fail()

        assertEquals(listOf(PullResult.FAILED), results)
        assertEquals(false, reporting.pull.state.value!!.spinner)
        assertEquals(rows, reporting.sortedPlaylistList.value)
    }

    private var online = true
    private val reporting: PlaylistCatalogueViewModel by lazy {
        mockStatic(Preferences::class.java).use { prefs ->
            prefs.`when`<String> { Preferences.getHomeSortPlaylists() }.thenReturn(Constants.PLAYLIST_ORDER_BY_NAME)
            PlaylistCatalogueViewModel(
                mock(Application::class.java), repository, snapshot, offline, delay, pullEnvironment({ online }),
            )
        }
    }

    @Test
    fun aPullWithoutNetworkSendsNothing() {
        online = false
        val results = mutableListOf<PullResult>()
        reporting.pull.pullAndReport { results += it }
        assertEquals(listOf(PullResult.OFFLINE), results)
        assertEquals(false, reporting.pull.state.value!!.spinner)
        assertTrue(refreshes.isEmpty())
    }

    @Test
    fun aPullDuringAPullJoinsItAndEveryCallerGetsTheSameResultOnce() {
        val first = mutableListOf<PullResult>()
        val second = mutableListOf<PullResult>()
        reporting.pull.pullAndReport { first += it }
        reporting.pull.pullAndReport { second += it }
        assertEquals(1, refreshes.size)
        refreshes.removeAt(0).succeed()
        assertEquals(listOf(PullResult.DONE), first)
        assertEquals(listOf(PullResult.DONE), second)
    }

    @Test
    fun anEmptyCatalogueShowsOfflineWhenNoRowsAreSaved() {
        offline.value = true
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state())
    }
}
