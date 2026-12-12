package com.gesaracino.cithara.core.search

import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Playlist
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pause in typing, the latest-text-wins rule and the states of the suggestion list. */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchSuggestionControllerTest {
    private val states = mutableListOf<SuggestionState>()
    private val fetched = mutableListOf<String>()
    private var offline = false
    private val offlineAsked = mutableListOf<String>()
    private var offlineAnswer: suspend (String) -> List<SearchSuggestion> = { emptyList() }
    private var answer: suspend (String) -> List<SearchSuggestion>? = { listOf(artist(it)) }

    // One instance per name: the payload models have no equals, so equal rows must share them.
    private val artists = mutableMapOf<String, SearchSuggestion>()

    private fun artist(name: String) = artists.getOrPut(name) {
        SearchSuggestion(SuggestionType.ARTIST, "id-$name", name, null, 0, null, ArtistID3(id = "id-$name", name = name))
    }

    private fun TestScope.controller() = SearchSuggestionController(
        scope = this,
        isOffline = { offline },
        fetch = { query ->
            fetched += query
            answer(query)
        },
        onState = { states += it },
        offlineItems = { query ->
            offlineAsked += query
            offlineAnswer(query)
        },
    )

    @Test
    fun anEmptyFieldShowsTheRecentSearches() = runTest {
        val c = controller()
        c.onQueryChanged("")
        c.onQueryChanged("   ")

        assertEquals(listOf(SuggestionState.Recent, SuggestionState.Recent), states)
        advanceUntilIdle()
        assertTrue(fetched.isEmpty())
    }

    @Test
    fun oneCharacterSaysTheMinimumAndSendsNothing() = runTest {
        val c = controller()
        c.onQueryChanged("q")
        c.onQueryChanged(" q ")
        advanceUntilIdle()

        assertEquals(listOf(SuggestionState.TooShort, SuggestionState.TooShort), states)
        assertTrue(fetched.isEmpty())
    }

    @Test
    fun theRequestWaitsThreeHundredMillisecondsAfterTheLastKeystroke() = runTest {
        val c = controller()
        c.onQueryChanged("qu")
        assertEquals(listOf<SuggestionState>(SuggestionState.Searching("qu")), states)

        advanceTimeBy(299)
        runCurrent()
        assertTrue(fetched.isEmpty())

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("qu"), fetched)
        assertEquals(SuggestionState.Results("qu", listOf(artist("qu"))), states.last())
    }

    @Test
    fun typingInsideThePauseSendsOneRequestForTheLastText() = runTest {
        val c = controller()
        c.onQueryChanged("qu")
        advanceTimeBy(200)
        c.onQueryChanged("que")
        advanceTimeBy(200)
        c.onQueryChanged("quee")
        advanceTimeBy(299)
        runCurrent()
        assertTrue(fetched.isEmpty())

        advanceUntilIdle()
        assertEquals(listOf("quee"), fetched)
        assertEquals(SuggestionState.Results("quee", listOf(artist("quee"))), states.last())
    }

    @Test
    fun theQueryIsSentTrimmed() = runTest {
        val c = controller()
        c.onQueryChanged("  queen ")
        advanceUntilIdle()

        assertEquals(listOf("queen"), fetched)
    }

    @Test
    fun anOlderAnswerNeverReplacesANewerOne() = runTest {
        val first = CompletableDeferred<List<SearchSuggestion>?>()
        answer = { query ->
            // A request that does not give way when it is cancelled, like a slow reply already read.
            if (query == "que") withContext(NonCancellable) { first.await() } else listOf(artist(query))
        }
        val c = controller()
        try {
            c.onQueryChanged("que")
            advanceTimeBy(300)
            runCurrent()
            assertEquals(listOf("que"), fetched)

            c.onQueryChanged("quee")
            advanceUntilIdle()
            assertEquals(SuggestionState.Results("quee", listOf(artist("quee"))), states.last())

            first.complete(listOf(artist("que")))
            advanceUntilIdle()
            assertEquals(SuggestionState.Results("quee", listOf(artist("quee"))), states.last())
            assertTrue(states.none { it == SuggestionState.Results("que", listOf(artist("que"))) })
        } finally {
            // The request that ignores cancellation must end, or runTest waits for it for ever.
            first.complete(null)
        }
    }

    @Test
    fun anOlderAnswerAfterTheFieldWasClearedChangesNothing() = runTest {
        val pending = CompletableDeferred<List<SearchSuggestion>?>()
        answer = { withContext(NonCancellable) { pending.await() } }
        val c = controller()
        try {
            c.onQueryChanged("queen")
            advanceTimeBy(300)
            runCurrent()

            c.onQueryChanged("")
            pending.complete(listOf(artist("queen")))
            advanceUntilIdle()

            assertEquals(SuggestionState.Recent, states.last())
        } finally {
            pending.complete(null)
        }
    }

    @Test
    fun goingBackToOneCharacterDropsThePendingRequest() = runTest {
        val c = controller()
        c.onQueryChanged("qu")
        advanceTimeBy(100)
        c.onQueryChanged("q")
        advanceUntilIdle()

        assertTrue(fetched.isEmpty())
        assertEquals(SuggestionState.TooShort, states.last())
    }

    @Test
    fun anEmptyAnswerSaysThereAreNoResultsForTheQuery() = runTest {
        answer = { emptyList() }
        val c = controller()
        c.onQueryChanged("zzzz")
        advanceUntilIdle()

        assertEquals(SuggestionState.NoResults("zzzz"), states.last())
    }

    @Test
    fun aFailedRequestShowsTheError() = runTest {
        answer = { null }
        val c = controller()
        c.onQueryChanged("queen")
        advanceUntilIdle()

        assertEquals(SuggestionState.Error, states.last())
    }

    @Test
    fun aRequestThatThrowsShowsTheError() = runTest {
        answer = { throw IllegalStateException("boom") }
        val c = controller()
        c.onQueryChanged("queen")
        advanceUntilIdle()

        assertEquals(SuggestionState.Error, states.last())
    }

    @Test
    fun offlineShowsTheOfflineMessageWithoutARequest() = runTest {
        offline = true
        val c = controller()
        c.onQueryChanged("queen")
        advanceUntilIdle()

        assertTrue(fetched.isEmpty())
        assertEquals(SuggestionState.Offline(emptyList()), states.last())
    }

    @Test
    fun offlineKeepsTheSavedPlaylistsThatMatch() = runTest {
        offline = true
        val mix = SearchSuggestion(SuggestionType.PLAYLIST, "p1", "Queen mix", null, 7, null, Playlist("p1", "Queen mix", 7, null))
        offlineAnswer = { listOf(mix) }
        val c = controller()
        c.onQueryChanged(" queen ")
        advanceUntilIdle()

        assertEquals(listOf("queen"), offlineAsked)
        assertTrue(fetched.isEmpty())
        assertEquals(SuggestionState.Offline(listOf(mix)), states.last())
    }

    @Test
    fun offlineSuggestionsIncludeTheDownloadedSongs() = runTest {
        offline = true
        val song = SearchSuggestion(SuggestionType.SONG, "s1", "Afterglow", "Band", 0, null, com.gesaracino.cithara.subsonic.models.Child("s1"))
        offlineAnswer = { listOf(artist("Afterglow"), song) }
        val c = controller()
        c.onQueryChanged("afterglow")
        advanceUntilIdle()

        assertTrue(fetched.isEmpty())
        val items = (states.last() as SuggestionState.Offline).items
        assertEquals(listOf(SuggestionType.ARTIST, SuggestionType.SONG), items.map { it.type })
    }

    @Test
    fun onlineNeverAsksForTheOfflineList() = runTest {
        val c = controller()
        c.onQueryChanged("queen")
        advanceUntilIdle()

        assertTrue(offlineAsked.isEmpty())
    }

    @Test
    fun aFailingOfflineLookupStillShowsTheOfflineMessage() = runTest {
        offline = true
        offlineAnswer = { throw IllegalStateException("boom") }
        val c = controller()
        c.onQueryChanged("queen")
        advanceUntilIdle()

        assertEquals(SuggestionState.Offline(emptyList()), states.last())
    }

    @Test
    fun theNextKeystrokeAfterAnErrorSearchesAgain() = runTest {
        answer = { null }
        val c = controller()
        c.onQueryChanged("queen")
        advanceUntilIdle()
        assertEquals(SuggestionState.Error, states.last())

        answer = { listOf(artist(it)) }
        c.onQueryChanged("queens")
        advanceUntilIdle()
        assertEquals(SuggestionState.Results("queens", listOf(artist("queens"))), states.last())
    }

    @Test
    fun cancelDropsAPendingRequest() = runTest {
        val c = controller()
        c.onQueryChanged("queen")
        c.cancel()
        advanceUntilIdle()

        assertTrue(fetched.isEmpty())
        assertEquals(listOf<SuggestionState>(SuggestionState.Searching("queen")), states)
    }
}
