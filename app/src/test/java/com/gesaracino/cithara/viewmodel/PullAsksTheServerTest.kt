package com.gesaracino.cithara.viewmodel

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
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
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.album.AlbumListState
import com.gesaracino.cithara.library.catalogue.CatalogueState
import com.gesaracino.cithara.library.podcast.PodcastRefresher
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.remote.RemoteResult
import com.gesaracino.cithara.library.remote.SubsonicLibraryApi
import com.gesaracino.cithara.library.server.ActiveServer
import com.gesaracino.cithara.library.server.ServerIdObserver
import com.gesaracino.cithara.library.shares.PendingShareEdit
import com.gesaracino.cithara.library.sync.RefreshOrigin
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.model.HomeSector
import com.gesaracino.cithara.repository.AlbumRepository
import com.gesaracino.cithara.repository.ArtistRepository
import com.gesaracino.cithara.repository.DirectoryRepository
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.repository.SavedSongsSource
import com.gesaracino.cithara.repository.SharingRepository
import com.gesaracino.cithara.repository.SongRepository
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.Constants
import com.gesaracino.cithara.util.Preferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import retrofit2.Call
import java.io.File
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Consumer

/**
 * A pull (and a library pass) is answered by the server, also while the HTTP cache holds a copy that is still valid:
 * it sends its request, shows what the server answers now, and that answer replaces the copy, so that it is what the
 * app shows offline. A stored copy (the phone has no network) is a failure of the pull. A plain read stays as it was:
 * a valid copy answers it, as the server asked.
 *
 * The server marks every answer valid for an hour. Each test fills the cache, changes the server, and pulls through
 * the production caller of the read.
 */
@OptIn(ExperimentalOkHttpApi::class)
@RunWith(AndroidJUnit4::class)
class PullAsksTheServerTest {
    private val mock = MockWebServer()

