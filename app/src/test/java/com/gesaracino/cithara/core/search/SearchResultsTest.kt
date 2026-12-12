package com.gesaracino.cithara.core.search

import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.SearchResult3
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

private fun artist(name: String, id: String = "ar-$name") = ArtistID3(id = id, name = name, coverArtId = "c-$id")
private fun album(name: String, id: String = "al-$name") = AlbumID3(id = id, name = name, artist = "Band", coverArtId = "c-$id")
private fun song(title: String, id: String = "s-$title") = Child(id = id, title = title, artist = "Singer")
private fun playlist(name: String, id: String = "p-$name") = Playlist(id, name, 0, null)

private fun results(
    query: String,
    artists: List<ArtistID3> = emptyList(),
    albums: List<AlbumID3> = emptyList(),
    songs: List<Child> = emptyList(),
    playlists: List<Playlist> = emptyList(),
) = SearchResults(query, artists, albums, songs, playlists)

/** The top result of "All": the exact artist, else the exact album, else the first one returned. */
class TopResultTest {
    @Test
    fun anArtistWhoseNameEqualsTheQueryWinsOverEverythingElse() {
        val queen = artist("Queen")
        val r = results(
            "queen",
            artists = listOf(artist("Queens of the Stone Age"), queen),
            albums = listOf(album("Queen")),
            songs = listOf(song("Queen")),
        )
        assertSame(queen, SearchResultsLayout.topResult(r)!!.payload)
        assertEquals(SuggestionType.ARTIST, SearchResultsLayout.topResult(r)!!.type)
    }

    @Test
    fun withoutAnExactArtistTheExactAlbumWins() {
        val album = album("Parachutes")
        val r = results(
            "parachutes",
            artists = listOf(artist("Coldplay")),
            albums = listOf(album("Parachutes Live"), album),
            songs = listOf(song("Parachutes")),
        )
        val top = SearchResultsLayout.topResult(r)!!
        assertEquals(SuggestionType.ALBUM, top.type)
        assertSame(album, top.payload)
    }

    @Test
    fun caseAccentsAndOuterSpacesAreIgnored() {
        val beyonce = artist("Beyoncé")
        val r = results("  BEYONCE ", artists = listOf(artist("Beyoncé Fans"), beyonce))
        assertSame(beyonce, SearchResultsLayout.topResult(r)!!.payload)

        val r2 = results("agtis", albums = listOf(album("Other"), album("Ágtis")))
        assertEquals("Ágtis", SearchResultsLayout.topResult(r2)!!.title)
    }

    @Test
    fun withoutAnExactNameTheFirstArtistAlbumOrSongIsTheFallbackInThatOrder() {
        val a = artist("Queen Tribute")
        val al = album("A Night at the Opera")
        val s = song("Dancing Queen")

        assertSame(a, SearchResultsLayout.topResult(results("queen", artists = listOf(a), albums = listOf(al), songs = listOf(s)))!!.payload)
        assertSame(al, SearchResultsLayout.topResult(results("queen", albums = listOf(al), songs = listOf(s)))!!.payload)
        val top = SearchResultsLayout.topResult(results("queen", songs = listOf(s)))!!
        assertEquals(SuggestionType.SONG, top.type)
        assertSame(s, top.payload)
        assertEquals("Singer", top.detail)
    }

    @Test
    fun anExactAlbumBeatsAnEarlierNonMatchingArtist() {
        val exact = album("Queen")
        val r = results("queen", artists = listOf(artist("Queensryche")), albums = listOf(album("The Game"), exact))
        // No artist is exactly "queen", so the exact album wins over the first artist returned.
        assertSame(exact, SearchResultsLayout.topResult(r)!!.payload)
    }

    @Test
    fun playlistsAreNeverTheTopResultAndNothingMeansNoCard() {
        assertNull(SearchResultsLayout.topResult(results("mix", playlists = listOf(playlist("Mix")))))
        assertNull(SearchResultsLayout.topResult(results("mix")))
    }

    @Test
    fun rowsWithoutAnIdOrANameAreNotCandidates() {
        val blank = ArtistID3(id = "x", name = " ")
        val good = artist("Real")
        assertSame(good, SearchResultsLayout.topResult(results("q", artists = listOf(blank, good)))!!.payload)
    }
}

