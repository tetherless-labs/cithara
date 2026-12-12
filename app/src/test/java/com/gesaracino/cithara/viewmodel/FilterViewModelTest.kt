package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.catalogue.CatalogueState
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.ui.section.SectionState
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock

class FilterViewModelTest {
    @get:Rule val instant = InstantTaskExecutorRule()
    @Test fun sharedCatalogueSortsAndKeepsSelectionsAcrossUpdates() {
        val catalogue = MutableLiveData(CatalogueState("a", listOf(Genre("Rock"), Genre("Jazz")), false, true, false, null, null))
        val offline = MutableLiveData(false)
        val model = FilterViewModel(mock(Application::class.java), catalogue, offline)
        var names = emptyList<String>()
        var state: SectionState? = null
        model.genreList.observeForever { names = it.mapNotNull { genre -> genre.genre } }
        model.state.observeForever { state = it }
        assertEquals(listOf("Jazz", "Rock"), names)
        model.addFilter("Jazz", "Jazz")
        catalogue.value = CatalogueState("a", listOf(Genre("Jazz")), false, true, true, "NETWORK", null)
        assertEquals(listOf("Jazz"), model.filters)
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
        model.removeFilter("Jazz", "Jazz")
        assertTrue(model.filters.isEmpty())
        catalogue.value = CatalogueState("b", emptyList(), false, true, false, null, 100)
        assertEquals(SectionState.EMPTY, state)
    }
}
