@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.viewmodel

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.test.core.app.ApplicationProvider
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.library.ScriptedSubsonicServer
import com.gesaracino.cithara.library.album.AlbumCatalogueSynchronizer
import com.gesaracino.cithara.library.album.AlbumExtrasStore
import com.gesaracino.cithara.library.album.AlbumLibraryRepository
import com.gesaracino.cithara.library.album.AlbumListSynchronizer
import com.gesaracino.cithara.library.artist.ArtistExtrasStore
import com.gesaracino.cithara.library.okAnswer
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.LibraryRemoteProvider
import com.gesaracino.cithara.library.sync.RoomTransactionRunner
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.repository.AlbumRepository
import com.gesaracino.cithara.repository.ArtistRepository
import com.gesaracino.cithara.repository.FavoriteRepository
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.AlbumInfo
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.ArtistInfo2
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.SimilarArtistID3
import com.gesaracino.cithara.subsonic.utils.CacheUtil
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import retrofit2.Call
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer

/**
 * The saved top songs, artist information and album notes against every answer that is none:
 * only a live ok answer that holds its container replaces the saved copy, and top songs of which none
 * has an id are no answer either. The real view model,
 * repository, client, store and database against a mock server; synthetic data only.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
class SavedExtrasAnswerFormTest(private val extra: Extra, private val form: Form) {

    /** One saved part of a page: the operation that answers it, its container, and its list if it has one. */
    enum class Extra(val operation: String, val container: String, val list: String?, val filled: String, val new: String) {
        ARTIST_INFO("getArtistInfo2", "artistInfo2", "similarArtist", """{"biography":"New","similarArtist":[{"id":"n","name":"N"}]}""", "New/n"),
        TOP_SONGS("getTopSongs", "topSongs", "song", """{"song":[{"id":"n1","title":"New"}]}""", "n1"),
        ALBUM_NOTES("getAlbumInfo2", "albumInfo", null, """{"notes":"New"}""", "New"),
    }

    enum class Form { ROUTE_404, GONE_410, NOT_IMPLEMENTED_501, WORDED_NOT_IMPLEMENTED, CONTAINER_MISSING, CONTAINER_NULL, LIST_NULL, STORED_ANSWER, HTTP_500, ITEMS_WITHOUT_ID, SOME_ITEMS_WITHOUT_ID, EMPTY_LIST, EMPTY_CONTAINER, FILLED }

    private val mock = MockWebServer()
    private val server = ScriptedSubsonicServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = SERVER)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private val libraryScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var artistStore: ArtistExtrasStore
    private lateinit var albumStore: AlbumExtrasStore
    private val offline = MutableLiveData(false)

    @Before
    fun setUp() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        mock.dispatcher = server
        subsonic.signIn()
        db = TestDatabases.inMemory(App.getContext())
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val changes = ServerChangeCounter(scope)
        artistStore = ArtistExtrasStore(db.libraryArtistExtrasDao(), { SERVER }, true, scope, clock = { 1L }, changes = changes)
        albumStore = AlbumExtrasStore(db.libraryAlbumExtrasDao(), { SERVER }, true, scope, clock = { 1L }, changes = changes)
    }

    @After
    fun tearDown() {
        scope.cancelAndJoinBlocking()
        libraryScope.cancelAndJoinBlocking()
        db.close()
        mock.shutdown()
    }

    @Test
    fun onlyALiveAnswerThatHoldsItsContainerReplacesTheSavedCopy() {
        if (form == Form.STORED_ANSWER) aStoredAnswerKeepsTheSavedCopy() else anAnswerFromTheNetwork()
    }

    private fun anAnswerFromTheNetwork() {
        save()
        val saved = savedCopy()
        server.on(extra.operation) { answer() }

        val visit = visit()

        val replaces = form in listOf(Form.EMPTY_CONTAINER, Form.EMPTY_LIST, Form.FILLED, Form.SOME_ITEMS_WITHOUT_ID)
        val expected = when (form) {
            Form.FILLED -> extra.new
            Form.SOME_ITEMS_WITHOUT_ID -> "n1,-"
            Form.EMPTY_CONTAINER, Form.EMPTY_LIST -> nothing()
            else -> saved
        }
        // A list with a song without an id is not whole: the page shows it, and the saved copy keeps the saved
        // songs it does not name.
        val expectedCopy = if (form == Form.SOME_ITEMS_WITHOUT_ID) "n1,s1,s2" else expected
        assertEquals("$extra $form: the saved copy", expectedCopy, savedCopy())
        assertEquals("$extra $form: one outcome", listOf(!replaces), visit.outcomes)
        assertEquals("$extra $form: on the page", expected, visit.shown)
        assertEquals("$extra $form: requests", listOf(extra.operation), server.operations)
    }

    /** The answer the HTTP cache still holds is older than the saved copy, and the device has no network. */
    private fun aStoredAnswerKeepsTheSavedCopy() {
        connectivity(true)
        server.on(extra.operation) { okAnswer(""","${extra.container}":{}""", "max-age=86400") }
        visit()
        save()
        val saved = savedCopy()
        server.forget()
        server.on(extra.operation) { MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build() }
        connectivity(false)
        val stored = call().execute()
        assertNotNull("the HTTP cache holds the answer", stored.raw().cacheResponse)
        assertNull("and nothing comes from the network", stored.raw().networkResponse)

        val visit = visit()

        assertEquals("$extra: the saved copy", saved, savedCopy())
        assertEquals("$extra: one outcome", listOf(true), visit.outcomes)
        assertEquals("$extra: on the page", saved, visit.shown)
        assertEquals("$extra: the server is not reached", emptyList<String>(), server.operations)
    }

    private fun answer(): MockResponse = when (form) {
        Form.ROUTE_404 -> status(404, "404 page not found")
        Form.GONE_410 -> status(410, "")
        Form.NOT_IMPLEMENTED_501 -> status(501, "Not Implemented")
        Form.WORDED_NOT_IMPLEMENTED -> MockResponse.Builder()
            .addHeader("Content-Type", "application/json")
            .body("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"Not implemented"}}}""")
            .build()
        Form.CONTAINER_MISSING -> okAnswer()
        Form.CONTAINER_NULL -> okAnswer(""","${extra.container}":null""")
        Form.LIST_NULL -> okAnswer(""","${extra.container}":{"${extra.list}":null}""")
        Form.HTTP_500 -> status(500, "")
        Form.ITEMS_WITHOUT_ID -> okAnswer(""","topSongs":{"song":[{"title":"no id"},{"id":" ","title":"blank"}]}""")
        Form.SOME_ITEMS_WITHOUT_ID -> okAnswer(""","topSongs":{"song":[{"id":"n1","title":"New"},{"title":"no id"}]}""")
        Form.EMPTY_LIST -> okAnswer(""","topSongs":{"song":[]}""")
        Form.EMPTY_CONTAINER -> okAnswer(""","${extra.container}":{}""")
        Form.FILLED -> okAnswer(""","${extra.container}":${extra.filled}""")
        Form.STORED_ANSWER -> error("has its own test")
    }

    private fun status(code: Int, body: String) = MockResponse.Builder().code(code).body(body).build()

    /** The request the page sends, made directly: for what the HTTP cache serves. */
    private fun call(): Call<ApiResponse> {
        val client = App.getSubsonicClientInstance(false).browsingClient
        return when (extra) {
            Extra.ARTIST_INFO -> client.getArtistInfo2(ARTIST)
            Extra.TOP_SONGS -> client.getTopSongs(ARTIST_NAME, 20)
            Extra.ALBUM_NOTES -> client.getAlbumInfo2(ALBUM)
        }
    }

    // ---- the saved copy

    private fun save() = runBlocking {
        when (extra) {
            Extra.ARTIST_INFO -> artistStore.saveInfo(
                SERVER, ARTIST,
                ArtistInfo2().apply {
                    biography = "Saved"
                    similarArtists = listOf(SimilarArtistID3().apply { id = "s"; name = "S" })
                },
            )
            Extra.TOP_SONGS -> artistStore.saveTopSongs(SERVER, ARTIST, listOf(Child("s1"), Child("s2")))
            Extra.ALBUM_NOTES -> albumStore.saveInfo(SERVER, ALBUM, AlbumInfo().apply { notes = "Saved" })
        }
    }

    private fun savedCopy(): String? = runBlocking {
        when (extra) {
            Extra.ARTIST_INFO -> artistStore.readInfo(SERVER, ARTIST)?.let(::describe)
            Extra.TOP_SONGS -> artistStore.readTopSongs(SERVER, ARTIST)?.let(::describe)
            Extra.ALBUM_NOTES -> albumStore.readInfo(SERVER, ALBUM)?.let(::describe)
        }
    }

    /** What an answer with nothing is saved and shown as. */
    private fun nothing(): String = when (extra) {
        Extra.ARTIST_INFO -> "null/"
        Extra.TOP_SONGS -> ""
        Extra.ALBUM_NOTES -> "null"
    }

    private fun describe(info: ArtistInfo2) = "${info.biography}/${info.similarArtists.orEmpty().joinToString(",") { it.id.orEmpty() }}"

    private fun describe(songs: List<Child>) = songs.joinToString(",") { (it.id as String?) ?: "-" }

    private fun describe(info: AlbumInfo) = "${info.notes}"

    // ---- a visit of the page

    private class Visit(val outcomes: List<Boolean>, val shown: String?)

    /** Opens the page as the fragment does, and waits for the call's outcome and for the store. */
    private fun visit(): Visit {
        val outcomes = CopyOnWriteArrayList<Boolean>()
        val artists = object : ArtistRepository() {
            override fun getArtistFullInfo(id: String, onOutcome: Consumer<Boolean>?): MutableLiveData<ArtistInfo2> =
                super.getArtistFullInfo(id, Consumer { onOutcome?.accept(it); outcomes += it })

            override fun getTopSongs(artistId: String?, artistName: String, count: Int, onOutcome: Consumer<Boolean>?): MutableLiveData<List<Child>> =
                super.getTopSongs(artistId, artistName, count, Consumer { onOutcome?.accept(it); outcomes += it })
        }
        val albums = object : AlbumRepository() {
            override fun getAlbumInfo(id: String, onOutcome: Consumer<Boolean>?): MutableLiveData<AlbumInfo> =
                super.getAlbumInfo(id, Consumer { onOutcome?.accept(it); outcomes += it })
        }
        var shown: String? = null
        val application = ApplicationProvider.getApplicationContext<Application>()
        if (extra == Extra.ALBUM_NOTES) {
            val library = albumLibrary()
            val viewModel = AlbumPageViewModel(
                application, albums, artists, FavoriteRepository(), { library }, { albumStore }, offline, 0L, pullEnvironment(),
            )
            // An owner that is never started: the page's track list is not observed, so it asks for nothing.
            viewModel.setAlbum(createdOwner(), AlbumID3(id = ALBUM, name = "Album"))
            observe(viewModel.albumInfo) { shown = it?.let(::describe) }
        } else {
            val viewModel = ArtistPageViewModel(
                application, albums, artists, FavoriteRepository(), { error("the albums of the artist are not loaded here") },
                { artistStore }, offline, 0L, pullEnvironment(),
            )
            viewModel.setArtist(ArtistID3(id = ARTIST, name = ARTIST_NAME))
            if (extra == Extra.ARTIST_INFO) {
                observe(viewModel.getArtistInfo(ARTIST)) { shown = it?.let(::describe) }
            } else {
                observe(viewModel.artistTopSongList) { shown = it?.let(::describe) }
            }
        }
        waitFor("the outcome") { outcomes.isNotEmpty() }
        waitFor("the store") { scope.coroutineContext.job.children.none() }
        return Visit(outcomes, shown)
    }

    private fun <T> observe(data: LiveData<T>, seen: (T) -> Unit) = data.observeForever { seen(it) }

    private fun createdOwner() = object : LifecycleOwner {
        private val registry = LifecycleRegistry(this).also { it.handleLifecycleEvent(Lifecycle.Event.ON_CREATE) }
        override val lifecycle: Lifecycle get() = registry
    }

    /** The album repository the page needs for its track list, over the same database, with no server to sync with. */
    private fun albumLibrary(): AlbumLibraryRepository {
        val states = SyncStateStore(db.librarySyncStateDao()) { 1L }
        // Its own scope: what the repository keeps running is not a save of the store.
        val coordinator = SyncCoordinator(libraryScope)
        val tx = RoomTransactionRunner(db)
        val remotes = object : LibraryRemoteProvider {
            override suspend fun forServer(serverId: String): LibraryRemoteDataSource? = null
        }
        return AlbumLibraryRepository(
            albumDao = db.libraryAlbumDao(),
            songDao = db.librarySongDao(),
            serverDao = db.serverDao(),
            stateStore = states,
            policy = SyncPolicy(),
            coordinator = coordinator,
            synchronizer = AlbumCatalogueSynchronizer(db.libraryAlbumDao(), db.serverDao(), states, SyncPolicy(), coordinator, remotes, tx, { null }),
            listSynchronizer = AlbumListSynchronizer(db.libraryAlbumDao(), db.serverDao(), states, SyncPolicy(), coordinator, remotes, tx, { null }),
            remoteFactory = remotes,
            tx = tx,
            folderIdFor = { null },
            scope = libraryScope,
        )
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.nanoTime() < deadline) { "Timed out waiting for $what" }
            Thread.sleep(10)
        }
    }

    private fun connectivity(online: Boolean) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val capabilities = ShadowNetworkCapabilities.newInstance()
        if (online) shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, capabilities)
        assertEquals(online, CacheUtil.isConnected())
    }

    companion object {
        private const val SERVER = "srv-extras-form"
        private const val ARTIST = "r1"
        private const val ARTIST_NAME = "Artist"
        private const val ALBUM = "al1"

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}, {1}")
        fun cases(): List<Array<Any>> = Extra.values().flatMap { extra ->
            Form.values()
                .filter { it != Form.LIST_NULL || extra.list != null }
                // What the items of a list hold is judged for the top songs alone.
                .filter { extra == Extra.TOP_SONGS || it !in listOf(Form.ITEMS_WITHOUT_ID, Form.SOME_ITEMS_WITHOUT_ID, Form.EMPTY_LIST) }
                .map { arrayOf<Any>(extra, it) }
        }
    }
}
