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
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.catalogue.CatalogueState
import com.gesaracino.cithara.library.podcast.PodcastOutboxBridge
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.ServerIdObserver
import com.gesaracino.cithara.library.shares.ShareRevocationBridge
import com.gesaracino.cithara.model.HomeSector
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.repository.PodcastRepository
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.PodcastChannel
import com.gesaracino.cithara.subsonic.models.Share
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.HttpCacheOwner
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.adapter.ShareHorizontalAdapter
import com.gesaracino.cithara.util.Constants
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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The user removes a share or a podcast episode while an older read of its list is on its way; that read's answer, which
 * still holds the item, arrives last. These two lists are kept for offline use by the HTTP client only. The removed item
 * must stay gone on the screen and after a restart without a network. The screens, the outbox, the real client and its
 * cache; a server that holds the first read.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class RemovedItemLateReadTest {
    private val mock = MockWebServer()

    /** A server of its own for each test: the database, and with it the queued changes, outlives the test. */
    private val serverId = "removed-late-read-${System.nanoTime()}"

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = serverId)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    @get:Rule
    val specification = SpecificationRule()

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val offlineMode = OfflineModeState()
    private val requests = CopyOnWriteArrayList<String>()

    @Volatile private var shareRevoked = false
    @Volatile private var episodeRemoved = false

    /** The operation whose next answer is held, as the server had it when the request came. */
    @Volatile private var holdNext: String? = null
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
    private var sharingBefore = false

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val operation = request.requestUrl!!.pathSegments.last()
                val members = members(operation)
                when (operation) {
                    "deleteShare" -> shareRevoked = true
                    "deletePodcastEpisode" -> episodeRemoved = true
                }
                val hold = synchronized(this) { (operation == holdNext).also { if (it) holdNext = null } }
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
        sharingBefore = Preferences.isSharingEnabled()
        App.getInstance().preferences.edit().putBoolean("share", true).commit()
        // The refreshes of the podcast lists and the outbox take their client from the saved server entry.
        runBlocking(Dispatchers.IO) { LibraryGraph.database.serverDao().insert(subsonic.server()) }
        owner.registry.currentState = Lifecycle.State.STARTED
    }

    @After
    fun tearDown() {
        release.countDown()
        owner.registry.currentState = Lifecycle.State.DESTROYED
        activeServerPreferences.edit().putString(Preferences.SERVER_ID, activeServerBefore).commit()
        App.getInstance().preferences.edit().putBoolean("share", sharingBefore).commit()
        offlineMode.restore()
        mock.shutdown()
    }

    private fun members(operation: String): String = when (operation) {
        "getShares" -> {
            val gone = if (shareRevoked) "" else """{"id":"sh-gone","url":"http://share.example/g"},"""
            ""","shares":{"share":[$gone{"id":"sh-kept","url":"http://share.example/k"}]}"""
        }
        "getPodcasts" -> {
            val gone = if (episodeRemoved) "" else """{"id":"e-gone","channelId":"ch1","status":"completed"},"""
            ""","podcasts":{"channel":[{"id":"ch1","title":"c","status":"completed","episode":[""" +
                gone + """{"id":"e-kept","channelId":"ch1","status":"completed"}]}]}"""
        }
        else -> ""
    }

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

    private fun <T> current(live: LiveData<T?>): T {
        live.watched()
        await("the rows") { live.value != null }
        return live.value!!
    }

    private fun deliverTheOutbox() {
        runBlocking(Dispatchers.IO) { LibraryGraph.outboxProcessor.run(serverId) }
    }

    /** A new process without a network: new clients read the cache directory again. */
    private fun restartOffline() {
        HttpCacheOwner.endProcess()
        subsonic.signIn()
        offlineMode.restore()
        offlineMode.establish(online = false)
    }

    // ---- the Home screen's shares

    private fun home(): HomeViewModel {
        Preferences.setHomeSectorList(listOf(HomeSector(Constants.HOME_SECTOR_SHARED, "shares", true, 1),
            HomeSector(Constants.HOME_SECTOR_CONTINUE_LISTENING, "off", false, 2)))
        val snapshot = MutableLiveData(CatalogueState<Playlist>(serverId, emptyList(), false, false, false, null, null))
        return HomeViewModel(application, mock(PlaylistRepository::class.java), snapshot, { },
            { _, _, _ -> }, pullEnvironment())
            .apply { confirmShares = java.util.function.BiConsumer { _, _ -> } }
    }

    private fun readsStillOut(model: HomeViewModel): Boolean =
        (HomeViewModel::class.java.getDeclaredField("sharesLoad").apply { isAccessible = true }.get(model)
            as LatestSectionLoad<*>).isBusy

    /** The shares the Home screen lists: its adapter lays the confirmed revocations over the list it is given. */
    private fun listed(shares: List<Share>): List<String?> {
        val adapter = ShareHorizontalAdapter(mock(com.gesaracino.cithara.interfaces.ClickCallback::class.java))
        adapter.setItems(shares)
        adapter.setPending(current(ShareRevocationBridge.pending()))
        adapter.setPendingEdits(emptyList())
        return (0 until adapter.itemCount).map { adapter.getItem(it).id }
    }

    @Test
    fun aShareRevokedWhileAnOlderReadIsOutStaysGoneOnTheScreenAndAfterARestart() {
        val model = home()
        holdNext = "getShares"
        val shares = model.getShares(owner).watched()
        await("the older read reaches the server") { held.count == 0L }

        val epoch = LibraryGraph.serverChangeCounter.current(serverId)
        runBlocking(Dispatchers.IO) { check(LibraryGraph.shareRevocation.enqueue(serverId, epoch, "sh-gone")) }
        deliverTheOutbox()
        assertEquals("the revocation reached the server", 1, requests.count { it == "deleteShare" })
        model.refreshSharesAfterWrite(owner)
        await("the read after the change") { shares.value?.map { it.id } == listOf("sh-kept") }

        release.countDown()
        await("the older read ends") { !readsStillOut(model) }
        assertEquals("on the screen", listOf("sh-kept"), listed(shares.value!!))

        restartOffline()
        val asked = requests.size
        val after = home().getShares(owner).watched()
        await("the stored shares") { after.value != null }
        assertEquals("offline after a restart", listOf("sh-kept"), listed(after.value!!))
        assertEquals("no request", asked, requests.size)
    }

    // ---- the channel page

    /** The production repository; [olderArrived] tells that the answer of the page's plain read has been delivered. */
    private class Episodes : PodcastRepository() {
        @Volatile var olderArrived = false

        override fun getPodcastChannels(
            includeEpisodes: Boolean,
            channelId: String?,
            onOutcome: java.util.function.Consumer<Boolean>?,
        ): MutableLiveData<List<PodcastChannel>> =
            super.getPodcastChannels(includeEpisodes, channelId, onOutcome)
                .also { live -> live.observeForever { if (it != null) olderArrived = true } }
    }

    private fun channelPage(repository: PodcastRepository, offline: Boolean = false) =
        PodcastChannelPageViewModel(application, repository, MutableLiveData(offline), 0L)
            .apply { podcastChannel = PodcastChannel().apply { id = "ch1" } }

    /** The page is opened, an episode is removed while that read is out, and its answer comes after the newer one. */
    private fun removeAnEpisodeWhileThePageIsBeingRead() {
        val repository = Episodes()
        val model = channelPage(repository)
        val episodes = model.episodes.watched()
        holdNext = "getPodcasts"
        model.load()
        await("the older read reaches the server") { held.count == 0L }

        val epoch = LibraryGraph.serverChangeCounter.current(serverId)
        runBlocking(Dispatchers.IO) { check(LibraryGraph.podcastOutbox.removeEpisode(serverId, epoch, "ch1", "e-gone")) }
        deliverTheOutbox()
        assertEquals("the removal reached the server", 1, requests.count { it == "deletePodcastEpisode" })
        model.setPendingChanges(current(PodcastOutboxBridge.pending()))
        model.refreshAfterWrite()
        await("the read after the change") { episodes.value?.map { it.id } == listOf("e-kept") }

        release.countDown()
        await("the older answer") { repository.olderArrived }
        assertEquals("on the screen", listOf("e-kept"), episodes.value!!.map { it.id })
    }

    @Test
    fun theScreenKeepsAnEpisodeRemovedWhileAnOlderReadWasOut() = removeAnEpisodeWhileThePageIsBeingRead()

    @Test
    @KnownDeviation("BS-003-010", "BS-003-010: an episode the user removed must not come back offline; " +
        "shown after the restart: \\[e-gone, e-kept\\]$")
    fun anEpisodeRemovedWhileAnOlderReadWasOutStaysGoneOffline() {
        removeAnEpisodeWhileThePageIsBeingRead()

        restartOffline()
        val asked = requests.size
        val after = channelPage(PodcastRepository(), offline = true)
        val episodes = after.episodes.watched()
        after.setPendingChanges(current(PodcastOutboxBridge.pending()))
        after.load()
        await("the stored page") { episodes.value != null }
        assertEquals("no request", asked, requests.size)

        val shown = episodes.value!!.map { it.id }
        org.junit.Assert.assertTrue(
            "BS-003-010: an episode the user removed must not come back offline; shown after the restart: $shown",
            shown == listOf("e-kept"),
        )
    }
}