    /**
     * Its own for each test: what a test saves (the Discovery pick, the catalogue's freshness) stays in the process's
     * database, and a test of the same server would be answered by it, or find its pass not due.
     */
    private val serverId = "pull-asks-server-${servers.incrementAndGet()}"

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock, serverId = serverId)

    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private val application: Application = ApplicationProvider.getApplicationContext()
    private val offlineMode = OfflineModeState()

    /** What the server holds: every answer carries it. */
    @Volatile private var version = "a"
    private val requests = CopyOnWriteArrayList<Request>()

    /** When set, the answers carry this validator, are stale at once, and a matching question gets a 304. */
    @Volatile private var validator: String? = null

    private class Request(val operation: String, val query: Map<String, String?>, val cacheControl: String?, val ifNoneMatch: String?)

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
    private lateinit var network: NetworkCapabilities

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val operation = url.pathSegments.last()
                val query = url.queryParameterNames.associateWith { url.queryParameter(it) }
                requests += Request(operation, query, request.headers["Cache-Control"], request.headers["If-None-Match"])
                val tag = validator
                if (tag != null && request.headers["If-None-Match"] == tag) return MockResponse.Builder().code(304).build()
                val answer = MockResponse.Builder().addHeader("Content-Type", "application/json")
                    .addHeader("Cache-Control", if (tag == null) "public, max-age=3600" else "max-age=0")
                    .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"${members(operation, query)}}}""")
                if (tag != null) answer.addHeader("ETag", tag)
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
        network = connectivity().getNetworkCapabilities(connectivity().activeNetwork)!!
        // The podcast reads take their client from the saved server entry.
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

    private fun members(operation: String, query: Map<String, String?>): String {
        val v = version
        val year = if (v == "a") 1981 else 2001
        return when (operation) {
            // The catalogue sync that Flashback starts must leave the catalogue empty: its pages of the alphabetical
            // list have no albums. The pass under test asks a page of another size.
            "getAlbumList2" -> if (query["type"] == "alphabeticalByName" && query["size"] != PAGE.toString()) {
                ""","albumList2":{}"""
            } else ""","albumList2":{"album":[{"id":"al-$v","name":"$v","year":$year}]}"""
            "getAlbum" -> ""","album":{"id":"al1","name":"$v","songCount":1,"song":[{"id":"s-$v"}]}"""
            "getArtists" -> ""","artists":{"index":[{"name":"A","artist":[{"id":"ar-$v","name":"$v"}]}]}"""
            "getArtist" -> ""","artist":{"id":"ar1","name":"$v","albumCount":1,"album":[{"id":"al-$v"}]}"""
            "getStarred2" -> ""","starred2":{"song":[{"id":"s-$v"}]}"""
            "getArtistInfo2" -> ""","artistInfo2":{"biography":"$v"}"""
            "getAlbumInfo2" -> ""","albumInfo":{"notes":"$v"}"""
            "getTopSongs" -> ""","topSongs":{"song":[{"id":"s-$v"}]}"""
            "getRandomSongs" -> ""","randomSongs":{"song":[{"id":"s-$v","year":1995}]}"""
            "getSongsByGenre" -> ""","songsByGenre":{"song":[{"id":"${query["genre"]}-$v"}]}"""
            "getMusicFolders" -> ""","musicFolders":{"musicFolder":[{"id":"1","name":"$v"}]}"""
            "getIndexes" -> ""","indexes":{"index":[{"name":"A","artist":[{"id":"ar-$v","name":"$v"}]}]}"""
            "getMusicDirectory" -> ""","directory":{"id":"d1","name":"$v"}"""
            "getPodcasts" -> ""","podcasts":{"channel":[{"id":"ch1","title":"$v","status":"completed","episode":[{"id":"e-$v"}]}]}"""
            "getNewestPodcasts" -> ""","newestPodcasts":{"episode":[{"id":"e-$v","status":"completed"}]}"""
            "getShares" -> ""","shares":{"share":[{"id":"sh-$v","url":"http://share.example/$v"}]}"""
            else -> ""
        }
    }

    private fun connectivity() = App.getContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    /** The device has no network: the offline rule answers a plain or a no-cache GET from the cache only. */
    private fun deviceHasNetwork(has: Boolean) {
        shadowOf(connectivity()).setNetworkCapabilities(connectivity().activeNetwork, if (has) network else null)
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.nanoTime() < deadline) { "Timed out: $what ${requests.map { it.operation }}" }
            Thread.sleep(10)
        }
    }

    /** What a pull ended with: whether it failed, and what it delivered or what the screen shows after it. */
    private data class Pulled(val failed: Boolean, val shown: String?)

    /**
     * The sequence every read goes through. [plain] is the read of an opening and returns what it shows; [pull] the
     * pull; [asked] picks the pull's requests; [keptOnFailure] is what the pull leaves on screen when it fails (null
     * for a read that delivers nothing then).
     */
    private fun assertPullAsksTheServer(
        plain: () -> String?,
        pull: () -> Pulled,
        asked: (Request) -> Boolean,
        a: String,
        b: String,
        keptOnFailure: String? = null,
        requestsPerPull: Int = 1,
    ) {
        fun sent() = requests.count(asked)
        assertEquals("the opening", a, plain())
        val before = sent()
        assertEquals("control: the opening is answered by the valid copy", a, plain())
        assertEquals("control: without a request", before, sent())

        version = "b"
        deviceHasNetwork(false)
        val without = pull()
        assertEquals("without a network the stored copy is no answer", Pulled(true, keptOnFailure), without)
        assertEquals("and nothing is sent", before, sent())

        deviceHasNetwork(true)
        val pulled = pull()
        assertEquals("the pull shows what the server holds now", Pulled(false, b), pulled)
        assertEquals("one request per operation", before + requestsPerPull, sent())
        assertEquals("the pull's requests do not forbid storing", List(requestsPerPull) { "no-cache" },
            requests.filter(asked).takeLast(requestsPerPull).map { it.cacheControl })

        deviceHasNetwork(false)
        assertEquals("offline, the pull's answer is what is left", b, plain())
        assertEquals(before + requestsPerPull, sent())
    }

    private fun operation(name: String): (Request) -> Boolean = { it.operation == name }

    // ---- the library's own passes (their copy is saved in the database)

    private fun client(): Subsonic = App.getSubsonicClientInstance(false)

    private fun remote() = LibraryRemoteDataSource(SubsonicLibraryApi(client()))

    private fun answerOf(call: Call<ApiResponse>) = call.execute().body()?.subsonicResponse

    private fun <T> passed(result: RemoteResult<T>, shown: (T) -> String?): Pulled = when (result) {
        is RemoteResult.Success -> Pulled(false, shown(result.value))
        is RemoteResult.Failure -> {
            assertEquals(RemoteError.NotNetworkFresh, result.error)
            Pulled(true, null)
        }
    }

    @Test
    fun theAlbumCataloguePassAsksTheServer() = assertPullAsksTheServer(
        plain = { answerOf(client().albumSongListClient.getAlbumList2("alphabeticalByName", PAGE, 0, null, null, null))?.albumList2?.albums?.single()?.name },
        pull = { runBlocking { passed(remote().getAlbumListPage("alphabeticalByName", PAGE, 0, null)) { it.single().name } } },
        asked = operation("getAlbumList2"), a = "a", b = "b",
    )

    @Test
    fun theNewReleasesPassAsksTheServer() = assertPullAsksTheServer(
        plain = { answerOf(client().albumSongListClient.getAlbumList2("byYear", 500, 0, 2026, 2026, null))?.albumList2?.albums?.single()?.name },
        pull = { runBlocking { passed(remote().getAlbumListByYear(2026, 2026, 500, null)) { it.single().name } } },
        asked = operation("getAlbumList2"), a = "a", b = "b",
    )

    @Test
    fun theAlbumPassAsksTheServer() = assertPullAsksTheServer(
        plain = { answerOf(client().browsingClient.getAlbum("al1"))?.album?.name },
        pull = { runBlocking { passed(remote().getAlbum("al1")) { it.name } } },
        asked = operation("getAlbum"), a = "a", b = "b",
    )

    @Test
    fun theArtistIndexPassAsksTheServer() = assertPullAsksTheServer(
        plain = { answerOf(client().browsingClient.getArtists())?.artists?.indices?.single()?.artists?.single()?.name },
        pull = { runBlocking { passed(remote().getArtistIndex(null)) { it.artists.single().name } } },
        asked = operation("getArtists"), a = "a", b = "b",
    )

    @Test
    fun theArtistPassAsksTheServer() = assertPullAsksTheServer(
        plain = { answerOf(client().browsingClient.getArtist("ar1"))?.artist?.name },
        pull = { runBlocking { passed(remote().getArtist("ar1")) { it.name } } },
        asked = operation("getArtist"), a = "a", b = "b",
    )

    @Test
    fun theStarredPassAsksTheServer() = assertPullAsksTheServer(
        plain = { answerOf(client().albumSongListClient.getStarred2())?.starred2?.songs?.single()?.id },
        pull = { runBlocking { passed(remote().getStarred2()) { it.songs!!.single().id } } },
        asked = operation("getStarred2"), a = "s-a", b = "s-b",
    )

    // ---- the lists that are shown and not saved by the app

    /** One call of a reporting overload: waits for its outcome. */
    private fun <T> reported(start: (Consumer<Boolean>) -> LiveData<T>, shown: (T) -> String?): Pulled {
        var outcome: Boolean? = null
        val live = start(Consumer { outcome = it })
        await("the outcome") { outcome != null }
        return Pulled(outcome!!, live.value?.let(shown))
    }

    /** One call of a plain overload: waits for a value [shown] can read. */
    private fun <T> delivered(live: LiveData<T>, shown: (T) -> String?): String? {
        var value: String? = null
        await("the value") { live.value?.let { value = shown(it) }; value != null }
        return value
    }

    @Test
    fun theArtistInfoReadForTheScreenAsksTheServer() = assertPullAsksTheServer(
        plain = { delivered(ArtistRepository().getArtistFullInfo("ar1")) { it.biography } },
        pull = { reported({ ArtistRepository().getArtistFullInfo("ar1", it) }) { it?.biography } },
        asked = operation("getArtistInfo2"), a = "a", b = "b",
    )

    @Test
    fun theAlbumInfoReadForTheScreenAsksTheServer() = assertPullAsksTheServer(
        plain = { delivered(AlbumRepository().getAlbumInfo("al1")) { it.notes } },
        pull = { reported({ AlbumRepository().getAlbumInfo("al1", it) }) { it?.notes } },
        asked = operation("getAlbumInfo2"), a = "a", b = "b",
    )

    @Test
    fun theTopSongsReadByNameAsksTheServer() = assertPullAsksTheServer(
        plain = { delivered(ArtistRepository().getTopSongs("Lumen", 5)) { it.firstOrNull()?.id } },
        pull = { reported({ ArtistRepository().getTopSongs(null, "Lumen", 5, it) }) { it.firstOrNull()?.id } },
        asked = { it.operation == "getTopSongs" && it.query["artist"] == "Lumen" }, a = "s-a", b = "s-b",
    )

    @Test
    fun theTopSongsReadByArtistIdAsksTheServer() {
        ServerProfileStore().put(serverId, ServerProfile(openSubsonic = true, extensions = mapOf("topSongsByArtistId" to listOf(1))))
        assertPullAsksTheServer(
            plain = { delivered(ArtistRepository().getTopSongs("ar1", "Lumen", 5)) { it.firstOrNull()?.id } },
            pull = { reported({ ArtistRepository().getTopSongs("ar1", "Lumen", 5, it) }) { it.firstOrNull()?.id } },
            asked = { it.operation == "getTopSongs" && it.query["id"] == "ar1" }, a = "s-a", b = "s-b",
        )
    }

    @Test
    fun thePullOfTheMusicFoldersAsksTheServer() = assertPullAsksTheServer(
        plain = { delivered(DirectoryRepository().getMusicFolders(false) { }) { it.single().name } },
        pull = { reported({ DirectoryRepository().getMusicFolders(true, it) }) { it.single().name } },
        asked = operation("getMusicFolders"), a = "a", b = "b",
    )

    // No screen pulls these two yet: the reads exist for the pull of the folder pages.
    @Test
    fun theFolderIndexForARefreshAsksTheServer() = assertPullAsksTheServer(
        plain = { answerOf(client().browsingClient.getIndexes(null, null))?.indexes?.indices?.single()?.artists?.single()?.name },
        pull = { pulledByClient(client().browsingClient.getIndexesForRefresh(null, null)) { it.indexes?.indices?.single()?.artists?.single()?.name } },
        asked = operation("getIndexes"), a = "a", b = "b",
    )

    @Test
    fun theFolderForARefreshAsksTheServer() = assertPullAsksTheServer(
        plain = { answerOf(client().browsingClient.getMusicDirectory("d1"))?.directory?.name },
        pull = { pulledByClient(client().browsingClient.getMusicDirectoryForRefresh("d1")) { it.directory?.name } },
        asked = operation("getMusicDirectory"), a = "a", b = "b",
    )

    private fun pulledByClient(call: Call<ApiResponse>, shown: (com.gesaracino.cithara.subsonic.models.SubsonicResponse) -> String?): Pulled {
        val response = call.execute()
        if (response.raw().networkResponse == null) return Pulled(true, null)
        return Pulled(false, shown(response.body()!!.subsonicResponse))
    }

    // ---- podcasts: the refresh of the Podcast screens

    private val podcasts = com.gesaracino.cithara.repository.PodcastRepository()

    @Test
    fun theRefreshOfTheChannelsAsksTheServer() = assertPullAsksTheServer(
        plain = { delivered(podcasts.getPodcastChannels(false, null) { }) { it.single().title } },
        pull = { reported({ PodcastRefresher().refreshChannels(onOutcome = it) }) { it.single().title } },
        asked = operation("getPodcasts"), a = "a", b = "b",
    )

    @Test
    fun theRefreshOfAChannelPageAsksTheServer() = assertPullAsksTheServer(
        plain = { delivered(podcasts.getPodcastChannels(true, "ch1") { }) { it.single().episodes?.single()?.id } },
        pull = { reported({ PodcastRefresher().refreshChannels(true, "ch1", it) }) { it.single().episodes?.single()?.id } },
        asked = operation("getPodcasts"), a = "e-a", b = "e-b",
    )

    @Test
    fun theRefreshOfTheNewestEpisodesAsksTheServer() = assertPullAsksTheServer(
        plain = { delivered(podcasts.getNewestPodcastEpisodes(20) { }) { it.single().id } },
        pull = { reported({ PodcastRefresher().refreshNewest(it) }) { it.single().id } },
        asked = operation("getNewestPodcasts"), a = "e-a", b = "e-b",
    )

    // ---- Home

    private fun home(section: String): HomeViewModel {
        // Continue listening is named: a saved layout without it gets it switched on.
        Preferences.setHomeSectorList(listOf(HomeSector(section, section, true, 1),
            HomeSector(Constants.HOME_SECTOR_CONTINUE_LISTENING, "off", false, 2)))
        val playlists = org.mockito.Mockito.mock(PlaylistRepository::class.java)
        val snapshot = MutableLiveData(CatalogueState<Playlist>(serverId, emptyList(), false, false, false, null, null))
        return HomeViewModel(application, playlists, snapshot, { }, { _, _, _ -> }, pullEnvironment())
    }

    private fun pullHome(model: HomeViewModel): Boolean {
        var result: PullResult? = null
        model.refreshAll(owner) { result = it }
        await("the pull of Home ends") { result != null }
        assertNotEquals("no other ending is expected here", PullResult.NO_LIST, result)
        return result != PullResult.DONE
    }

    @Test
    fun thePullOfFlashbackAsksTheServer() {
        // The pass an empty catalogue starts has run already, so the section does not start it beside its questions.
        var pass: SyncOutcome? = null
        LibraryGraph.albumRepository.refreshCatalogueAsync(false, RefreshOrigin.AUTOMATIC) { pass = it }
        await("the catalogue pass") { pass != null }
        assertEquals(SyncOutcome.Success, pass)
        val model = home(Constants.HOME_SECTOR_FLASHBACK)
        fun decade() = AlbumRepository().getDecades().let { live ->
            var first: String? = null
            live.observe(owner) { first = it.firstOrNull()?.toString() }
            await("the decades") { first != null }
            first
        }
        // The section's own opening load, once the copy is there: it is answered by it.
        assertEquals("1980", decade())
        val years = model.getYearList(owner).also { it.observe(owner) { } }
        await("the section's decades") { years.value != null }
        assertPullAsksTheServer(
            plain = ::decade,
            pull = { Pulled(pullHome(model), years.value?.singleOrNull()?.toString()) },
            asked = { it.operation == "getAlbumList2" && it.query["size"] == "1" && it.query["type"] == "byYear" },
            a = "1980", b = "2000", keptOnFailure = "1980", requestsPerPull = 2,
        )
    }

    @Test
    fun thePullOfSharesOnHomeAsksTheServer() {
        val model = home(Constants.HOME_SECTOR_SHARED)
        val shares = model.getShares(owner).also { it.observe(owner) { } }
        // Home's own read asks for the same list: while its answer is being stored, another one of the same address is
        // not stored, and the control would ask the server again. It is waited for first.
        await("Home's own read") { shares.value?.singleOrNull()?.id == "sh-a" }
        assertPullAsksTheServer(
            plain = { delivered(SharingRepository().getShares { }) { it.single().id } },
            pull = { Pulled(pullHome(model), shares.value?.singleOrNull()?.id) },
            asked = operation("getShares"), a = "sh-a", b = "sh-b", keptOnFailure = "sh-a",
        )
    }

    /** The pull also settles a confirmed share edit: it hands the edit and the server's list to be matched. */
    @Test
    fun thePullOfHomeSettlesAConfirmedShareEdit() {
        val model = home(Constants.HOME_SECTOR_SHARED)
        val settled = CopyOnWriteArrayList<Pair<List<String>, List<String?>>>()
        model.confirmShares = java.util.function.BiConsumer { edits, shares -> settled += edits.map { it.id } to shares.map { it.id } }
        model.getShares(owner).observe(owner) { }
        await("the opening") { model.getShares(owner).value != null }

        model.setConfirmedShareEdits(listOf(PendingShareEdit("sh-a", "new", null, "confirmed")))
        version = "b"
        assertFalse(pullHome(model))

        assertEquals(listOf(listOf("sh-a") to listOf<String?>("sh-b")), settled.toList())
    }

    /** Discovery saves what it is answered, so its opening asks the server too, not only its pull. */
    @Test
    fun theNewPickOfDiscoveryIsAlwaysTheServers() {
        fun plain() = delivered(SongRepository().getRandomSample(10, null, null) { }) { it.firstOrNull()?.id }
        val picks: (Request) -> Boolean = operation("getRandomSongs")
        assertEquals("s-a", plain())
        assertEquals(1, requests.count(picks))
        version = "b"

        val opened = home(Constants.HOME_SECTOR_DISCOVERY)
        val pick = opened.getDiscoverSongSample(owner).also { it.observe(owner) { } }
        await("the first pick") { pick.value != null }
        assertEquals("nothing is saved: the server is asked, not the valid copy", listOf("s-b"), pick.value!!.map { it.id })
        assertEquals(2, requests.count(picks))

        version = "a"
        deviceHasNetwork(false)
        assertTrue("without a network the stored copy is no new pick", pullHome(opened))
        assertEquals(listOf("s-b"), pick.value!!.map { it.id })
        assertEquals(2, requests.count(picks))

        deviceHasNetwork(true)
        assertEquals(false, pullHome(opened))
        assertEquals(listOf("s-a"), pick.value!!.map { it.id })
        assertEquals(3, requests.count(picks))
        deviceHasNetwork(false)
        assertEquals("s-a", plain())
        assertEquals(3, requests.count(picks))
    }

    // ---- the full-list pages

    @Test
    fun thePullOfAnAlbumListPageAsksTheServer() {
        val albums = object : AlbumRepository() {
            override fun getSavedAlbumList(type: String?): LiveData<AlbumListState> = MutableLiveData()
        }
        val model = AlbumListPageViewModel(application, albums, { error("no artist here") }, MutableLiveData(false), 0L, pullEnvironment())
        model.title = Constants.ALBUM_RECENTLY_PLAYED
        var emissions = 0
        model.albumList.observe(owner) { if (it != null) emissions++ }
        fun shown() = model.albumList.value?.singleOrNull()?.name
        assertPullAsksTheServer(
            plain = {
                val before = emissions
                model.openList()
                await("the list") { emissions > before }
                shown()
            },
            pull = {
                var result: PullResult? = null
                model.pull.pullAndReport { result = it }
                await("the pull ends") { result != null }
                Pulled(result != PullResult.DONE, shown())
            },
            asked = operation("getAlbumList2"), a = "a", b = "b", keptOnFailure = "a",
        )
    }

    private object NothingSaved : SavedSongsSource {
        override fun forGenres(names: List<String>, callback: Consumer<List<Child>>) = callback.accept(emptyList())
        override fun forYears(from: Int, to: Int, callback: Consumer<List<Child>>) = callback.accept(emptyList())
        override fun topSongsOf(artistId: String, callback: Consumer<List<Child>>) = callback.accept(emptyList())
    }

    private fun assertPullOfASongListPageAsksTheServer(
        fields: SongListPageViewModel.() -> Unit,
        asked: (Request) -> Boolean,
        a: String,
        b: String,
        requestsPerPull: Int = 1,
    ) {
        val model = SongListPageViewModel(application, SongRepository(), ArtistRepository(), MutableLiveData(false), 0L, NothingSaved,
            pullEnvironment())
        model.fields()
        var emissions = 0
        model.songList.observe(owner) { if (it != null) emissions++ }
        fun shown() = model.songList.value?.map { it.id }?.sorted()?.joinToString(",")
        assertPullAsksTheServer(
            plain = {
                val before = emissions
                model.openList()
                await("the list") { emissions > before }
                shown()
            },
            pull = {
                var result: PullResult? = null
                model.pull.pullAndReport { result = it }
                await("the pull ends") { result != null }
                Pulled(result != PullResult.DONE, shown())
            },
            asked = asked, a = a, b = b, keptOnFailure = a, requestsPerPull = requestsPerPull,
        )
    }

    @Test
    fun thePullOfADecadesSongsAsksTheServer() = assertPullOfASongListPageAsksTheServer(
        { title = Constants.MEDIA_BY_YEAR; year = 1990 }, operation("getRandomSongs"), "s-a", "s-b",
    )

    @Test
    fun thePullOfAGenresSongsAsksTheServer() = assertPullOfASongListPageAsksTheServer(
        { title = Constants.MEDIA_BY_GENRE; genre = Genre("Rock") },
        { it.operation == "getRandomSongs" && it.query["genre"] == "Rock" }, "s-a", "s-b",
    )

    @Test
    fun thePullOfAGenresSongsOnAServerThatNeedsSongsByGenreAsksTheServer() {
        ServerProfileStore().put(serverId, ServerProfile(type = "lms"))
        assertPullOfASongListPageAsksTheServer(
            { title = Constants.MEDIA_BY_GENRE; genre = Genre("Rock") }, operation("getSongsByGenre"), "Rock-a", "Rock-b",
        )
    }

    @Test
    fun thePullOfTheSongsOfSeveralGenresAsksTheServer() {
        oneRequestAtATime(client().albumSongListClient.getSongsByGenre("Rock", 1, 0))
        assertPullOfASongListPageAsksTheServer(
            { title = Constants.MEDIA_BY_GENRES; filters = arrayListOf("Rock", "Jazz") },
            operation("getSongsByGenre"), "Jazz-a,Rock-a", "Jazz-b,Rock-b", requestsPerPull = 2,
        )
    }

    /**
     * A phone delivers every answer on the main thread; a unit test delivers it on the request's own thread. The read
     * of several genres counts its answers without a lock, so the requests of [call]'s client run one after the other.
     */
    private fun oneRequestAtATime(call: Call<ApiResponse>) {
        val field = call.javaClass.getDeclaredField("callFactory").apply { isAccessible = true }
        (field.get(call) as OkHttpClient).dispatcher.maxRequestsPerHost = 1
    }

    // ---- the reload after a share was created

    /** The two places that create a share are screens built by Android: what they call is read from the source. */
    @Test
    fun theReloadAfterASharedItemWasCreatedIsTheReadAfterAChange() {
        val ui = File("src/main/java/com/gesaracino/cithara/ui")
        val menu = File(ui, "itemmenu/ItemActions.java").readText()
        assertTrue(menu.contains("homeViewModel.refreshSharesAfterWrite(activity)"))
        assertFalse(menu.contains("homeViewModel.refreshShares("))
        val songSheet = File(ui, "fragment/bottomsheetdialog/SongBottomSheetDialog.java").readText()
            .substringAfter("private void refreshShares() {").substringBefore("}")
        assertEquals("homeViewModel.refreshSharesAfterWrite(requireActivity());", songSheet.trim())
    }

    // ---- the plain read of a stale copy

    @Test
    fun aPlainReadOfAStaleCopyWithAValidatorAsksWhetherItChangedAndShowsIt() {
        validator = "\"v1\""
        fun plain() = delivered(AlbumRepository().getAlbums("newest", 500, null, null) { }) { it.single().name }
        assertEquals("a", plain())
        version = "b" // The validator stays: the server says nothing changed.
        assertEquals("the copy the server confirmed", "a", plain())
        assertEquals(listOf(null, "\"v1\""), requests.map { it.ifNoneMatch })
        assertNull(requests.last().cacheControl)
    }

    private companion object {
        val servers = AtomicInteger()
        const val PAGE = 499
    }
}
