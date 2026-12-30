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
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.album.toSongEntity
import com.gesaracino.cithara.library.catalogue.CatalogueState
import com.gesaracino.cithara.library.outbox.PendingChangeActions
import com.gesaracino.cithara.library.outbox.UnsentChangesList
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.ServerIdObserver
import com.gesaracino.cithara.model.Chronology
import com.gesaracino.cithara.model.ChronologyPlay
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.model.LyricsCache
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.repository.QueueRepository
import com.gesaracino.cithara.repository.RadioRepository
import androidx.media3.session.MediaBrowser
import com.gesaracino.cithara.service.MediaManager
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.ui.server.SignedInSession
import com.google.common.util.concurrent.Futures
import kotlinx.coroutines.flow.first
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.offline.PendingChangesViewModel
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.`when`
import org.mockito.Mockito.mock
import org.mockito.Mockito.verify
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * BS-004-005 for the screens that follow the active server through `LiveData`: the server is switched under the screen's
 * own view model, from A to B, to a server with nothing saved, and back to A, all of it without a network. The process's
 * `ActiveServer`, the production reads and a real database; every saved value says which server it came from.
 * The screens that follow a flow are in `ServerSwitchOnOpenScreensTest`.
 *
 * Two screens take the server when they are asked, and are asked again after the switch, as a new view of them does:
 * the top songs of Home and the lyrics of the player. The radio tab is made again, as after a sign-in.
 *
 * The app switches server through a sign-out, which drops the view models of the main screen (`MainActivity.quit`). The
 * last tests make that sign-out.
 */
