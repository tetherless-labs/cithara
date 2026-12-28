package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.catalogue.CatalogueState
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.ui.section.SectionState
import java.util.function.Consumer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock

class GenreCatalogueViewModelTest {
    @get:Rule val instant = InstantTaskExecutorRule()
    private val offline = MutableLiveData(false)
    private val catalogue = MutableLiveData(snapshot(emptyList(), settled = false))
    private val callbacks = mutableListOf<Consumer<SyncOutcome>>()
    private val model = GenreCatalogueViewModel(mock(Application::class.java), catalogue, offline) { callbacks += it }

    @Test fun statesAndSortedRowsComeFromOneSnapshot() {
        val states = mutableListOf<SectionState>()
        val rows = mutableListOf<List<String>>()
        model.state.observeForever { states += it }
        model.genreList.observeForever { rows.add(it.mapNotNull { genre -> genre.genre }) }
        assertEquals(SectionState.LOADING, states.last())
        catalogue.value = snapshot(emptyList(), settled = true, success = 100)
        assertEquals(SectionState.EMPTY, states.last())
        catalogue.value = snapshot(listOf(Genre("Rock"), Genre("Jazz")), settled = true)
        assertEquals(listOf("Jazz", "Rock"), rows.last())
        catalogue.value = snapshot(listOf(Genre("Jazz")), settled = true, failed = true)
        assertEquals(SectionState.DATA_WITH_NOTICE, states.last())
        offline.value = true
        assertEquals(SectionState.DATA, states.last())
        catalogue.value = snapshot(emptyList(), settled = true, failed = true)
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, states.last())
        offline.value = false
        assertEquals(SectionState.NOTICE_ONLY, states.last())
    }

    @Test fun reconnectWaitsForAnAnswerInsteadOfShowingEmpty() {
        offline.value = true
        catalogue.value = snapshot(emptyList(), settled = true)
        val states = mutableListOf<SectionState>()
        model.state.observeForever { states += it }
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, states.last())
        offline.value = false
        assertEquals(SectionState.LOADING, states.last())
        catalogue.value = CatalogueState("a", emptyList(), false, true, false, "UNSUPPORTED", null)
        assertEquals(SectionState.EMPTY, states.last())
    }

    private var online = true
    private val reporting by lazy {
        GenreCatalogueViewModel(
            mock(Application::class.java), catalogue, offline, { callbacks += it }, pullEnvironment({ online }),
        )
    }

    @Test fun aPullWithoutNetworkSendsNothing() {
        online = false
        val results = mutableListOf<PullResult>()
        reporting.pull.pullAndReport { results += it }
        assertEquals(listOf(PullResult.OFFLINE), results)
        assertEquals(false, reporting.pull.state.value!!.spinner)
        assertEquals(0, callbacks.size)
    }

    @Test fun aPullReportsTheOutcomeOfItsOneRead() {
        val results = mutableListOf<PullResult>()
        reporting.pull.pullAndReport { results += it }
        assertEquals(true, reporting.pull.state.value!!.spinner)
        callbacks.removeAt(0).accept(SyncOutcome.Failed(RemoteError.Http(500)))
        assertEquals(listOf(PullResult.FAILED), results)
        assertEquals(false, reporting.pull.state.value!!.spinner)

        reporting.pull.pullAndReport { results += it }
        callbacks.removeAt(0).accept(SyncOutcome.Skipped("offline"))
        assertEquals(PullResult.OFFLINE, results.last())
    }

    @Test fun aPullDuringAPullJoinsItAndEveryCallerGetsTheSameResultOnce() {
        val first = mutableListOf<PullResult>()
        val second = mutableListOf<PullResult>()
        reporting.pull.pullAndReport { first += it }
        reporting.pull.pullAndReport { second += it }
        assertEquals(1, callbacks.size)
        callbacks.removeAt(0).accept(SyncOutcome.Success)
        assertEquals(listOf(PullResult.DONE), first)
        assertEquals(listOf(PullResult.DONE), second)
    }

    private fun snapshot(rows: List<Genre>, settled: Boolean, failed: Boolean = false, success: Long? = null) =
        CatalogueState("a", rows, false, settled, failed, if (failed) "NETWORK" else null, success)
}
