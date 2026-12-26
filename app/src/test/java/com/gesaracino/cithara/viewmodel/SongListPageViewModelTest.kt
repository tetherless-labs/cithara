package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.starred.StarredState
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.repository.ArtistRepository
import com.gesaracino.cithara.repository.SavedSongsSource
import com.gesaracino.cithara.repository.SongRepository
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.util.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.doAnswer
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.whenever
import java.util.function.Consumer

/**
 * The song list page on the shared screen code (AOS-5), for every list it shows: what it shows
 * after each outcome of the opening load of a genre, a pull, a reload after a reconnect, a later
 * page that fails, and a list opened after another. Then one test per other list (the genre filter, a
 * decade, an artist's top songs, the starred songs) that its outcome reaches the state. The
 * repositories are scripted: a test ends each call when it wants, in the order the real ones do (the
 * songs, then the outcome).
 */
class SongListPageViewModelTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    /** A call of a reporting overload: the way to end it as the repository does. */
    private class Call(val args: List<Any?>, val fromServer: Boolean?, val live: MutableLiveData<List<Child>>, val onOutcome: Consumer<Boolean>) {
        fun answer(songs: List<Child>) {
            live.value = songs
            onOutcome.accept(false)
        }

        /** No usable answer: nothing is posted. */
        fun fail() = onOutcome.accept(true)
    }

    private val genreCalls = mutableListOf<Call>()
    private val pageCalls = mutableListOf<Call>()
    private val genresCalls = mutableListOf<Call>()
    private val yearCalls = mutableListOf<Call>()
    private val topCalls = mutableListOf<Call>()

    private val starred = MutableLiveData<StarredState<Child>>()
    private val starredPulls = mutableListOf<Consumer<SyncOutcome>>()
    private var starredReloads = 0

    /** [argumentCount] arguments, then "from the server" where the overload has it, then the outcome. */
    private fun call(arguments: Array<Any?>, list: MutableList<Call>, argumentCount: Int): MutableLiveData<List<Child>> =
        MutableLiveData<List<Child>>().also {
            @Suppress("UNCHECKED_CAST")
            list += Call(arguments.take(argumentCount), arguments.drop(argumentCount).dropLast(1).singleOrNull() as Boolean?, it,
                arguments.last() as Consumer<Boolean>)
        }

    private val songRepository = mock(SongRepository::class.java).also { repo ->
        whenever(repo.getGenreSample(any<Int>(), any<Int>(), any<String>(), any<Boolean>(), any<Consumer<Boolean>>()))
            .thenAnswer { call(it.arguments, genreCalls, 3) }
        whenever(repo.getSongsByGenre(any<String>(), any<Int>(), any<Consumer<Boolean>>()))
            .thenAnswer { call(it.arguments, pageCalls, 2) }
        whenever(repo.getSongsByGenres(any<ArrayList<String>>(), any<Boolean>(), any<Consumer<Boolean>>()))
            .thenAnswer { call(it.arguments, genresCalls, 1) }
        whenever(repo.getRandomSample(any<Int>(), any<Int>(), any<Int>(), any<Boolean>(), any<Consumer<Boolean>>()))
            .thenAnswer { call(it.arguments, yearCalls, 3) }
        whenever(repo.starredSongsState).thenReturn(starred)
        doAnswer {
            @Suppress("UNCHECKED_CAST")
            starredPulls += it.arguments[0] as Consumer<SyncOutcome>
            null
        }.whenever(repo).refreshStarredSongs(any())
        doAnswer { starredReloads++; null }.whenever(repo).reloadStarredSongs()
    }

    private val artistRepository = mock(ArtistRepository::class.java).also { repo ->
        whenever(repo.getTopSongs(anyOrNull<String>(), any<String>(), any<Int>(), any<Consumer<Boolean>>()))
            .thenAnswer { call(it.arguments, topCalls, 3) }
    }

    private val offline = MutableLiveData(false)
    private var reconnectsAtStart = 0L

    /** The phone's own songs (OUX-2.04): what each saved read answers with, and what was asked. */
    private class FakeSaved : SavedSongsSource {
        var ofGenres: List<Child> = emptyList()
        var ofYears: List<Child> = emptyList()
        var topSongs: List<Child> = emptyList()
        val genreAsks = mutableListOf<List<String>>()
        val yearAsks = mutableListOf<Pair<Int, Int>>()
        val artistAsks = mutableListOf<String>()

        override fun forGenres(names: List<String>, callback: Consumer<List<Child>>) {
            genreAsks += names
            callback.accept(ofGenres)
        }

        override fun forYears(from: Int, to: Int, callback: Consumer<List<Child>>) {
            yearAsks += from to to
            callback.accept(ofYears)
        }

        override fun topSongsOf(artistId: String, callback: Consumer<List<Child>>) {
            artistAsks += artistId
            callback.accept(topSongs)
        }
    }

    private val saved = FakeSaved()

    // Online unless a test says otherwise: the pull goes on at once.
    private val prepare = PullPrepare.Controlled()

    // Built on first use: the constructor needs the instant executor rule.
    private val viewModel: SongListPageViewModel by lazy {
        SongListPageViewModel(mock(Application::class.java), songRepository, artistRepository, offline, reconnectsAtStart, saved, prepare)
    }

    private val states = mutableListOf<SectionState?>()

    private fun songs(vararg ids: String) = ids.map { Child(it) }
    private fun ids(list: List<Child>?) = list?.map { it.id }
    private val state get() = viewModel.songsSectionState.value
    private val shown get() = ids(viewModel.songList.value)

    private fun observe() {
        viewModel.songsSectionState.observeForever { states += it }
        viewModel.songList.observeForever { }
        viewModel.refreshing.observeForever { }
    }

    /** The page of the genre [name], opened as the fragment does: the fields, then the load. */
    private fun openGenre(name: String = "Rock", perPage: Int = 500) {
        viewModel.title = Constants.MEDIA_BY_GENRE
        viewModel.genre = Genre(name)
        viewModel.maxNumberByGenre = perPage
        viewModel.openList()
        if (states.isEmpty()) observe()
    }

    @Test
    fun reopeningAfterOfflineSwitchWaitsForReconnect() {
        openGenre()
        genreCalls.single().answer(songs("old"))
        offline.value = true
        viewModel.prepareMusicFolderForOpen("other")
        viewModel.openList()
        assertEquals(1, genreCalls.size)
        assertNull(shown)
        offline.value = false
        viewModel.onReconnects(1L)
        assertEquals(2, genreCalls.size)
        genreCalls.last().answer(songs("new"))
        assertEquals(listOf("new"), shown)
    }

    @Test
    fun folderSwitchDropsLateAnswersAndDoesNotRequestOffline() {
        openGenre()
        viewModel.onMusicFolderChanged("one")
        assertEquals(2, genreCalls.size)
        viewModel.onMusicFolderChanged("one")
        assertEquals(2, genreCalls.size)
        genreCalls[0].answer(songs("old"))
        assertNull(shown)
        genreCalls[1].answer(songs("new"))
        assertEquals(listOf("new"), shown)
        offline.value = true
        viewModel.onMusicFolderChanged("two")
        assertEquals(2, genreCalls.size)
        assertNull(shown)
        offline.value = false
        viewModel.onReconnects(1L)
        assertEquals(3, genreCalls.size)
        genreCalls[2].answer(songs("newest"))
        assertEquals(listOf("newest"), shown)
    }

    @Test
    fun serverChangeWaitsForOutstandingGenrePageAndRestartsFromFirstPage() {
        viewModel.onServerChanges("server", mapOf("server" to 1L)) // baseline
        openGenre(perPage = 2)
        genreCalls.single().answer(songs("old1", "old2"))
        viewModel.getSongsByPage()
        viewModel.onServerChanges("server", mapOf("server" to 2L))
        viewModel.onServerChanges("server", mapOf("server" to 3L))
        assertEquals(1, genreCalls.size)
        pageCalls.single().answer(songs("stale"))
        assertEquals(listOf("old1", "old2"), shown)
        assertEquals(2, genreCalls.size)
        genreCalls.last().answer(songs("new"))
        assertEquals(listOf("new"), shown)
        viewModel.onServerChanges("server", mapOf("server" to 3L))
        viewModel.onServerChanges("other", mapOf("other" to 9L))
        assertEquals(2, genreCalls.size)
    }

    @Test
    fun serverChangeLeavesStarredRevalidationToRepositoryObservation() {
        viewModel.onServerChanges("server", mapOf("server" to 1L))
        viewModel.title = Constants.MEDIA_STARRED
        viewModel.openList()
        viewModel.onServerChanges("server", mapOf("server" to 2L))
        assertEquals(0, starredReloads)
        assertEquals(0, starredPulls.size)
    }

    // ---- the genre: each state

    @Test
    fun theFirstLoadIsLoadingUntilItEnds() {
        openGenre()

        assertEquals(1, genreCalls.size)
        assertEquals("the request is the genre's: 500 songs up to year 3000", listOf<Any?>(500, 3000, "Rock"), genreCalls.single().args)
        assertEquals(SectionState.LOADING, state)
        assertNull("no list yet", viewModel.songList.value)
    }

    @Test
    fun anAnswerWithSongsShowsThem() {
        openGenre()

        genreCalls.single().answer(songs("a", "b"))

        assertEquals(SectionState.DATA, state)
        assertEquals(listOf("a", "b"), shown)
    }

    @Test
    fun anAnswerWithNoSongsIsEmpty() {
        openGenre()

        genreCalls.single().answer(emptyList())

        assertEquals("the server answered: No content", SectionState.EMPTY, state)
        assertEquals(emptyList<String>(), shown)
    }

    @Test
    fun aFailedLoadOnlineIsCouldntUpdate() {
        openGenre()

        genreCalls.single().fail()

        assertEquals(SectionState.NOTICE_ONLY, state)
        assertNull("nothing was posted", viewModel.songList.value)
    }

    @Test
    fun offlineWithNothingIsUnavailableOffline() {
        offline.value = true
        openGenre()

        assertEquals("at once, there is nothing to wait for", SectionState.UNAVAILABLE_OFFLINE, state)
        genreCalls.single().fail()
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state)
    }

    @Test
    fun comingBackOnlineLeavesUnavailableOfflineForTheLoadsOutcome() {
        offline.value = true
        openGenre()
        genreCalls.single().fail()

        offline.value = false

        assertEquals("online and the last load failed", SectionState.NOTICE_ONLY, state)
    }

    // ---- the genre: a pull

    @Test
    fun aPullThatAnswersReplacesTheListAndEndsTheSpinner() {
        openGenre()
        genreCalls.single().answer(songs("a", "b"))
        var failed = 0

        viewModel.refresh { failed++ }
        assertEquals("the spinner is on", true, viewModel.refreshing.value)
        assertEquals("the list stays while it runs", listOf("a", "b"), shown)
        assertEquals(2, genreCalls.size)
        genreCalls[1].answer(songs("c"))

        assertEquals(false, viewModel.refreshing.value)
        assertEquals(listOf("c"), shown)
        assertEquals(SectionState.DATA, state)
        assertEquals("no message for an answer", 0, failed)
        assertEquals("only the pull must be the server's answer", listOf(false, true), genreCalls.map { it.fromServer })
    }

    @Test
    fun aPullThatFailsKeepsTheListAndShowsTheNoticeOnline() {
        openGenre()
        genreCalls.single().answer(songs("a", "b"))
        var failed = 0

        viewModel.refresh { failed++ }
        genreCalls[1].fail()

        assertEquals(false, viewModel.refreshing.value)
        assertEquals(listOf("a", "b"), shown)
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
        assertEquals("the failure is told once", 1, failed)
    }

    @Test
    fun aPullThatFailsOfflineKeepsTheListWithNoNotice() {
        openGenre()
        genreCalls.single().answer(songs("a", "b"))
        offline.value = true
        var failed = 0

        viewModel.refresh { failed++ }
        assertEquals("a pull asks the server although the app thinks it is offline", 2, genreCalls.size)
        genreCalls[1].fail()

        assertEquals(listOf("a", "b"), shown)
        assertEquals("offline: the saved data, no notice", SectionState.DATA, state)
        assertEquals("the message bar still says it", 1, failed)
    }

    @Test
    fun aPullAnswerThatIsEmptyReplacesTheListWithNoContent() {
        openGenre()
        genreCalls.single().answer(songs("a"))

        viewModel.refresh(null)
        genreCalls[1].answer(emptyList())

        assertEquals(SectionState.EMPTY, state)
    }

    @Test
    fun aPullAfterAFailedLoadThatAnswersClearsTheFailure() {
        openGenre()
        genreCalls.single().fail()

        viewModel.refresh(null)
        genreCalls[1].answer(songs("a"))

        assertEquals(SectionState.DATA, state)
        assertEquals(listOf("a"), shown)
    }

    @Test
    fun aSecondPullWhileOneRunsDoesNothing() {
        openGenre()
        genreCalls.single().answer(songs("a"))

        viewModel.refresh(null)
        viewModel.refresh(null)

        assertEquals(2, genreCalls.size)
    }

    // ---- the pull when the server is away (ManualRefresh answers at once)

    @Test
    fun anUnreachablePullEndsAtOnceWithTheOfflineMessageOnceAndAsksNothing() {
        openGenre()
        genreCalls.single().answer(songs("a"))
        prepare.answer = false
        var messages = 0

        viewModel.refresh { messages++ }

        assertEquals(false, viewModel.refreshing.value)
        assertEquals(1, messages)
        assertEquals(1, genreCalls.size)
        assertEquals(listOf("a"), shown)
    }

    @Test
    fun anUnreachablePullOfTheStarredSongsAsksNothing() {
        viewModel.title = Constants.MEDIA_STARRED
        viewModel.openList()
        observe()
        prepare.answer = false
        var messages = 0

        viewModel.refresh { messages++ }

        assertEquals(false, viewModel.refreshing.value)
        assertEquals(1, messages)
        assertEquals(0, starredPulls.size)
    }

    @Test
    fun whenTheServerAnswersLaterTheListIsAskedAgainQuietly() {
        openGenre()
        genreCalls.single().answer(songs("a"))
        prepare.answer = false
        var messages = 0
        viewModel.refresh { messages++ }
        val spinner = mutableListOf<Boolean?>()
        viewModel.refreshing.observeForever { spinner += it }

        prepare.backOnline.single().run()
        assertEquals(2, genreCalls.size)
        assertEquals("the quiet repeat is the pull: only the server's answer counts", true, genreCalls[1].fromServer)
        genreCalls[1].answer(songs("b"))

        assertEquals(listOf<Boolean?>(false), spinner)
        assertEquals(listOf("b"), shown)
        assertEquals(1, messages)
    }

    @Test
    fun whenTheServerAnswersLaterTheStarredSongsAreAskedAgainQuietly() {
        viewModel.title = Constants.MEDIA_STARRED
        viewModel.openList()
        observe()
        prepare.answer = false
        var messages = 0
        viewModel.refresh { messages++ }

        prepare.backOnline.single().run()
        assertEquals(1, starredPulls.size)
        starredPulls.single().accept(SyncOutcome.Failed(RemoteError.Malformed))

        assertEquals(false, viewModel.refreshing.value)
        assertEquals(1, messages)
    }

    @Test
    fun theQuietRefreshDoesNothingAfterTheModelIsClearedOrTheListChanged() {
        openGenre()
        genreCalls.single().answer(songs("a"))
        prepare.answer = false
        viewModel.refresh(null)
        openGenre("Jazz")
        val callsAfterOpening = genreCalls.size
        prepare.backOnline[0].run()
        assertEquals(callsAfterOpening, genreCalls.size)

        viewModel.refresh(null)
        viewModel.onCleared()
        prepare.backOnline[1].run()
        assertEquals(callsAfterOpening, genreCalls.size)
    }

    @Test
    fun anOnlinePullAnswerAfterTheListChangedTouchesNothing() {
        openGenre()
        genreCalls.single().answer(songs("a"))
        prepare.answer = null
        var messages = 0
        viewModel.refresh { messages++ }
        openGenre("Jazz")
        val callsAfterOpening = genreCalls.size

        prepare.ready.single().accept(true)

        assertEquals(callsAfterOpening, genreCalls.size)
        assertEquals(0, messages)
    }

    @Test
    fun aPullBeforeAnyListIsOpenedDoesNothing() {
        viewModel.refresh(null)

        assertEquals(0, genreCalls.size)
        assertEquals(false, viewModel.refreshing.value)
    }

    // ---- the genre: the reload after a reconnect

    @Test
    fun aReconnectReloadsAFirstLoadThatFailed() {
        openGenre()
        genreCalls.single().fail()

        viewModel.onReconnects(1)
        assertEquals("asked again", 2, genreCalls.size)
        assertEquals("loading again, not the failure", SectionState.LOADING, state)
        genreCalls[1].answer(songs("a"))

        assertEquals(SectionState.DATA, state)
        assertEquals(listOf("a"), shown)
    }

    @Test
    fun aReconnectReloadsAFailedPullAndAnswerReplacesTheList() {
        openGenre()
        genreCalls.single().answer(songs("a"))
        viewModel.refresh(null)
        genreCalls[1].fail()
        assertEquals(SectionState.DATA_WITH_NOTICE, state)

        viewModel.onReconnects(1)
        assertEquals(3, genreCalls.size)
        assertEquals("the list stays while it reloads", listOf("a"), shown)
        assertEquals(false, viewModel.refreshing.value)
        genreCalls[2].answer(songs("z"))

        assertEquals(listOf("z"), shown)
        assertEquals(SectionState.DATA, state)
    }

    @Test
    fun aReconnectAfterAGoodLoadReloadsNothing() {
        openGenre()
        genreCalls.single().answer(songs("a"))

        viewModel.onReconnects(1)

        assertEquals(1, genreCalls.size)
    }

    @Test
    fun aReconnectWhileTheFirstLoadRunsReloadsNothing() {
        openGenre()

        viewModel.onReconnects(1)

        assertEquals("its outcome is not known yet", 1, genreCalls.size)
    }

    @Test
    fun aReconnectReloadsOncePerRiseOfTheCount() {
        openGenre()
        genreCalls.single().fail()

        viewModel.onReconnects(1)
        genreCalls[1].fail()
        viewModel.onReconnects(1) // the same count again: no new reconnect
        assertEquals(2, genreCalls.size)

        viewModel.onReconnects(2)
        assertEquals(3, genreCalls.size)
    }

    @Test
    fun theCountAtTheStartOfTheViewModelIsNotAReconnect() {
        reconnectsAtStart = 5
        openGenre()
        genreCalls.single().fail()

        viewModel.onReconnects(5)

        assertEquals(1, genreCalls.size)
    }

    @Test
    fun aReconnectWhileAPullRunsReloadsNothing() {
        openGenre()
        genreCalls.single().fail()
        viewModel.refresh(null)

        viewModel.onReconnects(1)

        assertEquals("the pull is the load", 2, genreCalls.size)
    }

    @Test
    fun aReconnectBeforeAnyListIsOpenedReloadsNothing() {
        viewModel.onReconnects(1)

        assertEquals(0, genreCalls.size)
    }

    // ---- the genre: the later pages

    private fun onFirstPageOfTwo(): Unit {
        openGenre(perPage = 2)
        genreCalls.single().answer(songs("a", "b"))
    }

    @Test
    fun aLaterPageIsAskedForByItsNumberAndAppended() {
        onFirstPageOfTwo()

        viewModel.getSongsByPage()
        assertEquals(listOf<Any?>("Rock", 1), pageCalls.single().args)
        assertTrue(viewModel.isLoadingMore)
        pageCalls.single().answer(songs("c", "d"))

        assertEquals(listOf("a", "b", "c", "d"), shown)
        assertEquals(SectionState.DATA, state)
        assertFalse(viewModel.isLoadingMore)
    }

    @Test
    fun aLaterPageThatFailsKeepsTheListAndShowsTheNoticeOnline() {
        onFirstPageOfTwo()

        viewModel.getSongsByPage()
        pageCalls.single().fail()

        assertEquals(listOf("a", "b"), shown)
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
        assertFalse(viewModel.isLoadingMore)
    }

    @Test
    fun aLaterPageThatFailsOfflineKeepsTheListWithNothingMore() {
        onFirstPageOfTwo()
        offline.value = true

        viewModel.getSongsByPage()
        pageCalls.single().fail()

        assertEquals(listOf("a", "b"), shown)
        assertEquals(SectionState.DATA, state)
    }

    @Test
    fun aFailedLaterPageIsNotAskedForAgainByScrolling() {
        onFirstPageOfTwo()
        viewModel.getSongsByPage()
        pageCalls.single().fail()

        viewModel.getSongsByPage()
        viewModel.getSongsByPage()

        assertEquals("one request per scroll event would hammer a server that is down", 1, pageCalls.size)
    }

    @Test
    fun aReconnectAsksAgainForAFailedLaterPageAndNotForTheFirst() {
        onFirstPageOfTwo()
        viewModel.getSongsByPage()
        pageCalls.single().fail()

        viewModel.onReconnects(1)

        assertEquals("the first page was fine: it stays", 1, genreCalls.size)
        assertEquals("the same page, again", listOf<Any?>("Rock", 1), pageCalls[1].args)
        pageCalls[1].answer(songs("c", "d"))
        assertEquals(listOf("a", "b", "c", "d"), shown)
        assertEquals(SectionState.DATA, state)
    }

    @Test
    fun aLaterPageThatSucceedsClearsTheNoticeOfAnEarlierOne() {
        onFirstPageOfTwo()
        viewModel.getSongsByPage()
        pageCalls.single().fail()
        assertEquals(SectionState.DATA_WITH_NOTICE, state)

        viewModel.onReconnects(1)
        pageCalls[1].answer(songs("c"))

        assertEquals(SectionState.DATA, state)
    }

    @Test
    fun aLaterPageWithNoSongsEndsTheList() {
        onFirstPageOfTwo()
        viewModel.getSongsByPage()
        pageCalls.single().answer(emptyList())

        viewModel.getSongsByPage()

        assertEquals(listOf("a", "b"), shown)
        assertEquals("nothing more to ask for", 1, pageCalls.size)
        assertEquals(SectionState.DATA, state)
    }

    @Test
    fun noLaterPageIsAskedWhileOneIsOut() {
        onFirstPageOfTwo()

        viewModel.getSongsByPage()
        viewModel.getSongsByPage()

        assertEquals(1, pageCalls.size)
    }

    @Test
    fun aListThatIsNotAWholeNumberOfPagesAsksForNoMore() {
        openGenre(perPage = 2)
        genreCalls.single().answer(songs("a", "b", "c"))

        viewModel.getSongsByPage()

        assertEquals(0, pageCalls.size)
    }

    @Test
    fun noLaterPageIsAskedBeforeTheFirstListArrived() {
        openGenre(perPage = 2)

        viewModel.getSongsByPage()

        assertEquals(0, pageCalls.size)
    }

    @Test
    fun theOtherListsHaveNoLaterPages() {
        viewModel.title = Constants.MEDIA_BY_YEAR
        viewModel.year = 1990
        viewModel.openList()
        observe()
        yearCalls.single().answer(songs("a"))

        viewModel.getSongsByPage()

        assertEquals(0, pageCalls.size)
    }

    @Test
    fun aPullThatAnswersWhileALaterPageIsOutDropsThatPage() {
        onFirstPageOfTwo()
        viewModel.getSongsByPage()

        viewModel.refresh(null)
        genreCalls[1].answer(songs("x", "y"))
        pageCalls.single().answer(songs("late1", "late2"))

        assertEquals("the page belongs to the list that was replaced", listOf("x", "y"), shown)
        assertFalse(viewModel.isLoadingMore)
    }

    // ---- the genre: a list opened after another

    @Test
    fun anAnswerForThePreviousGenreIsDropped() {
        openGenre("Rock")
        val rock = genreCalls.single()

        openGenre("Jazz")
        assertEquals("loading, not the songs of the list before", SectionState.LOADING, state)
        rock.answer(songs("r1"))

        assertEquals(SectionState.LOADING, state)
        assertNull(viewModel.songList.value)

        genreCalls[1].answer(songs("j1"))
        assertEquals(SectionState.DATA, state)
        assertEquals(listOf("j1"), shown)
    }

    @Test
    fun aFailureForThePreviousGenreIsDropped() {
        openGenre("Rock")
        val rock = genreCalls.single()
        openGenre("Jazz")
        genreCalls[1].answer(songs("j1"))

        rock.fail()

        assertEquals(SectionState.DATA, state)
        assertEquals(listOf("j1"), shown)
    }

    @Test
    fun aNewGenreClearsTheSongsAndTheFailureOfTheOneBefore() {
        openGenre("Rock")
        genreCalls.single().answer(songs("r1"))
        viewModel.refresh(null)
        genreCalls[1].fail()
        assertEquals(SectionState.DATA_WITH_NOTICE, state)

        openGenre("Jazz")

        assertNull(viewModel.songList.value)
        assertEquals(SectionState.LOADING, state)
    }

    @Test
    fun aPullOfThePreviousGenreEndsNothingOnTheNewOne() {
        openGenre("Rock")
        genreCalls.single().answer(songs("r1"))
        var failed = 0
        viewModel.refresh { failed++ }
        assertEquals(true, viewModel.refreshing.value)

        openGenre("Jazz")
        assertEquals("the new page has no pull running", false, viewModel.refreshing.value)
        viewModel.refresh(null) // a pull on the new page
        assertEquals(true, viewModel.refreshing.value)
        genreCalls[1].fail() // Rock's pull ends late, with a failure

        assertEquals("the new page's pull is still running", true, viewModel.refreshing.value)
        assertEquals("no message for a pull the user has left", 0, failed)
    }

    @Test
    fun aLaterPageOfThePreviousGenreIsDropped() {
        openGenre("Rock", perPage = 2)
        genreCalls.single().answer(songs("a", "b"))
        viewModel.getSongsByPage()
        val rockPage = pageCalls.single()

        openGenre("Jazz", perPage = 2)
        genreCalls[1].answer(songs("j1", "j2"))
        rockPage.answer(songs("r3", "r4"))

        assertEquals(listOf("j1", "j2"), shown)
        assertFalse("the Jazz page can ask for its own", viewModel.isLoadingMore)
    }

    @Test
    fun aReconnectReloadsTheListOnScreenNotThePreviousOne() {
        openGenre("Rock")
        genreCalls.single().fail()
        openGenre("Jazz")
        genreCalls[1].fail()

        viewModel.onReconnects(1)

        assertEquals(3, genreCalls.size)
        assertEquals("Jazz", genreCalls[2].args[2])
    }

    // ---- the same list opened again (the view was built again)

    @Test
    fun theSameGenreOpenedAgainKeepsItsSongsWhileItLoads() {
        openGenre()
        genreCalls.single().answer(songs("a", "b"))

        viewModel.openList()

        assertEquals(2, genreCalls.size)
        assertEquals(listOf("a", "b"), shown)
        assertEquals(SectionState.DATA, state)
        genreCalls[1].answer(songs("c"))
        assertEquals(listOf("c"), shown)
    }

    @Test
    fun theOlderLoadOfTheSameListIsDroppedWhenAnotherWasStarted() {
        openGenre()
        val older = genreCalls.single()
        viewModel.openList()

        older.answer(songs("old"))
        assertNull("the newer load is the one that counts", viewModel.songList.value)
        assertEquals(SectionState.LOADING, state)

        genreCalls[1].answer(songs("new"))
        assertEquals(listOf("new"), shown)
    }

    @Test
    fun theSameGenreOpenedAgainAfterAFailureShowsLoadingAgain() {
        openGenre()
        genreCalls.single().fail()
        assertEquals(SectionState.NOTICE_ONLY, state)

        viewModel.openList()

        assertEquals(SectionState.LOADING, state)
    }

    @Test
    fun theSameGenreOpenedAgainAfterAFailedPullKeepsTheNoticeUntilTheAnswer() {
        openGenre()
        genreCalls.single().answer(songs("a"))
        viewModel.refresh(null)
        genreCalls[1].fail()

        viewModel.openList()
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
        genreCalls[2].answer(songs("a"))

        assertEquals(SectionState.DATA, state)
    }

    // ---- the other lists

    @Test
    fun aDecadeOutcomeReachesTheState() {
        viewModel.title = Constants.MEDIA_BY_YEAR
        viewModel.year = 1990
        viewModel.openList()
        observe()

        assertEquals("a decade: the years 1990 to 2000, 500 songs", listOf<Any?>(500, 1990, 2000), yearCalls.single().args)
        assertEquals(SectionState.LOADING, state)
        yearCalls.single().fail()
        assertEquals(SectionState.NOTICE_ONLY, state)

        viewModel.refresh(null)
        yearCalls[1].answer(songs("a"))
        assertEquals(SectionState.DATA, state)

        viewModel.refresh(null)
        yearCalls[2].answer(emptyList())
        assertEquals(SectionState.EMPTY, state)
        assertEquals(listOf(false, true, true), yearCalls.map { it.fromServer })
    }

    @Test
    fun aDecadeReloadsAfterAReconnectOnlyAfterAFailure() {
        viewModel.title = Constants.MEDIA_BY_YEAR
        viewModel.year = 1990
        viewModel.openList()
        observe()
        yearCalls.single().fail()

        viewModel.onReconnects(1)
        yearCalls[1].answer(songs("a"))
        viewModel.onReconnects(2)

        assertEquals(2, yearCalls.size)
        assertEquals(SectionState.DATA, state)
    }

    @Test
    fun theGenreFilterOutcomeReachesTheState() {
        viewModel.title = Constants.MEDIA_BY_GENRES
        viewModel.filters = arrayListOf("Rock", "Jazz")
        viewModel.openList()
        observe()

        assertEquals("the genres of the filter, in the order picked", listOf<Any?>(arrayListOf("Rock", "Jazz")), genresCalls.single().args)
        genresCalls.single().fail()
        assertEquals(SectionState.NOTICE_ONLY, state)

        viewModel.refresh(null)
        genresCalls[1].answer(songs("a", "b"))
        assertEquals(SectionState.DATA, state)
        assertEquals(listOf("a", "b"), shown)

        viewModel.refresh(null)
        genresCalls[2].fail()
        assertEquals("the list stays", SectionState.DATA_WITH_NOTICE, state)
        assertEquals(listOf("a", "b"), shown)
        assertEquals(listOf(false, true, true), genresCalls.map { it.fromServer })
    }

    @Test
    fun theGenreFilterEmptyAnswerIsNoContent() {
        viewModel.title = Constants.MEDIA_BY_GENRES
        viewModel.filters = arrayListOf("Rock")
        viewModel.openList()
        observe()

        genresCalls.single().answer(emptyList())

        assertEquals(SectionState.EMPTY, state)
    }

    @Test
    fun anArtistsTopSongsOutcomeReachesTheState() {
        viewModel.title = Constants.MEDIA_BY_ARTIST
        viewModel.artist = ArtistID3(id = "r1", name = "Lumen")
        viewModel.openList()
        observe()

        assertEquals(listOf<Any?>("r1", "Lumen", 50), topCalls.single().args)
        topCalls.single().answer(songs("a"))
        assertEquals(SectionState.DATA, state)

        viewModel.refresh(null)
        topCalls[1].fail()
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
        assertEquals(listOf("a"), shown)

        viewModel.refresh(null)
        topCalls[2].answer(emptyList())
        assertEquals("an artist with no top songs: No content", SectionState.EMPTY, state)
    }

    @Test
    fun anArtistsTopSongsFailureOfflineWithNothingIsUnavailableOffline() {
        offline.value = true
        viewModel.title = Constants.MEDIA_BY_ARTIST
        viewModel.artist = ArtistID3(id = "r1", name = "Lumen")
        viewModel.openList()
        observe()
        topCalls.single().fail()

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state)
    }

    @Test
    fun aListThisPageDoesNotLoadIsEmptyAndNotFailed() {
        viewModel.title = Constants.MEDIA_DOWNLOADED
        viewModel.openList()
        observe()

        assertEquals(SectionState.EMPTY, state)
    }

    // ---- the starred songs: the saved copy and its sync state

    private fun openStarred() {
        viewModel.title = Constants.MEDIA_STARRED
        viewModel.openList()
        observe()
    }

    private fun starredState(failed: Boolean, settled: Boolean, vararg ids: String) =
        StarredState(songs(*ids), loadFailed = failed, settled = settled)

    @Test
    fun theStarredListIsLoadingUntilTheSavedCopyIsSettled() {
        openStarred()
        assertEquals(SectionState.LOADING, state)

        starred.value = starredState(failed = false, settled = false)
        assertEquals("the first load of an empty copy has no answer yet", SectionState.LOADING, state)
        assertEquals(0, genreCalls.size + yearCalls.size)
    }

    @Test
    fun theStarredListShowsTheSavedSongs() {
        openStarred()

        starred.value = starredState(failed = false, settled = true, "s1", "s2")

        assertEquals(SectionState.DATA, state)
        assertEquals(listOf("s1", "s2"), shown)
    }

    @Test
    fun theStarredListShowsTheSavedSongsOfflineWithNoNotice() {
        offline.value = true
        openStarred()

        starred.value = starredState(failed = true, settled = true, "s1")

        assertEquals("what it showed offline before: the saved songs, and it still does", SectionState.DATA, state)
        assertEquals(listOf("s1"), shown)
    }

    @Test
    fun theStarredListWithSavedSongsAndAFailedUpdateShowsTheNoticeOnline() {
        openStarred()

        starred.value = starredState(failed = true, settled = true, "s1")

        assertEquals(SectionState.DATA_WITH_NOTICE, state)
        assertEquals(listOf("s1"), shown)
    }

    @Test
    fun theStarredListWithNothingSavedAndAFailedLoadIsCouldntUpdate() {
        openStarred()

        starred.value = starredState(failed = true, settled = true)

        assertEquals(SectionState.NOTICE_ONLY, state)
    }

    @Test
    fun theStarredListWithNothingSavedOfflineIsUnavailableOffline() {
        offline.value = true
        openStarred()

        starred.value = starredState(failed = false, settled = false)

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state)
    }

    @Test
    fun theStarredListTheServerAnsweredEmptyIsNoContent() {
        openStarred()

        starred.value = starredState(failed = false, settled = true)

        assertEquals(SectionState.EMPTY, state)
    }

    @Test
    fun theStarredListFollowsTheSavedCopyAsItChanges() {
        openStarred()
        starred.value = starredState(failed = false, settled = true, "s1")

        starred.value = starredState(failed = false, settled = true, "s1", "s2")

        assertEquals(listOf("s1", "s2"), shown)
    }

    @Test
    fun theStarredListIsACopyThePageMayShuffle() {
        openStarred()
        val repositoryList = songs("s1", "s2", "s3")
        starred.value = StarredState(repositoryList, loadFailed = false, settled = true)

        assertTrue("the page holds its own list", viewModel.songList.value !== repositoryList)
    }

    @Test
    fun aStarredPullAsksTheRepositoryAndEndsTheSpinnerWithAnyOutcome() {
        openStarred()
        starred.value = starredState(failed = false, settled = true, "s1")
        var failed = 0

        viewModel.refresh { failed++ }
        assertEquals(true, viewModel.refreshing.value)
        assertEquals(1, starredPulls.size)
        starredPulls.single().accept(SyncOutcome.Success)

        assertEquals(false, viewModel.refreshing.value)
        assertEquals("no message for an answer", 0, failed)
    }

    @Test
    fun aStarredPullThatFailsTellsItOnceAndTheListKeepsItsSongs() {
        openStarred()
        starred.value = starredState(failed = false, settled = true, "s1")
        var failed = 0

        viewModel.refresh { failed++ }
        // The repository records the failure in the sync state, which the list follows.
        starred.value = starredState(failed = true, settled = true, "s1")
        starredPulls.single().accept(SyncOutcome.Failed(RemoteError.Malformed))

        assertEquals(false, viewModel.refreshing.value)
        assertEquals(1, failed)
        assertEquals(SectionState.DATA_WITH_NOTICE, state)
        assertEquals(listOf("s1"), shown)
    }

    @Test
    fun aStarredPullThatWasSkippedSaysNothing() {
        openStarred()
        var failed = 0

        viewModel.refresh { failed++ }
        starredPulls.single().accept(SyncOutcome.Skipped("network-only"))

        assertEquals(false, viewModel.refreshing.value)
        assertEquals(0, failed)
    }

    @Test
    fun aStarredPullThatEndsAfterTheListChangedEndsNothing() {
        openStarred()
        var failed = 0
        viewModel.refresh { failed++ }
        val pull = starredPulls.single()

        viewModel.title = Constants.MEDIA_BY_YEAR
        viewModel.year = 1990
        viewModel.openList()
        viewModel.refresh(null)
        pull.accept(SyncOutcome.Failed(RemoteError.Malformed))

        assertEquals("the pull of the new list runs on", true, viewModel.refreshing.value)
        assertEquals(0, failed)
    }

    @Test
    fun aReconnectAsksForTheStarredDataAgainOnlyAfterAFailure() {
        openStarred()
        starred.value = starredState(failed = false, settled = true, "s1")

        viewModel.onReconnects(1)
        assertEquals(0, starredReloads)

        starred.value = starredState(failed = true, settled = true, "s1")
        viewModel.onReconnects(2)
        assertEquals(1, starredReloads)
    }

    @Test
    fun theStarredSourceIsLeftWhenAnotherListIsOpened() {
        openStarred()
        starred.value = starredState(failed = false, settled = true, "s1")

        viewModel.title = Constants.MEDIA_BY_YEAR
        viewModel.year = 1990
        viewModel.openList()
        assertNull(viewModel.songList.value)
        starred.value = starredState(failed = false, settled = true, "s1", "s2")

        assertNull("the starred copy does not feed the decade", viewModel.songList.value)
        assertEquals(SectionState.LOADING, state)
    }

    // ---- the phone's own songs instead of "nothing saved" (OUX-2.04)

    @Test
    fun offlineAGenreShowsItsDownloadedSongsAsSavedOnly() {
        saved.ofGenres = songs("d1", "d2")
        offline.value = true
        openGenre("Rock")
        genreCalls.single().fail()

        assertEquals(SectionState.DATA_SAVED_ONLY, state)
        assertEquals(listOf("d1", "d2"), shown)
        assertEquals(listOf(listOf("Rock")), saved.genreAsks)
    }

    @Test
    fun offlineAGenreWithNothingDownloadedKeepsTheOfflineText() {
        offline.value = true
        openGenre("Rock")
        genreCalls.single().fail()

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state)
        assertNull(viewModel.songList.value)
    }

    @Test
    fun anOnlineFailureShowsTheDownloadedSongsWithCouldntUpdate() {
        saved.ofGenres = songs("d1")
        openGenre("Rock")
        genreCalls.single().fail()

        assertEquals(SectionState.DATA_WITH_NOTICE, state)
        assertEquals(listOf("d1"), shown)
    }

    @Test
    fun theServersAnswerReplacesTheSavedSongs() {
        saved.ofGenres = songs("d1")
        offline.value = true
        openGenre("Rock")
        genreCalls.single().fail()
        assertEquals(SectionState.DATA_SAVED_ONLY, state)

        offline.value = false
        viewModel.onReconnects(1)
        genreCalls.last().answer(songs("s1", "s2"))

        assertEquals(SectionState.DATA, state)
        assertEquals(listOf("s1", "s2"), shown)
    }

    @Test
    fun anAnsweredEmptyListIsNoContentNotTheSavedSongs() {
        saved.ofGenres = songs("d1")
        openGenre("Rock")
        genreCalls.single().answer(emptyList())

        assertEquals(SectionState.EMPTY, state)
        assertEquals(0, saved.genreAsks.size)
    }

    @Test
    fun theSavedSongsOfOneListAreNotShownOnAnother() {
        saved.ofGenres = songs("d1")
        offline.value = true
        openGenre("Rock")
        genreCalls.single().fail()
        assertEquals(listOf("d1"), shown)

        saved.ofGenres = emptyList()
        openGenre("Jazz")
        genreCalls.last().fail()

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, state)
        assertNull(viewModel.songList.value)
    }

    @Test
    fun aDecadeOfflineShowsTheDownloadedSongsOfItsYears() {
        saved.ofYears = songs("y1")
        offline.value = true
        viewModel.title = Constants.MEDIA_BY_YEAR
        viewModel.year = 1990
        viewModel.openList()
        observe()
        yearCalls.single().fail()

        assertEquals(SectionState.DATA_SAVED_ONLY, state)
        assertEquals(listOf("y1"), shown)
        assertEquals("the years the server is asked for", listOf(1990 to 2000), saved.yearAsks)
    }

    @Test
    fun theGenreFilterOfflineShowsTheDownloadedSongsOfAllItsGenres() {
        saved.ofGenres = songs("f1", "f2")
        offline.value = true
        viewModel.title = Constants.MEDIA_BY_GENRES
        viewModel.filters = arrayListOf("Rock", "Jazz")
        viewModel.openList()
        observe()
        genresCalls.single().fail()

        assertEquals(SectionState.DATA_SAVED_ONLY, state)
        assertEquals(listOf("f1", "f2"), shown)
        assertEquals(listOf(listOf("Rock", "Jazz")), saved.genreAsks)
    }

    @Test
    fun anArtistsShowAllSongsOfflineShowsTheSavedTopSongs() {
        saved.topSongs = songs("top1", "top2")
        offline.value = true
        viewModel.title = Constants.MEDIA_BY_ARTIST
        viewModel.artist = ArtistID3(id = "r1", name = "Lumen")
        viewModel.openList()
        observe()
        topCalls.single().fail()

        assertEquals(SectionState.DATA_SAVED_ONLY, state)
        assertEquals(listOf("top1", "top2"), shown)
        assertEquals(listOf("r1"), saved.artistAsks)
    }

}
