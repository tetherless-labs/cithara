package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.catalogue.CatalogueState
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.RefreshResult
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

    private val prepares = mutableListOf<Consumer<Boolean>>()
    private val backOnlines = mutableListOf<Runnable>()
    private val reporting = GenreCatalogueViewModel(
        mock(Application::class.java), catalogue, offline, { callbacks += it },
        { done, backOnline -> prepares += done; backOnlines += backOnline },
    )

    @Test fun anOfflinePullEndsAtOnceAndRefreshesQuietlyWhenTheServerAnswers() {
        val results = mutableListOf<RefreshResult>()
        reporting.refresh { results += it }
        prepares.removeAt(0).accept(false)
        assertEquals(listOf(RefreshResult.OFFLINE), results)
        assertEquals(false, reporting.refreshing.value)
        assertEquals(0, callbacks.size)

        backOnlines.single().run()
        assertEquals(1, callbacks.size)
        assertEquals(false, reporting.refreshing.value)
        callbacks.removeAt(0).accept(SyncOutcome.Failed(RemoteError.Http(500)))
        assertEquals(listOf(RefreshResult.OFFLINE), results)
        assertEquals(false, reporting.refreshing.value)
    }

    @Test fun aBackOnlineCallbackAfterTheModelIsClearedDoesNothing() {
        reporting.refresh { }
        prepares.removeAt(0).accept(false)
        reporting.onCleared()
        backOnlines.single().run()
        assertEquals(0, callbacks.size)
    }

    @Test fun aReportingPullProbesFirstThenReportsOneResult() {
        val results = mutableListOf<RefreshResult>()
        reporting.refresh { results += it }
        assertEquals(true, reporting.refreshing.value)
        assertEquals(0, callbacks.size)
        prepares.removeAt(0).accept(true)
        assertEquals(1, callbacks.size)
        callbacks.removeAt(0).accept(SyncOutcome.Failed(RemoteError.Http(500)))
        assertEquals(listOf(RefreshResult.FAILED), results)
        assertEquals(false, reporting.refreshing.value)

        reporting.refresh { results += it }
        prepares.removeAt(0).accept(true)
        callbacks.removeAt(0).accept(SyncOutcome.Failed(RemoteError.UnsupportedOperation))
        assertEquals(RefreshResult.DONE, results.last())
        assertEquals(2, results.size)
    }

    @Test fun anOfflineSkipOrNoNetworkIsOfflineNotFailedAndAServerChangeSkipIsDone() {
        val results = mutableListOf<RefreshResult>()
        reporting.refresh { results += it }
        prepares.removeAt(0).accept(false)
        assertEquals(0, callbacks.size)
        assertEquals(listOf(RefreshResult.OFFLINE), results)

        reporting.refresh { results += it }
        prepares.removeAt(0).accept(true)
        callbacks.removeAt(0).accept(SyncOutcome.Skipped("offline"))
        assertEquals(RefreshResult.OFFLINE, results.last())

        reporting.refresh { results += it }
        prepares.removeAt(0).accept(true)
        callbacks.removeAt(0).accept(SyncOutcome.Skipped("server-changed"))
        assertEquals(RefreshResult.DONE, results.last())
    }

    @Test fun aPullDuringAPullJoinsItAndEveryCallerGetsTheSameResultOnce() {
        val first = mutableListOf<RefreshResult>()
        val second = mutableListOf<RefreshResult>()
        reporting.refresh { first += it }
        reporting.refresh { second += it }
        assertEquals(1, prepares.size)
        prepares.removeAt(0).accept(true)
        callbacks.removeAt(0).accept(SyncOutcome.Success)
        assertEquals(listOf(RefreshResult.DONE), first)
        assertEquals(listOf(RefreshResult.DONE), second)
    }

    private fun snapshot(rows: List<Genre>, settled: Boolean, failed: Boolean = false, success: Long? = null) =
        CatalogueState("a", rows, false, settled, failed, if (failed) "NETWORK" else null, success)
}