@RunWith(AndroidJUnit4::class)
class ServerSwitchOnFollowingScreensTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = A)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    @get:Rule
    val specification = SpecificationRule()

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val offlineMode = OfflineModeState()
    private lateinit var db: AppDatabase
    private var databaseBefore: AppDatabase? = null
    private var activeServerBefore: String? = null

    private val owner = object : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private val instance get() = AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }

    /** `ActiveServer` reads the preferences of the Application of the first test that touched it, in the whole JVM. */
    private val activeServerPreferences: SharedPreferences by lazy {
        val observer = (ActiveServer::class.java.getDeclaredField("observer\$delegate").apply { isAccessible = true }
            .get(null) as Lazy<*>).value as ServerIdObserver
        ServerIdObserver::class.java.getDeclaredField("prefs").apply { isAccessible = true }.get(observer) as SharedPreferences
    }

    @Before
    fun setUp() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        ActiveServer.current()
        activeServerBefore = activeServerPreferences.getString(Preferences.SERVER_ID, null)
        // The library graph keeps the database it met first: that must not be the one of this test.
        LibraryGraph.database
        db = TestDatabases.inMemory(application)
        databaseBefore = instance.get(null) as AppDatabase?
        instance.set(null, db)
        save(A, "A")
        save(B, "B")
        owner.registry.currentState = Lifecycle.State.STARTED
        switchTo(A)
        offlineMode.establish(online = false)
    }

    @After
    fun tearDown() {
        owner.registry.currentState = Lifecycle.State.DESTROYED
        shadowOf(Looper.getMainLooper()).idle()
        activeServerPreferences.edit().putString(Preferences.SERVER_ID, activeServerBefore).commit()
        offlineMode.restore()
        instance.set(null, databaseBefore)
        db.close()
        mock.shutdown()
    }

    // ---- the screens

    @Test
    fun downloadsAndWaitingDownloads() {
        val model = DownloadViewModel(application)
        val downloads = model.getDownloadedTracks(owner).watched()
        follows("downloads", { listOf("$it download") }, emptyList<String>()) { downloads.value?.map { it.title } }

        switchTo(A)
        val waiting = model.waitingGroup.watched()
        follows("waiting downloads", { listOf("$it waiting") }, emptyList<String>()) {
            waiting.value?.let { group -> group.rows.map { it.title } }
        }
    }

    @Test
    fun queueOfThePlayer() {
        val queue = PlayerBottomSheetViewModel(application).queueSong.watched()
        follows("player queue", { listOf("$it queued") }, emptyList<String>()) { queue.value?.map { it.title } }
    }

    @Test
    fun recentlyPlayedTopSongsOfHome() {
        val snapshot = MutableLiveData(CatalogueState<Playlist>(A, emptyList(), false, false, false, null, null))
        val home = HomeViewModel(application, mock(PlaylistRepository::class.java), snapshot, { }, { _, _, _ -> }, pullEnvironment())
        val top = home.getChronologySample(owner).watched()
        follows("top songs of Home", { listOf("$it heard") }, emptyList<String>(), asked = { home.getChronologySample(owner) }) {
            top.value?.map { it.title }
        }
    }

    @Test
    fun playlistPreviewOfHomeAndSortedPlaylists() {
        val preview = PlaylistRepository().getSortedPlaylistsPreview(Constants.PLAYLIST_ORDER_BY_NAME, 20).watched()
        follows("playlist row of Home", { listOf("$it playlist") }, emptyList<String>()) { preview.value?.map { it.name } }

        switchTo(A)
        val sorted = PlaylistRepository().getSortedPlaylists(Constants.PLAYLIST_ORDER_BY_NAME).watched()
        follows("sorted playlists", { listOf("$it playlist") }, emptyList<String>()) { sorted.value?.map { it.name } }
    }

    @Test
    fun pinnedPlaylists() {
        val pinned = PlaylistRepository().pinnedPlaylists.watched()
        follows("pinned playlists", { listOf("pinned-$it") }, emptyList<String>()) { pinned.value?.map { it.playlistId } }
    }

    @Test
    fun lyricsOfThePlayer() {
        val model = PlayerBottomSheetViewModel(application)
        val lyrics = model.liveLyrics.watched()
        val ask = { model.setLiveMedia(owner, null, "so-1", null) }
        ask()
        follows("lyrics of the player", { "$it words" }, null, asked = ask) { lyrics.value }
    }

    @Test
    fun radioTabMadeAfterTheSwitch() {
        var stations = radioTab()
        follows("radio tab", { listOf("$it station") }, emptyList<String>(), asked = { stations = radioTab() }) {
            stations.value?.map { it.name }
        }
    }

    @Test
    fun changesWaitingToBeSent() {
        val model = PendingChangesViewModel(
            ActiveServer.serverIdLiveData(), UnsentChangesList()::observe, mock(PendingChangeActions::class.java),
        ) { false }
        val changes = model.changes.watched()
        follows("changes waiting to be sent", { listOf("$it song") }, emptyList<String>()) { changes.value?.map { it.name } }
    }

    // ---- the switch as the app makes it: a sign-out, then a sign-in to the other server

    @Test
    fun aSignOutStopsThePlaybackAndKeepsWhatWaitsForItsServer() {
        io { db.outboxDao().put(OutboxEntry(A, "op-a", "r1", "rating", "rating:so-1", "A change", 1L, 0L, 0, "pending")) }
        val waiting = waiting(A) to waiting(B)

        val player = signOut()

        verify(player).pause()
        verify(player).stop()
        verify(player).clearMediaItems()
        assertEquals("waiting changes of A and of B", waiting, waiting(A) to waiting(B))
        assertEquals("waiting changes of A", listOf("A change") to listOf("so-1"), waiting(A))
        assertEquals("waiting changes of B", emptyList<String>() to listOf("so-1"), waiting(B))
    }

    @Test
    @KnownDeviation(
        "BS-004-005",
        "the saved queue of A, back on it after a sign-out expected:<\\[A queued\\]> but was:<\\[\\]>",
    )
    fun theSavedQueueIsThereAgainAfterSigningOutForAnotherServer() {
        assertEquals("the saved queue of A at the start", listOf("A queued"), savedQueue(A))

        signOut()
        switchTo(B)
        assertEquals("the saved queue of B, never that of A", listOf("B queued"), savedQueue(B))
        signOut()
        switchTo(A)

        assertEquals("the saved queue of A, back on it after a sign-out", listOf("A queued"), savedQueue(A))
    }

    /** What `MainActivity.quit` does with the session and the player, here with a stand-in for the player. */
    private fun signOut(): MediaBrowser {
        val leaving = ActiveServer.current()
        val player = mock(MediaBrowser::class.java)
        `when`(player.isPlaying).thenReturn(true)
        SignedInSession.end(application)
        activeServerPreferences.edit().remove(Preferences.SERVER_ID).commit()
        MediaManager.reset(Futures.immediateFuture(player), leaving)
        QueueRepository.awaitWrites()
        shadowOf(Looper.getMainLooper()).idle()
        return player
    }

    private fun savedQueue(server: String) = io { db.queueDao().getAllSimple(server).map { it.title } }

    /** The changes of [server] that wait: the queued ones by their content, the likes by their song. */
    private fun waiting(server: String) = io {
        db.pendingChangesDao().observeOutbox(server).first().map { it.payload } to
            db.pendingChangesDao().observeFavorites(server).first().map { it.songId }
    }

    private fun <T> io(read: suspend () -> T): T = runBlocking(Dispatchers.IO) { read() }

    /**
     * A, B, the server with nothing saved, A again. [asked] is what a screen does that takes the server when it is asked;
     * a screen that follows the server by itself needs nothing.
     */
    private fun <T> follows(screen: String, own: (String) -> T, nothing: T?, asked: () -> Any? = {}, read: () -> T?) {
        for ((server, mark) in listOf(A to "A", B to "B", NOTHING to null, A to "A")) {
            val expected: T? = if (mark == null) nothing else own(mark)
            switchTo(server)
            asked()
            await { read() == expected }
            assertEquals("$screen, on ${mark ?: "the server with nothing saved"}", expected, read())
        }
    }

    private fun switchTo(server: String) {
        App.getInstance().preferences.edit().putString(Preferences.SERVER_ID, server).commit()
        activeServerPreferences.edit().putString(Preferences.SERVER_ID, server).commit()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun radioTab(): LiveData<List<com.gesaracino.cithara.subsonic.models.InternetRadioStation>> {
        val model = RadioViewModel(application, RadioRepository(), MutableLiveData(true), 0L)
        val stations = model.internetRadioStations.watched()
        model.loadInternetRadioStations()
        return stations
    }

    private fun <T> LiveData<T>.watched(): LiveData<T> = apply { observe(owner) { } }

    /** Waits for [condition]; it gives up after a time, and the assertion that follows says what is there. */
    private fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(5)
        } while (System.nanoTime() < deadline)
    }

    // ---- what one server saved

    private fun save(server: String, mark: String) = runBlocking(Dispatchers.IO) {
        fun song(id: String, title: String) = Child(id).apply { this.title = title }

        db.downloadDao().insert(Download(song("so-1", "$mark download"), server).apply { downloadState = 1 })
        db.downloadDao().insert(Download(song("so-2", "$mark waiting"), server).apply { downloadState = 0 })
        db.queueDao().insert(Queue(song("so-1", "$mark queued")).apply {
            serverId = server
            trackOrder = 0
            lastPlay = 1L
        })
        val now = System.currentTimeMillis()
        db.chronologyDao().insert(Chronology("so-1", now, server).apply { title = "$mark heard" })
        db.chronologyDao().insertPlay(ChronologyPlay(0, server, "so-1", now))
        db.playlistCatalogueDao().upsertAllFor(server, listOf(Playlist("pl-1", "$mark playlist")))
        db.pinnedPlaylistDao().pin(server, "pinned-$mark")
        db.lyricsDao().insert(LyricsCache(server, "so-1", lyrics = "$mark words"))
        db.internetRadioStationDao().insert(InternetRadioStationCache("st-1", "$mark station", serverId = server))
        db.librarySongDao().upsertSongs(listOf(song("so-1", "$mark song").toSongEntity(server, null, 1L)))
        // The time of a queued like is its key: each server's like needs its own.
        db.favoriteDao().insert(Favorite(if (server == A) 1L else 2L, "so-1", null, null, true, server))
    }

    private companion object {
        const val A = "switch-follow-a"
        const val B = "switch-follow-b"
        const val NOTHING = "switch-follow-c"
    }
}
