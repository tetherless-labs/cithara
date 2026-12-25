@file:Suppress("DEPRECATION")

package com.gesaracino.cithara.repository

import android.content.Context
import android.net.ConnectivityManager
import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.subsonic.capability.ServerOperations
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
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
 * connection failed, or only the HTTP cache had an empty list). A list sent as `null` is never an empty list.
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

    @Before
    fun setUp() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        val operations = ServerOperations.forServer("srv-a", ServerProfileStore(FakeSharedPreferences()))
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
