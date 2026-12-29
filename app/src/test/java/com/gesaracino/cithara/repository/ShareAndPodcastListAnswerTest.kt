@file:Suppress("DEPRECATION")

package com.gesaracino.cithara.repository

import android.content.Context
import android.net.ConnectivityManager
import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.podcast.PodcastRefresher
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.subsonic.capability.OperationCapabilities
import com.gesaracino.cithara.subsonic.capability.ServerOperations
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/**
 * What the share list and the podcast lists tell their caller: a list (an empty container included); an answer
 * of the server without a usable list (no container, a list sent as `null`, an error); or no answer at all (the
 * connection failed, or only the HTTP cache had an empty list). A list sent as `null` is not an empty list,
 * except where a server rule says so: Gonic sends its empty podcast lists that way.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class ShareAndPodcastListAnswerTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private lateinit var shares: SharingRepository
    private lateinit var podcasts: PodcastRepository
    private lateinit var operations: OperationCapabilities

    @Before
    fun setUp() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        operations = ServerOperations.forServer("srv-a", ServerProfileStore(FakeSharedPreferences()))
        shares = SharingRepository(operations)
        podcasts = PodcastRepository(operations)
    }

    @After
    fun tearDown() {
        mock.shutdown()
        OfflineModeState().forgetServer()
    }

    /** One list load: the body's container and list names, and how it is asked. */
    private class Load(
        val label: String,
        val container: String,
        val list: String,
        val ask: (Consumer<Boolean>) -> LiveData<*>,
    )

    private fun loads() = listOf(
        Load("shares", "shares", "share") { shares.getShares(it) },
        Load("channels", "podcasts", "channel") { podcasts.getPodcastChannels(false, null, it) },
        Load("newest", "newestPodcasts", "episode") { podcasts.getNewestPodcastEpisodes(5, it) },
    )

    private fun body(extra: String) = """{"subsonic-response":{"status":"ok","version":"1.16.1"$extra}}"""

    private fun enqueue(body: String, code: Int = 200, cacheable: Boolean = false) {
        val response = MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body)
        if (cacheable) response.addHeader("Cache-Control", "public, max-age=600")
        mock.enqueue(response.build())
    }

    private fun ask(load: Load): Pair<ListAnswer, Any?> {
        var answer: ListAnswer? = null
        val data = load.ask(ListOutcome { answer = it })
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (answer == null) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < deadline) { "Timed out: ${load.label}" }
            Thread.sleep(10)
        }
        return answer!! to data.value
    }

    @Test
    fun anEmptyContainerIsTheEmptyList() {
        for (load in loads()) {
            enqueue(body(""","${load.container}":{}"""))

            val (answer, value) = ask(load)

            assertEquals(load.label, ListAnswer.LIST, answer)
            assertEquals(load.label, emptyList<Any>(), value)
        }
    }

    @Test
    fun anAnswerWithoutAUsableListIsToldFromNoAnswer() {
        for (load in loads()) {
            val answers = listOf(
                "no container" to { enqueue(body("")) },
                "a null list" to { enqueue(body(""","${load.container}":{"${load.list}":null}""")) },
                "a failed answer" to
                    { enqueue("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"x"}}}""") },
                "HTTP 501" to { enqueue("no", code = 501) },
                "HTTP 500" to { enqueue("no", code = 500) },
            )
            for ((label, enqueueAnswer) in answers) {
                enqueueAnswer()

                val (answer, value) = ask(load)

                assertEquals("${load.label}: $label", ListAnswer.NO_LIST, answer)
                assertNull("${load.label}: $label delivers no list", value)
            }
        }
    }

    // ---- Gonic's empty podcast lists

    /** Gonic's recorded answer to a server without podcasts. */
    private fun gonic(operation: String, scenario: String) =
        FixtureLoader.load("gonic", "0.23.0", operation, scenario).response.body.utf8()

    /** The podcast reads of the screens, plain and refreshing, each with Gonic's recorded answer to it. */
    private fun podcastReads(): List<Pair<Load, String>> {
        val refresher = PodcastRefresher(ServerChangeCounter(), { "srv-a" }, { subsonic.client() }, { operations })
        val channels = gonic("getPodcasts", "list")
        val episodes = gonic("getPodcasts", "media-episodes")
        val newest = gonic("getNewestPodcasts", "count-20")
        return listOf(
            Load("channels", "podcasts", "channel") { podcasts.getPodcastChannels(false, null, it) } to channels,
            Load("channels with episodes", "podcasts", "channel") { podcasts.getPodcastChannels(true, null, it) } to episodes,
            Load("newest", "newestPodcasts", "episode") { podcasts.getNewestPodcastEpisodes(5, it) } to newest,
            Load("channels, refresh", "podcasts", "channel") { refresher.refreshChannels(false, null, it) } to channels,
            Load("channels with episodes, refresh", "podcasts", "channel") { refresher.refreshChannels(true, null, it) } to episodes,
            Load("newest, refresh", "newestPodcasts", "episode") { refresher.refreshNewest(it) } to newest,
        )
    }

    @Test
    fun gonicsEmptyPodcastListsSentAsNullAreEmptyLists() {
        for ((load, answer) in podcastReads()) {
            enqueue(answer)

            val (ended, value) = ask(load)

            assertEquals(load.label, ListAnswer.LIST, ended)
            assertEquals(load.label, emptyList<Any>(), value)
        }
    }

    @Test
    fun theSameAnswersOfAnotherOrUnnamedServerHoldNoList() {
        for (type in listOf(""""type":"navidrome",""", """"type":"airsonic-advanced",""", "")) {
            for ((load, answer) in podcastReads()) {
                val other = answer.replace(""""type":"gonic",""", type)
                assertNotEquals("the answer names its server", answer, other)
                enqueue(other)

                val (ended, value) = ask(load)

                assertEquals("${load.label}: $type", ListAnswer.NO_LIST, ended)
                assertNull("${load.label}: $type", value)
            }
        }
    }

    @Test
    fun gonicsAnswerWithoutAContainerWithAnErrorOrAWrongTypeIsStillNoList() {
        fun gonicBody(extra: String, status: String = "ok") =
            """{"subsonic-response":{"status":"$status","version":"1.16.1","type":"gonic"$extra}}"""
        for ((load, _) in podcastReads()) {
            val answers = listOf(
                "no container" to gonicBody(""),
                "a null container" to gonicBody(""","${load.container}":null"""),
                "a failed answer" to gonicBody(""","error":{"code":0,"message":"x"},"${load.container}":{"${load.list}":null}""", "failed"),
                "a wrong type" to gonicBody(""","${load.container}":{"${load.list}":"none"}"""),
            )
            for ((label, answer) in answers) {
                enqueue(answer)

                val (ended, value) = ask(load)

                assertNotEquals("${load.label}: $label", ListAnswer.LIST, ended)
                assertNull("${load.label}: $label delivers no list", value)
            }
        }
    }

    /** Gonic leaves the member out for a channel without episodes, so a `null` one is no list there either. */
    @Test
    fun aNullEpisodeListOfOneOfGonicsChannelsIsStillNoList() {
        val answer = gonic("getPodcasts", "list").replace("\"channel\":null", "\"channel\":[{\"id\":\"pd-1\",\"episode\":null}]")
        for ((load, _) in podcastReads().filter { it.first.label.startsWith("channels with episodes") }) {
            enqueue(answer)

            val (ended, value) = ask(load)

            assertEquals(load.label, ListAnswer.NO_LIST, ended)
            assertNull(load.label, value)
        }
    }

    @Test
    fun aCutConnectionIsNoAnswer() {
        for (load in loads()) {
            // OkHttp may retry a connection that failed, so more than one disconnect is queued.
            repeat(4) { mock.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()) }

            val (answer, value) = ask(load)

            assertEquals(load.label, ListAnswer.NONE, answer)
            assertNull(load.label, value)
            OfflineModeState().forgetServer()
        }
    }

    @Test
    fun anEmptyShareListThatOnlyTheCacheHoldsIsNoAnswer() {
        val load = loads().first()
        enqueue(body(""","shares":{}"""), cacheable = true)
        assertEquals(ListAnswer.LIST, ask(load).first)

        val manager = App.getContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, null)
        val (answer, value) = ask(load)

        assertEquals(ListAnswer.NONE, answer)
        assertNull("never a known empty list from the cache", value)
        assertEquals(1, mock.requestCount)
    }
}
