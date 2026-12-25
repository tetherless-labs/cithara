package com.gesaracino.cithara.library.artist

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.core.network.ReconnectCounter
import com.gesaracino.cithara.database.library.dao.LibraryAlbumDao
import com.gesaracino.cithara.database.library.dao.LibrarySongDao
import com.gesaracino.cithara.database.library.dao.LibrarySyncStateDao
import com.gesaracino.cithara.database.library.entity.LibraryAlbumEntity
import com.gesaracino.cithara.database.library.entity.LibraryAlbumListEntryEntity
import com.gesaracino.cithara.database.library.entity.LibraryArtistEntity
import com.gesaracino.cithara.database.library.entity.LibraryArtistListEntryEntity
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import com.gesaracino.cithara.library.album.CatalogueMode
import com.gesaracino.cithara.library.album.toEntity
import com.gesaracino.cithara.library.album.toSongEntity
import com.gesaracino.cithara.library.fakes.FakeLibraryAlbumDao
import com.gesaracino.cithara.library.fakes.FakeLibraryArtistDao
import com.gesaracino.cithara.library.fakes.FakeLibrarySongDao
import com.gesaracino.cithara.library.fakes.FakeLibrarySyncStateDao
import com.gesaracino.cithara.library.fakes.FakeRemoteProvider
import com.gesaracino.cithara.library.fakes.FakeServerDao
import com.gesaracino.cithara.library.fakes.ScriptedLibraryApi
import com.gesaracino.cithara.library.fakes.artistDetailCall
import com.gesaracino.cithara.library.fakes.artistIndexCall
import com.gesaracino.cithara.library.fakes.subsonicFailureCall
import com.gesaracino.cithara.library.remote.FakeCall
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.okApiResponse
import com.gesaracino.cithara.library.remote.successCall
import com.gesaracino.cithara.library.sync.Freshness
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.library.sync.TransactionRunner
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.ArtistWithAlbumsID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.testutil.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * [ArtistLibraryRepository] over fake DAOs and a scripted API, on virtual time. The 300 ms
 * index debounce is advanced explicitly. Data correctness against real Room is covered by
 * `ArtistDetailRefreshTest` and `ArtistIndexSyncIntegrationTest`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ArtistLibraryRepositoryTest {
    @get:Rule(order = 0) val instantTaskRule = InstantTaskExecutorRule()
    @get:Rule(order = 1) val mainRule = MainDispatcherRule()

    private val base = 10_000_000_000L
    private val hour = TimeUnit.HOURS.toMillis(1)
    private val listKey = ArtistIndexSynchronizer.listKey("all")
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    /** Pass-through [TransactionRunner] that records where each transaction starts and ends. */
    private class RecordingTx(private val events: MutableList<String>) : TransactionRunner {
        var runs = 0
            private set

        override suspend fun <R> run(block: suspend () -> R): R {
            runs++
            events += "tx-begin"
            try {
                return block()
            } finally {
                events += "tx-end"
            }
        }
    }

    /** Records every state write ("state:success" / "state:attempt") into [events]. */
    private class RecordingStateDao(
        private val events: MutableList<String>,
        private val delegate: FakeLibrarySyncStateDao = FakeLibrarySyncStateDao(),
    ) : LibrarySyncStateDao by delegate {
        override suspend fun upsert(state: LibrarySyncStateEntity) {
            val kind = if (state.lastSuccessAt != null && state.lastError == null) "success" else "attempt"
            events += "state:$kind"
            delegate.upsert(state)
        }
    }

    /** Records the album upserts into [events]; everything else goes to [delegate]. */
    private class RecordingAlbumDao(
        private val events: MutableList<String>,
        private val delegate: FakeLibraryAlbumDao,
    ) : LibraryAlbumDao by delegate {
        override suspend fun upsertAlbums(albums: List<LibraryAlbumEntity>) {
            events += "upsertAlbums"
            delegate.upsertAlbums(albums)
        }
    }

    private inner class Harness(
        val testScope: TestScope,
        serverIds: Set<String> = setOf("A"),
        activeId: String? = "A",
        offlineEnabled: Boolean = true,
        songDaoFor: (FakeLibrarySongDao) -> LibrarySongDao = { it },
    ) {
        val dispatcher: CoroutineDispatcher = StandardTestDispatcher(testScope.testScheduler)
        val dispatchers = object : DispatcherProvider {
            override val main = dispatcher
            override val default = dispatcher
            override val io = dispatcher
        }

        /** Order of the writes that matter: transactions, DAO writes and state writes. */
        val events = mutableListOf<String>()

        /** The server-bound API behind the sync (cached mode). */
        val api = ScriptedLibraryApi()

        /** The session API (network-only mode). */
        val sessionApi = ScriptedLibraryApi()
        val albumDao = FakeLibraryAlbumDao()
        val songDao = FakeLibrarySongDao()
        val artistDao = FakeLibraryArtistDao(events, albumDao)
        val serverDao = FakeServerDao(*serverIds.toTypedArray())
        val stateDao = RecordingStateDao(events)
        val tx = RecordingTx(events)
        val provider = FakeRemoteProvider(api, serverIds)
        val clock: () -> Long = { base + testScope.testScheduler.currentTime }
        val store = SyncStateStore(stateDao, clock)
        val active = MutableStateFlow(activeId)
        val appScope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes += it }
        private val collectScope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes += it }
        val coordinator = SyncCoordinator(appScope)
        val synchronizer = ArtistIndexSynchronizer(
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
        )
        val offline = ReconnectCounter()
        var disconnected = false
        val repo = ArtistLibraryRepository(
            artistDao = artistDao,
            albumDao = RecordingAlbumDao(events, albumDao),
            songDao = songDaoFor(songDao),
            serverDao = serverDao,
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = coordinator,
            indexSynchronizer = synchronizer,
            remoteFactory = provider,
            tx = tx,
            activeServerId = active,
            folderIdFor = { null },
            sessionRemote = { LibraryRemoteDataSource(sessionApi) },
            offlineEnabled = offlineEnabled,
            scope = appScope,
            dispatchers = dispatchers,
            clock = clock,
            reconnects = offline.count,
            isOffline = { disconnected },
        )
        val reload = MutableSharedFlow<Unit>(replay = 1).apply { tryEmit(Unit) }

        val indexKey = { serverId: String -> SyncKey(serverId, SyncResource.ARTIST_INDEX, "all") }
        val detailKey = { serverId: String, artistId: String -> SyncKey(serverId, SyncResource.ARTIST_DETAIL, artistId) }

        fun <T> collect(flow: Flow<T>): MutableList<T> {
            val out = mutableListOf<T>()
            // Not backgroundScope: advanceUntilIdle() does not run background-only work.
            collectScope.launch { flow.collect { out += it } }
            return out
        }

        suspend fun seedIndex(serverId: String, vararg ids: String, label: String = serverId) {
            ids.forEachIndexed { index, id ->
                artistDao.upsertArtists(listOf(artist(serverId, id, "$label-$id")))
                artistDao.upsertEntries(listOf(LibraryArtistListEntryEntity(serverId, listKey, id, index, 1L)))
            }
        }

        suspend fun seedState(
            serverId: String,
            resource: SyncResource,
            scope: String,
            lastSuccessAgo: Long? = null,
            lastAttemptAgo: Long? = lastSuccessAgo,
            error: String? = null,
        ) {
            val now = clock()
            stateDao.upsert(
                LibrarySyncStateEntity(
                    serverId = serverId,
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

        suspend fun seedFreshIndex(serverId: String, vararg ids: String) {
            seedIndex(serverId, *ids)
            seedState(serverId, SyncResource.ARTIST_INDEX, "all", lastSuccessAgo = hour)
        }

        /**
         * Cached tracks of [albumId] as a successful album fetch leaves them (the `ALBUM_DETAIL`
         * state succeeded, DV-3); the album row itself is seeded by [seedArtistWithAlbums].
         */
        suspend fun seedSongs(serverId: String, albumId: String, vararg songs: Child) {
            seedPartialSongs(serverId, albumId, *songs)
            seedState(serverId, SyncResource.ALBUM_DETAIL, albumId, lastSuccessAgo = hour)
        }

        /** Track rows of [albumId] without a successful album fetch, for example starred songs (D-3). */
        suspend fun seedPartialSongs(serverId: String, albumId: String, vararg songs: Child) {
            songDao.upsertSongs(songs.map { it.toSongEntity(serverId, albumId, 1L) })
        }

        /** The artist, its albums and the `artist|<id>` entries, as a successful refresh leaves them. */
        suspend fun seedArtistWithAlbums(serverId: String, artistId: String, vararg albumIds: String) {
            artistDao.upsertArtists(listOf(artist(serverId, artistId, "$serverId-$artistId")))
            albumDao.upsertAlbums(
                albumIds.map { AlbumID3(id = it, name = "$serverId-$it", releaseTypes = listOf("Album")).toEntity(serverId, 1L) },
            )
            albumDao.upsertEntries(
                albumIds.mapIndexed { i, id ->
                    LibraryAlbumListEntryEntity(serverId, ArtistLibraryRepository.albumsListKey(artistId), id, i, 0L)
                },
            )
        }
    }

    private fun artist(serverId: String, id: String, name: String): LibraryArtistEntity =
        ArtistID3(id = id, name = name, albumCount = 2).toEntity(serverId, 1L)

    private fun networkFailure() = FakeCall(failure = IOException("offline"))

    // -------------------------------------------------------------------------------- mode selection

    @Test
    fun legacyFingerprintDoesNotChangeFreshnessOrRows() = runTest {
        val h = Harness(this)
        h.seedFreshIndex("A", "old")
        val states = h.collect(h.repo.observeArtistIndex(h.reload))
        advanceUntilIdle()
        assertEquals(Freshness.FRESH, states.last().freshness)
        h.stateDao.upsert(LibrarySyncStateEntity("A", "SERVER_FINGERPRINT", "all", null, null,
            h.clock() + 10_000, null, 0, "3:new"))
        advanceUntilIdle()
        assertEquals(Freshness.FRESH, states.last().freshness)
    }

    @Test
    fun nullServerIsNoSession() = runTest {
        val h = Harness(this, activeId = null)

        val states = h.collect(h.repo.observeArtistIndex(h.reload))
        advanceUntilIdle()

        assertEquals(1, states.size)
        assertEquals(CatalogueMode.NO_SESSION, states[0].mode)
        assertTrue(states[0].artists.isEmpty())
        assertFalse(states[0].isRefreshing)
        assertTrue(states[0].settled)
        assertFalse(states[0].loadFailed)
        assertEquals(0, h.api.totalCalls + h.sessionApi.totalCalls)
    }

    @Test
    fun aServerRowMakesTheIndexCached() = runTest {
        val h = Harness(this)
        h.seedFreshIndex("A", "a1")

        val states = h.collect(h.repo.observeArtistIndex(h.reload))
        advanceUntilIdle()

        assertEquals(CatalogueMode.CACHED, states.last().mode)
        assertEquals(0, h.sessionApi.totalCalls)
    }

    @Test
    fun missingServerRowIsNetworkOnly() = runTest {
        val h = Harness(this, serverIds = emptySet(), activeId = "A")
        h.sessionApi.artistsHandler = { artistIndexCall(listOf(listOf("x1", "x2"))) }

        val states = h.collect(h.repo.observeArtistIndex(h.reload))
        advanceUntilIdle()

        assertEquals(CatalogueMode.NETWORK_ONLY, states.first().mode)
        assertTrue(states.first().isRefreshing)
        assertEquals(CatalogueMode.NETWORK_ONLY, states.last().mode)
        assertEquals(listOf("x1", "x2"), states.last().artists.map { it.id })
        assertEquals(0, h.provider.forServerCalls)
    }

    @Test
    fun killSwitchOffIsNetworkOnlyEvenWithAServerRow() = runTest {
        val h = Harness(this, offlineEnabled = false)
        h.sessionApi.artistsHandler = { artistIndexCall(listOf(listOf("x1"))) }

        val states = h.collect(h.repo.observeArtistIndex(h.reload))
        advanceUntilIdle()

        assertEquals(CatalogueMode.NETWORK_ONLY, states.last().mode)
        assertEquals(listOf("x1"), states.last().artists.map { it.id })
        assertEquals("the sync must not run", 0, h.api.totalCalls)
        assertEquals(SyncOutcome.Skipped("network-only"), h.repo.refreshArtistIndex(force = true))
        assertEquals(SyncOutcome.Skipped("network-only"), h.repo.refreshArtist("x1", force = true))
    }

    @Test
    fun refreshWithoutASessionIsSkipped() = runTest {
        val h = Harness(this, activeId = null)

        assertEquals(SyncOutcome.Skipped("no-session"), h.repo.refreshArtistIndex(force = true))
        assertEquals(SyncOutcome.Skipped("no-session"), h.repo.refreshArtist("x", force = true))
        assertEquals(0, h.api.totalCalls)
    }

    @Test
    fun detailModeFollowsTheSameRules() = runTest {
        val noSession = Harness(this, activeId = null)
        val none = noSession.collect(noSession.repo.observeArtistDetail("x"))
        advanceUntilIdle()
        assertEquals(listOf(ArtistDetail(null, emptyList(), AlbumsState.UNAVAILABLE)), none)

        val noRow = Harness(this, serverIds = emptySet())
        noRow.sessionApi.artistHandler = { artistDetailCall("x", listOf("al1")) }
        val network = noRow.collect(noRow.repo.observeArtistDetail("x"))
        advanceUntilIdle()
        assertEquals(listOf("x"), noRow.sessionApi.artistIds)
        assertEquals(0, noRow.api.totalCalls)

        val killed = Harness(this, offlineEnabled = false)
        killed.sessionApi.artistHandler = { artistDetailCall("x", listOf("al1")) }
        val viaSwitch = killed.collect(killed.repo.observeArtistDetail("x"))
        advanceUntilIdle()
        assertEquals(listOf("x"), killed.sessionApi.artistIds)
        assertEquals("the sync must not run", 0, killed.api.totalCalls)
        assertEquals(AlbumsState.AVAILABLE, network.last().albumsState)
        assertEquals(AlbumsState.AVAILABLE, viaSwitch.last().albumsState)
    }

    // -------------------------------------------------------------------------------- revalidation

    @Test
    fun collectingTheCachedIndexStartsExactlyOneSync() = runTest {
        val h = Harness(this)
        h.api.artistsHandler = { artistIndexCall(listOf(listOf("a1", "a2")), lastModified = 5L) }

        val states = h.collect(h.repo.observeArtistIndex(h.reload))
        advanceUntilIdle()

        assertEquals(listOf<String?>(null), h.api.artistsFolders)
        assertEquals(CatalogueMode.CACHED, states.last().mode)
        assertEquals(listOf("a1", "a2"), states.last().artists.map { it.id })
        assertEquals(Freshness.FRESH, states.last().freshness)
        assertNotNull(states.last().lastSuccessAt)
        assertFalse(states.last().isRefreshing)
    }

    @Test
    fun aSecondCollectorInsideTheSingleFlightMakesNoSecondRequest() = runTest {
        val h = Harness(this)
        val gate = CompletableDeferred<Unit>()
        h.api.artistsHandler = { artistIndexCall(listOf(listOf("a1"))) }
        val job = async { h.coordinator.run(h.indexKey("A")) { gate.await(); SyncOutcome.Success } }
        runCurrent()

        h.collect(h.repo.observeArtistIndex(h.reload))
        h.collect(h.repo.observeArtistIndex(h.reload))
        runCurrent()
        assertEquals("both revalidations join the running sync", 0, h.api.artistsFolders.size)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(SyncOutcome.Success, job.await())
        assertEquals(0, h.api.artistsFolders.size)

        // Without a running sync, two collectors still make one request.
        val other = Harness(this)
        other.api.artistsHandler = { artistIndexCall(listOf(listOf("a1"))) }
        other.collect(other.repo.observeArtistIndex(other.reload))
        other.collect(other.repo.observeArtistIndex(other.reload))
        advanceUntilIdle()
        assertEquals(1, other.api.artistsFolders.size)
    }

    @Test
    fun staleIndexEmitsTheCacheWhileTheServerIsStillSilent() = runTest {
        val h = Harness(this)
        h.seedIndex("A", "a1", "a2")
        h.seedState("A", SyncResource.ARTIST_INDEX, "all", lastSuccessAgo = 13 * hour)
        h.api.artistsHandler = { FakeCall() } // never answers

        val states = h.collect(h.repo.observeArtistIndex(h.reload))
        runCurrent()

        // AC-1: the cache is on screen while the revalidation is still waiting for the server.
        assertEquals(1, h.api.artistsFolders.size)
        assertEquals(listOf("A-a1", "A-a2"), states.first().artists.map { it.name })
        assertEquals(Freshness.STALE, states.first().freshness)
        assertTrue(states.first().isRefreshing)
    }

    @Test
    fun staleIndexIsRefreshedOnceWithoutUserAction() = runTest {
        val h = Harness(this)
        h.seedIndex("A", "a1", "a2")
        h.seedState("A", SyncResource.ARTIST_INDEX, "all", lastSuccessAgo = 13 * hour)
        h.api.artistsHandler = { artistIndexCall(listOf(listOf("a1", "a2", "a3")), lastModified = 9L) }

        val states = h.collect(h.repo.observeArtistIndex(h.reload))
        advanceUntilIdle()

        assertEquals(1, h.api.artistsFolders.size)
        assertEquals(listOf("a1", "a2", "a3"), states.last().artists.map { it.id })
        assertEquals(Freshness.FRESH, states.last().freshness)
    }

    @Test
    fun freshIndexMakesNoRemoteCall() = runTest {
        val h = Harness(this)
        h.seedFreshIndex("A", "a1")

        val states = h.collect(h.repo.observeArtistIndex(h.reload))
        advanceUntilIdle()

        assertEquals(0, h.api.totalCalls)
        assertEquals(listOf("a1"), states.last().artists.map { it.id })
    }

    // -------------------------------------------------------------------------------- server switch

    @Test
    fun switchingServerNeverEmitsAnotherServersRows() = runTest {
        val h = Harness(this, serverIds = setOf("A", "B"))
        h.seedFreshIndex("A", "1", "2")
        h.seedFreshIndex("B", "1", "2", "3")

        val states = h.collect(h.repo.observeArtistIndex(h.reload))
        advanceUntilIdle()
        assertEquals(listOf("A-1", "A-2"), states.last().artists.map { it.name })

        h.active.value = "B"
        advanceUntilIdle()
        val afterSwitch = states.size
        assertEquals(listOf("B-1", "B-2", "B-3"), states.last().artists.map { it.name })

        // Server A keeps syncing in the background: its writes must not reach this screen.
        h.artistDao.upsertArtists(listOf(artist("A", "9", "A-9")))
        h.artistDao.upsertEntries(listOf(LibraryArtistListEntryEntity("A", listKey, "9", 9, 2L)))
        advanceTimeBy(1_000)
        runCurrent()

        val later = states.drop(afterSwitch - 1)
        assertTrue(later.flatMap { it.artists }.none { it.name!!.startsWith("A-") })
        assertEquals("only B rows from the switch on", listOf("B-1", "B-2", "B-3"), states.last().artists.map { it.name })
    }

    @Test
    fun switchingServerRevalidatesTheNewPartition() = runTest {
        val h = Harness(this, serverIds = setOf("A", "B"))
        h.seedFreshIndex("A", "1")
        h.api.artistsHandler = { artistIndexCall(listOf(listOf("b1"))) }

        h.collect(h.repo.observeArtistIndex(h.reload))
        advanceUntilIdle()
        assertEquals("A is fresh", 0, h.api.totalCalls)

        h.active.value = "B"
        advanceUntilIdle()

        assertEquals("B had never synced: exactly one sync", 1, h.api.artistsFolders.size)
    }

    @Test
    fun switchingServerRestartsTheDetailFlowAndOnlyTheNewPartitionIsEmitted() = runTest {
        val h = Harness(this, serverIds = setOf("A", "B"))
        h.seedArtistWithAlbums("A", "x", "alA")
        h.seedArtistWithAlbums("B", "x", "alB1", "alB2")
        h.seedState("A", SyncResource.ARTIST_DETAIL, "x", lastSuccessAgo = hour)
        h.seedState("B", SyncResource.ARTIST_DETAIL, "x", lastSuccessAgo = hour)

        val details = h.collect(h.repo.observeArtistDetail("x"))
        advanceUntilIdle()
        assertEquals(listOf("alA"), details.last().albums.map { it.id })

        h.active.value = "B"
        advanceUntilIdle()
        val afterSwitch = details.size
        h.albumDao.upsertAlbums(listOf(AlbumID3(id = "alA2", name = "A-alA2").toEntity("A", 1L)))
        h.albumDao.upsertEntries(listOf(LibraryAlbumListEntryEntity("A", "artist|x", "alA2", 5, 0L)))
        advanceUntilIdle()

        assertEquals(listOf("alB1", "alB2"), details.last().albums.map { it.id })
        assertEquals("B-x", details.last().artist!!.name)
        assertEquals("a write of the old server emits nothing", afterSwitch, details.size)
    }

    // -------------------------------------------------------------------------------- de-duplication

    @Test
    fun anUnchangedEntityListAfterInvalidationCausesNoEmission() = runTest {
        val h = Harness(this)
        h.seedFreshIndex("A", "a1", "a2")

        val states = h.collect(h.repo.observeArtistIndex(h.reload))
        advanceUntilIdle()
        val before = states.size

        repeat(3) {
            h.artistDao.invalidate()
            advanceTimeBy(1_000)
            runCurrent()
        }

        assertEquals(before, states.size)
    }

    @Test
    fun aStateOnlyChangeKeepsTheMappedListInstance() = runTest {
        val h = Harness(this)
        h.seedFreshIndex("A", "a1", "a2")

        val states = h.collect(h.repo.observeArtistIndex(h.reload))
        advanceUntilIdle()
        val first = states.last()

        h.seedState("A", SyncResource.ARTIST_INDEX, "all", lastSuccessAgo = hour, error = "NETWORK")
        advanceTimeBy(1_000)
        runCurrent()

        assertEquals("NETWORK", states.last().lastErrorCode)
        assertSame("the entities did not change: no remap", first.artists, states.last().artists)
    }

    @Test
    fun anUnchangedDetailAfterInvalidationCausesNoEmission() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "al1", "al2")
        h.seedState("A", SyncResource.ARTIST_DETAIL, "x", lastSuccessAgo = hour)

        val details = h.collect(h.repo.observeArtistDetail("x"))
        advanceUntilIdle()
        val before = details.size

        repeat(3) {
            h.artistDao.invalidate()
            h.albumDao.invalidate()
            advanceUntilIdle()
        }

        assertEquals(before, details.size)
    }

    @Test
    fun laterEmissionsAreDebouncedAndTheFirstIsImmediate() = runTest {
        val h = Harness(this)
        h.seedFreshIndex("A", "a1")

        val states = h.collect(h.repo.observeArtistIndex(h.reload))
        runCurrent()
        assertEquals("first emission without waiting for the debounce", 1, states.size)

        h.artistDao.upsertArtists(listOf(artist("A", "a2", "A-a2")))
        h.artistDao.upsertEntries(listOf(LibraryArtistListEntryEntity("A", listKey, "a2", 1, 1L)))
        advanceTimeBy(299)
        assertEquals(1, states.size)

        // A second change inside the window restarts it: one emission for both.
        h.artistDao.upsertArtists(listOf(artist("A", "a3", "A-a3")))
        h.artistDao.upsertEntries(listOf(LibraryArtistListEntryEntity("A", listKey, "a3", 2, 1L)))
        advanceTimeBy(299)
        assertEquals(1, states.size)
        advanceTimeBy(1)
        runCurrent()

        assertEquals(2, states.size)
        assertEquals(listOf("a1", "a2", "a3"), states.last().artists.map { it.id })
    }

    // -------------------------------------------------------------------------------- index UI state

    @Test
    fun neverSyncedAndOfflineIsASettledFailedLoad() = runTest {
        val h = Harness(this)
        h.api.artistsHandler = { networkFailure() }

        val states = h.collect(h.repo.observeArtistIndex(h.reload))
        advanceUntilIdle()

        // AC-2: no endless spinner: the load is settled and failed, which the screen turns into its message.
        val last = states.last()
        assertTrue(last.artists.isEmpty())
        assertFalse(last.isRefreshing)
        assertEquals(Freshness.NEVER, last.freshness)
        assertEquals("NETWORK", last.lastErrorCode)
        assertTrue(last.settled)
        assertTrue(last.loadFailed)
    }

    @Test
    fun failureKeepsCachedRowsAndReportsTheError() = runTest {
        val h = Harness(this)
        h.seedIndex("A", "a1", "a2")
        h.seedState("A", SyncResource.ARTIST_INDEX, "all", lastSuccessAgo = 13 * hour)
        h.api.artistsHandler = { networkFailure() }

        val states = h.collect(h.repo.observeArtistIndex(h.reload))
        advanceUntilIdle()

        val last = states.last()
        assertEquals(listOf("a1", "a2"), last.artists.map { it.id })
        assertEquals("NETWORK", last.lastErrorCode)
        assertEquals(Freshness.STALE, last.freshness)
        assertTrue(last.settled)
        assertTrue(last.loadFailed)
        assertEquals(0, h.artistDao.sweeps.size)
    }

    @Test
    fun isRefreshingFollowsTheCoordinator() = runTest {
        val h = Harness(this)
        h.seedFreshIndex("A", "a1")
        val gate = CompletableDeferred<Unit>()
        val job = async { h.coordinator.run(h.indexKey("A")) { gate.await(); SyncOutcome.Success } }
        runCurrent()

        val states = h.collect(h.repo.observeArtistIndex(h.reload))
        runCurrent()
        assertTrue(states.last().isRefreshing)

        gate.complete(Unit)
        advanceTimeBy(300)
        runCurrent()

        assertEquals(SyncOutcome.Success, job.await())
        assertFalse(states.last().isRefreshing)
    }

    @Test
    fun settledAndLoadFailedDecideWhatTheScreenKnows() {
        val neverLoaded = ArtistCatalogueUiState(
            mode = CatalogueMode.CACHED,
            artists = emptyList(),
            isRefreshing = false,
            freshness = Freshness.NEVER,
            lastSuccessAt = null,
            lastErrorCode = null,
        )
        // Nothing yet and idle: no answer.
        assertFalse(neverLoaded.settled)
        assertFalse(neverLoaded.loadFailed)
        // A failed load that is over is an answer: failed.
        val failed = neverLoaded.copy(lastErrorCode = "NETWORK")
        assertTrue(failed.settled)
        assertTrue(failed.loadFailed)
        // While a retry runs the old error is stale and the screen is loading.
        assertFalse(failed.copy(isRefreshing = true).settled)
        assertFalse(failed.copy(isRefreshing = true).loadFailed)
        // An empty answer from the server is an answer (also while it is revalidated).
        val answeredEmpty = neverLoaded.copy(freshness = Freshness.FRESH, lastSuccessAt = 1L)
        assertTrue(answeredEmpty.settled)
        assertTrue(answeredEmpty.copy(isRefreshing = true).settled)
        assertFalse(answeredEmpty.loadFailed)
        // Saved artists are settled whatever the sync does.
        assertTrue(neverLoaded.copy(artists = listOf(ArtistID3(id = "a")), isRefreshing = true).settled)
        // No session: nothing to wait for.
        assertTrue(neverLoaded.copy(mode = CatalogueMode.NO_SESSION).settled)

        assertEquals(CatalogueMode.CACHED, ArtistCatalogueUiState.Initial.mode)
        assertTrue(ArtistCatalogueUiState.Initial.isRefreshing)
        assertTrue(ArtistCatalogueUiState.Initial.artists.isEmpty())
        assertFalse(ArtistCatalogueUiState.Initial.settled)
    }

    // -------------------------------------------------------------------------------- artist detail

    @Test
    fun detailGoesFromLoadingToAvailableAndStoresEverythingInOneTransaction() = runTest {
        val h = Harness(this)
        h.api.artistHandler = { artistDetailCall("x", listOf("al1", "al2")) }

        val details = h.collect(h.repo.observeArtistDetail("x"))
        advanceUntilIdle()

        assertEquals(AlbumsState.LOADING, details.first().albumsState)
        val last = details.last()
        assertEquals(AlbumsState.AVAILABLE, last.albumsState)
        assertEquals(listOf("al1", "al2"), last.albums.map { it.id })
        assertEquals("x", last.artist!!.id)
        assertEquals(1, h.tx.runs)
        assertEquals(listOf("x"), h.api.artistIds)
        assertNotNull(h.store.get(h.detailKey("A", "x"))!!.lastSuccessAt)
    }

    @Test
    fun refreshArtistWritesInOneTransactionInOrder() = runTest {
        val h = Harness(this)
        h.api.artistHandler = { artistDetailCall("x", listOf("al1", "al2")) }

        assertEquals(SyncOutcome.Success, h.repo.refreshArtist("x", force = false))

        assertEquals(
            listOf(
                "state:attempt",
                "tx-begin",
                "upsertArtists",
                "upsertAlbums",
                "deleteAlbumListEntries",
                "upsertAlbumListEntries",
                "state:success",
                "tx-end",
            ),
            h.events,
        )
        assertEquals(1, h.tx.runs)
        val entries = h.artistDao.albumEntries.values.toList()
        assertEquals(listOf("al1", "al2"), entries.map { it.albumId })
        assertEquals(listOf(0, 1), entries.map { it.position })
        assertTrue(entries.all { it.listKey == "artist|x" && it.serverId == "A" && it.syncGeneration == 0L })
        assertEquals(listOf("A" to "x"), h.artistDao.artists.keys.toList())
        assertEquals(setOf("al1", "al2"), h.albumDao.albums.keys.map { it.second }.toSet())
    }

    @Test
    fun theRequestedIdIsTheCacheKeyAndAlbumsWithoutAnIdAreSkipped() = runTest {
        val h = Harness(this)
        h.api.artistHandler = {
            successCall(
                okApiResponse {
                    artist = ArtistWithAlbumsID3(albums = listOf(AlbumID3(id = null), AlbumID3(id = "al1"), AlbumID3(id = "al2")))
                        .also { it.id = "echoed-other-id" }
                },
            )
        }

        assertEquals(SyncOutcome.Success, h.repo.refreshArtist("x", force = false))

        assertEquals(listOf("A" to "x"), h.artistDao.artists.keys.toList())
        assertEquals(listOf("al1", "al2"), h.artistDao.albumEntries.values.map { it.albumId })
        assertEquals(listOf(0, 1), h.artistDao.albumEntries.values.map { it.position })
        assertNotNull(h.store.get(h.detailKey("A", "x"))!!.lastSuccessAt)
    }

    @Test
    fun anArtistWithoutAlbumsIsAvailableAfterASuccessfulFetch() = runTest {
        val h = Harness(this)
        h.api.artistHandler = { artistDetailCall("x", emptyList()) }

        val details = h.collect(h.repo.observeArtistDetail("x"))
        advanceUntilIdle()

        assertEquals(AlbumsState.AVAILABLE, details.last().albumsState)
        assertTrue(details.last().albums.isEmpty())
        assertEquals("x", details.last().artist!!.id)
    }

    @Test
    fun albumsAreMappedWithExtras() = runTest {
        val h = Harness(this)
        h.api.artistHandler = { artistDetailCall("x", listOf("al1")) }

        val details = h.collect(h.repo.observeArtistDetail("x"))
        advanceUntilIdle()

        // D-7: the artist page sections read releaseTypes, which only the extras carry.
        assertEquals(listOf("Album"), details.last().albums.single().releaseTypes)
    }

    @Test
    fun detailGoesFromLoadingToUnavailableWhenTheRefreshFailsWithoutCachedAlbums() = runTest {
        val h = Harness(this)
        h.api.artistHandler = { networkFailure() }

        val details = h.collect(h.repo.observeArtistDetail("x"))
        advanceUntilIdle()

        assertEquals(AlbumsState.LOADING, details.first().albumsState)
        assertEquals(AlbumsState.UNAVAILABLE, details.last().albumsState)
        assertTrue(details.last().albums.isEmpty())
        assertEquals("NETWORK", h.store.get(h.detailKey("A", "x"))!!.lastError)

        // Observing again inside the cool-down does not hit the server again.
        h.collect(h.repo.observeArtistDetail("x"))
        advanceUntilIdle()
        assertEquals(1, h.api.artistIds.size)
    }

    @Test
    fun cachedAlbumsStayAvailableWhenTheRefreshFails() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "al1", "al2")
        h.seedState("A", SyncResource.ARTIST_DETAIL, "x", lastSuccessAgo = 25 * hour)
        h.api.artistHandler = { networkFailure() }

        val details = h.collect(h.repo.observeArtistDetail("x"))
        advanceUntilIdle()

        // AC-14: the page never drops to UNAVAILABLE while cached albums exist.
        assertEquals(1, h.api.artistIds.size)
        assertTrue(details.all { it.albumsState == AlbumsState.AVAILABLE })
        assertEquals(listOf("al1", "al2"), details.last().albums.map { it.id })
        assertEquals("NETWORK", h.store.get(h.detailKey("A", "x"))!!.lastError)
        assertEquals(0, h.tx.runs)
    }

    @Test
    fun d3PartialAlbumRowsAreNotShownAsTheArtistsAlbumsWhileTheFirstFetchRuns() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "starredAlbum")
        h.api.artistHandler = { FakeCall() } // never answers: the first fetch keeps running

        val details = h.collect(h.repo.observeArtistDetail("x"))
        advanceUntilIdle()

        assertTrue(details.isNotEmpty())
        assertTrue(details.all { it.albumsState == AlbumsState.LOADING && it.albums.isEmpty() })
        assertEquals("x", details.last().artist!!.id)
    }

    @Test
    fun d3PartialAlbumRowsAreUnavailableWithAnEmptyListWhenTheFetchFails() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "starredAlbum")
        h.api.artistHandler = { networkFailure() }

        val details = h.collect(h.repo.observeArtistDetail("x"))
        advanceUntilIdle()

        assertTrue("never shown as the artist's albums", details.all { it.albums.isEmpty() })
        assertEquals(AlbumsState.UNAVAILABLE, details.last().albumsState)
        assertNotNull(details.last().artist)
    }

    @Test
    fun d3PartialAlbumRowsAreUnavailableWhenNotRefreshing() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "starredAlbum")
        h.seedState("A", SyncResource.ARTIST_DETAIL, "x", lastSuccessAgo = null, lastAttemptAgo = 1_000L, error = "NETWORK")

        val details = h.collect(h.repo.observeArtistDetail("x"))
        advanceUntilIdle()

        assertEquals(0, h.api.artistIds.size)
        assertEquals(AlbumsState.UNAVAILABLE, details.last().albumsState)
        assertTrue(details.last().albums.isEmpty())
    }

    @Test
    fun d3TheFullAlbumListReplacesThePartialRowsAfterASuccessfulFetch() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "al2")
        h.api.artistHandler = { artistDetailCall("x", listOf("al1", "al2")) }

        val details = h.collect(h.repo.observeArtistDetail("x"))
        advanceUntilIdle()

        assertTrue(details.dropLast(1).all { it.albums.isEmpty() })
        assertEquals(AlbumsState.AVAILABLE, details.last().albumsState)
        assertEquals(listOf("al1", "al2"), details.last().albums.map { it.id })
    }

    @Test
    fun freshDetailMakesNoRemoteCall() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "al1")
        h.seedState("A", SyncResource.ARTIST_DETAIL, "x", lastSuccessAgo = hour)

        val details = h.collect(h.repo.observeArtistDetail("x"))
        advanceUntilIdle()

        assertEquals(0, h.api.totalCalls)
        assertEquals(AlbumsState.AVAILABLE, details.last().albumsState)
    }

    @Test
    fun refreshArtistHonoursFreshnessAndForce() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "al1")
        h.seedState("A", SyncResource.ARTIST_DETAIL, "x", lastSuccessAgo = hour)
        h.api.artistHandler = { artistDetailCall("x", listOf("al1", "al2")) }

        assertEquals(SyncOutcome.Skipped("fresh"), h.repo.refreshArtist("x", force = false))
        assertEquals(0, h.api.artistIds.size)

        assertEquals(SyncOutcome.Success, h.repo.refreshArtist("x", force = true))
        assertEquals(1, h.api.artistIds.size)
    }

    @Test
    fun refreshArtistIsSkippedWhenTheServerHasNoRemote() = runTest {
        val h = Harness(this)
        // A server row exists, but the remote factory cannot build a remote for it.
        val noRemote = ArtistLibraryRepository(
            artistDao = h.artistDao,
            albumDao = h.albumDao,
            songDao = h.songDao,
            serverDao = h.serverDao,
            stateStore = h.store,
            policy = SyncPolicy(),
            coordinator = h.coordinator,
            indexSynchronizer = h.synchronizer,
            remoteFactory = FakeRemoteProvider(h.api, emptySet()),
            tx = h.tx,
            activeServerId = h.active,
            folderIdFor = { null },
            scope = h.appScope,
            dispatchers = h.dispatchers,
            clock = h.clock,
        )

        assertEquals(SyncOutcome.Skipped("no-server"), noRemote.refreshArtist("x", force = true))
        assertEquals(0, h.api.totalCalls)
        assertEquals(0, h.tx.runs)
    }

    @Test
    fun aFailedRefreshRecordsTheErrorAndWritesNothing() = runTest {
        val h = Harness(this)
        h.api.artistHandler = { networkFailure() }

        val outcome = h.repo.refreshArtist("x", force = true)

        assertTrue(outcome is SyncOutcome.Failed)
        assertEquals(listOf("state:attempt", "state:attempt"), h.events)
        assertEquals(0, h.tx.runs)
        assertEquals(0, h.artistDao.writeCalls)
        assertEquals(0, h.albumDao.writeCalls)
    }

    @Test
    fun code70RemovesTheArtistKeepsTheAlbumsAndEmitsRemovedOnce() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "al1", "al2")
        h.seedState("A", SyncResource.ARTIST_DETAIL, "x", lastSuccessAgo = 25 * hour)
        h.api.artistHandler = { subsonicFailureCall(70) }
        val albumsBefore = h.albumDao.albums.keys.toSet()

        val details = h.collect(h.repo.observeArtistDetail("x"))
        advanceUntilIdle()

        assertEquals(listOf("A" to "x"), h.artistDao.cascades)
        assertTrue("artist row deleted", h.artistDao.artists.isEmpty())
        assertTrue("artist|x entries deleted", h.albumDao.entries.isEmpty())
        assertEquals("albums are not deleted", albumsBefore, h.albumDao.albums.keys.toSet())
        assertTrue(h.albumDao.cascades.isEmpty())
        assertEquals(AlbumsState.REMOVED, details.last().albumsState)
        assertEquals("REMOVED is emitted once", 1, details.count { it.albumsState == AlbumsState.REMOVED })
    }

    @Test
    fun aSuccessfulRefreshClearsTheRemovedFlag() = runTest {
        val h = Harness(this)
        h.api.artistHandler = { subsonicFailureCall(70) }
        assertTrue(h.repo.refreshArtist("x", force = true) is SyncOutcome.Failed)
        val first = h.collect(h.repo.observeArtistDetail("x"))
        runCurrent()
        assertEquals(AlbumsState.REMOVED, first.last().albumsState)

        h.api.artistHandler = { artistDetailCall("x", listOf("al1")) }
        assertEquals(SyncOutcome.Success, h.repo.refreshArtist("x", force = true))
        advanceUntilIdle()

        assertEquals(AlbumsState.AVAILABLE, first.last().albumsState)
    }

    // -------------------------------------------------------------------------------- network-only

    @Test
    fun networkOnlyIndexIsFetchedInMemoryAndPersistsNothing() = runTest {
        val h = Harness(this, serverIds = emptySet())
        h.sessionApi.artistsHandler = { artistIndexCall(listOf(listOf("a1", "a2"), listOf("b1"))) }

        val states = h.collect(h.repo.observeArtistIndex(h.reload))
        advanceUntilIdle()

        assertEquals(1, h.sessionApi.artistsFolders.size)
        assertEquals(listOf("a1", "a2", "b1"), states.last().artists.map { it.id })
        assertFalse(states.last().isRefreshing)
        assertEquals(Freshness.FRESH, states.last().freshness)
        assertEquals(0, h.artistDao.writeCalls)
        assertEquals(0, h.albumDao.writeCalls)
        assertEquals(0, h.tx.runs)
        assertTrue(h.events.isEmpty())
        assertNull(h.stateDao.get("A", SyncResource.ARTIST_INDEX.name, "all"))
        assertEquals(0, h.api.totalCalls)
    }

    @Test
    fun networkOnlyIndexFailureReportsTheCodeWithoutWriting() = runTest {
        val h = Harness(this, serverIds = emptySet())
        h.sessionApi.artistsHandler = { networkFailure() }

        val states = h.collect(h.repo.observeArtistIndex(h.reload))
        advanceUntilIdle()

        val last = states.last()
        assertEquals("NETWORK", last.lastErrorCode)
        assertTrue(last.settled)
        assertTrue(last.loadFailed)
        assertEquals(0, h.artistDao.writeCalls)
        assertTrue(h.events.isEmpty())
    }

    @Test
    fun networkOnlyDetailEmitsLoadingThenTheArtistAndPersistsNothing() = runTest {
        val h = Harness(this, serverIds = emptySet())
        h.sessionApi.artistHandler = { artistDetailCall("x", listOf("al1", "al2")) }

        val details = h.collect(h.repo.observeArtistDetail("x"))
        advanceUntilIdle()

        assertEquals(listOf(AlbumsState.LOADING, AlbumsState.AVAILABLE), details.map { it.albumsState })
        assertEquals(listOf("al1", "al2"), details.last().albums.map { it.id })
        assertEquals("x", details.last().artist!!.id)
        assertEquals(0, h.artistDao.writeCalls)
        assertEquals(0, h.albumDao.writeCalls)
        assertEquals(0, h.tx.runs)
        assertTrue(h.events.isEmpty())
        assertEquals(0, h.api.totalCalls)
    }

    @Test
    fun networkOnlyDetailMapsFailuresAndCode70() = runTest {
        val h = Harness(this, serverIds = emptySet())
        h.sessionApi.artistHandler = { networkFailure() }
        val failed = h.collect(h.repo.observeArtistDetail("x"))
        advanceUntilIdle()
        assertEquals(AlbumsState.UNAVAILABLE, failed.last().albumsState)

        h.sessionApi.artistHandler = { subsonicFailureCall(70) }
        val gone = h.collect(h.repo.observeArtistDetail("y"))
        advanceUntilIdle()
        assertEquals(AlbumsState.REMOVED, gone.last().albumsState)
        assertEquals(0, h.artistDao.writeCalls)
        assertEquals(0, h.albumDao.writeCalls)
    }

    // -------------------------------------------------------------------------------- refreshArtistIndex

    @Test
    fun refreshArtistIndexDelegatesToTheSynchronizerInCachedMode() = runTest {
        val h = Harness(this)
        h.seedFreshIndex("A", "a1")
        h.api.artistsHandler = { artistIndexCall(listOf(listOf("a1", "a2")), lastModified = 7L) }

        assertEquals(
            "fresh data and no force: the synchronizer skips",
            SyncOutcome.Skipped("fresh"),
            h.repo.refreshArtistIndex(force = false),
        )
        assertEquals(0, h.api.artistsFolders.size)

        assertEquals(SyncOutcome.Success, h.repo.refreshArtistIndex(force = true))
        assertEquals(1, h.api.artistsFolders.size)
        assertEquals(setOf("a1", "a2"), h.artistDao.artists.keys.map { it.second }.toSet())
    }

    // -------------------------------------------------------------------------------- Library tab sample

    private val manyIds = (1..30).map { "a%02d".format(it) }.toTypedArray()

    @Test
    fun sampleIsPickedFromTheCacheAndCappedAtTheRequestedSize() = runTest {
        val h = Harness(this)
        h.seedFreshIndex("A", *manyIds)

        val samples = h.collect(h.repo.observeIndexSample(10, seed = 7L))
        advanceUntilIdle()

        val last = samples.last()
        assertEquals(10, last.artists.size)
        assertEquals("no duplicates", 10, last.artists.map { it.id }.toSet().size)
        assertTrue(last.artists.all { it.id in manyIds })
        assertTrue(last.settled)
        assertFalse(last.loadFailed)
        assertEquals("fresh cache: the sample makes no remote call", 0, h.api.totalCalls)
    }

    @Test
    fun aSmallIndexIsReturnedWhole() = runTest {
        val h = Harness(this)
        h.seedFreshIndex("A", "a1", "a2", "a3")

        val samples = h.collect(h.repo.observeIndexSample(10, seed = 1L))
        advanceUntilIdle()

        assertEquals(setOf("a1", "a2", "a3"), samples.last().artists.map { it.id }.toSet())
    }

    @Test
    fun theSamePickIsKeptWhenOnlyTheSyncStateChanges() = runTest {
        val h = Harness(this)
        h.seedIndex("A", *manyIds)
        h.seedState("A", SyncResource.ARTIST_INDEX, "all", lastSuccessAgo = 13 * hour)
        h.api.artistsHandler = { networkFailure() }

        val samples = h.collect(h.repo.observeIndexSample(10, seed = 3L))
        advanceUntilIdle()

        // The sync went refreshing -> failed (state-only changes): the artists are the same ones,
        // and only the failure flag made a new emission.
        assertTrue(samples.size <= 2)
        val ids = samples.map { s -> s.artists.map { it.id } }.toSet()
        assertEquals("one pick for every state", 1, ids.size)
        assertTrue(samples.last().loadFailed)
        assertEquals(10, samples.last().artists.size)
    }

    @Test
    fun theSamePickIsKeptWhenTheFlowIsCollectedAgainWithTheSameSeed() = runTest {
        val h = Harness(this)
        h.seedFreshIndex("A", *manyIds)

        val first = h.collect(h.repo.observeIndexSample(10, seed = 42L))
        advanceUntilIdle()
        val second = h.collect(h.repo.observeIndexSample(10, seed = 42L))
        advanceUntilIdle()
        val third = h.collect(h.repo.observeIndexSample(10, seed = 43L))
        advanceUntilIdle()

        assertEquals(first.last().artists.map { it.id }, second.last().artists.map { it.id })
        assertTrue("another seed reshuffles", first.last().artists.map { it.id } != third.last().artists.map { it.id })
    }

    @Test
    fun theSampleIsPickedAgainWhenTheCachedListChanges() = runTest {
        val h = Harness(this)
        // No larger than the sample size, so every cached artist is in the sample.
        h.seedFreshIndex("A", "a1", "a2", "a3")

        val samples = h.collect(h.repo.observeIndexSample(10, seed = 5L))
        advanceUntilIdle()
        assertEquals(setOf("a1", "a2", "a3"), samples.last().artists.map { it.id }.toSet())

        h.seedIndex("A", "new1")
        advanceTimeBy(1_000)
        advanceUntilIdle()

        assertEquals(setOf("a1", "a2", "a3", "new1"), samples.last().artists.map { it.id }.toSet())
    }

    @Test
    fun aPersistedErrorIsNotAFailureWhileASyncIsRunning() = runTest {
        val h = Harness(this)
        h.seedIndex("A", "a1", "a2")
        h.seedState("A", SyncResource.ARTIST_INDEX, "all", lastSuccessAgo = 13 * hour, error = "NETWORK")
        h.api.artistsHandler = { FakeCall() } // never answers: the sync stays in flight

        val samples = h.collect(h.repo.observeIndexSample(10, seed = 1L))
        runCurrent()

        assertEquals(1, h.api.artistsFolders.size)
        assertEquals(setOf("a1", "a2"), samples.last().artists.map { it.id }.toSet())
        assertFalse("the error is from an earlier attempt", samples.last().loadFailed)
    }

    @Test
    fun theErrorComesBackWhenTheRefreshFailsAgain() = runTest {
        val h = Harness(this)
        h.seedIndex("A", "a1", "a2")
        h.seedState("A", SyncResource.ARTIST_INDEX, "all", lastSuccessAgo = 13 * hour, error = "NETWORK")
        h.api.artistsHandler = { networkFailure() }

        val samples = h.collect(h.repo.observeIndexSample(10, seed = 1L))
        advanceUntilIdle()

        assertTrue(samples.last().loadFailed)
        assertEquals(2, samples.last().artists.size)
    }

    @Test
    fun theErrorIsGoneWhenTheRefreshSucceeds() = runTest {
        val h = Harness(this)
        h.seedIndex("A", "a1", "a2")
        h.seedState("A", SyncResource.ARTIST_INDEX, "all", lastSuccessAgo = 13 * hour, error = "NETWORK")
        h.api.artistsHandler = { artistIndexCall(listOf(listOf("a1", "a2")), lastModified = 3L) }

        val samples = h.collect(h.repo.observeIndexSample(10, seed = 1L))
        advanceUntilIdle()

        assertEquals(1, h.api.artistsFolders.size)
        assertFalse(samples.last().loadFailed)
        assertTrue(samples.last().settled)
    }

    @Test
    fun anEmptyCacheWithAnErrorIsSettledAndFailed() = runTest {
        val h = Harness(this)
        h.api.artistsHandler = { networkFailure() }

        val samples = h.collect(h.repo.observeIndexSample(10, seed = 1L))
        advanceUntilIdle()

        assertEquals(ArtistSample(emptyList(), loadFailed = true, settled = true), samples.last())
    }

    @Test
    fun anAuthErrorCountsAsAFailureToo() = runTest {
        val h = Harness(this)
        h.seedIndex("A", "a1")
        h.seedState("A", SyncResource.ARTIST_INDEX, "all", lastSuccessAgo = 1_000L, error = "AUTH")

        val samples = h.collect(h.repo.observeIndexSample(10, seed = 1L))
        advanceUntilIdle()

        assertTrue(samples.last().loadFailed)
        assertEquals(listOf("a1"), samples.last().artists.map { it.id })
    }

    @Test
    fun anEmptyCacheIsNotSettledWhileTheFirstLoadRuns() = runTest {
        val h = Harness(this)
        h.api.artistsHandler = { FakeCall() } // never answers

        val samples = h.collect(h.repo.observeIndexSample(10, seed = 1L))
        runCurrent()

        assertEquals(ArtistSample(emptyList(), loadFailed = false, settled = false), samples.last())
    }

    @Test
    fun anEmptyIndexTheServerAnsweredIsSettledWithoutFailure() = runTest {
        val h = Harness(this)
        h.api.artistsHandler = { artistIndexCall(emptyList(), lastModified = 1L) }

        val samples = h.collect(h.repo.observeIndexSample(10, seed = 1L))
        advanceUntilIdle()

        assertEquals(ArtistSample(emptyList(), loadFailed = false, settled = true), samples.last())
    }

    @Test
    fun noSessionSampleIsSettledAndEmpty() = runTest {
        val h = Harness(this, activeId = null)

        val samples = h.collect(h.repo.observeIndexSample(10, seed = 1L))
        advanceUntilIdle()

        assertEquals(ArtistSample(emptyList(), loadFailed = false, settled = true), samples.last())
    }

    @Test
    fun networkOnlySampleComesFromTheSessionAndPersistsNothing() = runTest {
        val h = Harness(this, serverIds = emptySet(), activeId = "A")
        h.sessionApi.artistsHandler = { artistIndexCall(listOf(manyIds.toList())) }

        val samples = h.collect(h.repo.observeIndexSample(10, seed = 9L))
        advanceUntilIdle()

        assertFalse("not settled before the answer", samples.first().settled)
        assertEquals(10, samples.last().artists.size)
        assertTrue(samples.last().settled)
        assertEquals(0, h.artistDao.writeCalls)
    }

    @Test
    fun networkOnlySampleFailureIsFailedAndSettled() = runTest {
        val h = Harness(this, offlineEnabled = false)
        h.sessionApi.artistsHandler = { networkFailure() }

        val samples = h.collect(h.repo.observeIndexSample(10, seed = 9L))
        advanceUntilIdle()

        assertEquals(ArtistSample(emptyList(), loadFailed = true, settled = true), samples.last())
    }

    // -------------------------------------------------------------------------------- Java bridges

    @Test
    fun indexSampleLiveDataBridgesTheFlowAndRefreshArtistIndexAsyncForcesASync() = runTest {
        val h = Harness(this)
        h.seedFreshIndex("A", "a1", "a2")
        h.api.artistsHandler = { artistIndexCall(listOf(listOf("a1", "a2", "a3")), lastModified = 2L) }

        val seen = mutableListOf<ArtistSample>()
        h.repo.indexSampleLiveData(10, 1L).observeForever { seen += it }
        advanceUntilIdle()
        assertEquals(setOf("a1", "a2"), seen.last().artists.map { it.id }.toSet())

        h.repo.refreshArtistIndexAsync(force = true)
        assertEquals("nothing runs before the scope gets to run", 0, h.api.artistsFolders.size)
        advanceTimeBy(1_000)
        advanceUntilIdle()

        assertEquals(setOf("a1", "a2", "a3"), seen.last().artists.map { it.id }.toSet())
    }

    @Test
    fun refreshArtistAsyncRunsInTheRepositoryScope() = runTest {
        val h = Harness(this)
        h.api.artistHandler = { artistDetailCall("x", listOf("al1")) }

        h.repo.refreshArtistAsync("x")
        assertEquals("nothing runs before the scope gets to run", 0, h.api.artistIds.size)
        advanceUntilIdle()

        assertEquals(listOf("x"), h.api.artistIds)
        assertEquals(1, h.artistDao.artists.size)
    }

    @Test
    fun refreshArtistForcedAsyncIgnoresFreshnessAndReportsTheOutcomeOnTheMainDispatcher() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "al1")
        h.seedState("A", SyncResource.ARTIST_DETAIL, "x", lastSuccessAgo = hour) // fresh: a normal refresh is skipped
        h.api.artistHandler = { artistDetailCall("x", listOf("al1", "al2")) }
        val outcomes = mutableListOf<SyncOutcome>()

        h.repo.refreshArtistForcedAsync("x") { outcomes += it }
        assertEquals("nothing runs before the scope gets to run", 0, h.api.artistIds.size)
        advanceUntilIdle()

        assertEquals("a forced refresh asks the server although the copy is fresh", listOf("x"), h.api.artistIds)
        assertEquals(listOf<SyncOutcome>(SyncOutcome.Success), outcomes)
    }

    @Test
    fun refreshArtistForcedAsyncIgnoresTheFailureCooldown() = runTest {
        val h = Harness(this)
        h.api.artistHandler = { FakeCall(failure = IOException("offline")) }
        assertTrue(h.repo.refreshArtist("x", force = false) is SyncOutcome.Failed) // starts the cool-down
        h.api.artistHandler = { artistDetailCall("x", listOf("al1")) }
        val outcomes = mutableListOf<SyncOutcome>()

        h.repo.refreshArtistForcedAsync("x") { outcomes += it }
        advanceUntilIdle()

        assertEquals(listOf<SyncOutcome>(SyncOutcome.Success), outcomes)
    }

    @Test
    fun refreshArtistForcedAsyncReportsAFailureAndKeepsTheCachedRows() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "al1")
        h.seedState("A", SyncResource.ARTIST_DETAIL, "x", lastSuccessAgo = hour)
        h.api.artistHandler = { FakeCall(failure = IOException("offline")) }
        val outcomes = mutableListOf<SyncOutcome>()

        h.repo.refreshArtistForcedAsync("x") { outcomes += it }
        advanceUntilIdle()

        assertEquals(1, outcomes.size)
        assertTrue(outcomes.single() is SyncOutcome.Failed)
        assertEquals(1, h.artistDao.artists.size)
        assertEquals(1, h.albumDao.albums.size)
    }

    @Test
    fun refreshArtistForcedAsyncReportsAnArtistTheServerHasRemoved() = runTest {
        val h = Harness(this)
        h.api.artistHandler = { subsonicFailureCall(70) }
        val outcomes = mutableListOf<SyncOutcome>()

        h.repo.refreshArtistForcedAsync("x") { outcomes += it }
        advanceUntilIdle()

        assertEquals(listOf("A" to "x"), h.artistDao.cascades)
        assertEquals(listOf<SyncOutcome>(SyncOutcome.Failed(com.gesaracino.cithara.library.remote.RemoteError.Subsonic(70))), outcomes)
    }

    @Test
    fun refreshArtistForcedAsyncReportsASkippedRefresh() = runTest {
        val h = Harness(this, activeId = null)
        val outcomes = mutableListOf<SyncOutcome>()

        h.repo.refreshArtistForcedAsync("x") { outcomes += it }
        advanceUntilIdle()

        assertEquals(listOf<SyncOutcome>(SyncOutcome.Skipped("no-session")), outcomes)
    }

    @Test
    fun artistDetailLiveDataBridgesTheFlow() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "al1")
        h.seedState("A", SyncResource.ARTIST_DETAIL, "x", lastSuccessAgo = hour)

        val seen = mutableListOf<ArtistDetail>()
        h.repo.artistDetailLiveData("x").observeForever { seen += it }
        advanceUntilIdle()

        assertEquals(AlbumsState.AVAILABLE, seen.last().albumsState)
        assertEquals(listOf("al1"), seen.last().albums.map { it.id })
    }

    // -------------------------------------------------------------------------------- cached artist (AOS-15)

    private fun Harness.cachedArtist(artistId: String = "x"): List<ArtistID3?> {
        val out = Delivered<ArtistID3?>()
        repo.cachedArtistAsync(artistId, out.consumer)
        testScope.testScheduler.advanceUntilIdle()
        return out.calls
    }

    @Test
    fun cachedArtistIsTheSavedOneMappedAsTheArtistPageMapsIt() = runTest {
        val h = Harness(this)
        h.artistDao.upsertArtists(
            listOf(ArtistID3(id = "x", name = "Artist X", coverArtId = "cov", albumCount = 3).toEntity("A", 1L)),
        )
        val before = h.activity()
        val artistWrites = h.artistDao.writeCalls
        val out = Delivered<ArtistID3?>()

        h.repo.cachedArtistAsync("x", out.consumer)
        assertTrue("nothing is delivered before the scope runs", out.calls.isEmpty())
        advanceUntilIdle()

        val artist = out.calls.single()!!
        assertEquals("x", artist.id)
        assertEquals("Artist X", artist.name)
        assertEquals("cov", artist.coverArtId)
        assertEquals(3, artist.albumCount)
        assertEquals("read-only", before, h.activity())
        assertEquals("nothing written", artistWrites, h.artistDao.writeCalls)
    }

    @Test
    fun cachedArtistWithNothingSavedIsNull() = runTest {
        val h = Harness(this)
        val before = h.activity()

        assertEquals(listOf<ArtistID3?>(null), h.cachedArtist("missing"))
        assertEquals("read-only", before, h.activity())
    }

    @Test
    fun cachedArtistNeverComesFromAnotherServer() = runTest {
        val h = Harness(this, serverIds = setOf("A", "B"), activeId = "B")
        h.seedIndex("A", "x") // only server A has the artist

        assertEquals(listOf<ArtistID3?>(null), h.cachedArtist("x"))

        h.seedIndex("B", "x", label = "B")
        assertEquals("B-x", h.cachedArtist("x").single()!!.name)
    }

    @Test
    fun cachedArtistWithoutAnActiveServerIsNull() = runTest {
        val h = Harness(this, activeId = null)
        h.seedIndex("A", "x")

        assertEquals(listOf<ArtistID3?>(null), h.cachedArtist("x"))
    }

    @Test
    fun cachedArtistWithTheKillSwitchOffIsNull() = runTest {
        val h = Harness(this, offlineEnabled = false)
        h.seedIndex("A", "x")
        val before = h.activity()

        assertEquals(listOf<ArtistID3?>(null), h.cachedArtist("x"))
        assertEquals(before, h.activity())
    }

    // -------------------------------------------------------------------------------- cached artist songs

    private class Delivered<T> {
        val calls = mutableListOf<T>()
        val consumer = java.util.function.Consumer<T> { calls += it }
    }

    private fun song(id: String, track: Int, artistId: String? = "x", artist: String? = "A-x") =
        Child(id = id, title = "Title $id", track = track, artistId = artistId, artist = artist)

    /** Writes and remote calls so far: DAO writes, transactions and API calls. */
    private fun Harness.activity() =
        listOf(albumDao.writeCalls, songDao.writeCalls, tx.runs, api.totalCalls, sessionApi.totalCalls)

    private fun Harness.cachedSongs(
        artistId: String = "x",
        name: String? = null,
        limit: Int = 0,
    ): List<List<Child>> {
        val out = Delivered<List<Child>>()
        repo.cachedArtistSongsAsync(artistId, name, limit, out.consumer)
        testScope.testScheduler.advanceUntilIdle()
        return out.calls
    }

    @Test
    fun cachedArtistSongsFollowTheAlbumListThenTheTrackOrderWithoutWriting() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "al2", "al1")
        h.seedSongs("A", "al1", song("a2", 2), song("a1", 1))
        h.seedSongs("A", "al2", song("b2", 2), song("b1", 1))
        val out = Delivered<List<Child>>()
        val before = h.activity()

        h.repo.cachedArtistSongsAsync("x", null, 0, out.consumer)
        assertTrue("nothing is delivered before the scope runs", out.calls.isEmpty())
        advanceUntilIdle()

        assertEquals(1, out.calls.size)
        assertEquals(listOf("b1", "b2", "a1", "a2"), out.calls.single().map { it.id })
        // The list is the caller's own: reordering it must be possible.
        java.util.Collections.shuffle(out.calls.single())
        assertEquals(before, h.activity())
    }

    @Test
    fun cachedArtistSongsDropTheTracksOfOtherArtists() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "al1", "comp")
        h.seedSongs("A", "al1", song("a1", 1))
        h.seedSongs(
            "A", "comp",
            song("c1", 1, artistId = "other", artist = "Other"),
            song("c2", 2, artistId = "x", artist = "Other"),
            song("c3", 3, artistId = null, artist = "a-X"),
            song("c4", 4, artistId = null, artist = null),
        )

        val delivered = h.cachedSongs(artistId = "x", name = "A-x")

        assertEquals(listOf("a1", "c2", "c3"), delivered.single().map { it.id })
    }

    @Test
    fun aNullNameUsesTheCachedArtistsName() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "comp")
        h.seedSongs(
            "A", "comp",
            song("n1", 1, artistId = null, artist = "a-x"),
            song("n2", 2, artistId = null, artist = "Other"),
            song("n3", 3, artistId = "other", artist = "Other"),
        )

        val delivered = h.cachedSongs(name = null)

        assertEquals(listOf("n1"), delivered.single().map { it.id })
    }

    @Test
    fun anExplicitNameWinsOverTheCachedOne() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "comp")
        h.seedSongs("A", "comp", song("n1", 1, artistId = null, artist = "A-x"), song("n2", 2, artistId = null, artist = "Given"))

        val delivered = h.cachedSongs(name = "Given")

        assertEquals(listOf("n2"), delivered.single().map { it.id })
    }

    @Test
    fun aPositiveLimitReturnsDistinctSongsOfTheCachedSet() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "al1", "al2")
        h.seedSongs("A", "al1", song("a1", 1), song("a2", 2), song("a3", 3))
        h.seedSongs("A", "al2", song("b1", 1), song("b2", 2))
        val all = setOf("a1", "a2", "a3", "b1", "b2")

        val three = h.cachedSongs(limit = 3).single().map { it.id }
        val ten = h.cachedSongs(limit = 10).single().map { it.id }

        assertEquals(3, three.size)
        assertEquals(3, three.toSet().size)
        assertTrue(all.containsAll(three))
        assertEquals(5, ten.size)
        assertEquals(all, ten.toSet())
    }

    @Test
    fun aLimitOfZeroOrLessReturnsEverySong() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "al1")
        h.seedSongs("A", "al1", song("a1", 1), song("a2", 2), song("a3", 3))

        assertEquals(listOf("a1", "a2", "a3"), h.cachedSongs(limit = 0).single().map { it.id })
        assertEquals(listOf("a1", "a2", "a3"), h.cachedSongs(limit = -1).single().map { it.id })
    }

    @Test
    fun anAlbumWithoutCachedTracksContributesNothing() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "al1", "al2")
        h.seedSongs("A", "al2", song("b1", 1))

        assertEquals(listOf("b1"), h.cachedSongs().single().map { it.id })
    }

    @Test
    fun anAlbumWhoseFetchNeverSucceededContributesNothingEvenWithTrackRowsDv3() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "opened", "neverOpened", "failed")
        h.seedSongs("A", "opened", song("a1", 1))
        // Starred songs of albums that were never opened online: partial rows.
        h.seedPartialSongs("A", "neverOpened", song("starred1", 3))
        h.seedPartialSongs("A", "failed", song("starred2", 1))
        h.seedState("A", SyncResource.ALBUM_DETAIL, "failed", lastSuccessAgo = null, lastAttemptAgo = hour, error = "NETWORK")
        val before = h.activity()

        assertEquals(listOf("a1"), h.cachedSongs().single().map { it.id })
        assertEquals(listOf("a1"), h.cachedSongs(limit = 10).single().map { it.id })
        assertEquals(before, h.activity())
    }

    @Test
    fun anAlbumOfStaleButSucceededDetailStillContributesDv3() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "al1")
        h.seedPartialSongs("A", "al1", song("a1", 1))
        h.seedState("A", SyncResource.ALBUM_DETAIL, "al1", lastSuccessAgo = 40 * hour, error = "NETWORK")

        assertEquals(listOf("a1"), h.cachedSongs().single().map { it.id })
    }

    @Test
    fun cachedArtistSongsWithoutAnArtistAlbumListAreEmpty() = runTest {
        val h = Harness(this)
        // Songs of an album exist, but no `artist|x` list points to it.
        h.seedSongs("A", "al1", song("a1", 1))
        val before = h.activity()

        assertEquals(listOf(emptyList<Child>()), h.cachedSongs())
        assertEquals(before, h.activity())
    }

    @Test
    fun cachedArtistSongsWithoutAnActiveServerAreEmpty() = runTest {
        val h = Harness(this, activeId = null)
        h.seedArtistWithAlbums("A", "x", "al1")
        h.seedSongs("A", "al1", song("a1", 1))

        assertEquals(listOf(emptyList<Child>()), h.cachedSongs())
    }

    @Test
    fun cachedArtistSongsWithTheKillSwitchOffAreEmpty() = runTest {
        val h = Harness(this, offlineEnabled = false)
        h.seedArtistWithAlbums("A", "x", "al1")
        h.seedSongs("A", "al1", song("a1", 1))

        assertEquals(listOf(emptyList<Child>()), h.cachedSongs())
    }

    @Test
    fun aReadFailureIsDeliveredAsEmpty() = runTest {
        val h = Harness(this, songDaoFor = { real ->
            object : LibrarySongDao by real {
                override fun observeAlbumTracks(serverId: String, albumId: String) =
                    kotlinx.coroutines.flow.flow<List<com.gesaracino.cithara.database.library.dao.LibrarySongWithRating>> {
                        throw IllegalStateException("injected read failure")
                    }
            }
        })
        h.seedArtistWithAlbums("A", "x", "al1")
        h.seedSongs("A", "al1", song("a1", 1))

        assertEquals(listOf(emptyList<Child>()), h.cachedSongs())
    }

    @Test
    fun cachedArtistSongsReadOnlyTheActiveServersPartition() = runTest {
        val h = Harness(this, serverIds = setOf("A", "B"), activeId = "B")
        h.seedArtistWithAlbums("A", "x", "al1")
        h.seedSongs("A", "al1", song("fromA", 1))
        h.seedArtistWithAlbums("B", "x", "al1")
        h.seedSongs("B", "al1", song("fromB", 1, artist = "B-x"))

        val delivered = h.cachedSongs()

        assertEquals(listOf("fromB"), delivered.single().map { it.id })
    }

    @Test
    fun cachedArtistSongsOfAServerWithoutThatArtistAreEmpty() = runTest {
        val h = Harness(this, serverIds = setOf("A", "B"), activeId = "B")
        h.seedArtistWithAlbums("A", "x", "al1")
        h.seedSongs("A", "al1", song("fromA", 1))

        assertEquals(listOf(emptyList<Child>()), h.cachedSongs())
    }

    @Test
    fun theAlbumsListKeyIsTheArtistPrefixedId() {
        assertEquals("artist|ar-1", ArtistLibraryRepository.albumsListKey("ar-1"))
    }

    @Test
    fun suspendingCachedArtistSongsFollowTheSameRulesAsTheBridge() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "al2", "al1", "al3")
        h.seedSongs("A", "al1", song("a1", 1))
        h.seedSongs("A", "al2", song("b1", 1), song("o1", 2, artistId = "other", artist = "Other"))
        h.seedPartialSongs("A", "al3", song("starred-only", 1)) // no detail success: not the album (D-3)
        val before = h.activity()

        assertEquals(listOf("b1", "a1"), h.repo.cachedArtistSongs("x", null, 0).map { it.id })
        assertEquals(2, h.repo.cachedArtistSongs("x", null, 5).size)
        assertEquals(1, h.repo.cachedArtistSongs("x", null, 1).size)
        assertEquals("read-only", before, h.activity())
    }

    @Test
    fun cachedArtistAlbumIdsFollowTheStoredListAndAreEmptyWithoutOne() = runTest {
        val h = Harness(this)
        h.seedArtistWithAlbums("A", "x", "al2", "al1")
        h.seedArtistWithAlbums("B", "x", "alB")
        val before = h.activity()

        assertEquals(listOf("al2", "al1"), h.repo.cachedArtistAlbumIds("x"))
        assertEquals(emptyList<String>(), h.repo.cachedArtistAlbumIds("unknown"))
        assertEquals("read-only", before, h.activity())

        assertEquals(emptyList<String>(), Harness(this, activeId = null).repo.cachedArtistAlbumIds("x"))
        assertEquals(emptyList<String>(), Harness(this, offlineEnabled = false).repo.cachedArtistAlbumIds("x"))
    }

    // -------------------------------------------------------------------------------- reconnect (P6-T4)

    private fun Harness.goOffline() {
        disconnected = true
        offline.connectedChanged(false)
        testScope.testScheduler.advanceUntilIdle()
    }

    private fun Harness.comeBack() {
        disconnected = false
        offline.connectedChanged(true)
        testScope.testScheduler.advanceUntilIdle()
    }

    @Test
    fun offlineIndexBindWaitsForReconnectInBothModes() = runTest {
        for (cached in listOf(true, false)) {
            val h = Harness(this, offlineEnabled = cached)
            h.api.artistsHandler = { artistIndexCall(listOf(listOf("a1"))) }
            h.sessionApi.artistsHandler = { artistIndexCall(listOf(listOf("a1"))) }
            h.goOffline()
            h.collect(h.repo.observeArtistIndex(h.reload))
            advanceUntilIdle()
            assertEquals(0, h.api.artistsFolders.size + h.sessionApi.artistsFolders.size)
            h.comeBack()
            assertEquals(1, h.api.artistsFolders.size + h.sessionApi.artistsFolders.size)
        }
    }

    @Test
    fun aFailedArtistIndexIsForcedPastTheCooldownWhenOfflineModeEnds() = runTest {
        val h = Harness(this)
        h.seedIndex("A", "a1")
        h.seedState("A", SyncResource.ARTIST_INDEX, "all", lastSuccessAgo = null, lastAttemptAgo = 1_000L, error = "network")
        h.api.artistsHandler = { artistIndexCall(listOf(listOf("a1", "a2"))) }
        h.goOffline()

        h.collect(h.repo.observeArtistIndex(h.reload))
        advanceUntilIdle()
        assertEquals("the normal sync is inside the cool-down", 0, h.api.artistsFolders.size)

        h.comeBack()

        assertEquals("one forced request", 1, h.api.artistsFolders.size)
    }

    @Test
    fun aFailedArtistDetailIsForcedWhenOfflineModeEnds() = runTest {
        val h = Harness(this)
        h.seedState("A", SyncResource.ARTIST_DETAIL, "x", lastSuccessAgo = null, lastAttemptAgo = 1_000L, error = "network")
        h.api.artistHandler = { artistDetailCall("x", listOf("al1")) }
        h.goOffline()

        h.collect(h.repo.observeArtistDetail("x"))
        advanceUntilIdle()
        assertEquals(0, h.api.artistIds.size)

        h.comeBack()

        assertEquals(listOf("x"), h.api.artistIds)
    }

    @Test
    fun aHealthyFreshArtistKeyMakesNoRequestWhenOfflineModeEnds() = runTest {
        val h = Harness(this)
        h.seedFreshIndex("A", "a1")
        h.seedState("A", SyncResource.ARTIST_DETAIL, "x", lastSuccessAgo = hour)
        h.goOffline()

        h.collect(h.repo.observeArtistIndex(h.reload))
        h.collect(h.repo.observeArtistDetail("x"))
        advanceUntilIdle()
        h.comeBack()

        assertEquals(0, h.api.totalCalls)
    }

    @Test
    fun anArtistFlowThatIsNoLongerCollectedMakesNoRequestWhenOfflineModeEnds() = runTest {
        val h = Harness(this)
        h.seedState("A", SyncResource.ARTIST_DETAIL, "x", lastSuccessAgo = null, lastAttemptAgo = 1_000L, error = "network")
        h.api.artistHandler = { artistDetailCall("x", listOf("al1")) }
        h.goOffline()
        val job = launch { h.repo.observeArtistDetail("x").collect { } }
        advanceUntilIdle()

        job.cancel()
        advanceUntilIdle()
        h.comeBack()

        assertEquals(0, h.api.artistIds.size)
    }
}
