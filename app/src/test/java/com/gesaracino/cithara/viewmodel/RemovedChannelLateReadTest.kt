@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.viewmodel

import android.app.Application
import android.content.SharedPreferences
import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.podcast.PendingPodcastAction
import com.gesaracino.cithara.library.podcast.PodcastOutboxBridge
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.ServerIdObserver
import com.gesaracino.cithara.repository.PodcastRepository
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.models.PodcastChannel
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.HttpCacheOwner
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/**
 * BS-003-010 for a podcast channel: the user removes it while an older read of the channels is on its way, and that
 * read's answer, which still holds it, arrives last. It must stay gone on the screen and after a restart without a
 * network. The channel catalogue, the outbox, the real client and its cache; a server that holds the first read.
 * `RemovedItemLateReadTest` does the same for a share and an episode.
 */
@RunWith(AndroidJUnit4::class)
class RemovedChannelLateReadTest {
    private val mock = MockWebServer()

    /** A server of its own for each test: the database, and with it the queued changes, outlives the test. */
    private val serverId = "removed-channel-${System.nanoTime()}"

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = serverId)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    @get:Rule
    val specification = SpecificationRule()

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val offlineMode = OfflineModeState()
    private val requests = CopyOnWriteArrayList<String>()

    @Volatile private var channelRemoved = false
    @Volatile private var holdNext = false
    private val held = CountDownLatch(1)
    private val release = CountDownLatch(1)

    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    /** `ActiveServer` reads the preferences of the Application of the first test that touched it, in the whole JVM. */
    private val activeServerPreferences: SharedPreferences by lazy {
        val observer = (ActiveServer::class.java.getDeclaredField("observer\$delegate").apply { isAccessible = true }
            .get(null) as Lazy<*>).value as ServerIdObserver
        ServerIdObserver::class.java.getDeclaredField("prefs").apply { isAccessible = true }.get(observer) as SharedPreferences
    }
    private var activeServerBefore: String? = null

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val operation = request.requestUrl!!.pathSegments.last()
                // The members are taken now: a held answer is the one of the time it was asked.
                val members = if (operation == "getPodcasts") channels() else ""
                if (operation == "deletePodcastChannel") channelRemoved = true
                val hold = synchronized(this) { (holdNext && operation == "getPodcasts").also { if (it) holdNext = false } }
                requests += operation
                if (hold) {
                    held.countDown()
                    check(release.await(20, TimeUnit.SECONDS)) { "the held answer was not released" }
                }
                return MockResponse.Builder().addHeader("Content-Type", "application/json")
                    .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"$members}}""").build()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        offlineMode.establish(online = true)
        activeServerBefore = activeServerPreferences.getString(Preferences.SERVER_ID, null)
        activeServerPreferences.edit().putString(Preferences.SERVER_ID, serverId).commit()
        // The refreshes of the podcast lists and the outbox take their client from the saved server entry.
        runBlocking(Dispatchers.IO) { LibraryGraph.database.serverDao().insert(subsonic.server()) }
        owner.registry.currentState = Lifecycle.State.STARTED
    }

    @After
    fun tearDown() {
        release.countDown()
        owner.registry.currentState = Lifecycle.State.DESTROYED
        activeServerPreferences.edit().putString(Preferences.SERVER_ID, activeServerBefore).commit()
        offlineMode.restore()
        mock.shutdown()
    }

    private fun channels(): String {
        val gone = if (channelRemoved) "" else """{"id":"ch-gone","title":"gone","status":"completed"},"""
        return ""","podcasts":{"channel":[$gone{"id":"ch-kept","title":"kept","status":"completed"}]}"""
    }

    /** The production repository; [olderArrived] tells that the answer of the screen's plain read has been delivered. */
    private class Channels : PodcastRepository() {
        @Volatile var olderArrived = false

        override fun getPodcastChannels(
            includeEpisodes: Boolean,
            channelId: String?,
            onOutcome: Consumer<Boolean>?,
        ): MutableLiveData<List<PodcastChannel>> =
            super.getPodcastChannels(includeEpisodes, channelId, onOutcome)
                .also { live -> live.observeForever { if (it != null) olderArrived = true } }
    }

    private fun catalogue(repository: PodcastRepository, offline: Boolean = false) =
        PodcastChannelCatalogueViewModel(application, repository, MutableLiveData(offline), 0L)

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.nanoTime() < deadline) { "Timed out: $what $requests" }
            Thread.sleep(10)
        }
    }

    private fun <T> LiveData<T>.watched(): LiveData<T> = apply { observe(owner) { } }

    private fun pending(): List<PendingPodcastAction> {
        val live: LiveData<List<PendingPodcastAction>?> = PodcastOutboxBridge.pending().watched()
        await("the queued changes") { live.value != null }
        return live.value!!
    }

    /** The catalogue is opened, a channel is removed while that read is out, and its answer comes after the newer one. */
    private fun removeAChannelWhileTheChannelsAreBeingRead() {
        val repository = Channels()
        val model = catalogue(repository)
        val shown = model.podcastChannels.watched()
        holdNext = true
        model.load()
        await("the older read reaches the server") { held.count == 0L }

        val epoch = LibraryGraph.serverChangeCounter.current(serverId)
        runBlocking(Dispatchers.IO) { check(LibraryGraph.podcastOutbox.removeChannel(serverId, epoch, "ch-gone")) }
        runBlocking(Dispatchers.IO) { LibraryGraph.outboxProcessor.run(serverId) }
        assertEquals("the removal reached the server", 1, requests.count { it == "deletePodcastChannel" })
        model.setPendingChanges(pending())
        model.refreshAfterWrite()
        await("the read after the change") { shown.value?.map { it.id } == listOf("ch-kept") }

        release.countDown()
        await("the older answer") { repository.olderArrived }
        assertEquals("on the screen", listOf("ch-kept"), shown.value!!.map { it.id })
    }

    @Test
    fun theScreenKeepsAChannelRemovedWhileAnOlderReadWasOut() = removeAChannelWhileTheChannelsAreBeingRead()

    @Test
    @KnownDeviation(
        "BS-003-010",
        "BS-003-010: a channel the user removed must not come back offline; shown after the restart: \\[ch-gone, ch-kept\\]$",
    )
    fun aChannelRemovedWhileAnOlderReadWasOutStaysGoneOffline() {
        removeAChannelWhileTheChannelsAreBeingRead()

        // A new process without a network: new clients read the cache directory again.
        HttpCacheOwner.endProcess()
        subsonic.signIn()
        offlineMode.restore()
        offlineMode.establish(online = false)
        val asked = requests.size
        val after = catalogue(PodcastRepository(), offline = true)
        val shown = after.podcastChannels.watched()
        after.setPendingChanges(pending())
        after.load()
        await("the stored channels") { shown.value != null }
        assertEquals("no request", asked, requests.size)

        val channels = shown.value!!.map { it.id }
        assertTrue(
            "BS-003-010: a channel the user removed must not come back offline; shown after the restart: $channels",
            channels == listOf("ch-kept"),
        )
    }
}
