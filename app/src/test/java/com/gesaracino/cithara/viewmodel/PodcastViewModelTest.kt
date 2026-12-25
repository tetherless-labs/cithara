package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.sync.RefreshResult
import com.gesaracino.cithara.repository.ListAnswer
import com.gesaracino.cithara.repository.ListOutcome
import com.gesaracino.cithara.repository.PodcastRepository
import com.gesaracino.cithara.subsonic.models.PodcastChannel
import com.gesaracino.cithara.subsonic.models.PodcastEpisode
import com.gesaracino.cithara.ui.section.SectionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import java.util.function.Consumer

/**
 * OUX-2.06: the Podcast tab follows section 6. The repository is a fake that the test answers one request
 * at a time, the way it answers: the list first, then the outcome (true when the request failed). A request
 * that could not be made or answered is never an empty answer, so the tab's empty state (and Hide tab) is
 * [SectionState.EMPTY] of the channels only: a real empty answer, or a server without podcasts.
 */
class PodcastViewModelTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    /** One request to the server, ended by the test. */
    private class Pending<T>(private val live: MutableLiveData<List<T>>, private val outcome: Consumer<Boolean>) {
        fun answer(items: List<T>) {
            live.value = items
            outcome.accept(false)
        }

        /** The server is documented to have no podcasts: the repository answers with an empty list, not a failure. */
        fun notSupported() = answer(emptyList())

        fun fail() = outcome.accept(true)

        /** The server answered, but without a list. */
        fun noList() = ListOutcome.report(outcome, ListAnswer.NO_LIST)
    }

    private val channelRequests = mutableListOf<Pending<PodcastChannel>>()
    private val newestRequests = mutableListOf<Pending<PodcastEpisode>>()
    private val freshChannelRequests = mutableListOf<Pending<PodcastChannel>>()
    private val freshNewestRequests = mutableListOf<Pending<PodcastEpisode>>()

    private fun <T> start(into: MutableList<Pending<T>>, outcomeArgument: Int): (org.mockito.invocation.InvocationOnMock) -> LiveData<List<T>> = { invocation ->
        val live = MutableLiveData<List<T>>(null)
        @Suppress("UNCHECKED_CAST")
        into += Pending(live, invocation.arguments[outcomeArgument] as Consumer<Boolean>)
        live
    }

    private val repository = mock(PodcastRepository::class.java).also { repo ->
        doAnswer(start(channelRequests, 0)).`when`(repo).getPodcastChannels(any<Consumer<Boolean>>())
        doAnswer(start(newestRequests, 1)).`when`(repo).getNewestPodcastEpisodes(eq(20), any<Consumer<Boolean>>())
        doAnswer(start(freshChannelRequests, 0)).`when`(repo).getPodcastChannelsFresh(any<Consumer<Boolean>>())
        doAnswer(start(freshNewestRequests, 0)).`when`(repo).getNewestPodcastEpisodesFresh(any<Consumer<Boolean>>())
    }
    private val offline = MutableLiveData(false)
    private var deviceOnline = true
    private val viewModel by lazy {
        PodcastViewModel(mock(Application::class.java), repository, offline, 0L) { done, backOnline ->
            backOnlines += backOnline
            done.accept(deviceOnline)
        }
    }
    private val backOnlines = mutableListOf<Runnable>()

    private fun channelsState(): SectionState {
        var seen: SectionState? = null
        viewModel.channelsState.observeForever { seen = it }
        return seen!!
    }

    private fun newestState(): SectionState {
        var seen: SectionState? = null
        viewModel.newestState.observeForever { seen = it }
        return seen!!
    }

    private fun channels(vararg ids: String) = ids.map { PodcastChannel(id = it, title = it) }

    private fun episode(id: String, status: String) = PodcastEpisode(id = id, status = status)

    private fun pull(): List<RefreshResult> {
        val results = mutableListOf<RefreshResult>()
        viewModel.refresh { results += it }
        return results
    }

    // ---- the first load

    @Test
    fun theTabIsLoadingUntilTheServerAnswers() {
        viewModel.loadPodcasts()

        assertEquals(SectionState.LOADING, channelsState())
        assertEquals(SectionState.LOADING, newestState())
    }

    @Test
    fun aFailingRequestOfflineIsTheOfflineTextNeverEmpty() {
        offline.value = true
        viewModel.loadPodcasts()
        channelRequests.single().fail()
        newestRequests.single().fail()

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, channelsState())
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, newestState())
    }

    @Test
    fun offlineWithNoAnswerYetIsTheOfflineText() {
        offline.value = true

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, channelsState())
    }

    @Test
    fun aFailureOnlineIsCouldntUpdateAndNeverEmpty() {
        viewModel.loadPodcasts()
        channelRequests.single().fail()
        newestRequests.single().fail()

        assertEquals(SectionState.NOTICE_ONLY, channelsState())
        assertEquals(SectionState.NOTICE_ONLY, newestState())
    }

    @Test
    fun aServerWithoutPodcastsIsAnEmptyAnswer() {
        viewModel.loadPodcasts()
        channelRequests.single().notSupported()
        newestRequests.single().notSupported()

        assertEquals(SectionState.EMPTY, channelsState())
        assertEquals(SectionState.EMPTY, newestState())
    }

    @Test
    fun aRealEmptyAnswerIsEmpty() {
        viewModel.loadPodcasts()
        channelRequests.single().answer(emptyList())

        assertEquals(SectionState.EMPTY, channelsState())
    }

    @Test
    fun channelsWithNoDownloadedEpisodeLeaveTheNewestSectionEmpty() {
        viewModel.loadPodcasts()
        channelRequests.single().answer(channels("c1"))
        newestRequests.single().answer(listOf(episode("e1", "new"), episode("e2", "skipped")))

        assertEquals(SectionState.DATA, channelsState())
        assertEquals(SectionState.EMPTY, newestState())
    }

    @Test
    fun theNewestSectionShowsTheDownloadedEpisodesOnly() {
        viewModel.loadPodcasts()
        newestRequests.single().answer(listOf(episode("e1", "completed"), episode("e2", "new")))

        var shown: List<PodcastEpisode>? = null
        viewModel.newestPodcastEpisodes.observeForever { shown = it }
        assertEquals(listOf("e1"), shown!!.map { it.id })
        assertEquals(SectionState.DATA, newestState())
    }

    @Test
    fun aSecondOpenWhileARequestIsOnItsWayAsksNothing() {
        viewModel.loadPodcasts()
        viewModel.loadPodcasts()

        assertEquals(1, channelRequests.size)
        assertEquals(1, newestRequests.size)
    }

    @Test
    fun aListThatFailedIsAskedAgainOnTheNextOpen() {
        viewModel.loadPodcasts()
        channelRequests[0].fail()
        newestRequests[0].fail()

        viewModel.loadPodcasts()

        assertEquals(2, channelRequests.size)
        assertEquals(2, newestRequests.size)
    }

    @Test
    fun aListTheServerAnsweredIsNotAskedAgainOnTheNextOpen() {
        viewModel.loadPodcasts()
        channelRequests[0].answer(channels("c1"))
        newestRequests[0].answer(emptyList())

        viewModel.loadPodcasts()

        assertEquals(1, channelRequests.size)
        assertEquals(1, newestRequests.size)
    }

    // ---- the reconnect

    @Test
    fun aReconnectAfterAFailureAsksAgainAndTheChannelsAppear() {
        offline.value = true
        viewModel.loadPodcasts()
        channelRequests[0].fail()
        newestRequests[0].fail()
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, channelsState())

        offline.value = false
        viewModel.onReconnects(1)
        assertEquals("a reload is on its way", SectionState.LOADING, channelsState())
        channelRequests[1].answer(channels("c1", "c2"))

        assertEquals(SectionState.DATA, channelsState())
        var shown: List<PodcastChannel>? = null
        viewModel.podcastChannels.observeForever { shown = it }
        assertEquals(listOf("c1", "c2"), shown!!.map { it.id })
    }

    @Test
    fun aReconnectLeavesAListThatLoadedAlone() {
        viewModel.loadPodcasts()
        channelRequests[0].answer(channels("c1"))
        newestRequests[0].answer(emptyList())

        viewModel.onReconnects(1)

        assertEquals(1, channelRequests.size)
        assertEquals(1, newestRequests.size)
    }

    @Test
    fun aReconnectIsActedOnOnce() {
        viewModel.loadPodcasts()
        channelRequests[0].fail()
        newestRequests[0].fail()

        viewModel.onReconnects(1)
        viewModel.onReconnects(1)

        assertEquals(2, channelRequests.size)
    }

    @Test
    fun anEmptyAnswerStaysNoContentWhenTheAppGoesOffline() {
        viewModel.loadPodcasts()
        channelRequests[0].answer(emptyList())
        offline.value = true

        assertEquals(SectionState.EMPTY, channelsState())
    }

    // ---- the pull

    @Test
    fun aPullThatTheServerAnswersIsDoneAndReplacesTheLists() {
        viewModel.loadPodcasts()
        channelRequests[0].answer(channels("c1"))
        newestRequests[0].answer(emptyList())

        val results = pull()
        assertEquals("nothing is reported before both answered", emptyList<RefreshResult>(), results)
        freshChannelRequests.single().answer(channels("c1", "c2"))
        assertEquals(emptyList<RefreshResult>(), results)
        freshNewestRequests.single().answer(emptyList())

        assertEquals(listOf(RefreshResult.DONE), results)
        var shown: List<PodcastChannel>? = null
        viewModel.podcastChannels.observeForever { shown = it }
        assertEquals(listOf("c1", "c2"), shown!!.map { it.id })
    }

    @Test
    fun aPullThatFailsIsFailedAndKeepsWhatIsShown() {
        viewModel.loadPodcasts()
        channelRequests[0].answer(channels("c1"))
        newestRequests[0].answer(emptyList())

        val results = pull()
        freshChannelRequests.single().fail()
        freshNewestRequests.single().answer(emptyList())

        assertEquals(listOf(RefreshResult.FAILED), results)
        var shown: List<PodcastChannel>? = null
        viewModel.podcastChannels.observeForever { shown = it }
        assertEquals(listOf("c1"), shown!!.map { it.id })
        assertEquals(SectionState.DATA_WITH_NOTICE, channelsState())
    }

    @Test
    fun aPullOnAServerWithoutPodcastsIsDone() {
        viewModel.loadPodcasts()
        channelRequests[0].notSupported()
        newestRequests[0].notSupported()

        val results = pull()
        freshChannelRequests.single().notSupported()
        freshNewestRequests.single().notSupported()

        assertEquals(listOf(RefreshResult.DONE), results)
        assertEquals(SectionState.EMPTY, channelsState())
    }

    @Test
    fun aPullAnsweredWithoutAListSaysSoAndKeepsWhatIsShown() {
        viewModel.loadPodcasts()
        channelRequests[0].answer(channels("c1"))
        newestRequests[0].answer(emptyList())
        assertEquals(false, withoutList())

        val results = pull()
        freshChannelRequests.single().noList()
        freshNewestRequests.single().answer(emptyList())

        assertEquals(listOf(RefreshResult.NO_LIST), results)
        assertEquals(true, withoutList())
        assertEquals(SectionState.DATA_WITH_NOTICE, channelsState())

        val again = pull()
        freshChannelRequests[1].fail()
        freshNewestRequests[1].noList()

        assertEquals("no answer outweighs an answer without a list", listOf(RefreshResult.FAILED), again)
        assertEquals("no answer is not an answer without a list", false, withoutList())
    }

    private fun withoutList(): Boolean? {
        var seen: Boolean? = null
        viewModel.channelsAnsweredWithoutList.observeForever { seen = it }
        return seen
    }

    @Test
    fun aPullWithNoDeviceNetworkIsOfflineAndSendsNothing() {
        deviceOnline = false

        val results = pull()

        assertEquals(listOf(RefreshResult.OFFLINE), results)
        assertEquals(0, freshChannelRequests.size)
        assertEquals(0, freshNewestRequests.size)
    }

    @Test
    fun anOfflinePullEndsAtOnceAndAsksBothListsQuietlyWhenTheServerAnswers() {
        deviceOnline = false
        val results = pull()
        assertEquals(listOf(RefreshResult.OFFLINE), results)
        assertEquals(0, freshChannelRequests.size)

        backOnlines.single().run()
        assertEquals(1, freshChannelRequests.size)
        assertEquals(1, freshNewestRequests.size)
        freshChannelRequests[0].fail()
        freshNewestRequests[0].fail()
        assertEquals(listOf(RefreshResult.OFFLINE), results)
    }

    @Test
    fun aBackOnlineCallbackAfterTheModelIsClearedDoesNothing() {
        deviceOnline = false
        pull()
        viewModel.onCleared()

        backOnlines.single().run()

        assertEquals(0, freshChannelRequests.size)
        assertEquals(0, freshNewestRequests.size)
    }

    @Test
    fun aPullThatArrivesWhileOneRunsJoinsIt() {
        val first = pull()
        val second = mutableListOf<RefreshResult>()
        viewModel.refresh { second += it }

        assertEquals(1, freshChannelRequests.size)
        freshChannelRequests[0].answer(channels("c1"))
        freshNewestRequests[0].answer(emptyList())

        assertEquals(listOf(RefreshResult.DONE), first)
        assertEquals(listOf(RefreshResult.DONE), second)
    }

    @Test
    fun aFailedPullOfAListThatNeverLoadedIsCouldntUpdate() {
        viewModel.loadPodcasts()
        channelRequests[0].fail()
        newestRequests[0].fail()

        val results = pull()
        freshChannelRequests.single().fail()
        freshNewestRequests.single().fail()

        assertEquals(listOf(RefreshResult.FAILED), results)
        assertEquals(SectionState.NOTICE_ONLY, channelsState())
        assertNull(viewModel.podcastChannels.value)
    }
}
