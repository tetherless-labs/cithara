package com.gesaracino.cithara.viewmodel

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.catalogue.CatalogueState
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.ui.section.SectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** Home's playlist row projects one coherent catalogue snapshot and a local DAO sort. */
class PinnedPlaylistsSectionTest {
    @get:Rule val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val offline = MutableLiveData(false)
    private val snapshot = MutableLiveData(initial())
    private val sorted = MutableLiveData<List<Playlist>>(emptyList())
    private var forcedRefreshes = 0
    private val repository = mock(PlaylistRepository::class.java).also {
        whenever(it.getSortedPlaylistsPreview(any(), any())).thenReturn(sorted)
    }
    private val section by lazy {
        PinnedPlaylistsSection(repository, snapshot, offline, "name") { forcedRefreshes++ }
    }

    @Before
    fun observeItems() { section.items.observeForever { } }

    private fun playlist(id: String, server: String = "a") = Playlist(id).also { it.serverId = server }
    private fun initial() = CatalogueState<Playlist>("a", emptyList(), false, false, false, null, null)
    private fun answered(rows: List<Playlist>, failed: Boolean = false) =
        CatalogueState("a", rows, false, true, failed, if (failed) "NETWORK" else null, if (failed) null else 1L)

    private fun state(): SectionState {
        var current: SectionState? = null
        section.state.observeForever { current = it }
        return current!!
    }

    @Test
    fun anUnansweredEmptySnapshotShowsLoadingAndAValidEmptyAnswerShowsNoContent() {
        assertEquals(SectionState.LOADING, state())
        snapshot.value = answered(emptyList())
        assertEquals(SectionState.EMPTY, state())
    }

    @Test
    fun aFailedEmptySnapshotShowsCouldntUpdateAndOfflineEmptyShowsOffline() {
        snapshot.value = answered(emptyList(), failed = true)
        assertEquals(SectionState.NOTICE_ONLY, state())

        offline.value = true
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state())
    }

    @Test
    fun savedRowsStayVisibleOfflineAndShowTheRefreshNoticeOnFailure() {
        val rows = listOf(playlist("p1"), playlist("p2"))
        snapshot.value = answered(rows, failed = true)
        assertEquals(SectionState.DATA_WITH_NOTICE, state())
        assertEquals(rows, section.items.value)

        offline.value = true
        assertEquals(SectionState.DATA, state())
    }

    @Test
    fun localDaoOrderIsAppliedToTheSnapshotAndSortReloadDoesNotRefreshTheServer() {
        val rows = listOf(playlist("p1"), playlist("p2"), playlist("p3"))
        snapshot.value = answered(rows)
        sorted.value = listOf(playlist("p3"), playlist("other"), playlist("p1"))

        assertEquals(listOf("p3", "p1", "p2"), section.items.value!!.map { it.id })
        section.reloadSort("recent")
        verify(repository).getSortedPlaylistsPreview(eq("recent"), eq(20))
        assertEquals(0, forcedRefreshes)
    }

    @Test
    fun thePinnedRowUsesTheDaoOrderAndAppliesItsTwentyPlaylistLimit() {
        val rows = (1..25).map { playlist("p%02d".format(it)) }
        snapshot.value = answered(rows)
        sorted.value = rows.reversed()

        assertEquals(20, section.items.value!!.size)
        assertEquals((25 downTo 6).map { "p%02d".format(it) }, section.items.value!!.map { it.id })
    }

    @Test
    fun refreshRequestsAForcedPassWithoutChangingTheSnapshotItself() {
        val rows = listOf(playlist("p1"))
        snapshot.value = answered(rows)

        section.refresh()

        assertEquals(1, forcedRefreshes)
        assertEquals(rows, section.items.value)
        assertEquals(SectionState.DATA, state())
        assertFalse(section.items.value!!.isEmpty())
    }

    @Test
    fun anEqualListIsNotEmittedAgainAndAChangedOneIs() {
        val emissions = mutableListOf<List<String>>()
        section.items.observeForever { emissions += it.map { p -> p.id } }
        snapshot.value = answered(listOf(playlist("p1"), playlist("p2")))
        val first = emissions.size

        // The same playlists again, as new objects (a resume, a rewrite of the table).
        snapshot.value = answered(listOf(playlist("p1"), playlist("p2")))
        sorted.value = listOf(playlist("p1"), playlist("p2"))
        assertEquals(first, emissions.size)

        snapshot.value = answered(listOf(playlist("p1"), playlist("p2").also { it.name = "Renamed" }))
        assertEquals(first + 1, emissions.size)
    }

    @Test
    fun onlyRowsFromTheSnapshotServerParticipateInLocalSort() {
        snapshot.value = answered(listOf(playlist("p1"), playlist("p2")))
        sorted.value = listOf(playlist("p2"), playlist("foreign", "b"))

        assertEquals(listOf("p2", "p1"), section.items.value!!.map { it.id })
        assertTrue(section.items.value!!.all { it.serverId == "a" })
    }
}
