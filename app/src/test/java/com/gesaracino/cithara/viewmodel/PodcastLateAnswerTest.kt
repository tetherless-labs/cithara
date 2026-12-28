package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.repository.PodcastRepository
import com.gesaracino.cithara.subsonic.models.PodcastChannel
import com.gesaracino.cithara.subsonic.models.PodcastEpisode
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import java.util.function.Consumer

/** A late answer of the podcast catalogue or of a channel that must not be shown. */
class PodcastLateAnswerTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private class Request(private val live: MutableLiveData<List<PodcastChannel>>, private val outcome: Consumer<Boolean>) {
        @Suppress("UNCHECKED_CAST")
        fun answerEpisodes(episode: String) {
            (live as MutableLiveData<List<PodcastEpisode>>).value = listOf(PodcastEpisode(id = episode, status = "completed"))
            outcome.accept(false)
        }

        fun answer(episode: String) {
            live.value = listOf(PodcastChannel(id = "c1", title = "Show", episodes = listOf(PodcastEpisode(id = episode))))
            outcome.accept(false)
        }

        fun fail() = outcome.accept(true)
    }

    private val requests = mutableListOf<Request>()

    @Suppress("UNCHECKED_CAST")
    private fun sent(outcome: Any?) = MutableLiveData<List<PodcastChannel>>().also {
        requests += Request(it, outcome as Consumer<Boolean>)
    }

    private val repository = mock(PodcastRepository::class.java).also { repo ->
        doAnswer { sent(it.arguments[0]) }.`when`(repo).getPodcastChannels(any<Consumer<Boolean>>())
        doAnswer { sent(it.arguments[0]) }.`when`(repo).getPodcastChannelsFresh(any())
        doAnswer { sent(it.arguments[2]) }.`when`(repo).getPodcastChannels(eq(true), eq("c1"), any())
        doAnswer { sent(it.arguments[1]) }.`when`(repo).getPodcastChannelWithEpisodesFresh(eq("c1"), any())
        doAnswer { sent(it.arguments[1]) }.`when`(repo).getNewestPodcastEpisodes(any<Int>(), any<Consumer<Boolean>>())
        doAnswer { sent(it.arguments[0]) }.`when`(repo).getNewestPodcastEpisodesFresh(any())
    }
    private var account = "first"
    private val environment = pullEnvironment(account = { account })
    private val offline = MutableLiveData(false)

    private fun catalogue() =
        PodcastChannelCatalogueViewModel(mock(Application::class.java), repository, offline, 0L, environment)

    private fun tab() = PodcastViewModel(mock(Application::class.java), repository, offline, 0L, environment)

    private fun page() = PodcastChannelPageViewModel(mock(Application::class.java), repository, offline, 0L, environment)
        .also { it.podcastChannel = PodcastChannel(id = "c1") }

    @Test
    fun afterAReadThatFailedAnOlderAnswerDoesNotShowARemovedEpisode() {
        val model = page()
        model.load()
        model.refreshAfterWrite()
        requests[1].fail()
        requests[0].answer("removed")

        assertNull(model.episodes.value)
    }

    @Test
    fun afterAReadThatFailedAnOlderAnswerDoesNotComeBackToTheCatalogue() {
        val model = catalogue()
        model.load()
        model.refreshAfterWrite()
        requests[1].fail()
        requests[0].answer("removed")

        assertNull(model.podcastChannels.value)
    }

    @Test
    fun afterAReadThatFailedAnOlderAnswerDoesNotComeBackToTheTab() {
        val model = tab()
        model.loadPodcasts()
        model.refreshPodcastChannelsAfterWrite()
        model.refreshNewestPodcastEpisodesAfterWrite()
        requests[2].fail()
        requests[3].fail()
        requests[0].answer("removed")
        requests[1].answerEpisodes("removed")

        assertNull(model.podcastChannels.value)
        assertNull(model.newestPodcastEpisodes.value)
    }

    @Test
    fun anAnswerForAnotherAccountIsNotShownOnTheTab() {
        val model = tab()
        model.loadPodcasts()
        account = "second"
        requests[0].answer("theirs")
        requests[1].answerEpisodes("theirs")

        assertNull(model.podcastChannels.value)
        assertNull(model.newestPodcastEpisodes.value)
    }

    @Test
    fun anAnswerForAnotherAccountIsNotShownInTheCatalogue() {
        val model = catalogue()
        model.load()
        account = "second"
        requests.single().answer("theirs")

        assertNull(model.podcastChannels.value)
    }

    @Test
    fun anAnswerForAnotherAccountIsNotShownOnTheChannelPage() {
        val model = page()
        model.load()
        account = "second"
        requests.single().answer("theirs")

        assertNull(model.episodes.value)
    }
}
