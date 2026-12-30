package com.gesaracino.cithara.viewmodel

import android.app.Application
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.databinding.ItemHorizontalShareBinding
import com.gesaracino.cithara.interfaces.ClickCallback
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.catalogue.CatalogueState
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.ServerIdObserver
import com.gesaracino.cithara.library.shares.ShareRevocationBridge
import com.gesaracino.cithara.library.shares.ShareValue
import com.gesaracino.cithara.model.HomeSector
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.repository.RadioRepository
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.subsonic.models.Playlist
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
import org.junit.Assert.assertTrue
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
 * BS-003-010 for a change that still waits: a list read is on its way, the user renames a station or a share, and the
 * answer of that read, with the old value, arrives while nothing of the change has reached the server. The device
 * loses its network after the read was sent, which is why the change is not delivered. The answer also holds an item
 * that the first list did not, so that its use can be seen.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class WaitingEditUnderLateReadTest {
    private val mock = MockWebServer()

    /** A server of its own for each test: the database, and with it the waiting changes, outlives the test. */
    private val serverId = "waiting-edit-${System.nanoTime()}"

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = serverId)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val offlineMode = OfflineModeState()
    private val requests = CopyOnWriteArrayList<String>()

    @Volatile private var holdNextList = false
    @Volatile private var anotherClientAddedOne = false
    private val held = CountDownLatch(1)
    private val release = CountDownLatch(1)

    private class Screen : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
        fun open() = apply { registry.currentState = Lifecycle.State.STARTED }
        fun close() { registry.currentState = Lifecycle.State.DESTROYED }
    }

    private val screens = mutableListOf<Screen>()
    private fun screen() = Screen().open().also { screens += it }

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
                val operation = request.requestUrl!!.pathSegments.last().removeSuffix(".view")
                requests += operation
                // The answer is what the server holds when the request arrives, also when it is sent later.
                val body = """{"subsonic-response":{"status":"ok","version":"1.16.1"${members(operation)}}}"""
                if (holdNextList && operation in LISTS) {
                    holdNextList = false
                    held.countDown()
                    release.await(GUARD_SECONDS, TimeUnit.SECONDS)
                }
                return MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        offlineMode.establish(online = true)
        activeServerBefore = activeServerPreferences.getString(Preferences.SERVER_ID, null)
        activeServerPreferences.edit().putString(Preferences.SERVER_ID, serverId).commit()
        sharingBefore = Preferences.isSharingEnabled()
        App.getInstance().preferences.edit().putBoolean("share", true).commit()
        runBlocking(Dispatchers.IO) { LibraryGraph.database.serverDao().insert(subsonic.server()) }
    }

    @After
    fun tearDown() {
        release.countDown()
        screens.forEach { it.close() }
        activeServerPreferences.edit().putString(Preferences.SERVER_ID, activeServerBefore).commit()
        App.getInstance().preferences.edit().putBoolean("share", sharingBefore).commit()
        offlineMode.restore()
        mock.shutdown()
    }

    private fun members(operation: String): String {
        val later = anotherClientAddedOne
        return when (operation) {
            "getInternetRadioStations" -> {
                val stations = listOfNotNull(station("r1", "original"), if (later) station("r2", "other") else null)
                ""","internetRadioStations":{"internetRadioStation":[${stations.joinToString(",")}]}"""
            }
            "getShares" -> {
                val shares = listOfNotNull(share("sh1", "original"), if (later) share("sh2", "other") else null)
                ""","shares":{"share":[${shares.joinToString(",")}]}"""
            }
            "getMusicFolders" -> ""","musicFolders":{"musicFolder":[]}"""
            else -> ""
        }
    }

    private fun station(id: String, name: String) = """{"id":"$id","name":"$name","streamUrl":"http://stream.example/$id"}"""

    private fun share(id: String, description: String) =
        """{"id":"$id","description":"$description","url":"http://share.example/$id"}"""

    /** Runs the main looper until [condition] holds. The time limit only guards against hanging. */
    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(GUARD_SECONDS)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.nanoTime() < deadline) { "Timed out: $what $requests" }
            Thread.yield()
        }
    }

    private fun waitingChanges(): List<OutboxEntry> =
        runBlocking(Dispatchers.IO) { LibraryGraph.database.outboxDao().forServer(serverId) }

    private fun writesReceived() = requests.filter { it.startsWith("create") || it.startsWith("update") || it.startsWith("delete") }

    private fun goOffline() {
        offlineMode.restore()
        offlineMode.establish(online = false)
    }

    /** The one saved change, waiting and never tried, with nothing of it at the server. */
    private fun assertStillWaiting(): OutboxEntry {
        val row = waitingChanges().single()
        assertEquals("the change waits", OutboxProcessor.PENDING, row.state)
        assertEquals("no delivery was tried", 0, row.attempts)
        assertEquals("the server received no write", emptyList<String>(), writesReceived())
        return row
    }

    private fun assertSameChange(before: OutboxEntry) {
        val after = assertStillWaiting()
        assertEquals("the same change", before.operationId, after.operationId)
        assertEquals("the same revision", before.revision, after.revision)
        assertEquals("the same payload", before.payload, after.payload)
    }

    /** A new process: the HTTP cache object ends and the clients are new. */
    private fun restart() {
        screens.forEach { it.close() }
        HttpCacheOwner.endProcess()
        subsonic.signIn()
    }

    // ---- a station

    private fun radioTab(store: ViewModelStore, offline: Boolean): RadioViewModel = ViewModelProvider(store, viewModelFactory {
        initializer {
            RadioViewModel(application, RadioRepository(), MutableLiveData(offline), 0L, pullEnvironment())
        }
    })[RadioViewModel::class.java]

    private fun List<InternetRadioStation>.named(id: String) = singleOrNull { it.id == id }?.name

    @Test
    fun aStationRenameThatStillWaitsSurvivesTheAnswerOfAnOlderRead() {
        val store = ViewModelStore()
        val tab = radioTab(store, offline = false)
        val screen = screen()
        val published = CopyOnWriteArrayList<List<InternetRadioStation>>()
        tab.internetRadioStations.observe(screen) { if (it != null) published += it }
        // As the Radio screen does: it shows the saved stations again when a waiting radio change is written.
        LibraryGraph.database.outboxDao().observeRadio().observe(screen) { tab.onRadioChanged(serverId) }
        tab.loadInternetRadioStations()
        await("the first list") { published.lastOrNull()?.named("r1") == "original" }

        anotherClientAddedOne = true
        holdNextList = true
        var result: PullResult? = null
        tab.pull.pullAndReport { result = it }
        assertTrue("the read reached the server", held.await(GUARD_SECONDS, TimeUnit.SECONDS))
        goOffline()

        val editor = RadioEditorViewModel(application, RadioRepository())
        editor.setRadioToEdit(published.last().single { it.id == "r1" })
        editor.updateRadio("edited", "http://stream.example/r1", null, null)
        await("the saved change") { editor.isSuccess.value == true && waitingChanges().isNotEmpty() }
        assertTrue("the change is waiting for the server", editor.isWritePending)
        await("the edit on the screen") { published.last().named("r1") == "edited" }
        val change = assertStillWaiting()
        assertEquals("the read is still out", null, result)
        assertEquals("nothing of the older answer is shown yet", null, published.last().named("r2"))
        val publishedBeforeRelease = published.size

        release.countDown()
        await("the end of the read") { result != null }

        assertEquals("the read ended with a list", PullResult.DONE, result)
        assertEquals("the older answer was used", "other", published.last().named("r2"))
        assertEquals("BS-003-010: a waiting station edit must stay on the screen", List(published.size - publishedBeforeRelease) { "edited" },
            published.drop(publishedBeforeRelease).map { it.named("r1") })
        assertEquals("BS-003-010: a waiting station edit must stay on the screen", "edited", published.last().named("r1"))
        val saved = runBlocking(Dispatchers.IO) { RadioRepository().savedStations(serverId) }
        assertEquals("the older answer is what was saved", "other", saved.named("r2"))
        assertEquals("BS-003-010: a waiting station edit must stay in the saved list", "edited", saved.named("r1"))
        assertSameChange(change)

        store.clear()
        restart()
        val after = radioTab(ViewModelStore(), offline = true)
        val shownAfter = CopyOnWriteArrayList<List<InternetRadioStation>>()
        after.internetRadioStations.observe(screen()) { if (it != null) shownAfter += it }
        after.loadInternetRadioStations()
        await("the saved list") { shownAfter.lastOrNull()?.isNotEmpty() == true }
        assertEquals("BS-003-010: a waiting station edit must be shown after a restart", "edited", shownAfter.last().named("r1"))
        assertSameChange(change)
    }

    // ---- a share

    /** Home's share cards, fed as the music tab of Home feeds them. */
    private inner class ShareCards {
        private var bundle: Bundle? = null
        private val context = ContextThemeWrapper(application, R.style.AppTheme)
        private val adapter = ShareHorizontalAdapter(object : ClickCallback {
            override fun onShareLongClick(opened: Bundle) { bundle = opened }
        })
        private val screen = screen()
        val home: HomeViewModel
        var answers = 0
            private set

        init {
            Preferences.setHomeSectorList(listOf(HomeSector(Constants.HOME_SECTOR_SHARED, "shares", true, 1),
                HomeSector(Constants.HOME_SECTOR_CONTINUE_LISTENING, "off", false, 2)))
            val playlists = MutableLiveData(CatalogueState<Playlist>(serverId, emptyList(), false, false, false, null, null))
            home = HomeViewModel(application, mock(PlaylistRepository::class.java), playlists, { }, { _, _, _ -> },
                pullEnvironment())
            ShareRevocationBridge.pendingEdits().observe(screen) { adapter.setPendingEdits(it) }
            ShareRevocationBridge.pending().observe(screen) {
                if (it == null) adapter.setPendingUnavailable() else adapter.setPending(it)
            }
            home.getShares(screen).observe(screen) {
                if (it != null) {
                    answers++
                    adapter.setItems(it)
                }
            }
        }

        /** One card, bound again at each look: what the adapter shows for a position now. */
        private val card = adapter.createViewHolder(
            RecyclerView(context).apply { layoutManager = LinearLayoutManager(context) }, 0)

        /** The title of each card, by share id. */
        fun titles(): Map<String?, String> = (0 until adapter.itemCount).associate {
            adapter.onBindViewHolder(card, it)
            adapter.getItem(it).id to ItemHorizontalShareBinding.bind(card.itemView).shareTitleTextView.text.toString()
        }

        /** What the long press on the card of [id] hands to the share editor. */
        @Suppress("DEPRECATION")
        fun openEditor(id: String): ShareBottomSheetViewModel {
            val list = RecyclerView(context)
            list.layoutManager = LinearLayoutManager(context)
            list.adapter = adapter
            list.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.EXACTLY))
            list.layout(0, 0, 1000, 4000)
            val position = (0 until adapter.itemCount).single { adapter.getItem(it).id == id }
            list.findViewHolderForAdapterPosition(position)!!.itemView.performLongClick()
            list.adapter = null
            return ShareBottomSheetViewModel(application).apply {
                setShare(bundle!!.getParcelable<Share>(Constants.SHARE_OBJECT)!!,
                    bundle!!.getParcelable<ShareValue>(Constants.SHARE_LISTED_VALUE))
            }
        }
    }

    @Test
    fun aShareRenameThatStillWaitsSurvivesTheAnswerOfAnOlderRead() {
        val cards = ShareCards()
        await("the first list") { cards.titles() == mapOf("sh1" to "original") }
        val answersBefore = cards.answers

        anotherClientAddedOne = true
        holdNextList = true
        cards.home.retryShares(screen())
        assertTrue("the read reached the server", held.await(GUARD_SECONDS, TimeUnit.SECONDS))
        goOffline()

        var accepted: Boolean? = null
        cards.openEditor("sh1").updateShare("edited", null) { accepted = it }
        await("the saved change") { accepted != null }
        assertEquals("the edit was saved", true, accepted)
        await("the edit on the card") { cards.titles()["sh1"] == "edited" }
        val change = assertStillWaiting()
        assertEquals("the read is still out", answersBefore, cards.answers)
        assertEquals("nothing of the older answer is shown yet", mapOf("sh1" to "edited"), cards.titles())

        release.countDown()
        await("the end of the read") { cards.answers > answersBefore }

        assertEquals("BS-003-010: a waiting share edit must stay on the card, over the older answer",
            mapOf("sh1" to "edited", "sh2" to "other"), cards.titles())
        assertSameChange(change)

        restart()
        val after = ShareCards()
        await("the saved list and the waiting edit") { after.titles().size == 2 }
        assertEquals("BS-003-010: a waiting share edit must be shown after a restart",
            mapOf("sh1" to "edited", "sh2" to "other"), after.titles())
        assertSameChange(change)
    }

    private companion object {
        const val GUARD_SECONDS = 30L
        val LISTS = setOf("getInternetRadioStations", "getShares")
    }
}