/** Which chips show and what each one lists. */
class SearchResultsLayoutTest {
    private val full = results(
        "q",
        artists = (1..7).map { artist("Artist $it") },
        albums = (1..7).map { album("Album $it") },
        songs = (1..12).map { song("Song $it") },
        playlists = (1..5).map { playlist("Mix $it") },
    )

    @Test
    fun chipsAreAllThenOnlyTheTypesThatHaveResults() {
        assertEquals(
            listOf(SearchFilter.ALL, SearchFilter.SONGS, SearchFilter.ALBUMS, SearchFilter.ARTISTS, SearchFilter.PLAYLISTS),
            SearchResultsLayout.filters(full),
        )
        assertEquals(
            listOf(SearchFilter.ALL, SearchFilter.SONGS),
            SearchResultsLayout.filters(results("q", songs = listOf(song("a")))),
        )
        assertEquals(
            listOf(SearchFilter.ALL, SearchFilter.ALBUMS, SearchFilter.PLAYLISTS),
            SearchResultsLayout.filters(results("q", albums = listOf(album("a")), playlists = listOf(playlist("p")))),
        )
    }

    @Test
    fun noResultsHaveNoChipsAtAll() {
        assertTrue(SearchResultsLayout.filters(results("q")).isEmpty())
    }

    @Test
    fun aChipWithoutResultsFallsBackToAll() {
        val onlySongs = results("q", songs = listOf(song("a")))
        assertEquals(SearchFilter.SONGS, SearchResultsLayout.effectiveFilter(onlySongs, SearchFilter.SONGS))
        assertEquals(SearchFilter.ALL, SearchResultsLayout.effectiveFilter(onlySongs, SearchFilter.ALBUMS))
    }

    @Test
    fun allShowsAFewOfEachType() {
        assertEquals(3, SearchResultsLayout.artists(full, SearchFilter.ALL).size)
        assertEquals(3, SearchResultsLayout.albums(full, SearchFilter.ALL).size)
        assertEquals(5, SearchResultsLayout.songs(full, SearchFilter.ALL).size)
        assertEquals(3, SearchResultsLayout.playlists(full, SearchFilter.ALL).size)
        // In the order returned.
        assertEquals(listOf("Song 1", "Song 2", "Song 3", "Song 4", "Song 5"), SearchResultsLayout.songs(full, SearchFilter.ALL).map { it.title })
    }

    @Test
    fun aChipShowsOnlyItsTypeAndAllOfIt() {
        assertEquals(12, SearchResultsLayout.songs(full, SearchFilter.SONGS).size)
        assertTrue(SearchResultsLayout.albums(full, SearchFilter.SONGS).isEmpty())
        assertTrue(SearchResultsLayout.artists(full, SearchFilter.SONGS).isEmpty())
        assertTrue(SearchResultsLayout.playlists(full, SearchFilter.SONGS).isEmpty())

        assertEquals(7, SearchResultsLayout.albums(full, SearchFilter.ALBUMS).size)
        assertTrue(SearchResultsLayout.songs(full, SearchFilter.ALBUMS).isEmpty())
        assertEquals(7, SearchResultsLayout.artists(full, SearchFilter.ARTISTS).size)
        assertEquals(5, SearchResultsLayout.playlists(full, SearchFilter.PLAYLISTS).size)
        assertTrue(SearchResultsLayout.artists(full, SearchFilter.PLAYLISTS).isEmpty())
    }

    @Test
    fun seeAllShowsOnlyForTypesThatAllLeavesRowsOutOf() {
        for (type in SuggestionType.values()) assertTrue(SearchResultsLayout.hasMore(full, type))

        val small = results(
            "q",
            artists = (1..3).map { artist("A$it") },
            albums = (1..3).map { album("B$it") },
            songs = (1..5).map { song("S$it") },
            playlists = (1..3).map { playlist("P$it") },
        )
        for (type in SuggestionType.values()) assertEquals(type.name, false, SearchResultsLayout.hasMore(small, type))
    }

