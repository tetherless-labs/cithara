package com.gesaracino.cithara.repository

import android.content.Context
import android.net.ConnectivityManager
import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.subsonic.profile.Capabilities
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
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

/**
 * COR-05 (OUX-2.06): an empty podcast list that the HTTP cache serves offline is not the server's
 * answer, so it cannot make the list "known empty" (No podcasts yet, Hide tab). An empty list from
 * the network is.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class PodcastCachedEmptyTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private lateinit var repository: PodcastRepository

    @Before
    fun setUp() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        val capabilities = Capabilities(ServerProfileStore(FakeSharedPreferences()), { "srv-a" }, { 1_700_000_000_000L })
        repository = PodcastRepository(capabilities)
    }

    @After
    fun tearDown() {
        mock.shutdown()
    }

    private fun enqueueCacheableEmpty() = mock.enqueue(
        MockResponse.Builder()
            .addHeader("Content-Type", "application/json")
            .addHeader("Cache-Control", "public, max-age=600")
            .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
            .build(),
    )

    private fun goOffline() {
        val manager = App.getContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, null)
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.nanoTime() < deadline) { "Timed out" }
            Thread.sleep(10)
        }
    }

    @Test
    fun anEmptyChannelListFromTheNetworkIsAnAnswerAndOneFromTheCacheIsNot() {
        enqueueCacheableEmpty()
        var online: Boolean? = null
        val first = repository.getPodcastChannels { online = it }
        waitFor { online != null }
        assertEquals(false, online) // the server answered
        assertEquals(emptyList<Any>(), first.value) // an answer: known empty may follow

        goOffline()
        var offline: Boolean? = null
        val second = repository.getPodcastChannels { offline = it }
        waitFor { offline != null }
        assertEquals(true, offline) // the cache served it: no answer
        assertNull(second.value) // the list is not set, so it can never be "known empty"
        assertEquals(1, mock.requestCount)
    }

    @Test
    fun anEmptyNewestEpisodeListFromTheCacheIsNotAnAnswerEither() {
        enqueueCacheableEmpty()
        var online: Boolean? = null
        val first = repository.getNewestPodcastEpisodes(20) { online = it }
        waitFor { online != null }
        assertEquals(false, online)
        assertEquals(emptyList<Any>(), first.value)

        goOffline()
        var offline: Boolean? = null
        val second = repository.getNewestPodcastEpisodes(20) { offline = it }
        waitFor { offline != null }
        assertEquals(true, offline)
        assertNull(second.value)
    }

    private fun enqueueCacheable(body: String) = mock.enqueue(
        MockResponse.Builder()
            .addHeader("Content-Type", "application/json")
            .addHeader("Cache-Control", "public, max-age=600")
            .body(body)
            .build(),
    )

    @Test
    fun aCachedChannelWithoutEpisodesIsNotAnAnswerOnTheChannelPage() {
        // COR-09 (a): the channel exists, its episode list is empty.
        enqueueCacheable("""{"subsonic-response":{"status":"ok","version":"1.16.1","podcasts":{"channel":[{"id":"c1","episode":[]}]}}}""")
        var online: Boolean? = null
        val first = repository.getPodcastChannels(true, "c1", false) { online = it }
        waitFor { online != null }
        assertEquals(false, online)
        assertEquals(1, first.value!!.size) // the network's answer: the channel has no episodes

        goOffline()
        var offline: Boolean? = null
        val second = repository.getPodcastChannels(true, "c1", false) { offline = it }
        waitFor { offline != null }
        assertEquals(true, offline)
        assertNull(second.value)
    }

    @Test
    fun aCachedChannelWithEpisodesIsStillServedFromTheCache() {
        enqueueCacheable("""{"subsonic-response":{"status":"ok","version":"1.16.1","podcasts":{"channel":[{"id":"c1","episode":[{"id":"e1","status":"new"}]}]}}}""")
        var online: Boolean? = null
        repository.getPodcastChannels(true, "c1", false) { online = it }
        waitFor { online != null }

        goOffline()
        var offline: Boolean? = null
        val second = repository.getPodcastChannels(true, "c1", false) { offline = it }
        waitFor { offline != null }
        assertEquals(false, offline)
        assertEquals("e1", second.value!![0].episodes!![0].id)
    }

    @Test
    fun cachedNewestEpisodesWithNoneCompletedAreNotAnAnswer() {
        // COR-09 (b): the tab shows only completed episodes, so a cached list with none is as empty.
        enqueueCacheable("""{"subsonic-response":{"status":"ok","version":"1.16.1","newestPodcasts":{"episode":[{"id":"e1","status":"new"}]}}}""")
        var online: Boolean? = null
        val first = repository.getNewestPodcastEpisodes(20) { online = it }
        waitFor { online != null }
        assertEquals(false, online)
        assertEquals(1, first.value!!.size)

        goOffline()
        var offline: Boolean? = null
        val second = repository.getNewestPodcastEpisodes(20) { offline = it }
        waitFor { offline != null }
        assertEquals(true, offline)
        assertNull(second.value)
    }

    @Test
    fun cachedNewestEpisodesWithACompletedOneAreServed() {
        enqueueCacheable("""{"subsonic-response":{"status":"ok","version":"1.16.1","newestPodcasts":{"episode":[{"id":"e1","status":"new"},{"id":"e2","status":"completed"}]}}}""")
        var online: Boolean? = null
        repository.getNewestPodcastEpisodes(20) { online = it }
        waitFor { online != null }

        goOffline()
        var offline: Boolean? = null
        val second = repository.getNewestPodcastEpisodes(20) { offline = it }
        waitFor { offline != null }
        assertEquals(false, offline)
        assertEquals(2, second.value!!.size)
    }
}
