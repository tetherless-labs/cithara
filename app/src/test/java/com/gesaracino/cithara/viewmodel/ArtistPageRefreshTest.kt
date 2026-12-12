package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.artist.ArtistLibraryRepository
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.repository.AlbumRepository
import com.gesaracino.cithara.repository.ArtistRepository
import com.gesaracino.cithara.repository.FavoriteRepository
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.ArtistInfo2
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.SimilarArtistID3
import com.gesaracino.cithara.testutil.noSavedArtistExtras
import com.gesaracino.cithara.ui.section.SectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.whenever
import java.util.function.Consumer

/**
 * Pull-to-refresh of the artist page: the forced refresh, its outcome, the spinner, and the
 * biography, similar artists and top songs asked again. The library repository and the extras'
 * requests are scripted: a test ends each call when it wants.
 */
class ArtistPageRefreshTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private class PendingRefresh(val artistId: String, val callback: Consumer<SyncOutcome>) {
        fun end(outcome: SyncOutcome) = callback.accept(outcome)
    }

    private val refreshes = mutableListOf<PendingRefresh>()
    private val library = mock(ArtistLibraryRepository::class.java).also { repo ->
        whenever(repo.refreshArtistForcedAsync(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            refreshes += PendingRefresh(invocation.arguments[0] as String, invocation.arguments[1] as Consumer<SyncOutcome>)
            null
        }
    }

    /** The requests of the biography and similar artists, each with the LiveData the test answers (or leaves silent). */
    private val infoRequests = mutableListOf<Pair<String, MutableLiveData<ArtistInfo2>>>()

    /**
     * The top songs requests, all of the reporting overload: no value until the answer, and a failure
     * posts nothing. The first one of a page is the page's own, the next ones are a refresh's.
     */
    private val topSongsRequests = mutableListOf<Pair<String, MutableLiveData<List<Child>>>>()

    /** The outcome callbacks of the requests above, in the same order (null when the caller gave none). */
    private val infoOutcomes = mutableListOf<Consumer<Boolean>?>()
    private val topSongsOutcomes = mutableListOf<Consumer<Boolean>?>()

    private val artists = mock(ArtistRepository::class.java).also { repo ->
        // The reporting overload: the page and a refresh both use it, never the plain one.
        whenever(repo.getArtistFullInfo(any(), anyOrNull())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            infoOutcomes += invocation.arguments[1] as Consumer<Boolean>?
            MutableLiveData<ArtistInfo2>(null).also { infoRequests += (invocation.arguments[0] as String) to it }
        }
        whenever(repo.getTopSongs(anyOrNull(), any(), eq(20), anyOrNull())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            topSongsOutcomes += invocation.arguments[3] as Consumer<Boolean>?
            MutableLiveData<List<Child>>().also { topSongsRequests += (invocation.arguments[0] as String) to it }
        }
    }

    /** The offline state the page sees: a test turns it on and off. */
    private val offline = MutableLiveData(false)

    /** The reconnect count the view model was created with. */
    private val reconnectsAtStart = 0L

    // Online unless a test says otherwise: the pull goes on at once.
    private val prepare = PullPrepare.Controlled()

    private val viewModel = ArtistPageViewModel(
        mock(Application::class.java), mock(AlbumRepository::class.java), artists,
        mock(FavoriteRepository::class.java), { library }, { noSavedArtistExtras() }, offline, reconnectsAtStart, prepare,
    )

    /** The server answers a request, the way the repository does: the data first, then the outcome (not failed). */
    private fun answerTopSongs(request: Int, songs: List<Child>) {
        topSongsRequests[request].second.value = songs
        topSongsOutcomes[request]?.accept(false)
    }

    private fun answerInfo(request: Int, answer: ArtistInfo2) {
        infoRequests[request].second.value = answer
        infoOutcomes[request]?.accept(false)
    }

    /** A request fails: nothing is posted, the outcome says so. */
    private fun failTopSongs(request: Int) = topSongsOutcomes[request]?.accept(true)

    private fun failInfo(request: Int) = infoOutcomes[request]?.accept(true)

    private fun showArtist(id: String) = viewModel.setArtist(ArtistID3(id = id, name = "Artist $id"))

    private fun info(bio: String) = ArtistInfo2().apply { biography = bio }

    private fun song(id: String) = Child(id)

    private val network = SyncOutcome.Failed(RemoteError.Network)

    // ---- the pull when the server is away (ManualRefresh answers at once)

    @Test
    fun anUnreachablePullEndsAtOnceWithTheOfflineMessageOnceAndAsksNothing() {
        showArtist("r1")
        prepare.answer = false
        var messages = 0
        val requestsBefore = topSongsRequests.size + infoRequests.size

        viewModel.refresh { messages++ }

        assertEquals(false, viewModel.refreshing.value)
        assertEquals(1, messages)
        assertEquals(emptyList<String>(), refreshes.map { it.artistId })
        assertEquals(requestsBefore, topSongsRequests.size + infoRequests.size)
    }

    @Test
    fun whenTheServerAnswersLaterTheArtistIsAskedAgainQuietly() {
        showArtist("r1")
        prepare.answer = false
        var messages = 0
        viewModel.refresh { messages++ }
        val spinner = mutableListOf<Boolean?>()
        viewModel.refreshing.observeForever { spinner += it }

        prepare.backOnline.single().run()
        assertEquals(listOf("r1"), refreshes.map { it.artistId })
        refreshes[0].end(network)

        assertEquals(listOf<Boolean?>(false), spinner)
        assertEquals(1, messages)
    }

    @Test
    fun theQuietRefreshDoesNothingAfterTheModelIsClearedOrThePageMoved() {
        showArtist("r1")
        prepare.answer = false
        viewModel.refresh(null)
        showArtist("r2")
        prepare.backOnline[0].run()
        assertEquals(emptyList<String>(), refreshes.map { it.artistId })

        viewModel.refresh(null)
        viewModel.onCleared()
        prepare.backOnline[1].run()
        assertEquals(emptyList<String>(), refreshes.map { it.artistId })
    }

    @Test
    fun anOnlinePullAnswerAfterThePageMovedTouchesNothing() {
        showArtist("r1")
        prepare.answer = null
        var messages = 0
        viewModel.refresh { messages++ }
        showArtist("r2")

        prepare.ready.single().accept(true)

        assertEquals(emptyList<String>(), refreshes.map { it.artistId })
        assertEquals(0, messages)
    }

    // ---- the refresh and the spinner

    @Test
    fun aRefreshAsksTheServerForTheShownArtistWithTheForcedBridge() {
        showArtist("r1")

        viewModel.refresh(null)

        assertEquals(listOf("r1"), refreshes.map { it.artistId })
    }

    @Test
    fun theSpinnerIsOnFromTheStartOfARefreshUntilItsOutcome() {
        showArtist("r1")
        val seen = mutableListOf<Boolean?>()
        viewModel.refreshing.observeForever { seen += it }
        assertEquals(listOf<Boolean?>(false), seen)

        viewModel.refresh(null)
        assertEquals(true, viewModel.refreshing.value)

        refreshes[0].end(SyncOutcome.Success)
        assertEquals(listOf<Boolean?>(false, true, false), seen)
    }

    @Test
    fun aSuccessfulRefreshSaysNothing() {
        showArtist("r1")
        var failures = 0

        viewModel.refresh { failures++ }
        refreshes[0].end(SyncOutcome.Success)

        assertEquals(0, failures)
        assertEquals(false, viewModel.refreshing.value)
    }

    @Test
    fun aFailedRefreshCallsOnFailedOnceAfterTheSpinnerWentOff() {
        showArtist("r1")
        var failures = 0
        var spinnerInOnFailed: Boolean? = null

        viewModel.refresh { failures++; spinnerInOnFailed = viewModel.refreshing.value }
        refreshes[0].end(network)

        assertEquals(1, failures)
        assertEquals(false, spinnerInOnFailed)
    }

    @Test
    fun aSubsonicErrorOtherThanNotFoundIsAFailure() {
        showArtist("r1")
        var failures = 0

        viewModel.refresh { failures++ }
        refreshes[0].end(SyncOutcome.Failed(RemoteError.Subsonic(40)))

        assertEquals(1, failures)
    }

    @Test
    fun anArtistTheServerSaysIsGoneIsNotAFailureToAnnounce() {
        showArtist("r1")
        var failures = 0

        viewModel.refresh { failures++ }
        refreshes[0].end(SyncOutcome.Failed(RemoteError.Subsonic(70)))

        // The repository flagged the artist as removed and the page closes itself on AlbumsState.REMOVED.
        assertEquals(0, failures)
        assertEquals(false, viewModel.refreshing.value)
    }

    @Test
    fun aSkippedRefreshIsNeverAFailureButEndsTheSpinner() {
        showArtist("r1")
        var failures = 0

        for (reason in listOf("network-only", "no-session", "no-server", "cancelled")) {
            viewModel.refresh { failures++ }
            assertEquals(true, viewModel.refreshing.value)
            refreshes.last().end(SyncOutcome.Skipped(reason))
            assertEquals("the spinner stays on after Skipped($reason)", false, viewModel.refreshing.value)
        }

        assertEquals(0, failures)
    }

    @Test
    fun aSecondRefreshWhileOneRunsStartsNothing() {
        showArtist("r1")
        viewModel.artistTopSongList
        var failures = 0

        viewModel.refresh { failures++ }
        viewModel.refresh { failures++ }

        assertEquals(1, refreshes.size)
        assertEquals("the extras are not asked a second time: the page's request and one reload", 2, topSongsRequests.size)
        refreshes[0].end(network)
        // Only the refresh that ran reports.
        assertEquals(1, failures)
    }

    @Test
    fun aRefreshCanStartAgainOnceTheLastOneEnded() {
        showArtist("r1")
        viewModel.refresh(null)
        refreshes[0].end(network)

        viewModel.refresh(null)

        assertEquals(2, refreshes.size)
        assertEquals(true, viewModel.refreshing.value)
    }

    @Test
    fun aRefreshBeforeAnArtistIsShownDoesNothing() {
        viewModel.refresh(null)

        assertEquals(emptyList<PendingRefresh>(), refreshes)
        assertEquals(false, viewModel.refreshing.value)
    }

    @Test
    fun aBridgeThatAnswersAtOnceStillEndsTheSpinner() {
        showArtist("r1")
        whenever(library.refreshArtistForcedAsync(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            (invocation.arguments[1] as Consumer<SyncOutcome>).accept(network)
            null
        }
        var failures = 0

        viewModel.refresh { failures++ }

        assertEquals(false, viewModel.refreshing.value)
        assertEquals(1, failures)
    }

    // ---- the page moved on

    @Test
    fun aRefreshThatEndsAfterTheNextArtistWasShownDoesNothing() {
        showArtist("r1")
        var failures = 0
        viewModel.refresh { failures++ }

        showArtist("r2")
        assertEquals("the new page starts without a spinner", false, viewModel.refreshing.value)
        refreshes[0].end(network)

        assertEquals("no message for the page that is gone", 0, failures)
        assertEquals(false, viewModel.refreshing.value)
    }

    @Test
    fun aRefreshOfThePreviousArtistDoesNotEndTheSpinnerOfTheNewOne() {
        showArtist("r1")
        viewModel.refresh(null)
        showArtist("r2")
        viewModel.refresh(null)
        assertEquals(listOf("r1", "r2"), refreshes.map { it.artistId })

        refreshes[0].end(SyncOutcome.Success)
        assertEquals("the second artist's refresh is still running", true, viewModel.refreshing.value)

        refreshes[1].end(SyncOutcome.Success)
        assertEquals(false, viewModel.refreshing.value)
    }

    @Test
    fun theSameArtistInANewViewIsANewPageToo() {
        showArtist("r1")
        var failures = 0
        viewModel.refresh { failures++ }

        showArtist("r1") // the fragment's view was created again
        refreshes[0].end(network)

        assertEquals(0, failures)
        assertEquals(false, viewModel.refreshing.value)
    }

    // ---- the extras

    @Test
    fun aRefreshAsksTheBiographyAndTheTopSongsAgain() {
        showArtist("r1")
        viewModel.getArtistInfo("r1")
        viewModel.artistTopSongList

        viewModel.refresh(null)

        assertEquals(listOf("r1", "r1"), infoRequests.map { it.first })
        assertEquals(listOf("r1", "r1"), topSongsRequests.map { it.first }) // the page's request, then the reload
        // Both are the reporting overload, which posts nothing when it fails: the plain one is no longer used.
        verify(artists, times(2)).getTopSongs(anyOrNull(), any(), eq(20), anyOrNull())
        verify(artists, never()).getTopSongs(anyOrNull(), any(), eq(20))
    }

    @Test
    fun anExtraThatSucceedsReplacesTheBiographyOnTheLiveDataThePageObserves() {
        showArtist("r1")
        val shown = viewModel.getArtistInfo("r1")
        infoRequests[0].second.value = info("old")
        val seen = mutableListOf<String?>()
        shown.observeForever { seen += it?.biography }

        viewModel.refresh(null)
        infoRequests[1].second.value = info("new")

        assertEquals(listOf<String?>("old", "new"), seen)
    }

    @Test
    fun aBiographyThatFailsOnRefreshKeepsTheOneThatIsShown() {
        showArtist("r1")
        val shown = viewModel.getArtistInfo("r1")
        infoRequests[0].second.value = info("old")

        viewModel.refresh(null)
        // The request failed: the repository posts nothing, and its LiveData keeps the null it starts with.

        assertEquals("old", shown.value!!.biography)
    }

    @Test
    fun aBiographyThatHadNothingAppearsWhenTheRefreshBringsOne() {
        showArtist("r1")
        val shown = viewModel.getArtistInfo("r1")
        assertNull(shown.value)

        viewModel.refresh(null)
        infoRequests[1].second.value = info("now there is one")

        assertEquals("now there is one", shown.value!!.biography)
    }

    @Test
    fun theTopSongsThatSucceedReplaceTheOnesThatAreShown() {
        showArtist("r1")
        val shown = viewModel.artistTopSongList
        topSongsRequests[0].second.value = listOf(song("s1"))
        val seen = mutableListOf<List<String?>>()
        shown.observeForever { seen += it.map { s -> s.id } }

        viewModel.refresh(null)
        topSongsRequests[1].second.value = listOf(song("s2"), song("s3"))

        assertEquals(listOf(listOf<String?>("s1"), listOf<String?>("s2", "s3")), seen)
    }

    @Test
    fun topSongsThatFailOnRefreshKeepTheOnesThatAreShown() {
        showArtist("r1")
        val shown = viewModel.artistTopSongList
        topSongsRequests[0].second.value = listOf(song("s1"))

        viewModel.refresh(null)
        // The request failed: the reporting overload posts nothing, so its LiveData has no value.

        assertEquals(listOf("s1"), shown.value!!.map { it.id })
    }

    @Test
    fun topSongsThatHadNothingAppearWhenTheRefreshBringsSome() {
        showArtist("r1")
        val shown = viewModel.artistTopSongList
        topSongsRequests[0].second.value = emptyList() // the server answered: no top songs
        assertEquals(emptyList<Child>(), shown.value)

        viewModel.refresh(null)
        topSongsRequests[1].second.value = listOf(song("s1"))

        assertEquals(listOf("s1"), shown.value!!.map { it.id })
    }

    @Test
    fun aValidEmptyAnswerForTheTopSongsReplacesThem() {
        showArtist("r1")
        val shown = viewModel.artistTopSongList
        topSongsRequests[0].second.value = listOf(song("s1"))

        viewModel.refresh(null)
        topSongsRequests[1].second.value = emptyList() // the server answered: no top songs

        assertEquals(emptyList<Child>(), shown.value)
    }

    @Test
    fun theExtrasDoNotHoldTheSpinnerAndTheirFailureIsSilent() {
        showArtist("r1")
        viewModel.getArtistInfo("r1")
        viewModel.artistTopSongList
        var failures = 0

        viewModel.refresh { failures++ }
        refreshes[0].end(SyncOutcome.Success)

        // Neither extra answered: the spinner follows the artist refresh only, and nothing is announced.
        assertEquals(false, viewModel.refreshing.value)
        assertEquals(0, failures)
    }

    @Test
    fun extrasThatArriveAfterTheNextArtistWasShownAreDropped() {
        showArtist("r1")
        viewModel.getArtistInfo("r1")
        viewModel.artistTopSongList
        viewModel.refresh(null)

        showArtist("r2")
        val nextInfo = viewModel.getArtistInfo("r2")
        val nextSongs = viewModel.artistTopSongList
        assertEquals(listOf("r1", "r1", "r2"), infoRequests.map { it.first }) // the page, the reload, the next page
        infoRequests[1].second.value = info("of the first artist")
        topSongsRequests[1].second.value = listOf(song("of the first artist"))

        assertNull(nextInfo.value)
        assertNull("the next page has no answer yet", nextSongs.value)
    }

    @Test
    fun aRefreshDoesNotAskTheExtrasThePageNeverAskedFor() {
        showArtist("r1")

        viewModel.refresh(null)

        assertEquals(emptyList<Any>(), infoRequests)
        verify(artists, never()).getTopSongs(anyOrNull(), any(), eq(20), anyOrNull())
    }

    // ---- the page's own top songs: not answered, answered with nothing

    @Test
    fun theTopSongsOfThePageAreAskedWithTheReportingOverloadAndHaveNoValueUntilTheAnswer() {
        showArtist("r1")

        val shown = viewModel.artistTopSongList

        assertEquals(listOf("r1"), topSongsRequests.map { it.first })
        assertNull("not answered: no value, unlike an empty list", shown.value)
        verify(artists, never()).getTopSongs(anyOrNull(), any(), eq(20))
        topSongsRequests[0].second.value = emptyList()
        assertEquals("answered with no songs", emptyList<Child>(), shown.value)
    }

    // ---- the sections follow the section rule (SectionAvailability), for Top songs and More like this
    // (About has the same data and outcome as More like this; its text needs Android: ArtistPageBiographyStateTest)

    private class Seen(val top: MutableList<SectionState>, val similar: MutableList<SectionState>, val bio: MutableList<SectionState>)

    /** The page asks for its extras and observes the three states. */
    private fun states(): Seen {
        val seen = Seen(mutableListOf(), mutableListOf(), mutableListOf())
        viewModel.artistTopSongList
        viewModel.getArtistInfo("r1")
        viewModel.topSongsState.observeForever { seen.top += it }
        viewModel.similarArtistsState.observeForever { seen.similar += it }
        viewModel.biographyState.observeForever { seen.bio += it }
        return seen
    }

    private fun withSimilar() = ArtistInfo2().apply { similarArtists = listOf(SimilarArtistID3()) }

    @Test
    fun theFirstLoadOnlineIsLoadingForAllThree() {
        showArtist("r1")

        val seen = states()

        assertEquals(SectionState.LOADING, seen.top.last())
        assertEquals(SectionState.LOADING, seen.similar.last())
        assertEquals(SectionState.LOADING, seen.bio.last())
    }

    @Test
    fun topSongsAreDataWhenTheServerAnsweredWithSongs() {
        showArtist("r1")
        val seen = states()

        answerTopSongs(0, listOf(song("s1")))

        assertEquals(SectionState.DATA, seen.top.last())
    }

    @Test
    fun topSongsAreEmptyWhenTheServerAnsweredWithNone() {
        showArtist("r1")
        val seen = states()

        answerTopSongs(0, emptyList()) // also what a server without top songs gives (not supported)

        assertEquals("No content, never hidden for being empty", SectionState.EMPTY, seen.top.last())
    }

    @Test
    fun topSongsThatFailedOnlineAreNoticeOnly() {
        showArtist("r1")
        val seen = states()

        failTopSongs(0)

        assertEquals(SectionState.NOTICE_ONLY, seen.top.last())
    }

    @Test
    fun topSongsOfflineWithoutAnAnswerAreUnavailableOffline() {
        showArtist("r1")
        val seen = states()

        offline.value = true

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, seen.top.last())
    }

    @Test
    fun topSongsThatFailedOfflineStayUnavailableOffline() {
        showArtist("r1")
        val seen = states()
        offline.value = true

        failTopSongs(0)

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, seen.top.last())
    }

    @Test
    fun moreLikeThisAndAboutShareTheOneInfoLoad() {
        showArtist("r1")
        states()

        assertEquals("one getArtistInfo2 call for both", listOf("r1"), infoRequests.map { it.first })
    }

    @Test
    fun moreLikeThisIsDataWithSimilarArtistsAndAboutIsEmptyWithoutABiography() {
        showArtist("r1")
        val seen = states()

        answerInfo(0, withSimilar())

        assertEquals(SectionState.DATA, seen.similar.last())
        assertEquals(SectionState.EMPTY, seen.bio.last())
    }

    @Test
    fun anInfoAnswerWithNothingMakesBothEmpty() {
        showArtist("r1")
        val seen = states()

        answerInfo(0, ArtistInfo2()) // answered, or a server without getArtistInfo2 (not supported): nothing in it

        assertEquals(SectionState.EMPTY, seen.similar.last())
        assertEquals(SectionState.EMPTY, seen.bio.last())
    }

    @Test
    fun anInfoLoadThatFailedOnlineMakesBothNoticeOnly() {
        showArtist("r1")
        val seen = states()

        failInfo(0)

        assertEquals(SectionState.NOTICE_ONLY, seen.similar.last())
        assertEquals(SectionState.NOTICE_ONLY, seen.bio.last())
    }

    @Test
    fun anInfoLoadOfflineWithoutAnAnswerMakesBothUnavailableOffline() {
        showArtist("r1")
        val seen = states()

        offline.value = true

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, seen.similar.last())
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, seen.bio.last())
    }

    @Test
    fun contentStaysWhenTheAppGoesOfflineAndBackOnline() {
        showArtist("r1")
        val seen = states()
        answerTopSongs(0, listOf(song("s1")))
        answerInfo(0, withSimilar())

        offline.value = true
        offline.value = false

        assertEquals(SectionState.DATA, seen.top.last())
        assertEquals(SectionState.DATA, seen.similar.last())
    }

    @Test
    fun nothingIsAskedAgainWhenOfflineChanges() {
        showArtist("r1")
        states()
        failTopSongs(0)
        failInfo(0)

        offline.value = true
        offline.value = false

        assertEquals("the reload is the gate's, fed with the reconnect count", 1, topSongsRequests.size)
        assertEquals(1, infoRequests.size)
    }

    // ---- reconnect

    @Test
    fun onReconnectsLoadsAgainOnlyTheTopSongsThatFailed() {
        showArtist("r1")
        val seen = states()
        failTopSongs(0)
        answerInfo(0, withSimilar())

        viewModel.onReconnects(1)

        assertEquals("top songs asked again, for the artist on screen", listOf("r1", "r1"), topSongsRequests.map { it.first })
        assertEquals("the info loaded fine: left alone", 1, infoRequests.size)
        assertEquals("a load in progress is Loading…", SectionState.LOADING, seen.top.last())
        answerTopSongs(1, listOf(song("s1")))
        assertEquals(SectionState.DATA, seen.top.last())
    }

    @Test
    fun onReconnectsLoadsAgainOnlyTheInfoThatFailed() {
        showArtist("r1")
        val seen = states()
        answerTopSongs(0, listOf(song("s1")))
        failInfo(0)

        viewModel.onReconnects(1)

        assertEquals("the top songs loaded fine: left alone", 1, topSongsRequests.size)
        assertEquals(listOf("r1", "r1"), infoRequests.map { it.first })
        assertEquals(SectionState.LOADING, seen.similar.last())
        assertEquals(SectionState.LOADING, seen.bio.last())
        answerInfo(1, withSimilar())
        assertEquals(SectionState.DATA, seen.similar.last())
    }

    @Test
    fun onReconnectsLoadsAgainBothWhenBothFailed() {
        showArtist("r1")
        states()
        failTopSongs(0)
        failInfo(0)

        viewModel.onReconnects(1)

        assertEquals(2, topSongsRequests.size)
        assertEquals(2, infoRequests.size)
    }

    @Test
    fun onReconnectsDoesNothingWhenNothingFailed() {
        showArtist("r1")
        states()
        answerTopSongs(0, listOf(song("s1")))
        answerInfo(0, ArtistInfo2())

        viewModel.onReconnects(1)

        assertEquals(1, topSongsRequests.size)
        assertEquals(1, infoRequests.size)
    }

    @Test
    fun onReconnectsDoesNothingWhileTheLoadsAreStillRunning() {
        showArtist("r1")
        states() // no outcome yet

        viewModel.onReconnects(1)

        assertEquals(1, topSongsRequests.size)
        assertEquals(1, infoRequests.size)
    }

    @Test
    fun theSameReconnectCountIsActedOnceAndTheCountAtStartIsNoReconnect() {
        showArtist("r1")
        states()
        failTopSongs(0)

        viewModel.onReconnects(0) // the count the view model started with: nothing happened since
        assertEquals(1, topSongsRequests.size)
        viewModel.onReconnects(1)
        viewModel.onReconnects(1)

        assertEquals(2, topSongsRequests.size)
    }

    @Test
    fun aReconnectReloadHasNoSpinnerAndNoMessageAndNoArtistRefresh() {
        showArtist("r1")
        states()
        failTopSongs(0)
        val spinner = mutableListOf<Boolean?>()
        viewModel.refreshing.observeForever { spinner += it }

        viewModel.onReconnects(1)

        assertEquals(listOf<Boolean?>(false), spinner)
        assertEquals(emptyList<PendingRefresh>(), refreshes)
    }

    @Test
    fun aReconnectBeforeAnyArtistIsShownDoesNothing() {
        viewModel.onReconnects(1)

        assertEquals(emptyList<Any>(), topSongsRequests)
        assertEquals(emptyList<Any>(), infoRequests)
    }

    @Test
    fun aReloadThatEndsAfterTheNextArtistWasShownIsDropped() {
        showArtist("r1")
        states()
        failTopSongs(0)
        viewModel.onReconnects(1)

        showArtist("r2")
        val nextSongs = viewModel.artistTopSongList
        val next = mutableListOf<SectionState>()
        viewModel.topSongsState.observeForever { next += it }
        answerTopSongs(1, listOf(song("of the first artist"))) // the reload of r1 ends now

        assertEquals("the new page is still loading", SectionState.LOADING, next.last())
        assertNull(nextSongs.value)
    }

    @Test
    fun aReconnectReloadAsksForTheArtistOnScreen() {
        showArtist("r1")
        states()
        failTopSongs(0)
        showArtist("r2")
        viewModel.artistTopSongList
        viewModel.topSongsState.observeForever { }
        failTopSongs(1)

        viewModel.onReconnects(1)

        assertEquals(listOf("r1", "r2", "r2"), topSongsRequests.map { it.first })
    }

    // ---- a pull's outcome

    @Test
    fun aFailedPullOnlineKeepsTheDataWithCouldntUpdate() {
        showArtist("r1")
        val seen = states()
        answerTopSongs(0, listOf(song("s1")))
        answerInfo(0, withSimilar())

        viewModel.refresh(null)
        failTopSongs(1)
        failInfo(1)

        assertEquals(SectionState.DATA_WITH_NOTICE, seen.top.last())
        assertEquals(SectionState.DATA_WITH_NOTICE, seen.similar.last())
        assertEquals("the data is kept", listOf("s1"), topSongsRequests[0].second.value!!.map { it.id })
    }

    @Test
    fun aFailedPullOfflineKeepsTheDataAlone() {
        showArtist("r1")
        val seen = states()
        answerTopSongs(0, listOf(song("s1")))
        answerInfo(0, withSimilar())
        offline.value = true

        viewModel.refresh(null)
        failTopSongs(1)
        failInfo(1)

        assertEquals("the toolbar says Offline already", SectionState.DATA, seen.top.last())
        assertEquals(SectionState.DATA, seen.similar.last())
    }

    @Test
    fun aPullThatAnswersReplacesTheDataAndClearsTheNotice() {
        showArtist("r1")
        val seen = states()
        failTopSongs(0)
        failInfo(0)
        assertEquals(SectionState.NOTICE_ONLY, seen.top.last())

        viewModel.refresh(null)
        answerTopSongs(1, listOf(song("s1")))
        answerInfo(1, withSimilar())

        assertEquals(SectionState.DATA, seen.top.last())
        assertEquals(SectionState.DATA, seen.similar.last())
    }

    @Test
    fun aPullThatAnswersWithNothingMakesTheSectionsEmpty() {
        showArtist("r1")
        val seen = states()
        answerTopSongs(0, listOf(song("s1")))
        answerInfo(0, withSimilar())

        viewModel.refresh(null)
        answerTopSongs(1, emptyList())
        answerInfo(1, ArtistInfo2())

        assertEquals(SectionState.EMPTY, seen.top.last())
        assertEquals(SectionState.EMPTY, seen.similar.last())
    }

    @Test
    fun theSpinnerAndTheMessageStayThoseOfTheArtistRefresh() {
        showArtist("r1")
        states()
        var messages = 0

        viewModel.refresh { messages++ }
        failTopSongs(1)
        failInfo(1)
        assertEquals("the extras do not hold the spinner", true, viewModel.refreshing.value)
        refreshes[0].end(SyncOutcome.Success)

        assertEquals(false, viewModel.refreshing.value)
        assertEquals("a failed extra says nothing in the message bar", 0, messages)
    }

    // ---- the next artist

    @Test
    fun theNextArtistStartsLoadingWhateverTheLastOneShowed() {
        showArtist("r1")
        val first = states()
        answerTopSongs(0, listOf(song("s1")))
        answerInfo(0, withSimilar())
        assertEquals(SectionState.DATA, first.top.last())

        showArtist("r2")
        viewModel.artistTopSongList
        viewModel.getArtistInfo("r2")
        val top = mutableListOf<SectionState>()
        val similar = mutableListOf<SectionState>()
        viewModel.topSongsState.observeForever { top += it }
        viewModel.similarArtistsState.observeForever { similar += it }

        assertEquals(listOf(SectionState.LOADING), top)
        assertEquals(listOf(SectionState.LOADING), similar)
    }

    @Test
    fun theOutcomeOfTheLastArtistsLoadDoesNotReachTheNextOne() {
        showArtist("r1")
        states()
        showArtist("r2")
        viewModel.artistTopSongList
        val top = mutableListOf<SectionState>()
        viewModel.topSongsState.observeForever { top += it }

        failTopSongs(0) // the first artist's call ends now

        assertEquals(listOf(SectionState.LOADING), top)
    }
}
