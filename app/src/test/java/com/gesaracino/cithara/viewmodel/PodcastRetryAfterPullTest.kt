package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.core.network.NetworkGraph
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.util.Preferences
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The Podcast tab after a pull that failed while the read of the tab's opening was still on its way: the section's Retry
 * asks the server, and the older answer is shown only as long as nothing newer is there. Both lists, through the
 * production view model, repository and HTTP client against a local server that holds answers back.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
class PodcastRetryAfterPullTest(private val list: PodcastList, private val failure: Failure) {
    class PodcastList(
        private val name: String,
        val operation: String,
        /** The members of an answer with one entry of this title. */
        val answer: (String) -> String,
        val titles: (PodcastViewModel) -> List<String?>?,
        val failed: (PodcastViewModel) -> Boolean?,
        val state: (PodcastViewModel) -> SectionState?,
        val retry: (PodcastViewModel) -> Unit,
        val readAfterChange: (PodcastViewModel) -> Unit,
    ) {
        override fun toString() = name
    }

    class Failure(private val name: String, val noAnswer: Boolean) {
        override fun toString() = name
    }

    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = "retry-after-pull-${servers.incrementAndGet()}")

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private val server by lazy { PullScreensHarness(mock, subsonic) }
    private val application: Application = ApplicationProvider.getApplicationContext()
    private val observed = mutableListOf<Pair<LiveData<Any?>, Observer<Any?>>>()
    private val models = ViewModelStore()

    /** The automatic reads of the tab's opening wait here; they answer "old". */
    private val older = CountDownLatch(1)

    /** The reads sent once the failing ones are over wait here; they answer "new". */
    private val newer = CountDownLatch(1)

    @Volatile
    private var failing = true
    private val asked = ConcurrentHashMap<String, AtomicInteger>()

    @Before
    fun setUp() {
        server.setUp()
        server.otherwise = { operation ->
            LISTS.find { it.operation == operation }?.let { held ->
                val number = asked.getOrPut(operation) { AtomicInteger() }.incrementAndGet()
                when {
                    number == 1 -> {
                        older.await(20, TimeUnit.SECONDS)
                        server.ok(held.answer("old"))
                    }
                    failing -> if (failure.noAnswer) server.dropped() else MockResponse.Builder().code(500).build()
                    else -> {
                        newer.await(20, TimeUnit.SECONDS)
                        server.ok(held.answer("new"))
                    }
                }
            }
        }
    }

    @After
    fun tearDown() {
        older.countDown()
        newer.countDown()
        server.otherwise = { null }
        observed.forEach { (data, observer) -> data.removeObserver(observer) }
        models.clear()
        server.tearDown()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> watch(data: LiveData<T>) {
        val observer = Observer<Any?> { }
        (data as LiveData<Any?>).observeForever(observer)
        observed += data to observer
    }

    private fun tab(): PodcastViewModel {
        val model = PodcastViewModel(application)
        ViewModelProvider(
            models,
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <V : ViewModel> create(modelClass: Class<V>): V = model as V
            },
        )[PodcastViewModel::class.java]
        watch(model.channelsState); watch(model.newestState); watch(model.podcastChannels)
        watch(model.newestPodcastEpisodes); watch(model.pull.state)
        return model
    }

    /** Opens the tab, pulls while the opening's reads are held back, and lets the pull fail. */
    private fun pullFailedOverTheOpening(): PodcastViewModel {
        val model = tab()
        model.loadPodcasts()
        server.await("the opening asks both lists") { LISTS.all { asked[it.operation]?.get() == 1 } }
        model.pull.pull()
        server.await("the pull fails") { !model.pull.state.value!!.running }
        server.awaitHeld()
        failing = false
        server.forget()
        assertNull(list.titles(model))
        assertEquals(true, list.failed(model))
        return model
    }

    private fun sent() = server.requests().count { it == list.operation }

    /** The section's Retry, tapped twice: one request, and the list says that it loads. */
    private fun retryAsksOnce(model: PodcastViewModel) {
        server.forget()
        list.retry(model)
        server.await("Retry asks the server") { sent() == 1 }
        list.retry(model)
        server.awaitHeld()
        assertEquals(1, sent())
        assertTrue("the pull of that list runs", model.pull.state.value!!.running)
    }

    private fun answers(latch: CountDownLatch, model: PodcastViewModel, title: String) {
        latch.countDown()
        server.await("\"$title\" shows") { list.titles(model) == listOf(title) }
        server.awaitHeld()
    }

    private fun assertShows(model: PodcastViewModel, title: String, failed: Boolean?) {
        assertEquals(listOf(title), list.titles(model))
        assertEquals("the failure state", failed, list.failed(model))
    }

    @Test
    fun theSectionsRetryAsksAgainAndAnOlderAnswerThatComesAfterItIsNotShown() {
        val model = pullFailedOverTheOpening()

        retryAsksOnce(model)
        answers(newer, model, "new")
        assertShows(model, "new", failed = false)

        older.countDown()
        server.awaitQuiet()
        assertShows(model, "new", failed = false)
    }

    @Test
    fun anOlderAnswerBeforeTheRetryShowsWithTheFailureUntilTheNewOneComes() {
        val model = pullFailedOverTheOpening()

        answers(older, model, "old")
        assertShows(model, "old", failed = true)

        retryAsksOnce(model)
        assertShows(model, "old", failed = true)
        answers(newer, model, "new")
        assertShows(model, "new", failed = false)
    }

    @Test
    fun anOlderAnswerWhileTheRetryRunsIsNotShownTheRetryIsAPull() {
        val model = pullFailedOverTheOpening()
        retryAsksOnce(model)

        older.countDown()
        server.awaitHeld()
        assertNull(list.titles(model))

        // The newer read still runs: another tap asks nothing.
        list.retry(model)
        server.awaitHeld()
        assertEquals(1, sent())

        answers(newer, model, "new")
        assertShows(model, "new", failed = false)
    }

    @Test
    fun withoutARetryTheOlderListShowsAndTheFailureIsStillSaid() {
        val model = pullFailedOverTheOpening()

        answers(older, model, "old")

        assertShows(model, "old", failed = true)
    }

    @Test
    fun openingTheTabAgainSendsOneRequest() {
        val model = pullFailedOverTheOpening()

        model.loadPodcasts()
        server.await("the opening asks again") { sent() == 1 }
        model.loadPodcasts()
        server.awaitHeld()

        assertEquals(1, sent())
        answers(newer, model, "new")
        older.countDown()
        server.awaitQuiet()
        assertShows(model, "new", failed = false)
    }

    @Test
    fun theBarsRetryAndAReconnectAskAsBefore() {
        val model = pullFailedOverTheOpening()

        model.pull.retry()
        server.await("the bar's retry asks") { sent() == 1 }
        server.awaitHeld()
        assertEquals(1, sent())

        answers(newer, model, "new")
        older.countDown()
        server.awaitQuiet()
        assertShows(model, "new", failed = false)

        server.forget()
        model.onReconnects(NetworkGraph.offlineMode.currentReconnects() + 1)
        server.awaitQuiet()
        assertEquals("a list that loaded is left alone", 0, sent())
    }

    @Test
    fun anOlderAnswerOfAnotherAccountIsNotShown() {
        val model = pullFailedOverTheOpening()
        try {
            Preferences.setUser("someone-else")

            older.countDown()
            server.awaitQuiet()

            assertNull(list.titles(model))
        } finally {
            subsonic.signIn()
        }
    }

    /** A read made after a change failed too: the answer from before the change stays away. */
    @Test
    fun anAnswerFromBeforeAChangeIsNotShownWhenTheReadAfterItFailed() {
        val model = pullFailedOverTheOpening()
        failing = true
        server.forget()
        list.readAfterChange(model)
        server.await("the read after the change is asked") { sent() == 1 }
        server.awaitHeld()

        older.countDown()
        server.awaitQuiet()

        assertNull(list.titles(model))
        assertEquals(true, list.failed(model))
    }

    @Test
    fun anAnswerFromBeforeAChangeIsNotShownWhileTheReadAfterItRuns() {
        val model = pullFailedOverTheOpening()
        list.readAfterChange(model)
        server.await("the read after the change is asked") { sent() == 1 }

        older.countDown()
        server.awaitHeld()

        assertNull(list.titles(model))
        answers(newer, model, "new")
    }

    companion object {
        private val servers = AtomicInteger()

        private val LISTS = listOf(
            PodcastList(
                "channels", "getPodcasts",
                { ""","podcasts":{"channel":[{"id":"ch1","title":"$it","status":"completed"}]}""" },
                { model -> model.podcastChannels.value?.map { it.title } },
                { it.channelsFailed.value },
                { it.channelsState.value },
                { it.retryChannels() },
                { it.refreshPodcastChannelsAfterWrite() },
            ),
            PodcastList(
                "newest", "getNewestPodcasts",
                { ""","newestPodcasts":{"episode":[{"id":"e1","title":"$it","status":"completed"}]}""" },
                { model -> model.newestPodcastEpisodes.value?.map { it.title } },
                { it.newestFailed.value },
                { it.newestState.value },
                { it.retryNewest() },
                { it.refreshNewestPodcastEpisodesAfterWrite() },
            ),
        )

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}, {1}")
        fun cases(): List<Array<Any>> = listOf(
            Failure("no answer", noAnswer = true),
            Failure("HTTP 500", noAnswer = false),
        ).flatMap { failure -> LISTS.map { arrayOf<Any>(it, failure) } }
    }
}