    @Test
    fun seeAllSelectsTheMatchingChip() {
        assertEquals(SearchFilter.SONGS, SearchResultsLayout.filterOf(SuggestionType.SONG))
        assertEquals(SearchFilter.ALBUMS, SearchResultsLayout.filterOf(SuggestionType.ALBUM))
        assertEquals(SearchFilter.ARTISTS, SearchResultsLayout.filterOf(SuggestionType.ARTIST))
        assertEquals(SearchFilter.PLAYLISTS, SearchResultsLayout.filterOf(SuggestionType.PLAYLIST))
    }

    @Test
    fun theResultsAreTheServerAnswerPlusTheMatchingSavedPlaylists() {
        val server = SearchResult3().also {
            it.artists = listOf(artist("Queen"))
            it.songs = listOf(song("Radio Ga Ga"))
        }
        val saved = listOf(playlist("Queen mix"), playlist("Jazz"))
        val r = SearchResults.of("queen", server, saved)

        assertEquals(1, r.artists.size)
        assertTrue(r.albums.isEmpty())
        assertEquals(listOf("Queen mix"), r.playlists.map { it.name })
        assertTrue(SearchResults.of("zzz", SearchResult3(), saved).isEmpty())
        assertTrue(SearchResults.of("zzz", null, emptyList()).isEmpty())
    }

    @Test
    fun playlistRowsOfTheSuggestionsAreCappedAndMatched() {
        val saved = (1..5).map { playlist("Queen $it") } + playlist("Jazz")
        val rows = SearchSuggestionMapper.playlistRows(saved, "queen")
        assertEquals(SearchSuggestionMapper.MAX_PLAYLISTS, rows.size)
        assertTrue(rows.all { it.type == SuggestionType.PLAYLIST })
    }
}

/** The LIKE pattern of the offline search: the user's `%`, `_` and `\` match themselves. */
class SavedSearchPatternTest {
    @Test
    fun theQueryIsWrappedAndTrimmed() {
        assertEquals("%queen%", SavedSearch.likePattern("  queen "))
    }

    @Test
    fun wildcardsAndTheEscapeCharacterAreEscaped() {
        assertEquals("%100\\%%", SavedSearch.likePattern("100%"))
        assertEquals("%a\\_b%", SavedSearch.likePattern("a_b"))
        assertEquals("%a\\\\b%", SavedSearch.likePattern("a\\b"))
    }
}

