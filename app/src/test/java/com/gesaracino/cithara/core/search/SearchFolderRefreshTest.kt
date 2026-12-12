package com.gesaracino.cithara.core.search

import com.gesaracino.cithara.subsonic.models.SearchResult3
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchFolderRefreshTest {
    @Test
    fun refreshKeepsFilterAndScrollAndDropsPreviousAnswer() = runTest {
        val first = CompletableDeferred<SearchResult3?>()
        val second = CompletableDeferred<SearchResult3?>()
        var calls = 0
        val states = mutableListOf<ResultsState>()
        val controller = SearchResultsController(
            scope = this,
            isOffline = { false },
            fetch = { withContext(NonCancellable) { if (++calls == 1) first.await() else second.await() } },
            savedPlaylists = { emptyList() },
            onState = { states += it },
        )
        controller.search("music")
        runCurrent()
        controller.selectFilter(SearchFilter.SONGS)
        controller.rememberScroll(73)
        controller.refresh("music")
        runCurrent()
        first.complete(null)
        runCurrent()
        assertTrue(states.last() is ResultsState.Loading)
        second.complete(null)
        runCurrent()
        assertTrue(states.last() is ResultsState.Failed)
        assertEquals(SearchFilter.SONGS, controller.filter)
        assertEquals(73, controller.scrollY)
        assertEquals(2, calls)
    }
}
