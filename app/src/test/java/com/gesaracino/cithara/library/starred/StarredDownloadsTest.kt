package com.gesaracino.cithara.library.starred

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.dao.FavoriteDao
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import com.gesaracino.cithara.library.album.AlbumCatalogueSynchronizer
import com.gesaracino.cithara.library.album.AlbumLibraryRepository
import com.gesaracino.cithara.library.album.AlbumListSynchronizer
import com.gesaracino.cithara.library.album.toEntity
import com.gesaracino.cithara.library.album.toSongEntity
import com.gesaracino.cithara.library.artist.ArtistIndexSynchronizer
import com.gesaracino.cithara.library.artist.ArtistLibraryRepository
import com.gesaracino.cithara.library.artist.toEntity
import com.gesaracino.cithara.library.favorites.FavoriteMutationVersion
import com.gesaracino.cithara.library.fakes.FakeLibraryAlbumDao
import com.gesaracino.cithara.library.fakes.FakeLibraryArtistDao
import com.gesaracino.cithara.library.fakes.FakeLibrarySongDao
import com.gesaracino.cithara.library.fakes.FakeLibrarySyncStateDao
import com.gesaracino.cithara.library.fakes.FakeRemoteProvider
import com.gesaracino.cithara.library.fakes.FakeServerDao
import com.gesaracino.cithara.library.fakes.PassThroughTransactionRunner
import com.gesaracino.cithara.library.fakes.ScriptedLibraryApi
import com.gesaracino.cithara.library.fakes.starredCall
import com.gesaracino.cithara.library.fakes.subsonicFailureCall
import com.gesaracino.cithara.library.remote.FakeCall
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.okApiResponse
import com.gesaracino.cithara.library.remote.successCall
import com.gesaracino.cithara.library.starred.StarredDownloads.Mode
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.AlbumWithSongsID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.ArtistWithAlbumsID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.testutil.MainDispatcherRule
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.Request
import okio.Timeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import retrofit2.Call
import retrofit2.Callback
import retrofit2.Response
import java.io.IOException
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * [StarredDownloads] over the real [StarredRepository], [AlbumLibraryRepository] and
 * [ArtistLibraryRepository], fake DAOs and a scripted API, on virtual time. "No duplicate
 * requests" is measured at the API level (`api.starredCalls`, `api.albumIds`, `api.artistIds`).
 * The network-only fallbacks are injected and counted.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class StarredDownloadsTest {
    @get:Rule(order = 0) val instantTaskRule = InstantTaskExecutorRule()
    @get:Rule(order = 1) val mainRule = MainDispatcherRule()

    private val base = 10_000_000_000L
    private val hour = TimeUnit.HOURS.toMillis(1)
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    private class EmptyFavoriteDao : FavoriteDao {
        override fun markRefused(serverId: String, timestamp: Long, code: String): Int = 0
        override fun clearRefusal(serverId: String, timestamp: Long): Int = 0
        override fun maxTimestamp(): Long = getAll().maxOfOrNull { it.timestamp } ?: 0L
        override fun getAll(): List<Favorite> = emptyList()
        override fun getForServer(serverId: String): List<Favorite> = emptyList()
        override fun insert(favorite: Favorite) = Unit
        override fun delete(favorite: Favorite) = Unit
        override fun deleteAll() = Unit
    }

    /** A call that answers only when [release] is called, so a test can hold requests in flight. */
    private class GatedCall(private val answer: FakeCall) : Call<ApiResponse> {
        private var callback: Callback<ApiResponse>? = null

        override fun enqueue(callback: Callback<ApiResponse>) {
            this.callback = callback
        }

        fun release() {
            val held = callback ?: return
            callback = null
            answer.enqueue(held)
        }

        override fun execute(): Response<ApiResponse> = throw UnsupportedOperationException()
        override fun isExecuted(): Boolean = callback != null
        override fun cancel() = Unit
        override fun isCanceled(): Boolean = false
        override fun clone(): Call<ApiResponse> = GatedCall(answer)
        override fun request(): Request = Request.Builder().url("http://localhost/rest/test").build()
        override fun timeout(): Timeout = Timeout.NONE
    }

    private inner class Harness(
        val testScope: TestScope,
        serverIds: Set<String> = setOf("A"),
        activeId: String? = "A",
        starredOffline: Boolean = true,
        albumsOffline: Boolean = true,
        artistsOffline: Boolean = true,
        remoteKnown: Set<String> = serverIds,
        parallelism: Int = StarredDownloads.MAX_PARALLELISM,
    ) {
        val dispatcher: CoroutineDispatcher = StandardTestDispatcher(testScope.testScheduler)
        val dispatchers = object : DispatcherProvider {
            override val main = dispatcher
            override val default = dispatcher
            override val io = dispatcher
        }

        /** The server-bound API behind the syncs (cached mode). */
        val api = ScriptedLibraryApi()

        /** The session API (network-only mode of the starred repository). */
        val sessionApi = ScriptedLibraryApi()
        val albumDao = FakeLibraryAlbumDao()
        val artistDao = FakeLibraryArtistDao(albumDao = albumDao)
        val songDao = FakeLibrarySongDao()
        val serverDao = FakeServerDao(*serverIds.toTypedArray())
        val stateDao = FakeLibrarySyncStateDao()
        val tx = PassThroughTransactionRunner()
        val provider = FakeRemoteProvider(api, remoteKnown)
        val clock: () -> Long = { base + testScope.testScheduler.currentTime }
        val store = SyncStateStore(stateDao, clock)
        val active = MutableStateFlow(activeId)
        val appScope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes += it }
        val coordinator = SyncCoordinator(appScope)

        val starredSynchronizer = StarredSynchronizer(
            albumDao = albumDao,
            artistDao = artistDao,
            songDao = songDao,
            favoriteDao = EmptyFavoriteDao(),
            serverDao = serverDao,
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = coordinator,
            remoteFactory = provider,
            tx = tx,
            dispatchers = dispatchers,
            clock = clock,
        )
        val starredRepo = StarredRepository(
            albumDao = albumDao,
            artistDao = artistDao,
            songDao = songDao,
            serverDao = serverDao,
            stateStore = store,
            coordinator = coordinator,
            synchronizer = starredSynchronizer,
            activeServerId = active,
            sessionRemote = { LibraryRemoteDataSource(sessionApi) },
            offlineEnabled = starredOffline,
            scope = appScope,
            dispatchers = dispatchers,
        )
        val albumRepo = AlbumLibraryRepository(
            albumDao = albumDao,
            songDao = songDao,
            serverDao = serverDao,
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = coordinator,
            synchronizer = AlbumCatalogueSynchronizer(
                albumDao = albumDao,
                serverDao = serverDao,
                stateStore = store,
                policy = SyncPolicy(),
                coordinator = coordinator,
                remoteFactory = provider,
                tx = tx,
                folderIdFor = { null },
                dispatchers = dispatchers,
                clock = clock,
            ),
            listSynchronizer = AlbumListSynchronizer(
                albumDao = albumDao,
                serverDao = serverDao,
                stateStore = store,
                policy = SyncPolicy(),
                coordinator = coordinator,
                remoteFactory = provider,
                tx = tx,
                folderIdFor = { null },
                dispatchers = dispatchers,
                clock = clock,
            ),
            remoteFactory = provider,
            tx = tx,
            activeServerId = active,
            folderIdFor = { null },
            sessionRemote = { LibraryRemoteDataSource(sessionApi) },
            currentServerId = { active.value },
            offlineEnabled = albumsOffline,
            scope = appScope,
            dispatchers = dispatchers,
            clock = clock,
        )
        val artistRepo = ArtistLibraryRepository(
            artistDao = artistDao,
            albumDao = albumDao,
            songDao = songDao,
            serverDao = serverDao,
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = coordinator,
            indexSynchronizer = ArtistIndexSynchronizer(
                artistDao = artistDao,
                serverDao = serverDao,
                stateStore = store,
                policy = SyncPolicy(),
                coordinator = coordinator,
                remoteFactory = provider,
                tx = tx,
                changes = ServerChangeCounter(),
                folderIdFor = { null },
                dispatchers = dispatchers,
                clock = clock,
            ),
            remoteFactory = provider,
            tx = tx,
            activeServerId = active,
            folderIdFor = { null },
            sessionRemote = { LibraryRemoteDataSource(sessionApi) },
            offlineEnabled = artistsOffline,
            scope = appScope,
            dispatchers = dispatchers,
            clock = clock,
        )

        /** What the injected network-only fallbacks were asked, and what they answer. */
        val legacyAlbumCalls = mutableListOf<String>()
        val legacyArtistCalls = mutableListOf<String>()
        var legacyAlbumAnswer: (String) -> List<Child>? = { id -> listOf(Child(id = "$id-legacy")) }
        var legacyArtistAnswer: (String) -> List<Child>? = { id -> listOf(Child(id = "$id-legacy")) }

        val downloads = StarredDownloads(
            starred = starredRepo,
            albums = albumRepo,
            artists = artistRepo,
            legacyAlbumTracks = { id, onResult ->
                legacyAlbumCalls += id
                onResult(legacyAlbumAnswer(id))
            },
            legacyArtistSongs = { id, onResult ->
                legacyArtistCalls += id
                onResult(legacyArtistAnswer(id))
            },
            activeServerId = active,
            scope = appScope,
            dispatchers = dispatchers,
            parallelism = parallelism,
        )

        /** Total requests of the server-bound API. */
        val requests: Int get() = api.totalCalls

        fun serveStarredAlbums(vararg ids: String) {
            api.starredHandler = { starredCall(albums = ids.map { AlbumID3(id = it, name = "Album $it", starred = Date(1L)) }) }
            api.albumHandler = { id -> trackCall(id, listOf("$id-t1", "$id-t2")) }
        }

        suspend fun seedStarredState(lastSuccessAgo: Long, server: String = "A") = seedState(
            server, SyncResource.STARRED, "all", lastSuccessAgo = lastSuccessAgo,
        )

        suspend fun seedState(
            server: String,
            resource: SyncResource,
            scope: String,
            lastSuccessAgo: Long? = null,
            lastAttemptAgo: Long? = lastSuccessAgo,
            error: String? = null,
        ) {
            val now = clock()
            stateDao.upsert(
                LibrarySyncStateEntity(
                    serverId = server,
                    resource = resource.name,
                    scope = scope,
                    lastAttemptAt = lastAttemptAgo?.let { now - it },
                    lastSuccessAt = lastSuccessAgo?.let { now - it },
                    lastFullPassAt = lastSuccessAgo?.let { now - it },
                    lastError = error,
                    generation = 1L,
                    changeToken = null,
                ),
            )
        }

        suspend fun seedStarredAlbums(vararg ids: String, server: String = "A") {
            albumDao.upsertAlbums(ids.mapIndexed { i, id ->
                AlbumID3(id = id, name = "Album $id", starred = Date(10_000L - i)).toEntity(server, 1L)
            })
        }

        /** Tracks of [albumId] in Room; with [detailSuccess] the album's own fetch is recorded too (D-3). */
        suspend fun seedTracks(albumId: String, vararg trackIds: String, detailSuccess: Boolean, server: String = "A") {
            songDao.upsertSongs(trackIds.mapIndexed { i, t ->
                Child(id = t, title = "Track $t", track = i + 1).toSongEntity(server, albumId, 1L)
            })
            // An old success: stale (24 h TTL), so a refresh is attempted.
            if (detailSuccess) seedState(server, SyncResource.ALBUM_DETAIL, albumId, lastSuccessAgo = 30 * hour)
        }
    }

    private fun ids(songs: List<Child>?): List<String>? = songs?.map { it.id }

    private fun song(id: String, track: Int, artistId: String?, artist: String?) =
        Child(id = id, title = "Title $id", track = track, artistId = artistId, artist = artist)

    /** A `getAlbum` answer. A real server sends the star of a starred album with it, so it is kept here. */
    private fun albumCall(id: String, vararg songs: Child) = successCall(
        okApiResponse {
            album = AlbumWithSongsID3(songs = songs.toList()).also {
                it.id = id
                it.name = "Album $id"
                it.starred = Date(1L)
            }
        },
    )

    private fun trackCall(id: String, trackIds: List<String>) =
        albumCall(id, *trackIds.mapIndexed { i, t -> Child(id = t, title = "Track $t", track = i + 1) }.toTypedArray())

    /** A `getArtist` answer that keeps the artist's star, as a real server's does. */
    private fun starredArtistDetailCall(id: String, albumIds: List<String>) = successCall(
        okApiResponse {
            artist = ArtistWithAlbumsID3(albums = albumIds.map { AlbumID3(id = it, name = "Album $it") }).also {
                it.id = id
                it.name = "Artist $id"
                it.starred = Date(1L)
            }
        },
    )

    private fun starredArtistsCall(vararg ids: String) = starredCall(
        artists = ids.map { ArtistID3(id = it, name = "Artist $it", starred = Date(1L)) },
    )

    // -------------------------------------------------------------------------------- albums: requests

    @Test
    fun concurrentCountRunsShareOneStarredRequestAndOneAlbumRequestEach() = runTest {
        val h = Harness(this)
        h.serveStarredAlbums("a1", "a2")

        val first = async { h.downloads.starredAlbumSongs(Mode.COUNT) }
        val second = async { h.downloads.starredAlbumSongs(Mode.COUNT) }
        val expected = listOf("a1-t1", "a1-t2", "a2-t1", "a2-t2")

        assertEquals(expected, ids(first.await()))
        assertEquals(expected, ids(second.await()))
        assertEquals(1, h.api.starredCalls)
        assertEquals(listOf("a1", "a2"), h.api.albumIds.sorted())
    }

    @Test
    fun aSecondCountRunRightAfterMakesNoRequestAtAll() = runTest {
        val h = Harness(this)
        h.serveStarredAlbums("a1", "a2")
        h.downloads.starredAlbumSongs(Mode.COUNT)
        val before = h.requests

        val again = h.downloads.starredAlbumSongs(Mode.COUNT)

        assertEquals(listOf("a1-t1", "a1-t2", "a2-t1", "a2-t2"), ids(again))
        assertEquals("within the TTLs nothing is asked", before, h.requests)
        assertEquals(1, h.api.starredCalls)
    }

    @Test
    fun concurrentRunsOfOneKindJoinTheSameRunEvenWithoutTheSyncCoordinator() = runTest {
        // The album repository is network-only here, so only the collector's own single-flight
        // can keep the legacy path to one request per album.
        val h = Harness(this, albumsOffline = false)
        h.serveStarredAlbums("a1", "a2")

        val first = async { h.downloads.starredAlbumSongs(Mode.COUNT) }
        val second = async { h.downloads.starredAlbumSongs(Mode.COUNT) }
        first.await()
        second.await()

        assertEquals(listOf("a1", "a2"), h.legacyAlbumCalls.sorted())
        assertEquals(1, h.api.starredCalls)
    }

    @Test
    fun theResultOfAJoinedRunIsACopyPerCaller() = runTest {
        val h = Harness(this)
        h.serveStarredAlbums("a1")

        val first = async { h.downloads.starredAlbumSongs(Mode.COUNT) }
        val second = async { h.downloads.starredAlbumSongs(Mode.COUNT) }
        val a = first.await()!!
        val b = second.await()!!

        (a as MutableList<Child>).clear()
        assertEquals(listOf("a1-t1", "a1-t2"), ids(b))
    }

    @Test
    fun downloadForcesOneStarredRequestPerCallAndNoAlbumRequestWithinTheTtl() = runTest {
        val h = Harness(this)
        h.serveStarredAlbums("a1", "a2")
        h.seedStarredState(lastSuccessAgo = 1_000L) // fresh: a COUNT run would not ask

        val first = h.downloads.starredAlbumSongs(Mode.DOWNLOAD)
        assertEquals(1, h.api.starredCalls)
        assertEquals(listOf("a1-t1", "a1-t2", "a2-t1", "a2-t2"), ids(first))
        assertEquals(2, h.api.albumCalls)

        val second = h.downloads.starredAlbumSongs(Mode.DOWNLOAD)
        assertEquals("one forced request per user action", 2, h.api.starredCalls)
        assertEquals(ids(first), ids(second))
        assertEquals("albums are inside their TTL", 2, h.api.albumCalls)
    }

    @Test
    fun countOfFreshStarredDataDoesNotAskTheServerForStarred() = runTest {
        val h = Harness(this)
        h.seedStarredAlbums("a1")
        h.seedStarredState(lastSuccessAgo = 1_000L)
        h.seedTracks("a1", "t1", detailSuccess = false)
        h.seedState("A", SyncResource.ALBUM_DETAIL, "a1", lastSuccessAgo = 1_000L)

        val songs = h.downloads.starredAlbumSongs(Mode.COUNT)

        assertEquals(listOf("t1"), ids(songs))
        assertEquals(0, h.requests)
    }

    @Test
    fun aFailedStarredRequestInDownloadModeDeliversNullAndRequestsNoAlbum() = runTest {
        val h = Harness(this)
        h.seedStarredAlbums("a1", "a2") // Room has starred albums, but the pass failed
        h.seedTracks("a1", "t1", detailSuccess = true)
        h.api.starredHandler = { FakeCall(failure = IOException("offline")) }
        h.api.albumHandler = { id -> trackCall(id, listOf("$id-t1")) }

        val songs = h.downloads.starredAlbumSongs(Mode.DOWNLOAD)

        assertNull(songs)
        assertEquals(1, h.api.starredCalls)
        assertEquals(0, h.api.albumCalls)
    }

    @Test
    fun aFailedStarredRequestInDownloadModeDeliversNullForSongsAndArtistsToo() = runTest {
        val h = Harness(this)
        h.api.starredHandler = { FakeCall(failure = IOException("offline")) }

        assertNull(h.downloads.starredSongs(Mode.DOWNLOAD))
        assertNull(h.downloads.starredArtistSongs(Mode.DOWNLOAD))
        assertEquals(0, h.api.artistIds.size)
    }

    @Test
    fun countWhenStarredFailsUsesRoomAndKeepsOnlyAlbumsWithADetailSuccess() = runTest {
        val h = Harness(this)
        h.seedStarredAlbums("a1", "a2")
        // a1 was fetched once (stale now); a2 only has rows that exist because they are starred.
        h.seedTracks("a1", "t1", "t2", detailSuccess = true)
        h.seedTracks("a2", "starred-only", detailSuccess = false)
        h.api.starredHandler = { FakeCall(failure = IOException("offline")) }
        h.api.albumHandler = { FakeCall(failure = IOException("offline")) }

        val songs = h.downloads.starredAlbumSongs(Mode.COUNT)

        assertEquals("D-3: a2 contributes nothing", listOf("t1", "t2"), ids(songs))
        assertEquals(1, h.api.starredCalls)
        assertEquals(listOf("a1", "a2"), h.api.albumIds.sorted())
    }

    @Test
    fun anAlbumTheServerReportsAsGoneContributesNothing() = runTest {
        val h = Harness(this)
        h.serveStarredAlbums("a1", "a2")
        h.api.albumHandler = { id -> if (id == "a1") subsonicFailureCall(70) else trackCall(id, listOf("$id-t1")) }

        val songs = h.downloads.starredAlbumSongs(Mode.DOWNLOAD)

        assertEquals(listOf("a2-t1"), ids(songs))
    }

    @Test
    fun starredSongsAreReadFromRoomAfterOneForcedRevalidation() = runTest {
        val h = Harness(this)
        h.api.starredHandler = {
            starredCall(
                songs = listOf(
                    Child(id = "s1", albumId = "al", starred = Date(1L)),
                    Child(id = "s2", albumId = "al", starred = Date(1L)),
                    Child(id = "s1", albumId = "al", starred = Date(1L)),
                ),
            )
        }

        val songs = h.downloads.starredSongs(Mode.DOWNLOAD)

        assertEquals(listOf("s1", "s2").sorted(), ids(songs)!!.sorted())
        assertEquals(1, h.api.starredCalls)
        assertEquals(0, h.api.albumCalls)
    }

    @Test
    fun noStarredAlbumsDeliversAnEmptyListNotNull() = runTest {
        val h = Harness(this)
        h.api.starredHandler = { starredCall() }

        assertEquals(emptyList<Child>(), h.downloads.starredAlbumSongs(Mode.DOWNLOAD))
        assertEquals(0, h.api.albumCalls)
    }

    // -------------------------------------------------------------------------------- limits

    @Test
    fun networkRefreshesOfOneRunStayWithinTheParallelismLimit() = runTest {
        val h = Harness(this)
        val albumIds = (1..10).map { "a$it" }.toTypedArray()
        h.serveStarredAlbums(*albumIds)
        val held = mutableListOf<GatedCall>()
        h.api.albumHandler = { id -> GatedCall(trackCall(id, listOf("$id-t1"))).also { held += it } }

        val run = async { h.downloads.starredAlbumSongs(Mode.DOWNLOAD) }
        var maxInFlight = 0
        while (!run.isCompleted) {
            runCurrent()
            val pending = held.filter { it.isExecuted }
            maxInFlight = maxOf(maxInFlight, pending.size)
            if (pending.isEmpty()) break
            pending.first().release()
        }
        val songs = run.await()

        assertEquals(StarredDownloads.MAX_PARALLELISM, maxInFlight)
        assertEquals(10, h.api.albumCalls)
        assertEquals(10, songs!!.size)
    }

    // -------------------------------------------------------------------------------- artists

    private fun Harness.serveStarredArtists() {
        api.starredHandler = { starredArtistsCall("x", "y") }
        api.artistHandler = { id ->
            when (id) {
                "x" -> starredArtistDetailCall("x", listOf("x1", "comp"))
                else -> starredArtistDetailCall("y", listOf("y1", "comp"))
            }
        }
        api.albumHandler = { id ->
            when (id) {
                "x1" -> albumCall("x1", song("x1-1", 1, "x", "Artist x"), song("x1-2", 2, "x", "Artist x"))
                "y1" -> albumCall("y1", song("y1-1", 1, "y", "Artist y"))
                else -> albumCall(
                    "comp",
                    song("c-x", 1, "x", "Artist x"),
                    song("c-y", 2, "y", "Artist y"),
                    song("c-z", 3, "z", "Artist z"),
                    // credited to both artists: kept by x (id) and by y (name), must count once
                    song("c-both", 4, "x", "Artist y"),
                )
            }
        }
    }

    @Test
    fun starredArtistsMakeOneArtistRequestPerArtistAndOneAlbumRequestPerAlbumAndNoDuplicateSongs() = runTest {
        val h = Harness(this)
        h.serveStarredArtists()

        val songs = h.downloads.starredArtistSongs(Mode.DOWNLOAD)

        assertEquals(1, h.api.starredCalls)
        assertEquals(listOf("x", "y"), h.api.artistIds.sorted())
        assertEquals("the shared album is fetched once", listOf("comp", "x1", "y1"), h.api.albumIds.sorted())
        // x: x1 tracks, then the compilation tracks of x; y: y1, then the compilation tracks of y.
        assertEquals(listOf("x1-1", "x1-2", "c-x", "c-both", "y1-1", "c-y"), ids(songs))
        assertEquals(ids(songs)!!.size, ids(songs)!!.toSet().size)
    }

    @Test
    fun aSecondArtistRunMakesNoRequest() = runTest {
        val h = Harness(this)
        h.serveStarredArtists()
        val first = h.downloads.starredArtistSongs(Mode.COUNT)
        val before = h.requests

        val second = h.downloads.starredArtistSongs(Mode.COUNT)

        assertEquals(ids(first), ids(second))
        assertEquals(before, h.requests)
        assertEquals(2, h.api.artistIds.size)
        assertEquals(3, h.api.albumIds.size)
    }

    @Test
    fun anArtistTheServerReportsAsGoneContributesNothing() = runTest {
        val h = Harness(this)
        h.serveStarredArtists()
        val ok = h.api.artistHandler
        h.api.artistHandler = { id -> if (id == "x") subsonicFailureCall(70) else ok(id) }

        val songs = h.downloads.starredArtistSongs(Mode.DOWNLOAD)

        assertEquals(listOf("y1-1", "c-y", "c-both"), ids(songs))
    }

    @Test
    fun aFailingArtistRequestDoesNotAskForItsAlbums() = runTest {
        val h = Harness(this)
        h.serveStarredArtists()
        h.api.artistHandler = { FakeCall(failure = IOException("offline")) }

        val songs = h.downloads.starredArtistSongs(Mode.DOWNLOAD)

        assertEquals(emptyList<Child>(), songs)
        assertEquals(0, h.api.albumCalls)
    }

    // -------------------------------------------------------------------------------- single items

    @Test
    fun singleAlbumMakesNoStarredRequestAndNoSecondAlbumRequest() = runTest {
        val h = Harness(this)
        h.api.albumHandler = { id -> trackCall(id, listOf("$id-t1", "$id-t2")) }

        val first = h.downloads.albumSongs("a1")
        val second = h.downloads.albumSongs("a1")

        assertEquals(listOf("a1-t1", "a1-t2"), ids(first))
        assertEquals(ids(first), ids(second))
        assertEquals(0, h.api.starredCalls)
        assertEquals(listOf("a1"), h.api.albumIds)
    }

    @Test
    fun singleAlbumFailureWithNothingSavedIsEmpty() = runTest {
        val h = Harness(this)
        h.api.albumHandler = { FakeCall(failure = IOException("offline")) }

        assertEquals(emptyList<Child>(), h.downloads.albumSongs("a1"))
        assertEquals(0, h.api.starredCalls)
    }

    @Test
    fun aForcedAlbumLookupIgnoresTheFailureCooldownButAPlainOneRespectsIt() = runTest {
        val h = Harness(this)
        h.api.albumHandler = { id -> trackCall(id, listOf("$id-t1", "$id-t2")) }
        // The offline attempt at star time failed 5 s ago: inside the 30 s cooldown.
        h.seedState("A", SyncResource.ALBUM_DETAIL, "a1", lastSuccessAgo = null, lastAttemptAgo = 5_000L, error = "offline")

        val plain = h.downloads.albumSongs("a1")
        assertEquals(emptyList<Child>(), plain)
        assertEquals(0, h.api.albumCalls)

        val forced = h.downloads.albumSongs("a1", force = true)
        assertEquals(listOf("a1-t1", "a1-t2"), ids(forced))
        assertEquals(listOf("a1"), h.api.albumIds)
    }

    @Test
    fun aForcedRunIsNotSwallowedByAPlainRunInFlight() = runTest {
        val h = Harness(this)
        h.api.albumHandler = { id -> trackCall(id, listOf("$id-t1")) }
        h.seedState("A", SyncResource.ALBUM_DETAIL, "a1", lastSuccessAgo = null, lastAttemptAgo = 5_000L, error = "offline")

        val plain = async { h.downloads.albumSongs("a1") }
        val forced = async { h.downloads.albumSongs("a1", force = true) }

        assertEquals(emptyList<Child>(), plain.await())
        assertEquals(listOf("a1-t1"), ids(forced.await()))
    }

    @Test
    fun aForcedArtistLookupIgnoresTheFailureCooldownButAPlainOneRespectsIt() = runTest {
        val h = Harness(this)
        h.serveStarredArtists()
        h.seedState("A", SyncResource.ARTIST_DETAIL, "x", lastSuccessAgo = null, lastAttemptAgo = 5_000L, error = "offline")

        val plain = h.downloads.artistSongs("x")
        assertEquals(emptyList<Child>(), plain)
        assertEquals(emptyList<String>(), h.api.artistIds)

        val forced = h.downloads.artistSongs("x", force = true)
        assertEquals(listOf("x"), h.api.artistIds)
        assertEquals(listOf("x1-1", "x1-2", "c-x", "c-both"), ids(forced))
    }

    @Test
    fun singleArtistMakesNoStarredRequestAppliesTheCompilationRuleAndRequestsOnce() = runTest {
        val h = Harness(this)
        h.serveStarredArtists()

        val first = h.downloads.artistSongs("x")
        val second = h.downloads.artistSongs("x")

        assertEquals(listOf("x1-1", "x1-2", "c-x", "c-both"), ids(first))
        assertEquals(ids(first), ids(second))
        assertEquals(0, h.api.starredCalls)
        assertEquals(listOf("x"), h.api.artistIds)
        assertEquals(listOf("comp", "x1"), h.api.albumIds.sorted())
    }

    @Test
    fun concurrentSingleArtistRunsJoinOneRun() = runTest {
        val h = Harness(this, artistsOffline = false)

        val first = async { h.downloads.artistSongs("x") }
        val second = async { h.downloads.artistSongs("x") }
        first.await()
        second.await()
        val other = h.downloads.artistSongs("y")

        assertEquals(listOf("x", "y"), h.legacyArtistCalls)
        assertEquals(listOf("y-legacy"), ids(other))
    }

    // -------------------------------------------------------------------------------- network-only fallbacks

    @Test
    fun anAlbumRepositoryInNetworkOnlyModeUsesTheLegacyPathPerAlbum() = runTest {
        val h = Harness(this, albumsOffline = false)
        h.serveStarredAlbums("a1", "a2")

        val songs = h.downloads.starredAlbumSongs(Mode.DOWNLOAD)

        assertEquals(listOf("a1", "a2"), h.legacyAlbumCalls)
        assertEquals(listOf("a1-legacy", "a2-legacy"), ids(songs))
        assertEquals("no album request of the cache path", 0, h.api.albumCalls)
        assertEquals(1, h.api.starredCalls)
    }

    @Test
    fun aMissingServerRemoteUsesTheLegacyPathAndCountStillWorksFromRoom() = runTest {
        // The server row exists, but no remote can be built for it: every sync is Skipped("no-server").
        val h = Harness(this, remoteKnown = emptySet())
        h.seedStarredAlbums("a1")

        val songs = h.downloads.starredAlbumSongs(Mode.COUNT)

        assertEquals(listOf("a1"), h.legacyAlbumCalls)
        assertEquals(listOf("a1-legacy"), ids(songs))
        assertEquals(0, h.requests)
    }

    @Test
    fun aFailedLegacyAlbumAnswerIsEmpty() = runTest {
        val h = Harness(this, albumsOffline = false)
        h.serveStarredAlbums("a1", "a2")
        h.legacyAlbumAnswer = { id -> if (id == "a1") null else listOf(Child(id = "ok")) }

        assertEquals(listOf("ok"), ids(h.downloads.starredAlbumSongs(Mode.DOWNLOAD)))
    }

    @Test
    fun anArtistRepositoryInNetworkOnlyModeUsesTheLegacyPath() = runTest {
        val h = Harness(this, artistsOffline = false)
        h.api.starredHandler = { starredArtistsCall("x", "y") }

        val songs = h.downloads.starredArtistSongs(Mode.DOWNLOAD)

        assertEquals(listOf("x", "y"), h.legacyArtistCalls)
        assertEquals(listOf("x-legacy", "y-legacy"), ids(songs))
        assertEquals(0, h.api.artistIds.size)
    }

    @Test
    fun anArtistWhoseAlbumRepositoryIsNetworkOnlyFallsBackToTheLegacyPath() = runTest {
        val h = Harness(this, albumsOffline = false)
        h.serveStarredArtists()

        val songs = h.downloads.artistSongs("x")

        assertEquals(listOf("x"), h.legacyArtistCalls)
        assertEquals(listOf("x-legacy"), ids(songs))
    }

    @Test
    fun starredNetworkOnlyModeUsesTheSharedSessionRequestInBothModes() = runTest {
        val h = Harness(this, starredOffline = false)
        h.sessionApi.starredHandler = { starredCall(albums = listOf(AlbumID3(id = "a1", name = "Album a1"))) }
        h.api.albumHandler = { id -> trackCall(id, listOf("$id-t1")) }

        assertEquals(listOf("a1-t1"), ids(h.downloads.starredAlbumSongs(Mode.DOWNLOAD)))
        assertEquals(listOf("a1-t1"), ids(h.downloads.starredAlbumSongs(Mode.COUNT)))

        assertEquals("the cache path never asks for starred", 0, h.api.starredCalls)
        assertEquals(2, h.sessionApi.starredCalls)
        assertEquals("the album is inside its TTL for the second run", 1, h.api.albumCalls)
    }

    @Test
    fun starredNetworkOnlyFailureDeliversNullInBothModes() = runTest {
        val h = Harness(this, starredOffline = false)
        h.sessionApi.starredHandler = { FakeCall(failure = IOException("offline")) }

        assertNull(h.downloads.starredAlbumSongs(Mode.DOWNLOAD))
        assertNull(h.downloads.starredAlbumSongs(Mode.COUNT))
        assertNull(h.downloads.starredSongs(Mode.COUNT))
        assertEquals(0, h.api.albumCalls)
    }

    // -------------------------------------------------------------------------------- server switch

    @Test
    fun anActiveServerChangeDuringTheStarredRequestDeliversNullAndAsksForNoAlbum() = runTest {
        val h = Harness(this, serverIds = setOf("A", "B"))
        h.serveStarredAlbums("a1", "a2")
        val ok = h.api.starredHandler
        h.api.starredHandler = { h.active.value = "B"; ok() }

        val songs = h.downloads.starredAlbumSongs(Mode.DOWNLOAD)

        assertNull(songs)
        assertEquals(0, h.api.albumCalls)
    }

    @Test
    fun anActiveServerChangeDuringTheAlbumRequestsDeliversNull() = runTest {
        val h = Harness(this, serverIds = setOf("A", "B"))
        h.serveStarredAlbums("a1", "a2", "a3", "a4", "a5", "a6")
        h.api.albumHandler = { id ->
            h.active.value = "B"
            trackCall(id, listOf("$id-t1"))
        }

        val songs = h.downloads.starredAlbumSongs(Mode.DOWNLOAD)

        assertNull(songs)
        assertTrue("the run stopped asking after the switch", h.api.albumCalls < 6)
    }

    @Test
    fun theJavaBridgeDeliversOnTheMainDispatcherAndNullAfterAServerChange() = runTest {
        val h = Harness(this, serverIds = setOf("A", "B"))
        h.serveStarredAlbums("a1")
        val delivered = mutableListOf<List<Child>?>()

        h.downloads.starredAlbumSongsAsync(Mode.DOWNLOAD) { delivered += it }
        assertTrue("nothing is delivered before the scope runs", delivered.isEmpty())
        advanceUntilIdle()
        assertEquals(1, delivered.size)
        assertEquals(listOf("a1-t1", "a1-t2"), ids(delivered.single()))

        // The active server changes while the run is in flight.
        val ok = h.api.starredHandler
        h.api.starredHandler = { h.active.value = "B"; ok() }
        h.downloads.starredAlbumSongsAsync(Mode.DOWNLOAD) { delivered += it }
        advanceUntilIdle()
        assertEquals(2, delivered.size)
        assertNull(delivered.last())
    }

    @Test
    fun aForcedAlbumLookupDiscardedAsFavoriteChangedIsAskedAgainAndReturnsTheSongs() = runTest {
        val h = Harness(this)
        var asked = 0
        h.api.albumHandler = { id ->
            // The first answer arrives while a favourite changes: the repository discards it.
            if (asked++ == 0) FavoriteMutationVersion.changed("A")
            trackCall(id, listOf("$id-t1", "$id-t2"))
        }

        val songs = h.downloads.albumSongs("a1", force = true)

        assertEquals(listOf("a1-t1", "a1-t2"), ids(songs))
        assertEquals(2, h.api.albumCalls)
    }

    @Test
    fun aPlainAlbumLookupDiscardedAsFavoriteChangedIsNotAskedAgain() = runTest {
        val h = Harness(this)
        h.api.albumHandler = { id ->
            FavoriteMutationVersion.changed("A")
            trackCall(id, listOf("$id-t1"))
        }

        val songs = h.downloads.albumSongs("a1")

        assertTrue(songs.orEmpty().isEmpty())
        assertEquals(1, h.api.albumCalls)
    }

    @Test
    fun withoutAnActiveServerEveryCallDeliversNull() = runTest {
        val h = Harness(this, activeId = null)

        assertNull(h.downloads.starredSongs(Mode.DOWNLOAD))
        assertNull(h.downloads.albumSongs("a1"))
        assertNull(h.downloads.artistSongs("x"))
        assertEquals(0, h.requests)
    }
}
