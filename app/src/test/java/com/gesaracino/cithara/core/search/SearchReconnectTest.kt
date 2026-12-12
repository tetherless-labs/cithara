package com.gesaracino.cithara.core.search

import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.SearchResult3
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** After a counted reconnect, a search whose answer was not the server's is run again (OUX-3.01). */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchReconnectTest {
    private val states = mutableListOf<ResultsState>()
    private val fetched = mutableListOf<String>()
    private var offline = false
    private var answer: suspend (String) -> SearchResult3? = { SearchResult3().also { r -> r.artists = listOf(ArtistID3(id = "a", name = it)) } }
    private var saved = SavedMatches.EMPTY

    private fun TestScope.controller(reconnectsAtStart: Long = 0) = SearchResultsController(
        scope = this,
        isOffline = { offline },
        fetch = { query ->
            fetched += query
            answer(query)
        },
        savedPlaylists = { emptyList() },
        onState = { states += it },
        savedMatches = { saved },
        reconnectsAtStart = reconnectsAtStart,
    )

    @Test
    fun aFailedSearchIsRunAgainAfterAReconnect() = runTest {
        answer = { null }
        val c = controller()
        c.search("queen")
        advanceUntilIdle()
        assertTrue(states.last() is ResultsState.Failed)

        answer = { SearchResult3().also { r -> r.artists = listOf(ArtistID3(id = "a", name = "Queen")) } }
        c.onReconnects(1)
        advanceUntilIdle()

        assertEquals(listOf("queen", "queen"), fetched)
        val loaded = states.last() as ResultsState.Loaded
        assertFalse(loaded.results.savedOnly)
        assertEquals(listOf("Queen"), loaded.results.artists.map { it.name })
    }

    @Test
    fun anOfflineSearchWithNothingFoundIsRunAgainAfterAReconnect() = runTest {
        offline = true
        val c = controller()
        c.search("queen")
        advanceUntilIdle()
        assertEquals(ResultsState.Offline("queen"), states.last())
        assertTrue(fetched.isEmpty())

        offline = false
        c.onReconnects(1)
        advanceUntilIdle()

        assertEquals(listOf("queen"), fetched)
        assertTrue(states.last() is ResultsState.Loaded)
    }

    @Test
    fun anOfflineAnswerFromThePhoneIsReplacedByTheServersAfterAReconnect() = runTest {
        offline = true
        saved = SavedMatches(songs = listOf(Child("s1").apply { title = "Afterglow" }))
        val c = controller()
        c.search("afterglow")
        advanceUntilIdle()
        assertTrue((states.last() as ResultsState.Loaded).results.savedOnly)

        offline = false
        c.onReconnects(1)
        advanceUntilIdle()

        assertEquals(listOf("afterglow"), fetched)
        assertFalse((states.last() as ResultsState.Loaded).results.savedOnly)
    }

    @Test
    fun aServerAnswerIsNotRunAgain() = runTest {
        val c = controller()
        c.search("queen")
        advanceUntilIdle()
        val count = states.size

        c.onReconnects(1)
        advanceUntilIdle()

        assertEquals(listOf("queen"), fetched)
        assertEquals(count, states.size)
    }

    @Test
    fun aReconnectBeforeTheControllerWasCreatedIsNotCounted() = runTest {
        answer = { null }
        val c = controller(reconnectsAtStart = 3)
        c.search("queen")
        advanceUntilIdle()

        c.onReconnects(3)
        advanceUntilIdle()
        assertEquals(listOf("queen"), fetched)

        c.onReconnects(4)
        advanceUntilIdle()
        assertEquals(listOf("queen", "queen"), fetched)
    }

    @Test
    fun withNoSearchNothingRuns() = runTest {
        val c = controller()
        c.onReconnects(1)
        advanceUntilIdle()

        assertTrue(fetched.isEmpty())
        assertTrue(states.isEmpty())
    }
}
