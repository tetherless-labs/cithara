package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.podcast.PendingPodcastAction
import com.gesaracino.cithara.library.podcast.PodcastOutbox
import com.gesaracino.cithara.library.podcast.PodcastOverlay
import com.gesaracino.cithara.repository.PodcastRepository
import com.gesaracino.cithara.subsonic.models.PodcastChannel
import com.gesaracino.cithara.subsonic.models.PodcastEpisode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import java.util.function.Consumer

/**
 * The queued podcast additions and removals are laid over the lists the screens show. They show at
 * once, survive a refresh and a late answer, and stop when delivered (the server list shows it), refused (shown as the
 * server has it) or discarded (the row is gone).
 */
class PodcastPendingOverlayTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private fun channel(id: String, url: String = "http://feed/$id", episodes: List<String> = emptyList()) =
        PodcastChannel(id = id, url = url, title = id, episodes = episodes.map { PodcastEpisode(id = it, channelId = id, status = "completed") })

    private fun add(url: String, state: String = "pending", rev: String = "r-$url") = PendingPodcastAction(rev, state, PodcastOutbox.ADD, null, null, url)
    private fun removeChannel(id: String, state: String = "pending") = PendingPodcastAction("rc-$id", state, PodcastOutbox.CHANNEL, id, id, null)
    private fun removeEpisode(channelId: String, id: String, state: String = "pending") = PendingPodcastAction("re-$id", state, PodcastOutbox.EPISODE, id, channelId, null)

    @Test fun aQueuedAdditionShowsAtOnceAsAChannel() {
        val shown = PodcastOverlay.channels(listOf(channel("a")), listOf(add("http://new/feed")))
        assertEquals(listOf("a", null), shown.map { it.id })
        assertEquals("http://new/feed", shown.last().url)
        assertEquals(PodcastOverlay.PENDING_STATUS, shown.last().status)
    }

    @Test fun aQueuedAdditionAlreadyOnTheServerListIsNotShownTwice() {
        val shown = PodcastOverlay.channels(listOf(channel("a", "http://new/feed")), listOf(add("http://new/feed")))
        assertEquals(listOf("a"), shown.map { it.id })
    }

    @Test fun aQueuedChannelRemovalHidesTheChannelAndItsEpisodes() {
        val ch = listOf(channel("a"), channel("b"))
        assertEquals(listOf("b"), PodcastOverlay.channels(ch, listOf(removeChannel("a"))).map { it.id })
        val eps = listOf(PodcastEpisode(id = "e1", channelId = "a"), PodcastEpisode(id = "e2", channelId = "b"))
        assertEquals(listOf("e2"), PodcastOverlay.episodes(eps, listOf(removeChannel("a"))).map { it.id })
        assertEquals(emptyList<PodcastEpisode>(), PodcastOverlay.channelEpisodes("a", eps, listOf(removeChannel("a"))))
    }

    @Test fun aQueuedEpisodeRemovalHidesTheEpisodeInChannelsPageAndNewest() {
        val ch = listOf(channel("a", episodes = listOf("e1", "e2")))
        val shown = PodcastOverlay.channels(ch, listOf(removeEpisode("a", "e1")))
        assertEquals(listOf("e2"), shown.single().episodes!!.map { it.id })
        assertEquals(listOf("e1", "e2"), ch.single().episodes!!.map { it.id }) // the answer is not modified
        val eps = listOf(PodcastEpisode(id = "e1", channelId = "a"), PodcastEpisode(id = "e2", channelId = "a"))
        assertEquals(listOf("e2"), PodcastOverlay.channelEpisodes("a", eps, listOf(removeEpisode("a", "e1"))).map { it.id })
    }

    @Test fun aRefusedChangeOverlaysNothing() {
        val ch = listOf(channel("a", episodes = listOf("e1")))
        val shown = PodcastOverlay.channels(ch, listOf(add("http://x", "refused"), removeChannel("a", "refused"), removeEpisode("a", "e1", "refused")))
        assertEquals(listOf("a"), shown.map { it.id })
        assertEquals(listOf("e1"), shown.single().episodes!!.map { it.id })
    }

    @Test fun aConfirmedChangeAndTheConfirmationMarkerOverlayNothing() {
        val ch = listOf(channel("a"))
        val marker = PendingPodcastAction("m", "confirmed")
        assertEquals(listOf("a"), PodcastOverlay.channels(ch, listOf(marker, removeChannel("a", "confirmed"), add("http://x", "confirmed"))).map { it.id })
    }

    @Test fun anAwaitingSignInAndAnUncertainChangeStayShown() {
        assertEquals(emptyList<String?>(), PodcastOverlay.channels(listOf(channel("a")), listOf(removeChannel("a", "auth"))).map { it.id })
        assertEquals(listOf("a", null), PodcastOverlay.channels(listOf(channel("a")), listOf(add("http://x", "uncertain"))).map { it.id })
    }

    // ---- through the view models: the lists the screens read

    private val channelRequests = mutableListOf<Pair<MutableLiveData<List<PodcastChannel>>, Consumer<Boolean>>>()
    private val newestRequests = mutableListOf<Pair<MutableLiveData<List<PodcastEpisode>>, Consumer<Boolean>>>()
    private val repository = mock(PodcastRepository::class.java).also { repo ->
        doAnswer { i ->
            val live = MutableLiveData<List<PodcastChannel>>(null)
            @Suppress("UNCHECKED_CAST") channelRequests += live to (i.arguments[0] as Consumer<Boolean>)
            live as LiveData<List<PodcastChannel>>
        }.`when`(repo).getPodcastChannels(any<Consumer<Boolean>>())
        doAnswer { i ->
            val live = MutableLiveData<List<PodcastChannel>>(null)
            @Suppress("UNCHECKED_CAST") channelRequests += live to (i.arguments[1] as Consumer<Boolean>)
            live as LiveData<List<PodcastChannel>>
        }.`when`(repo).getPodcastChannelsFresh(eq(true), any<Consumer<Boolean>>())
        doAnswer { i ->
            val live = MutableLiveData<List<PodcastEpisode>>(null)
            @Suppress("UNCHECKED_CAST") newestRequests += live to (i.arguments[1] as Consumer<Boolean>)
            live as LiveData<List<PodcastEpisode>>
        }.`when`(repo).getNewestPodcastEpisodes(eq(20), any<Consumer<Boolean>>())
        doAnswer { i ->
            val live = MutableLiveData<List<PodcastEpisode>>(null)
            @Suppress("UNCHECKED_CAST") newestRequests += live to (i.arguments[1] as Consumer<Boolean>)
            live as LiveData<List<PodcastEpisode>>
        }.`when`(repo).getNewestPodcastEpisodesFresh(eq(true), any<Consumer<Boolean>>())
    }
    private val offline = MutableLiveData(false)
    private val viewModel by lazy { PodcastViewModel(mock(Application::class.java), repository, offline, 0L) { done, _ -> done.accept(true) } }

    private fun shown(): List<String?>? {
        var seen: List<PodcastChannel>? = null
        viewModel.podcastChannels.observeForever { seen = it }
        return seen?.map { it.id }
    }

    private fun answerChannels(vararg ids: String) {
        val (live, done) = channelRequests.removeAt(0)
        live.value = ids.map { channel(it) }
        done.accept(false)
    }

    @Test fun aChangeQueuedAfterTheAnswerShowsWithoutAnotherRequestAndStopsWhenDiscarded() {
        viewModel.loadPodcasts()
        answerChannels("a", "b")
        viewModel.setPendingChanges(listOf(removeChannel("a"), add("http://new")))
        assertEquals(listOf("b", null), shown())
        assertEquals(0, channelRequests.size) // no request: the overlay is local
        viewModel.setPendingChanges(emptyList()) // discarded: the row is gone
        assertEquals(listOf("a", "b"), shown())
    }

    @Test fun theIntentHoldsThroughAnAutomaticOrManualRefreshAndALateAnswer() {
        viewModel.loadPodcasts()
        viewModel.setPendingChanges(listOf(removeChannel("a")))
        answerChannels("a", "b") // the answer, which still lists the channel, arrives after the intent
        assertEquals(listOf("b"), shown())
        viewModel.refresh { }
        answerChannels("a", "b") // the manual refresh answers with the server's unchanged list
        assertEquals(listOf("b"), shown())
    }

    @Test fun aRestartStartsFromTheStoredRowsAndTheFirstAnswerIsOverlaid() {
        // After a restart the rows are read before or after the first answer; both orders show the same list.
        viewModel.setPendingChanges(listOf(add("http://new")))
        viewModel.loadPodcasts()
        answerChannels("a")
        assertEquals(listOf("a", null), shown())
    }

    @Test fun whenTheDeliveryIsConfirmedTheOverlayStopsAndTheServerListShowsTheResult() {
        viewModel.loadPodcasts()
        answerChannels("a")
        viewModel.setPendingChanges(listOf(add("http://new")))
        assertEquals(listOf("a", null), shown())
        viewModel.setPendingChanges(listOf(PendingPodcastAction("m", "confirmed"))) // the add row became the marker
        assertEquals(listOf("a"), shown())
    }

    @Test fun aRefusedAdditionIsNotShownAsAdded() {
        viewModel.loadPodcasts()
        answerChannels("a")
        viewModel.setPendingChanges(listOf(add("http://new")))
        viewModel.setPendingChanges(listOf(add("http://new", "refused")))
        assertEquals(listOf("a"), shown())
    }

    private fun state(): com.gesaracino.cithara.ui.section.SectionState {
        var seen: com.gesaracino.cithara.ui.section.SectionState? = null
        viewModel.channelsState.observeForever { seen = it }
        return seen!!
    }

    @Test fun aQueuedAdditionShowsAsDataBeforeAnyListWasLoadedEvenOffline() {
        offline.value = true
        viewModel.loadPodcasts()
        channelRequests.removeAt(0).second.accept(true) // the first load failed: offline, nothing known
        assertEquals(com.gesaracino.cithara.ui.section.SectionState.UNAVAILABLE_OFFLINE, state())
        viewModel.setPendingChanges(listOf(add("http://new")))
        assertEquals(listOf<String?>(null), shown())
        assertEquals("data, not the nothing-saved text", com.gesaracino.cithara.ui.section.SectionState.DATA, state())
        viewModel.setPendingChanges(emptyList()) // discarded: unknown again, never an empty answer
        assertEquals(null, shown())
        assertEquals(com.gesaracino.cithara.ui.section.SectionState.UNAVAILABLE_OFFLINE, state())
    }

    @Test fun aQueuedRemovalBeforeAnyListLeavesTheListUnknown() {
        viewModel.setPendingChanges(listOf(removeChannel("a")))
        assertEquals(null, shown())
    }

    @Test fun aPendingChannelDoesNotOpenAPageOrAMenuButAServerChannelDoes() {
        val pending = PodcastOverlay.channels(emptyList(), listOf(add("http://new"))).single()
        assertEquals(true, PodcastOverlay.isPending(pending))
        var opened = 0
        assertEquals(false, PodcastOverlay.openIfSettled(pending) { opened++ })
        assertEquals(false, PodcastOverlay.openIfSettled(null) { opened++ })
        assertEquals(0, opened)
        assertEquals(true, PodcastOverlay.openIfSettled(channel("a")) { opened++ })
        assertEquals(1, opened)
    }
}
