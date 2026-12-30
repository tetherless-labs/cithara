package com.gesaracino.cithara.viewmodel

import android.app.Application
import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.repository.PodcastRepository
import com.gesaracino.cithara.testutil.subsonic.HttpCacheOwner
import com.gesaracino.cithara.testutil.subsonic.StoredRead
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.testutil.subsonic.isDeviceOnline
import com.gesaracino.cithara.ui.section.SectionState
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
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
 * Where a server restricts the use of a stored list, or the list was never opened, the screen without a network says
 * that nothing is saved: the Podcasts tab over the app's client. The words of that state are tested with the views.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class RestrictedListNothingSavedTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private val application: Application = ApplicationProvider.getApplicationContext()

    @Volatile private var headers = emptyList<Pair<String, String>>()

    @Before
    fun startServer() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                StoredRead.response(request.requestUrl!!.pathSegments.last(), "a", headers)
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
    }

    @After
    fun stopServer() = mock.shutdown()

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.nanoTime() < deadline) { "Timed out: $what" }
            Thread.sleep(10)
        }
    }

    private fun openTab(offline: Boolean): PodcastViewModel {
        val model = PodcastViewModel(application, PodcastRepository(), MutableLiveData(offline), 0L, pullEnvironment())
        model.podcastChannels.observeForever { }
        model.newestPodcastEpisodes.observeForever { }
        model.channelsState.observeForever { }
        model.newestState.observeForever { }
        model.loadPodcasts()
        return model
    }

    private fun assertNothingSaved() {
        HttpCacheOwner.endProcess()
        subsonic.signIn()
        isDeviceOnline(false)
        val asked = mock.requestCount

        val tab = openTab(offline = true)
        await("the answers") { tab.channelsFailed.value == true && tab.newestFailed.value == true }

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, tab.channelsState.value)
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, tab.newestState.value)
        assertNull(tab.podcastChannels.value)
        assertNull(tab.newestPodcastEpisodes.value)
        assertEquals("a request was sent", asked, mock.requestCount)
    }

    private fun openOnlineThenAssertNothingSaved() {
        val tab = openTab(offline = false)
        await("the lists") { tab.podcastChannels.value != null && tab.newestPodcastEpisodes.value != null }
        assertEquals(listOf("a"), tab.podcastChannels.value!!.map { it.title })

        assertNothingSaved()
    }

    @Test
    fun aListWithNoCacheLeavesTheScreenSayingThatNothingIsSaved() {
        headers = listOf("Cache-Control" to "no-cache")

        openOnlineThenAssertNothingSaved()
    }

    @Test
    fun aListThatMustBeRevalidatedAndDeclaresNoValidityLeavesTheScreenSayingThatNothingIsSaved() {
        headers = listOf("Cache-Control" to "must-revalidate")

        openOnlineThenAssertNothingSaved()
    }

    @Test
    fun aListThatMustBeRevalidatedAndWhoseValidityEndedLeavesTheScreenSayingThatNothingIsSaved() {
        headers = listOf("Cache-Control" to "max-age=60, must-revalidate", "Age" to "3600")

        openOnlineThenAssertNothingSaved()
    }

    @Test
    fun aListNeverOpenedLeavesTheScreenSayingThatNothingIsSaved() {
        assertNothingSaved()
    }
}
