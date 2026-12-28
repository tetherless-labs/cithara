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
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.ServerIdObserver
import com.gesaracino.cithara.library.catalogue.CatalogueState
import com.gesaracino.cithara.library.shares.PendingShareEdit
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.repository.PodcastRepository
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.PodcastChannel
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.util.Preferences
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The user's Retry of the podcast lists and the share list, with the real repositories and HTTP client against a
 * local server: one network-only request per tap, none while one is on its way, and what the screen says follows
 * the answer. A saved list is never taken away by an answer without one.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class ListRetryViewModelTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = "list-retry")

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val offline = MutableLiveData(false)

    /** The members of the ok answer per operation; null cuts the connection. */
    private val answers = ConcurrentHashMap<String, String>()
    private val cut = CopyOnWriteArrayList<String>()
    private val requests = CopyOnWriteArrayList<Pair<String, String?>>()
    @Volatile private var held: CountDownLatch? = null

    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    /**
     * `ActiveServer` reads the preferences of the Application of the first test that touched it, in the whole JVM, and
     * Robolectric builds a new one for every test: the server id is written there too, and put back.
     */
    private val activeServerPreferences: SharedPreferences by lazy {
        val observer = (ActiveServer::class.java.getDeclaredField("observer\$delegate").apply { isAccessible = true }
            .get(null) as Lazy<*>).value as ServerIdObserver
        ServerIdObserver::class.java.getDeclaredField("prefs").apply { isAccessible = true }.get(observer) as SharedPreferences
    }
    private var activeServerBefore: String? = null

    /** An earlier class can leave the process without a network, and then no Retry is sent. */
    private val offlineMode = OfflineModeState()

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val operation = request.path!!.substringBefore('?').substringAfterLast('/')
                requests += operation to request.headers["Cache-Control"]
                held?.await(10, TimeUnit.SECONDS)
                if (operation in cut) return MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()
                return MockResponse.Builder().addHeader("Content-Type", "application/json")
                    .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"${answers[operation].orEmpty()}}}""").build()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        activeServerBefore = activeServerPreferences.getString(Preferences.SERVER_ID, null)
        activeServerPreferences.edit().putString(Preferences.SERVER_ID, "list-retry").commit()
        // The fresh reads take their client from the saved server entry.
        runBlocking(Dispatchers.IO) { LibraryGraph.database.serverDao().insert(subsonic.server()) }
        offlineMode.establish(online = true)
        owner.registry.currentState = Lifecycle.State.STARTED
    }

    @After
    fun tearDown() {
        held?.countDown()
        activeServerPreferences.edit().putString(Preferences.SERVER_ID, activeServerBefore).commit()
        mock.shutdown()
        offlineMode.restore()
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.nanoTime() < deadline) { "Timed out: $what ${requests.map { it.first }}" }
            Thread.sleep(10)
        }
    }

    private fun <T> LiveData<T>.watched(): () -> T? {
        observeForever { }
        return { value }
    }

    private fun count(operation: String) = requests.count { it.first == operation }

    private fun channels(vararg titles: String) = ""","podcasts":{"channel":[""" +
        titles.joinToString(",") { """{"id":"$it","title":"$it","status":"completed"}""" } + "]}"

    private fun tab() = PodcastViewModel(application, PodcastRepository(), offline, 0L)

    /**
     * Retry, then a second tap while the answer is held back; returns once the answer was shown.
     *
     * @param pull the pull that the Retry is, on the Podcasts tab: the spinner is its sign and the section does not say
     *   "Loading…". Without one the section does.
     */
    private fun tapTwice(operation: String, state: () -> SectionState?, retry: () -> Unit, pull: PullController? = null) {
        fun loading() = if (pull != null) pull.state.value!!.running else state() == SectionState.LOADING
        val before = count(operation)
        val latch = CountDownLatch(1).also { held = it }
        retry()
        retry()
        await("the retry reaches the server") { count(operation) == before + 1 }
        assertTrue(loading())
        if (pull != null) assertEquals(SectionState.NOTICE_ONLY, state())
        retry()
        latch.countDown()
        held = null
        await("the retry ends") { !loading() }
        assertEquals("one request per retry", before + 1, count(operation))
        assertEquals("the server is asked, and its answer stays for offline use", "no-cache", requests.last { it.first == operation }.second)
    }

    @Test
    fun theTabsRetryAsksOnceAndAListReplacesTheMessage() {
        val model = tab()
        val state = model.channelsState.watched()
        val newestState = model.newestState.watched()
        val noList = model.channelsAnsweredWithoutList.watched()
        model.loadPodcasts()
        await("no list") { state() == SectionState.NOTICE_ONLY && newestState() == SectionState.NOTICE_ONLY }
        assertEquals(true, noList())
        val newest = count("getNewestPodcasts")

        answers["getPodcasts"] = channels("one")
        tapTwice("getPodcasts", state, model::retryChannels, model.pull)

        assertEquals(SectionState.DATA, state())
        assertEquals(false, noList())
        assertEquals("the other list is not asked", newest, count("getNewestPodcasts"))
    }

    @Test
    fun anEmptyListAfterARetryIsTheRealEmptyState() {
        val model = tab()
        val state = model.channelsState.watched()
        model.loadPodcasts()
        await("no list") { state() == SectionState.NOTICE_ONLY }

        answers["getPodcasts"] = ""","podcasts":{}"""
        model.retryChannels()
        await("the empty list") { state() == SectionState.EMPTY }
        assertEquals(false, model.channelsAnsweredWithoutList.value)
    }

    @Test
    fun theNewestEpisodesHaveTheirOwnRetry() {
        val model = tab()
        val state = model.newestState.watched()
        val noList = model.newestAnsweredWithoutList.watched()
        model.loadPodcasts()
        await("no list") { state() == SectionState.NOTICE_ONLY }
        assertEquals(true, noList())
        val channels = count("getPodcasts")

        answers["getNewestPodcasts"] = ""","newestPodcasts":{"episode":[{"id":"e1","title":"e1","status":"completed"}]}"""
        tapTwice("getNewestPodcasts", state, model::retryNewest, model.pull)

        assertEquals(SectionState.DATA, state())
        assertEquals(channels, count("getPodcasts"))
    }

    @Test
    fun withoutAnAnswerTheMessageStaysThePlainOne() {
        cut += "getPodcasts"
        val model = tab()
        val state = model.channelsState.watched()
        model.loadPodcasts()
        await("no answer") { state() == SectionState.NOTICE_ONLY }
        assertEquals(false, model.channelsAnsweredWithoutList.value)
    }

    @Test
    fun leavingOfflineModeRemovesTheOfflineText() {
        offline.value = true
        cut += "getPodcasts"
        val model = tab()
        val state = model.channelsState.watched()
        model.loadPodcasts()
        await("offline") { state() == SectionState.UNAVAILABLE_OFFLINE && count("getPodcasts") > 0 }
        await("the request ended") { model.channelsAnsweredWithoutList.value == false && count("getNewestPodcasts") > 0 }

        cut.clear()
        answers["getPodcasts"] = channels("one")
        OfflineModeState().forgetServer()
        offline.value = false
        model.onReconnects(1L)

        await("the list") { state() == SectionState.DATA }
    }

    @Test
    fun aListOnScreenStaysWhenTheServerAnswersWithoutOne() {
        answers["getPodcasts"] = channels("one", "two")
        val model = tab()
        val state = model.channelsState.watched()
        val shown = model.podcastChannels.watched()
        model.loadPodcasts()
        await("the list") { state() == SectionState.DATA }

        answers.remove("getPodcasts")
        model.reloadPodcasts()
        await("no list") { state() == SectionState.DATA_WITH_NOTICE }
        assertEquals("the server answered", true, model.channelsAnsweredWithoutList.value)
        assertEquals(listOf("one", "two"), shown()!!.map { it.id })
    }

    @Test
    fun theCataloguesRetryAsksOnce() {
        val model = PodcastChannelCatalogueViewModel(application, PodcastRepository(), offline, 0L)
        val state = model.state.watched()
        val noList = model.answeredWithoutList.watched()
        model.load()
        await("no list") { state() == SectionState.NOTICE_ONLY }
        assertEquals(true, noList())

        answers["getPodcasts"] = channels("one")
        tapTwice("getPodcasts", state, model::retry, model.pull)

        assertEquals(SectionState.DATA, state())
    }

    @Test
    fun theChannelPagesRetryAsksOnceAndAChannelWithoutEpisodesIsEmpty() {
        val model = PodcastChannelPageViewModel(application, PodcastRepository(), offline, 0L)
        model.podcastChannel = PodcastChannel().apply { id = "one" }
        val state = model.state.watched()
        val noList = model.answeredWithoutList.watched()
        model.load()
        await("no list") { state() == SectionState.NOTICE_ONLY }
        assertEquals(true, noList())

        answers["getPodcasts"] = channels("one")
        tapTwice("getPodcasts", state, model::retry, model.pull)

        assertEquals(SectionState.EMPTY, state())
    }

    // --- the Shares section ---

    private val snapshot = MutableLiveData(CatalogueState<Playlist>("list-retry", emptyList(), false, false, false, null, null))

    private fun home(): HomeViewModel {
        val playlists = mock(PlaylistRepository::class.java).also {
            whenever(it.getSortedPlaylistsPreview(any(), any())).thenReturn(MutableLiveData(emptyList<Playlist>()))
        }
        return HomeViewModel(application, playlists, snapshot, { }, { _, _, _ -> }, pullEnvironment())
    }

    private fun shares(vararg ids: String) =
        ""","shares":{"share":[""" + ids.joinToString(",") { """{"id":"$it","url":"http://share.example/$it"}""" } + "]}"

    @Test
    fun theSharesRetryAsksOnceAndAListReplacesTheMessage() {
        val model = home()
        val state = model.sharesState.watched()
        val noList = model.sharesAnsweredWithoutList.watched()
        val list = model.getShares(owner).watched()
        await("no list") { state() == SectionState.NOTICE_ONLY }
        assertEquals(true, noList())

        answers["getShares"] = shares("s1")
        tapTwice("getShares", state, { model.retryShares(owner) })

        assertEquals(SectionState.DATA, state())
        assertEquals(false, noList())
        assertEquals(listOf("s1"), list()!!.map { it.id })
    }

    @Test
    fun anEmptyShareListAfterARetryIsTheRealEmptyState() {
        val model = home()
        val state = model.sharesState.watched()
        model.getShares(owner).watched()
        await("no list") { state() == SectionState.NOTICE_ONLY }

        answers["getShares"] = ""","shares":{}"""
        model.retryShares(owner)

        await("the empty list") { state() == SectionState.EMPTY }
    }

    @Test
    fun theSharesRetryOnlyReadsAndLeavesAConfirmedEditAlone() {
        val model = home()
        val confirmed = CopyOnWriteArrayList<List<String>>()
        model.confirmShares = java.util.function.BiConsumer { rows, _ -> confirmed += rows.map(PendingShareEdit::id) }
        val state = model.sharesState.watched()
        model.getShares(owner).watched()
        await("no list") { state() == SectionState.NOTICE_ONLY }
        model.setConfirmedShareEdits(listOf(PendingShareEdit("s1", "new", null, "confirmed")))

        answers["getShares"] = shares("s1")
        model.retryShares(owner)
        await("the list") { state() == SectionState.DATA }
        assertTrue(confirmed.toString(), confirmed.isEmpty())

        // Control: the read that follows a confirmed edit does clear its row.
        model.refreshSharesAfterWrite(owner)
        await("the confirmation") { confirmed.size == 1 }
    }
}
