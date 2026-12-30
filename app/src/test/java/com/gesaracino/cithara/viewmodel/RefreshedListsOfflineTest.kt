package com.gesaracino.cithara.viewmodel

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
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
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.catalogue.CatalogueState
import com.gesaracino.cithara.library.podcast.PodcastIntent
import com.gesaracino.cithara.library.podcast.PodcastOutbox
import com.gesaracino.cithara.library.podcast.PodcastOutboxBridge
import com.gesaracino.cithara.library.podcast.PodcastOverlay
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.ServerIdObserver
import com.gesaracino.cithara.library.shares.PendingShareEdit
import com.gesaracino.cithara.library.shares.RevocationPayload
import com.gesaracino.cithara.library.shares.ShareMetadataIntent
import com.gesaracino.cithara.library.shares.ShareRevocation
import com.gesaracino.cithara.library.shares.ShareRevocationBridge
import com.gesaracino.cithara.model.HomeSector
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.repository.PodcastRepository
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.PodcastChannel
import com.gesaracino.cithara.subsonic.models.PodcastEpisode
import com.gesaracino.cithara.subsonic.models.Share
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.HttpCacheOwner
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.Preferences
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * What a refresh brought is what the app shows offline afterwards, also in a new process: the podcast and share lists
 * are opened (list A), refreshed (list B), and read again by new clients without a device network (B, with no
 * request). A server that answers `no-store` is obeyed: nothing of it is kept.
 *
 * In the process that refreshed through another client, the session's client reads the refreshed list at once. Also
 * recorded here, as it is: what a change confirmed with no screen open leaves in the stored answers.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class RefreshedListsOfflineTest {
    private val mock = MockWebServer()

    /** A server of its own for each test: the database, and with it the queued changes, outlives the test. */
    private val serverId = "refreshed-offline-${System.nanoTime()}"

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = serverId)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val offlineMode = OfflineModeState()

    @Volatile private var version = "a"
    @Volatile private var noStore = false
    private val requests = CopyOnWriteArrayList<String>()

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
                requests += operation
                val answer = MockResponse.Builder().addHeader("Content-Type", "application/json")
                    .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"${members(operation)}}}""")
                if (noStore) answer.addHeader("Cache-Control", "no-store")
                return answer.build()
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
        owner.registry.currentState = Lifecycle.State.DESTROYED
        activeServerPreferences.edit().putString(Preferences.SERVER_ID, activeServerBefore).commit()
        App.getInstance().preferences.edit().putBoolean("share", sharingBefore).commit()
        offlineMode.restore()
        mock.shutdown()
    }

    private fun members(operation: String): String {
        val v = version
        return when (operation) {
            "getPodcasts" -> ""","podcasts":{"channel":[{"id":"ch1","title":"$v","status":"completed","episode":[{"id":"e-$v","channelId":"ch1","status":"completed"}]}]}"""
            "getNewestPodcasts" -> ""","newestPodcasts":{"episode":[{"id":"e-$v","channelId":"ch1","status":"completed"}]}"""
            "getShares" -> ""","shares":{"share":[{"id":"sh-$v","url":"http://share.example/$v"}]}"""
            "getMusicFolders" -> ""","musicFolders":{"musicFolder":[]}"""
            else -> ""
        }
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

    /** A new process: the cache object ends and the clients are new, so the directory is read again. */
    private fun restart() {
        HttpCacheOwner.endProcess()
        subsonic.signIn()
    }

    private fun goOffline() {
        offlineMode.restore()
        offlineMode.establish(online = false)
    }

    // ---- the screens

    private fun tab(offline: Boolean = false) =
        PodcastViewModel(application, PodcastRepository(), MutableLiveData(offline), 0L, pullEnvironment())

    private fun channelPage(offline: Boolean = false) =
        PodcastChannelPageViewModel(application, PodcastRepository(), MutableLiveData(offline), 0L)
            .apply { podcastChannel = PodcastChannel().apply { id = "ch1" } }

    private fun home(): HomeViewModel {
        Preferences.setHomeSectorList(listOf(HomeSector(Constants.HOME_SECTOR_SHARED, "shares", true, 1),
            HomeSector(Constants.HOME_SECTOR_CONTINUE_LISTENING, "off", false, 2)))
        val snapshot = MutableLiveData(CatalogueState<Playlist>(serverId, emptyList(), false, false, false, null, null))
        return HomeViewModel(application, org.mockito.Mockito.mock(PlaylistRepository::class.java), snapshot, { },
            { _, _, _ -> }, pullEnvironment())
            .apply { confirmShares = java.util.function.BiConsumer { _, _ -> } }
    }

    private fun LiveData<List<PodcastChannel>>.titles() = value?.map { it.title }
    private fun LiveData<List<PodcastEpisode>>.ids() = value?.map { it.id }
    private fun LiveData<List<Share>>.shareIds() = value?.map { it.id }

    // ---- opened, refreshed, read again

    @Test
    fun thePulledPodcastListsAreWhatTheTabShowsOfflineAfterARestart() {
        val model = tab()
        val channels = model.podcastChannels.watched()
        val newest = model.newestPodcastEpisodes.watched()
        model.loadPodcasts()
        await("the lists") { channels.value != null && newest.value != null }
        assertEquals(listOf("a"), channels.titles())

        version = "b"
        var result: PullResult? = null
        model.pull.pullAndReport { result = it }
        await("the pull") { result != null }
        assertEquals(PullResult.DONE, result)
        assertEquals(listOf("b"), channels.titles())
        assertEquals(listOf("e-b"), newest.ids())

        restart()
        goOffline()
        val asked = requests.size
        val after = tab(offline = true)
        val channelsAfter = after.podcastChannels.watched()
        val newestAfter = after.newestPodcastEpisodes.watched()
        after.loadPodcasts()
        await("the stored lists") { channelsAfter.value != null && newestAfter.value != null }
        assertEquals(listOf("b"), channelsAfter.titles())
        assertEquals(listOf("e-b"), newestAfter.ids())
        assertEquals("no request", asked, requests.size)
    }

    @Test
    fun theRefreshedChannelPageIsWhatItShowsOfflineAfterARestart() {
        val model = channelPage()
        val episodes = model.episodes.watched()
        model.load()
        await("the page") { episodes.value != null }
        assertEquals(listOf("e-a"), episodes.ids())

        version = "b"
        model.refreshAfterWrite()
        await("the refresh") { episodes.ids() == listOf("e-b") }

        restart()
        goOffline()
        val asked = requests.size
        val after = channelPage(offline = true)
        val episodesAfter = after.episodes.watched()
        after.load()
        await("the stored page") { episodesAfter.value != null }
        assertEquals(listOf("e-b"), episodesAfter.ids())
        assertEquals("no request", asked, requests.size)
    }

    private fun assertSharesOfflineAfterARestart(expected: String) {
        restart()
        goOffline()
        val asked = requests.size
        val shares = home().getShares(owner).watched()
        await("the stored shares") { shares.value != null }
        assertEquals(listOf(expected), shares.shareIds())
        assertEquals("no request", asked, requests.size)
    }

    private fun openedShares(model: HomeViewModel): LiveData<List<Share>> {
        val shares = model.getShares(owner).watched()
        await("the shares") { shares.value != null }
        assertEquals(listOf("sh-a"), shares.shareIds())
        version = "b"
        return shares
    }

    @Test
    fun theSharesReadAfterAConfirmedEditAreWhatHomeShowsOfflineAfterARestart() {
        val model = home()
        val shares = openedShares(model)

        model.setConfirmedShareEdits(listOf(PendingShareEdit("sh-a", "new", null, "confirmed")))
        model.refreshSharesAfterWrite(owner)
        await("the read after the edit") { shares.shareIds() == listOf("sh-b") }

        assertSharesOfflineAfterARestart("sh-b")
    }

    @Test
    fun thePulledSharesAreWhatHomeShowsOfflineAfterARestart() {
        val model = home()
        val shares = openedShares(model)

        var result: PullResult? = null
        model.refreshAll(owner) { result = it }
        await("the pull") { result != null }
        assertEquals(PullResult.DONE, result)
        assertEquals(listOf("sh-b"), shares.shareIds())

        assertSharesOfflineAfterARestart("sh-b")
    }

    // ---- a server that forbids storing

    @Test
    fun nothingIsKeptOfAServerThatAnswersNoStore() {
        noStore = true
        val model = tab()
        val channels = model.podcastChannels.watched()
        model.loadPodcasts()
        await("the list") { channels.value != null }
        val homeModel = home()
        val shares = homeModel.getShares(owner).watched()
        await("the shares") { shares.value != null }
        version = "b"
        var result: PullResult? = null
        model.pull.pullAndReport { result = it }
        await("the pull") { result != null }
        assertEquals(listOf("b"), channels.titles())

        restart()
        goOffline()
        val asked = requests.size
        val after = tab(offline = true)
        val channelsAfter = after.podcastChannels.watched()
        val newestAfter = after.newestPodcastEpisodes.watched()
        val channelsState = after.channelsState.watched()
        val channelsFailed = after.channelsFailed.watched()
        val newestFailed = after.newestFailed.watched()
        after.loadPodcasts()
        // Offline a section without items already says "nothing is saved" before its read has ended: wait for the read.
        await("the tab's reads end") { channelsFailed.value != null && newestFailed.value != null }
        assertNull("kept although the server said no-store", channelsAfter.titles())
        assertNull("kept although the server said no-store", newestAfter.ids())
        await("the tab's answer") { channelsState.value == SectionState.UNAVAILABLE_OFFLINE }

        val homeAfter = home()
        val sharesAfter = homeAfter.getShares(owner).watched()
        val sharesState = homeAfter.sharesState.watched()
        await("the section's read ends") { !sharesReadOut(homeAfter) }
        assertNull("kept although the server said no-store", sharesAfter.shareIds())
        await("the section's answer") { sharesState.value == SectionState.UNAVAILABLE_OFFLINE }
        assertEquals("no request", asked, requests.size)
    }

    private fun sharesReadOut(model: HomeViewModel): Boolean =
        (HomeViewModel::class.java.getDeclaredField("sharesLoad").apply { isAccessible = true }.get(model)
            as LatestSectionLoad<*>).isBusy

    // ---- the same process, two clients: the refresh of the podcast lists uses the client of the server entry

    private fun sessionChannels(): List<String?>? {
        var ended = false
        val live = PodcastRepository().getPodcastChannels(false, null) { ended = true }
        await("the session's read") { ended }
        return live.value?.map { it.title }
    }

    private fun refreshedByTheServersClient() {
        var failed: Boolean? = null
        val live = PodcastRepository().getPodcastChannelsFresh { failed = it }.watched()
        await("the refresh") { failed != null }
        assertEquals(listOf(version), live.value?.map { it.title })
    }

    @Test
    fun inTheSameProcessTheSessionClientThatHadTheOlderListReadsTheRefreshedOneOffline() {
        assertEquals(listOf("a"), sessionChannels())
        version = "b"
        refreshedByTheServersClient()

        goOffline()
        assertEquals(listOf("b"), sessionChannels())
    }

    /**
     * All API clients share one cache object: one that has already read from it (here another podcast read) sees an
     * entry that another client added since.
     */
    @Test
    fun inTheSameProcessAnOpenSessionClientWithNoCopyReadsTheRefreshedListOffline() {
        var ended = false
        PodcastRepository().getNewestPodcastEpisodes(20) { ended = true }.watched()
        await("another read of the session's podcast client") { ended }
        version = "b"
        refreshedByTheServersClient()

        goOffline()
        assertEquals(listOf("b"), sessionChannels())
    }

    /** So does a session client that has not read anything yet. */
    @Test
    fun inTheSameProcessAnUnusedSessionClientReadsTheRefreshedListOffline() {
        version = "b"
        refreshedByTheServersClient()

        goOffline()
        assertEquals(listOf("b"), sessionChannels())
    }

    // ---- the reads that are evidence for a queued change

    /** A queued change as the outbox would hand it to its check; not in the database, so that nothing sends it. */
    private fun queued(kind: String, payload: Any) =
        OutboxEntry(serverId, "check:$kind", "1", kind, "check:$kind", Gson().toJson(payload), 0L, 0L, 0, "uncertain")

    /** They ask the server and leave no trace in the cache: offline the screen's list is still the one it read. */
    @Test
    fun theReadsThatCheckAQueuedChangeAreNotStored() {
        var ended = false
        val channels = PodcastRepository().getPodcastChannels(true, null) { ended = true }.watched()
        await("the channels") { ended }
        assertEquals(listOf("a"), channels.titles())
        openedShares(home()) // Moves the server on to "b": what the checks read.
        val checks: List<Pair<String, suspend () -> Unit>> = listOf(
            "getShares" to {
                LibraryGraph.shareRevocation.reconcile(queued(ShareRevocation.KIND, RevocationPayload("sh-revoked")))
            },
            "getShares" to {
                LibraryGraph.shareMetadataOutbox.reconcile(
                    queued(ShareRevocation.EDIT_KIND, ShareMetadataIntent("sh-b", "new", null, sent = true)))
            },
            "getPodcasts" to {
                LibraryGraph.podcastOutbox.reconcile(
                    queued(PodcastOutbox.KIND, PodcastIntent(PodcastOutbox.EPISODE, "e-a", "ch1", null)))
            },
        )
        for ((operation, check) in checks) {
            val before = requests.count { it == operation }
            runBlocking(Dispatchers.IO) { check() }
            assertEquals("the check read the server", before + 1, requests.count { it == operation })
        }

        restart()
        goOffline()
        val shares = home().getShares(owner).watched()
        await("the stored shares") { shares.value != null }
        assertEquals(listOf("sh-a"), shares.shareIds())
        ended = false
        val stored = PodcastRepository().getPodcastChannels(true, null) { ended = true }.watched()
        await("the stored channels") { ended }
        assertEquals(listOf("a"), stored.titles())
    }

    // ---- a change confirmed with no screen open

    private fun deliverTheOutbox() {
        runBlocking(Dispatchers.IO) { LibraryGraph.outboxProcessor.run(serverId) }
    }

    private fun <T> current(live: LiveData<T?>): T {
        live.watched()
        await("the rows") { live.value != null }
        return live.value!!
    }

    /** As it is: the stored list still names the revoked share; the confirmed row is what hides it. */
    @Test
    fun aShareRevokedWithNoScreenOpenStaysInTheStoredListAndIsMarkedRevoked() {
        openedShares(home())
        val epoch = LibraryGraph.serverChangeCounter.current(serverId)
        runBlocking(Dispatchers.IO) { assertTrue(LibraryGraph.shareRevocation.enqueue(serverId, epoch, "sh-a")) }
        deliverTheOutbox()
        assertEquals("the revoke reached the server", 1, requests.count { it == "deleteShare" })

        assertSharesOfflineAfterARestart("sh-a")
        val marks = current(ShareRevocationBridge.pending())
        assertEquals(listOf("sh-a" to "confirmed"), marks.map { it.id to it.state })
    }

    /** As it is: no row hides an episode whose removal was confirmed, so the stored list shows it until a live read. */
    @Test
    fun anEpisodeRemovedWithNoScreenOpenStaysInTheStoredList() {
        val model = channelPage()
        val episodes = model.episodes.watched()
        model.load()
        await("the page") { episodes.value != null }
        val epoch = LibraryGraph.serverChangeCounter.current(serverId)
        runBlocking(Dispatchers.IO) { assertTrue(LibraryGraph.podcastOutbox.removeEpisode(serverId, epoch, "ch1", "e-a")) }
        deliverTheOutbox()
        assertEquals("the removal reached the server", 1, requests.count { it == "deletePodcastEpisode" })

        restart()
        goOffline()
        val after = channelPage(offline = true)
        val episodesAfter = after.episodes.watched()
        after.load()
        await("the stored page") { episodesAfter.value != null }
        val actions = current(PodcastOutboxBridge.pending())
        assertEquals(listOf("e-a"), PodcastOverlay.episodes(episodesAfter.value!!, actions).map { it.id })
    }

}