/** The last answer stays in the controller (the view model), so a new view needs no new request. */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchResultsControllerTest {
    private val states = mutableListOf<ResultsState>()
    private val fetched = mutableListOf<String>()
    private var offline = false
    private var saved = listOf(playlist("Queen mix"), playlist("Jazz"))
    private var answer: suspend (String) -> SearchResult3? = { query ->
        SearchResult3().also { it.artists = listOf(artist(query)) }
    }

    private fun TestScope.controller() = SearchResultsController(
        scope = this,
        isOffline = { offline },
        fetch = { query ->
            fetched += query
            answer(query)
        },
        savedPlaylists = { saved },
        onState = { states += it },
        fetchAllSongs = { query ->
            allSongsAsked += query
            allSongs(query)
        },
        savedMatches = { query -> savedMatches(query) },
    )

    private var savedMatches: suspend (String) -> SavedMatches = { SavedMatches.EMPTY }
    private val allSongsAsked = mutableListOf<String>()
    private var allSongs: suspend (String) -> List<Child> = { emptyList() }

    @Test
    fun playAllHandsOverEverySongTheCollectionFound() = runTest {
        allSongs = { (1..3).map { n -> song("S$n") } }
        val c = controller()
        var got: List<Child>? = null
        c.playAll("queen") { got = it }
        advanceUntilIdle()

        assertEquals(listOf("queen"), allSongsAsked)
        assertEquals(listOf("S1", "S2", "S3"), got!!.map { it.title })
    }

    @Test
    fun playAllGivesAnEmptyListWhenTheCollectionThrows() = runTest {
        allSongs = { throw IllegalStateException("boom") }
        val c = controller()
        var got: List<Child>? = null
        c.playAll("queen") { got = it }
        advanceUntilIdle()

        assertTrue(got!!.isEmpty())
    }

    @Test
    fun aNewSearchDropsARunningPlayAll() = runTest {
        val gate = CompletableDeferred<Unit>()
        allSongs = { gate.await(); listOf(song("late")) }
        val c = controller()
        var called = false
        c.playAll("queen") { called = true }
        runCurrent()
        c.search("abba")
        gate.complete(Unit)
        advanceUntilIdle()

        assertTrue(!called)
    }

    @Test
    fun clearAndCancelDropARunningPlayAll() = runTest {
        val gate = CompletableDeferred<Unit>()
        allSongs = { gate.await(); listOf(song("late")) }
        val c = controller()
        var calls = 0
        c.playAll("queen") { calls++ }
        runCurrent()
        c.clear()
        c.playAll("queen") { calls++ }
        runCurrent()
        c.cancel()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(0, calls)
    }

    private fun ResultsState.loaded() = (this as ResultsState.Loaded).results

    @Test
    fun theSearchShowsLoadingThenTheResultsWithMatchingPlaylists() = runTest {
        val c = controller()
        c.search("queen")
        assertEquals(ResultsState.Loading("queen"), states.single())

        advanceUntilIdle()
        val loaded = states.last().loaded()
        assertEquals("queen", loaded.query)
        assertEquals(listOf("queen"), loaded.artists.map { it.name })
        assertEquals(listOf("Queen mix"), loaded.playlists.map { it.name })
        assertEquals(listOf("queen"), fetched)
    }

    @Test
    fun theQueryIsTrimmedAndAnEmptyOneIsTheEmptyPage() = runTest {
        val c = controller()
        c.search("  queen ")
        advanceUntilIdle()
        assertEquals(listOf("queen"), fetched)

        c.search("   ")
        advanceUntilIdle()
        assertEquals(ResultsState.Idle, states.last())
        assertEquals(listOf("queen"), fetched)
    }

    @Test
    fun aNewViewReadsTheSameResultsFromTheControllerWithoutANewRequest() = runTest {
        val c = controller()
        c.search("queen")
        advanceUntilIdle()
        c.selectFilter(SearchFilter.ALBUMS)
        c.rememberScroll(840)
        val stateBefore = c.state

        // The view is destroyed and built again: it reads state, filter and scroll, nothing else.
        advanceUntilIdle()
        assertSame(stateBefore, c.state)
        assertEquals(SearchFilter.ALBUMS, c.filter)
        assertEquals(840, c.scrollY)
        assertEquals(listOf("queen"), fetched)
        assertEquals(2, states.size)
    }

    @Test
    fun aNewSearchReplacesTheResultsAndResetsTheChipAndTheScroll() = runTest {
        val c = controller()
        c.search("queen")
        advanceUntilIdle()
        c.selectFilter(SearchFilter.SONGS)
        c.rememberScroll(500)

        c.search("abba")
        advanceUntilIdle()
        assertEquals("abba", states.last().loaded().query)
        assertEquals(SearchFilter.ALL, c.filter)
        assertEquals(0, c.scrollY)
        assertEquals(listOf("queen", "abba"), fetched)
    }

    @Test
    fun pickingAChipScrollsBackToTheTop() = runTest {
        val c = controller()
        c.search("queen")
        advanceUntilIdle()
        c.rememberScroll(500)
        c.selectFilter(SearchFilter.ARTISTS)
        assertEquals(0, c.scrollY)

        c.rememberScroll(40)
        c.selectFilter(SearchFilter.ARTISTS)
        assertEquals(40, c.scrollY)
    }

    @Test
    fun onlyTheLatestSearchIsPublished() = runTest {
        val gate = CompletableDeferred<Unit>()
        answer = { query ->
            if (query == "queen") gate.await()
            SearchResult3().also { it.artists = listOf(artist(query)) }
        }
        val c = controller()
        c.search("queen")
        runCurrent()
        c.search("abba")
        advanceUntilIdle()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals("abba", (c.state as ResultsState.Loaded).results.query)
        assertEquals(1, states.count { it is ResultsState.Loaded })
    }

    @Test
    fun clearingGoesBackToTheEmptyPageAndDropsTheRunningRequest() = runTest {
        val gate = CompletableDeferred<Unit>()
        answer = { gate.await(); SearchResult3() }
        val c = controller()
        c.search("queen")
        runCurrent()
        c.clear()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(ResultsState.Idle, c.state)
        assertEquals(ResultsState.Idle, states.last())
        assertEquals(0, c.scrollY)
    }

    @Test
    fun clearingAfterResultsDropsThem() = runTest {
        val c = controller()
        c.search("queen")
        advanceUntilIdle()
        c.selectFilter(SearchFilter.SONGS)

        c.clear()
        assertEquals(ResultsState.Idle, c.state)
        assertEquals(SearchFilter.ALL, c.filter)
    }

    @Test
    fun offlineAnswersWithoutARequestAndKeepsTheMatchingPlaylists() = runTest {
        offline = true
        val c = controller()
        c.search("queen")
        advanceUntilIdle()

        assertTrue(fetched.isEmpty())
        val loaded = (states.last() as ResultsState.Loaded).results
        assertEquals("queen", loaded.query)
        assertTrue(loaded.savedOnly)
        assertEquals(listOf("Queen mix"), loaded.playlists.map { it.name })
    }

    @Test
    fun offlineReadsTheSavedMusicWithoutARequest() = runTest {
        offline = true
        savedMatches = { SavedMatches(songs = listOf(song("Foo"))) }
        val c = controller()
        c.search("foo")
        advanceUntilIdle()

        assertTrue(fetched.isEmpty())
        val loaded = (states.last() as ResultsState.Loaded).results
        assertTrue(loaded.savedOnly)
        assertEquals(listOf("Foo"), loaded.songs.map { it.title })
    }

    @Test
    fun offlineWithNothingSavedIsOfflineNotFailed() = runTest {
        offline = true
        val c = controller()
        c.search("zzzz")
        advanceUntilIdle()

        assertEquals(ResultsState.Offline("zzzz"), states.last())
        assertTrue(fetched.isEmpty())
    }

    @Test
    fun offlineWithAFailingSavedReadIsOffline() = runTest {
        offline = true
        savedMatches = { throw IllegalStateException("boom") }
        val c = controller()
        c.search("zzzz")
        advanceUntilIdle()

        assertEquals(ResultsState.Offline("zzzz"), states.last())
    }

    @Test
    fun playAllOfASavedOnlyPageHandsOverTheListedSongsWithNoRequest() = runTest {
        offline = true
        savedMatches = { SavedMatches(songs = listOf(song("Foo"), song("Foo 2"))) }
        allSongs = { throw AssertionError("no playAll request for saved results") }
        val c = controller()
        c.search("foo")
        advanceUntilIdle()

        var got: List<Child>? = null
        c.playAll("foo") { got = it }
        advanceUntilIdle()

        assertTrue(allSongsAsked.isEmpty())
        assertEquals(listOf("Foo", "Foo 2"), got!!.map { it.title })
    }

    @Test
    fun playAllOfAServerPageStillCollectsEverySong() = runTest {
        allSongs = { listOf(song("A"), song("B"), song("C")) }
        val c = controller()
        c.search("queen")
        advanceUntilIdle()

        var got: List<Child>? = null
        c.playAll("queen") { got = it }
        advanceUntilIdle()

        assertEquals(listOf("queen"), allSongsAsked)
        assertEquals(3, got!!.size)
    }

    @Test
    fun onlineNeverReadsTheSavedMusic() = runTest {
        savedMatches = { throw AssertionError("not offline") }
        val c = controller()
        c.search("queen")
        advanceUntilIdle()

        assertTrue(states.last() is ResultsState.Loaded)
        assertTrue(!(states.last() as ResultsState.Loaded).results.savedOnly)
    }

    @Test
    fun aFailedOrThrowingRequestOnlineIsFailed() = runTest {
        answer = { null }
        val c = controller()
        c.search("queen")
        advanceUntilIdle()
        assertEquals("queen", (states.last() as ResultsState.Failed).query)

        answer = { throw IllegalStateException("boom") }
        c.search("queens")
        advanceUntilIdle()
        assertEquals("queens", (states.last() as ResultsState.Failed).query)
    }

    @Test
    fun anAnswerWithNothingIsLoadedAndEmpty() = runTest {
        answer = { SearchResult3() }
        saved = emptyList()
        val c = controller()
        c.search("zzzz")
        advanceUntilIdle()

        assertTrue(states.last().loaded().isEmpty())
    }

    @Test
    fun cancelDropsAPendingRequest() = runTest {
        val c = controller()
        c.search("queen")
        c.cancel()
        advanceTimeBy(1000)
        advanceUntilIdle()

        assertEquals(listOf<ResultsState>(ResultsState.Loading("queen")), states)
    }
}
