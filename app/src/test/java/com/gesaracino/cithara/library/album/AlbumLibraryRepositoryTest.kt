package com.gesaracino.cithara.library.album

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.map
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.core.network.ReconnectCounter
import com.gesaracino.cithara.database.dao.DownloadDao
import com.gesaracino.cithara.database.library.dao.YearRange
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.database.library.entity.LibraryAlbumEntity
import com.gesaracino.cithara.database.library.entity.LibraryAlbumListEntryEntity
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import com.gesaracino.cithara.library.fakes.FakeLibraryAlbumDao
import com.gesaracino.cithara.library.fakes.FakeLibraryMaintenanceDao
import com.gesaracino.cithara.library.fakes.FakeLibrarySongDao
import com.gesaracino.cithara.library.fakes.FakeLibrarySyncStateDao
import com.gesaracino.cithara.library.fakes.FakeRemoteProvider
import com.gesaracino.cithara.library.fakes.FakeServerDao
import com.gesaracino.cithara.library.fakes.PassThroughTransactionRunner
import com.gesaracino.cithara.library.fakes.ScriptedLibraryApi
import com.gesaracino.cithara.library.fakes.albumDetailCall
import com.gesaracino.cithara.library.fakes.albumPageCall
import com.gesaracino.cithara.library.fakes.albumsCall
import com.gesaracino.cithara.library.fakes.subsonicFailureCall
import com.gesaracino.cithara.library.remote.FakeCall
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.server.LibraryCacheCleaner
import com.gesaracino.cithara.library.sync.Freshness
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.ItemGenre
import com.gesaracino.cithara.testutil.MainDispatcherRule
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.ui.section.SectionStateLiveData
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import retrofit2.Call
import retrofit2.Callback
import java.io.IOException
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * [AlbumLibraryRepository] over fake DAOs and a scripted API, on virtual time. The 300 ms
 * catalogue debounce is advanced explicitly. Data correctness against real Room is covered by
 * `AlbumDetailRefreshTest` and `AlbumCatalogueSyncIntegrationTest`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AlbumLibraryRepositoryTest {
    @get:Rule(order = 0) val instantTaskRule = InstantTaskExecutorRule()
    @get:Rule(order = 1) val mainRule = MainDispatcherRule()

    private val base = 10_000_000_000L
    private val hour = TimeUnit.HOURS.toMillis(1)
    private val listKey = AlbumCatalogueSynchronizer.listKey("all")
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    private inner class Harness(
        val testScope: TestScope,
        serverIds: Set<String> = setOf("A"),
        activeId: String? = "A",
        offlineEnabled: Boolean = true,
        /** The completed downloads every album of the active server has (none: no download DAO). */
        downloads: List<Child> = emptyList(),
    ) {
        /** `(serverId, albumId)` of every read of the saved songs of an album. */
        val downloadAsks = mutableListOf<Pair<String, String>>()
        val downloadDao: DownloadDao? = if (downloads.isEmpty()) null else org.mockito.Mockito.mock(DownloadDao::class.java).also { dao ->
            org.mockito.Mockito.`when`(dao.getCompletedByAlbumSync(org.mockito.kotlin.any(), org.mockito.kotlin.any())).thenAnswer {
                downloadAsks += (it.arguments[0] as String) to (it.arguments[1] as String)
                downloads.map { child -> Download(child, "A") }
            }
        }
        val dispatcher: CoroutineDispatcher = StandardTestDispatcher(testScope.testScheduler)
        val dispatchers = object : DispatcherProvider {
            override val main = dispatcher
            override val default = dispatcher
            override val io = dispatcher
        }

        /** The server-bound API behind the sync (cached mode). */
        val api = ScriptedLibraryApi()

        /** The session API (network-only mode). */
        val sessionApi = ScriptedLibraryApi()
        val albumDao = FakeLibraryAlbumDao()
        val songDao = FakeLibrarySongDao()
        val serverDao = FakeServerDao(*serverIds.toTypedArray())
        val stateDao = FakeLibrarySyncStateDao()
        val tx = PassThroughTransactionRunner()
        val provider = FakeRemoteProvider(api, serverIds)
        var clockOffset = 0L

        /** The selected music folder, as read by the repository and the list synchroniser. */
        var folderId: String? = null

        /** The current year, as the list synchroniser reads it for the new releases. */
        var year = 2026
        val clock: () -> Long = { base + testScope.testScheduler.currentTime + clockOffset }
        val store = SyncStateStore(stateDao, clock)
        val active = MutableStateFlow(activeId)
        val appScope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes += it }
        private val collectScope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes += it }
        val coordinator = SyncCoordinator(appScope)
        val synchronizer = AlbumCatalogueSynchronizer(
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
        )
        val listSynchronizer = AlbumListSynchronizer(
            albumDao = albumDao,
            serverDao = serverDao,
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = coordinator,
            remoteFactory = provider,
            tx = tx,
            folderIdFor = { folderId },
            currentYear = { year },
            dispatchers = dispatchers,
            clock = clock,
        )
        val offline = ReconnectCounter()
        var disconnected = false

        /** Whether the device has no network; while unset it is [disconnected], as the offline mode says it. */
        var noNetwork: Boolean? = null
        val repo = AlbumLibraryRepository(
            albumDao = albumDao,
            songDao = songDao,
            serverDao = serverDao,
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = coordinator,
            synchronizer = synchronizer,
            listSynchronizer = listSynchronizer,
            remoteFactory = provider,
            tx = tx,
            activeServerId = active,
            folderIdFor = { folderId },
            sessionRemote = { LibraryRemoteDataSource(sessionApi) },
            currentServerId = { active.value },
            offlineEnabled = offlineEnabled,
            scope = appScope,
            dispatchers = dispatchers,
            clock = clock,
            reconnects = offline.count,
            isOffline = { disconnected },
            hasNoNetwork = { noNetwork ?: disconnected },
            downloadDao = downloadDao,
        )
        val reload = MutableSharedFlow<Unit>(replay = 1).apply { tryEmit(Unit) }

        val catalogueKey = { serverId: String -> SyncKey(serverId, SyncResource.ALBUM_CATALOGUE, "all") }

        fun <T> collect(flow: Flow<T>): MutableList<T> {
            val out = mutableListOf<T>()
            // Not backgroundScope: advanceUntilIdle() does not run background-only work.
            collectScope.launch { flow.collect { out += it } }
            return out
        }

        suspend fun seedCatalogue(serverId: String, vararg ids: String, label: String = serverId) {
            ids.forEachIndexed { index, id ->
                albumDao.upsertAlbums(listOf(entity(serverId, id, "$label-$id")))
                albumDao.upsertEntries(listOf(LibraryAlbumListEntryEntity(serverId, listKey, id, index, 1L)))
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

        suspend fun seedFreshCatalogue(serverId: String, vararg ids: String) {
            seedCatalogue(serverId, *ids)
            seedState(serverId, SyncResource.ALBUM_CATALOGUE, "all", lastSuccessAgo = hour)
        }

        suspend fun seedAlbumWithTracks(serverId: String, albumId: String, vararg trackIds: String) {
            albumDao.upsertAlbums(listOf(entity(serverId, albumId, "$serverId-$albumId")))
            songDao.upsertSongs(trackIds.mapIndexed { i, t ->
                Child(id = t, title = "Track $t", track = i + 1).toSongEntity(serverId, albumId, 1L)
            })
        }
    }

    private fun entity(serverId: String, id: String, name: String): LibraryAlbumEntity =
        AlbumID3(id = id, name = name).toEntity(serverId, 1L)

    private fun networkFailure() = FakeCall(failure = IOException("offline"))

    // -------------------------------------------------------------------------------- mode selection

    @Test
    fun legacyFingerprintDoesNotChangeFreshnessOrRows() = runTest {
        val h = Harness(this)
        h.seedFreshCatalogue("A", "old")
        val states = h.collect(h.repo.observeCatalogue(h.reload))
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

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()

        assertEquals(1, states.size)
        assertEquals(CatalogueMode.NO_SESSION, states[0].mode)
        assertTrue(states[0].albums.isEmpty())
        assertFalse(states[0].isRefreshing)
        assertTrue(states[0].settled)
        assertFalse(states[0].loadFailed)
        assertEquals(0, h.api.totalCalls + h.sessionApi.totalCalls)
    }

    @Test
    fun missingServerRowIsNetworkOnly() = runTest {
        val h = Harness(this, serverIds = emptySet(), activeId = "A")
        h.sessionApi.serve { listOf("x1", "x2") }

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()

        assertEquals(CatalogueMode.NETWORK_ONLY, states.first().mode)
        assertTrue(states.first().isRefreshing)
        assertEquals(CatalogueMode.NETWORK_ONLY, states.last().mode)
        assertEquals(listOf("x1", "x2"), states.last().albums.map { it.id })
        assertEquals(0, h.provider.forServerCalls)
    }

    @Test
    fun killSwitchOffIsNetworkOnlyEvenWithAServerRow() = runTest {
        val h = Harness(this, offlineEnabled = false)
        h.sessionApi.serve { listOf("x1") }

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()

        assertEquals(CatalogueMode.NETWORK_ONLY, states.last().mode)
        assertEquals(listOf("x1"), states.last().albums.map { it.id })
        assertEquals("the sync must not run", 0, h.api.totalCalls)
        assertEquals(SyncOutcome.Skipped("network-only"), h.repo.refreshCatalogue(force = true))
        assertEquals(SyncOutcome.Skipped("network-only"), h.repo.refreshAlbum("x1", force = true))
    }

    @Test
    fun refreshWithoutASessionIsSkipped() = runTest {
        val h = Harness(this, activeId = null)

        assertEquals(SyncOutcome.Skipped("no-session"), h.repo.refreshCatalogue(force = true))
        assertEquals(SyncOutcome.Skipped("no-session"), h.repo.refreshAlbum("x", force = true))
        assertEquals(0, h.api.totalCalls)
    }

    // -------------------------------------------------------------------------------- revalidation

    @Test
    fun collectingTheCachedCatalogueStartsExactlyOneSync() = runTest {
        val h = Harness(this)
        h.api.serve { listOf("a1", "a2") }

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()

        assertEquals("one scan status call, one pass", 1, h.api.scanCalls)
        assertEquals(listOf(0, 2), h.api.albumListOffsets)
        assertEquals(CatalogueMode.CACHED, states.last().mode)
        assertEquals(listOf("a1", "a2"), states.last().albums.map { it.id })
        assertEquals(Freshness.FRESH, states.last().freshness)
        assertNotNull(states.last().lastSuccessAt)
        assertFalse(states.last().isRefreshing)
    }

    @Test
    fun staleCatalogueEmitsTheCacheWhileTheServerIsStillSilent() = runTest {
        val h = Harness(this)
        h.seedCatalogue("A", "a1", "a2")
        h.seedState("A", SyncResource.ALBUM_CATALOGUE, "all", lastSuccessAgo = 13 * hour)
        h.api.scanHandler = { FakeCall() } // never answers

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        runCurrent()

        // AC-1: the cache is on screen while the revalidation is still waiting for the server.
        assertEquals(1, h.api.scanCalls)
        assertEquals(listOf("A-a1", "A-a2"), states.first().albums.map { it.name })
        assertEquals(Freshness.STALE, states.first().freshness)
        assertTrue(states.first().isRefreshing)
    }

    @Test
    fun staleCatalogueIsRefreshedOnceWithoutUserAction() = runTest {
        val h = Harness(this)
        h.seedCatalogue("A", "a1", "a2")
        h.seedState("A", SyncResource.ALBUM_CATALOGUE, "all", lastSuccessAgo = 13 * hour)
        h.api.serve { listOf("a1", "a2", "a3") }

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()

        // AC-4: one refresh, and the list updates by itself.
        assertEquals(listOf(0, 3), h.api.albumListOffsets)
        assertEquals(listOf("a1", "a2", "a3"), states.last().albums.map { it.id })
        assertEquals(Freshness.FRESH, states.last().freshness)
    }

    @Test
    fun freshCatalogueMakesNoRemoteCall() = runTest {
        val h = Harness(this)
        h.seedFreshCatalogue("A", "a1")

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()

        assertEquals(0, h.api.totalCalls)
        assertEquals(listOf("a1"), states.last().albums.map { it.id })
    }

    @Test
    fun cachedCatalogueUsesNoExtras() = runTest {
        val h = Harness(this)
        h.seedFreshCatalogue("A", "a1")

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()

        val album = states.last().albums.single()
        assertNull(album.genres)
        assertNull(album.artists)
        assertNull(album.discTitles)
    }

    // -------------------------------------------------------------------------------- server switch

    @Test
    fun switchingServerNeverEmitsAnotherServersRows() = runTest {
        val h = Harness(this, serverIds = setOf("A", "B"))
        h.seedFreshCatalogue("A", "1", "2")
        h.seedFreshCatalogue("B", "1", "2", "3")

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()
        assertEquals(listOf("A-1", "A-2"), states.last().albums.map { it.name })

        h.active.value = "B"
        advanceUntilIdle()
        val afterSwitch = states.size
        assertEquals(listOf("B-1", "B-2", "B-3"), states.last().albums.map { it.name })

        // Server A keeps syncing in the background: its writes must not reach this screen.
        h.albumDao.upsertAlbums(listOf(entity("A", "9", "A-9")))
        h.albumDao.upsertEntries(listOf(LibraryAlbumListEntryEntity("A", listKey, "9", 9, 2L)))
        advanceTimeBy(1_000)
        runCurrent()

        val later = states.drop(afterSwitch - 1)
        assertTrue(later.flatMap { it.albums }.none { it.name!!.startsWith("A-") })
        assertEquals("only B rows from the switch on", listOf("B-1", "B-2", "B-3"), states.last().albums.map { it.name })
    }

    @Test
    fun switchingServerRevalidatesTheNewPartition() = runTest {
        val h = Harness(this, serverIds = setOf("A", "B"))
        h.seedFreshCatalogue("A", "1")
        h.api.serve { listOf("b1") }

        h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()
        assertEquals("A is fresh", 0, h.api.totalCalls)

        h.active.value = "B"
        advanceUntilIdle()

        assertEquals("B had never synced: exactly one sync", listOf(0, 1), h.api.albumListOffsets)
    }

    // -------------------------------------------------------------------------------- de-duplication

    @Test
    fun anUnchangedEntityListAfterInvalidationCausesNoEmission() = runTest {
        val h = Harness(this)
        h.seedFreshCatalogue("A", "a1", "a2")

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()
        val before = states.size

        repeat(3) {
            h.albumDao.invalidate()
            advanceTimeBy(1_000)
            runCurrent()
        }

        assertEquals(before, states.size)
    }

    @Test
    fun laterEmissionsAreDebouncedAndTheFirstIsImmediate() = runTest {
        val h = Harness(this)
        h.seedFreshCatalogue("A", "a1")

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        runCurrent()
        assertEquals("first emission without waiting for the debounce", 1, states.size)

        h.albumDao.upsertAlbums(listOf(entity("A", "a2", "A-a2")))
        h.albumDao.upsertEntries(listOf(LibraryAlbumListEntryEntity("A", listKey, "a2", 1, 1L)))
        advanceTimeBy(299)
        assertEquals(1, states.size)

        // A second change inside the window restarts it: one emission for both.
        h.albumDao.upsertAlbums(listOf(entity("A", "a3", "A-a3")))
        h.albumDao.upsertEntries(listOf(LibraryAlbumListEntryEntity("A", listKey, "a3", 2, 1L)))
        advanceTimeBy(299)
        assertEquals(1, states.size)
        advanceTimeBy(1)
        runCurrent()

        assertEquals(2, states.size)
        assertEquals(listOf("a1", "a2", "a3"), states.last().albums.map { it.id })
    }

    // -------------------------------------------------------------------------------- catalogue UI state

    @Test
    fun neverSyncedAndOfflineIsASettledFailedLoad() = runTest {
        val h = Harness(this)
        h.api.scanHandler = { networkFailure() }
        h.api.albumListHandler = { networkFailure() }

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()

        // AC-2: no endless spinner: the load is settled and failed, which the screen turns into its message.
        val last = states.last()
        assertTrue(last.albums.isEmpty())
        assertFalse(last.isRefreshing)
        assertEquals(Freshness.NEVER, last.freshness)
        assertEquals("NETWORK", last.lastErrorCode)
        assertTrue(last.settled)
        assertTrue(last.loadFailed)
    }

    @Test
    fun failureKeepsCachedRowsAndReportsTheError() = runTest {
        val h = Harness(this)
        h.seedCatalogue("A", "a1", "a2")
        h.seedState("A", SyncResource.ALBUM_CATALOGUE, "all", lastSuccessAgo = 13 * hour)
        h.api.scanHandler = { networkFailure() }
        h.api.albumListHandler = { networkFailure() }

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()

        val last = states.last()
        assertEquals(listOf("a1", "a2"), last.albums.map { it.id })
        assertEquals("NETWORK", last.lastErrorCode)
        assertEquals(Freshness.STALE, last.freshness)
        assertTrue(last.settled)
        assertTrue(last.loadFailed)
        assertEquals(0, h.albumDao.sweeps.size)
    }

    @Test
    fun isRefreshingFollowsTheCoordinator() = runTest {
        val h = Harness(this)
        h.seedFreshCatalogue("A", "a1")
        val gate = CompletableDeferred<Unit>()
        val job = async { h.coordinator.run(h.catalogueKey("A")) { gate.await(); SyncOutcome.Success } }
        runCurrent()

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        runCurrent()
        assertTrue(states.last().isRefreshing)

        gate.complete(Unit)
        advanceTimeBy(300)
        runCurrent()

        assertEquals(SyncOutcome.Success, job.await())
        assertFalse(states.last().isRefreshing)
    }

    // -------------------------------------------------------------------------------- album detail

    @Test
    fun detailGoesFromLoadingToAvailableAndStoresEverythingInOneTransaction() = runTest {
        val h = Harness(this)
        h.api.albumHandler = { albumDetailCall("x", listOf("t1", "t2")) }

        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()

        assertEquals(TracksState.LOADING, details.first().tracksState)
        val last = details.last()
        assertEquals(TracksState.AVAILABLE, last.tracksState)
        assertEquals(listOf("t1", "t2"), last.tracks.map { it.id })
        assertEquals("x", last.album!!.id)
        assertEquals(1, h.tx.runs)
        assertEquals(listOf("A" to "x"), h.songDao.replaced)
        assertNotNull(h.store.get(SyncKey("A", SyncResource.ALBUM_DETAIL, "x"))!!.lastSuccessAt)
        assertEquals(listOf("x"), h.api.albumIds)
    }

    @Test
    fun detailGoesFromLoadingToUnavailableWhenTheRefreshFailsWithoutCachedTracks() = runTest {
        val h = Harness(this)
        h.api.albumHandler = { networkFailure() }

        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()

        assertEquals(TracksState.LOADING, details.first().tracksState)
        assertEquals(TracksState.UNAVAILABLE, details.last().tracksState)
        assertTrue(details.last().tracks.isEmpty())
        assertEquals("NETWORK", h.store.get(SyncKey("A", SyncResource.ALBUM_DETAIL, "x"))!!.lastError)

        // Observing again inside the cool-down does not hit the server again.
        h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()
        assertEquals(1, h.api.albumCalls)
    }

    @Test
    fun cachedTracksStayAvailableWhenTheRefreshFails() = runTest {
        val h = Harness(this)
        h.seedAlbumWithTracks("A", "x", "t1", "t2")
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = 25 * hour)
        h.api.albumHandler = { networkFailure() }

        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()

        // AC-14: the screen never drops to UNAVAILABLE while cached tracks exist.
        assertEquals(1, h.api.albumCalls)
        assertTrue(details.all { it.tracksState == TracksState.AVAILABLE })
        assertEquals(listOf("t1", "t2"), details.last().tracks.map { it.id })
        assertEquals("NETWORK", h.store.get(SyncKey("A", SyncResource.ALBUM_DETAIL, "x"))!!.lastError)
    }

    // AOS-3: the track list says "Couldn't update" over saved tracks, so the detail tells that the last refresh failed.

    @Test
    fun aFailedRefreshWithCachedTracksSaysTheLastRefreshFailedOnceItEnded() = runTest {
        val h = Harness(this)
        h.seedAlbumWithTracks("A", "x", "t1", "t2")
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = 25 * hour)
        h.api.albumHandler = { networkFailure() }

        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()

        assertEquals(1, h.api.albumCalls)
        assertEquals(TracksState.AVAILABLE, details.last().tracksState)
        assertTrue(details.last().lastRefreshFailed)
        assertFalse("the first emission is the saved copy, before any attempt", details.first().lastRefreshFailed)
        // The saved tracks are still the album's.
        assertEquals(listOf("t1", "t2"), details.last().tracks.map { it.id })
    }

    @Test
    fun aRefreshThatIsRunningAgainIsNotFailed() = runTest {
        val h = Harness(this)
        h.seedAlbumWithTracks("A", "x", "t1")
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = 25 * hour, lastAttemptAgo = hour, error = "NETWORK")
        h.api.albumHandler = { FakeCall() } // never answers: the refresh keeps running

        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()

        // The failure of the attempt before is not shown while the next one runs.
        assertEquals(TracksState.AVAILABLE, details.last().tracksState)
        assertFalse(details.last().lastRefreshFailed)
    }

    @Test
    fun anAnswerClearsTheLastRefreshFailed() = runTest {
        val h = Harness(this)
        h.seedAlbumWithTracks("A", "x", "t1")
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = 25 * hour)
        h.api.albumHandler = { networkFailure() }
        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()
        assertTrue(details.last().lastRefreshFailed)

        h.api.albumHandler = { albumDetailCall("x", listOf("t1", "t2")) }
        h.repo.refreshAlbumForcedAsync("x") { }
        advanceUntilIdle()

        assertFalse(details.last().lastRefreshFailed)
        assertEquals(listOf("t1", "t2"), details.last().tracks.map { it.id })
    }

    @Test
    fun aForcedRefreshOfThePageThatFailsIsRecordedAsTheLastRefreshFailed() = runTest {
        val h = Harness(this)
        h.seedAlbumWithTracks("A", "x", "t1")
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = hour)
        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()
        assertFalse("fresh: no call, no failure", details.last().lastRefreshFailed)

        h.api.albumHandler = { networkFailure() }
        val outcomes = mutableListOf<SyncOutcome>()
        h.repo.refreshAlbumForcedAsync("x") { outcomes += it }
        advanceUntilIdle()

        assertTrue(outcomes.single() is SyncOutcome.Failed)
        assertTrue("the pull's failure reaches the detail through the sync state", details.last().lastRefreshFailed)
        assertEquals(TracksState.AVAILABLE, details.last().tracksState)
        assertEquals(listOf("t1"), details.last().tracks.map { it.id })
    }

    @Test
    fun aFirstLoadThatFailedIsUnavailableAndNotMarkedAsAFailedRefresh() = runTest {
        val h = Harness(this)
        h.api.albumHandler = { networkFailure() }

        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()

        assertEquals(TracksState.UNAVAILABLE, details.last().tracksState)
        assertFalse("UNAVAILABLE already says the load failed", details.last().lastRefreshFailed)
        assertTrue(details.none { it.lastRefreshFailed })
    }

    @Test
    fun aSuccessfulLoadIsNeverMarkedAsAFailedRefresh() = runTest {
        val h = Harness(this)
        h.api.albumHandler = { albumDetailCall("x", listOf("t1")) }

        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()

        assertTrue(details.none { it.lastRefreshFailed })
    }

    @Test
    fun d3PartialTrackRowsAreNotShownAsTheAlbumWhileTheFirstFetchRuns() = runTest {
        val h = Harness(this)
        h.seedAlbumWithTracks("A", "x", "starred1")
        h.api.albumHandler = { FakeCall() } // never answers: the first fetch keeps running

        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()

        assertTrue(details.isNotEmpty())
        assertTrue(details.all { it.tracksState == TracksState.LOADING && it.tracks.isEmpty() })
        assertEquals("x", details.last().album!!.id)
    }

    @Test
    fun d3PartialTrackRowsAreUnavailableWithAnEmptyListWhenTheFetchFails() = runTest {
        val h = Harness(this)
        h.seedAlbumWithTracks("A", "x", "starred1")
        h.api.albumHandler = { networkFailure() }

        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()

        assertTrue("never shown as the album", details.all { it.tracks.isEmpty() })
        assertEquals(TracksState.UNAVAILABLE, details.last().tracksState)
        assertNotNull(details.last().album)
    }

    @Test
    fun d3PartialTrackRowsAreUnavailableWhenNotRefreshing() = runTest {
        val h = Harness(this)
        h.seedAlbumWithTracks("A", "x", "starred1")
        // A failed attempt inside the cool-down: nothing runs, nothing succeeded.
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = null, lastAttemptAgo = 1_000L, error = "NETWORK")

        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()

        assertEquals(0, h.api.albumCalls)
        assertEquals(TracksState.UNAVAILABLE, details.last().tracksState)
        // OUX-2.04: the partial rows still never become the album's tracks (never DATA). Saved
        // songs come from the downloads only, and this repository has none.
        assertTrue(details.last().tracks.isEmpty())
        assertTrue(details.last().savedTracks.isEmpty())
        assertFalse(details.last().savedOnly)
    }

    @Test
    fun d3DownloadedSongsOfAnUnfetchedAlbumAreSavedOnlyAndTheRowsStayOutOfTheTracks() = runTest {
        val h = Harness(this, downloads = listOf(Child("dl1")))
        h.seedAlbumWithTracks("A", "x", "starred1")
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = null, lastAttemptAgo = 1_000L, error = "NETWORK")

        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()

        val last = details.last()
        assertEquals(TracksState.UNAVAILABLE, last.tracksState)
        assertTrue("the starred row is not the album", last.tracks.isEmpty())
        assertEquals(listOf("dl1"), last.savedTracks.map { it.id })
        assertTrue(last.savedOnly)
        assertEquals(listOf("A" to "x"), h.downloadAsks)
    }

    @Test
    fun d3TheFullTrackListReplacesThePartialRowsAfterASuccessfulFetch() = runTest {
        val h = Harness(this)
        h.seedAlbumWithTracks("A", "x", "t2")
        h.api.albumHandler = { albumDetailCall("x", listOf("t1", "t2", "t3")) }

        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()

        assertTrue(details.dropLast(1).all { it.tracks.isEmpty() })
        assertEquals(TracksState.AVAILABLE, details.last().tracksState)
        assertEquals(listOf("t1", "t2", "t3"), details.last().tracks.map { it.id })
    }

    @Test
    fun d3AnAlbumTheServerAnsweredWithoutTracksIsAvailableAndEmpty() = runTest {
        val h = Harness(this)
        h.seedAlbumWithTracks("A", "x", "starred1")
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = hour)
        h.songDao.songs.clear()

        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()

        assertEquals(TracksState.AVAILABLE, details.last().tracksState)
        assertTrue(details.last().tracks.isEmpty())
    }

    @Test
    fun freshDetailMakesNoRemoteCall() = runTest {
        val h = Harness(this)
        h.seedAlbumWithTracks("A", "x", "t1")
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = hour)

        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()

        assertEquals(0, h.api.totalCalls)
        assertEquals(TracksState.AVAILABLE, details.last().tracksState)
    }

    @Test
    fun albumWithoutTracksOnTheServerIsAvailableAfterASuccessfulFetch() = runTest {
        val h = Harness(this)
        h.api.albumHandler = { albumDetailCall("x", emptyList()) }

        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()

        assertEquals(TracksState.AVAILABLE, details.last().tracksState)
        assertTrue(details.last().tracks.isEmpty())
    }

    @Test
    fun code70RemovesTheAlbumAndEmitsRemovedOnce() = runTest {
        val h = Harness(this)
        h.seedAlbumWithTracks("A", "x", "t1", "t2")
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = 25 * hour)
        h.api.albumHandler = { subsonicFailureCall(70) }

        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()

        assertEquals(listOf("A" to "x"), h.albumDao.cascades)
        assertEquals(TracksState.REMOVED, details.last().tracksState)
        assertEquals("REMOVED is emitted once", 1, details.count { it.tracksState == TracksState.REMOVED })
    }

    @Test
    fun aSuccessfulRefreshClearsTheRemovedFlag() = runTest {
        val h = Harness(this)
        h.api.albumHandler = { subsonicFailureCall(70) }
        assertTrue(h.repo.refreshAlbum("x", force = true) is SyncOutcome.Failed)
        val first = h.collect(h.repo.observeAlbumDetail("x"))
        runCurrent()
        assertEquals(TracksState.REMOVED, first.last().tracksState)

        h.api.albumHandler = { albumDetailCall("x", listOf("t1")) }
        assertEquals(SyncOutcome.Success, h.repo.refreshAlbum("x", force = true))
        advanceUntilIdle()

        assertEquals(TracksState.AVAILABLE, first.last().tracksState)
    }

    @Test
    fun switchingServerRestartsTheDetailFlow() = runTest {
        val h = Harness(this, serverIds = setOf("A", "B"))
        h.seedAlbumWithTracks("A", "x", "tA")
        h.seedAlbumWithTracks("B", "x", "tB1", "tB2")
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = hour)
        h.seedState("B", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = hour)

        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()
        assertEquals(listOf("tA"), details.last().tracks.map { it.id })

        h.active.value = "B"
        advanceUntilIdle()

        assertEquals(listOf("tB1", "tB2"), details.last().tracks.map { it.id })
        assertEquals("B-x", details.last().album!!.name)
    }

    @Test
    fun refreshAlbumAsyncRunsInTheRepositoryScope() = runTest {
        val h = Harness(this)
        h.api.albumHandler = { albumDetailCall("x", listOf("t1")) }

        h.repo.refreshAlbumAsync("x")
        assertEquals("nothing runs before the scope gets to run", 0, h.api.albumCalls)
        advanceUntilIdle()

        assertEquals(1, h.api.albumCalls)
        assertEquals(1, h.songDao.songs.size)
    }

    @Test
    fun refreshAlbumForcedAsyncIgnoresFreshnessAndReportsTheOutcomeOnTheMainDispatcher() = runTest {
        val h = Harness(this)
        h.seedAlbumWithTracks("A", "x", "t1")
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = hour) // fresh: a normal refresh is skipped
        h.api.albumHandler = { albumDetailCall("x", listOf("t1", "t2")) }
        val outcomes = mutableListOf<SyncOutcome>()

        h.repo.refreshAlbumForcedAsync("x") { outcomes += it }
        assertEquals("nothing runs before the scope gets to run", 0, h.api.albumCalls)
        advanceUntilIdle()

        assertEquals("a forced refresh asks the server although the copy is fresh", 1, h.api.albumCalls)
        assertEquals(listOf<SyncOutcome>(SyncOutcome.Success), outcomes)
        assertEquals(2, h.songDao.songs.size)
    }

    @Test
    fun refreshAlbumForcedAsyncIgnoresTheFailureCooldown() = runTest {
        val h = Harness(this)
        h.api.albumHandler = { networkFailure() }
        assertTrue(h.repo.refreshAlbum("x", force = false) is SyncOutcome.Failed) // starts the cool-down
        h.api.albumHandler = { albumDetailCall("x", listOf("t1")) }
        val outcomes = mutableListOf<SyncOutcome>()

        h.repo.refreshAlbumForcedAsync("x") { outcomes += it }
        advanceUntilIdle()

        assertEquals(listOf<SyncOutcome>(SyncOutcome.Success), outcomes)
    }

    @Test
    fun refreshAlbumForcedAsyncReportsAFailureAndKeepsTheCachedRows() = runTest {
        val h = Harness(this)
        h.seedAlbumWithTracks("A", "x", "t1")
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = hour)
        h.api.albumHandler = { networkFailure() }
        val outcomes = mutableListOf<SyncOutcome>()

        h.repo.refreshAlbumForcedAsync("x") { outcomes += it }
        advanceUntilIdle()

        assertEquals(1, outcomes.size)
        assertTrue(outcomes.single() is SyncOutcome.Failed)
        assertEquals(1, h.songDao.songs.size)
    }

    @Test
    fun refreshAlbumForcedAsyncReportsAnAlbumTheServerHasRemoved() = runTest {
        val h = Harness(this)
        h.api.albumHandler = { subsonicFailureCall(70) }
        val outcomes = mutableListOf<SyncOutcome>()

        h.repo.refreshAlbumForcedAsync("x") { outcomes += it }
        advanceUntilIdle()

        assertEquals(1, outcomes.size)
        assertEquals(listOf("A" to "x"), h.albumDao.cascades)
        assertEquals(SyncOutcome.Failed(com.gesaracino.cithara.library.remote.RemoteError.Subsonic(70)), outcomes.single())
    }

    @Test
    fun refreshAlbumForcedAsyncReportsASkippedRefresh() = runTest {
        val h = Harness(this, activeId = null)
        val outcomes = mutableListOf<SyncOutcome>()

        h.repo.refreshAlbumForcedAsync("x") { outcomes += it }
        advanceUntilIdle()

        assertEquals(listOf<SyncOutcome>(SyncOutcome.Skipped("no-session")), outcomes)
    }

    @Test
    fun albumDetailLiveDataBridgesTheFlow() = runTest {
        val h = Harness(this)
        h.seedAlbumWithTracks("A", "x", "t1")
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = hour)

        val liveData = h.repo.albumDetailLiveData("x")
        val seen = mutableListOf<AlbumDetail>()
        liveData.observeForever { seen += it }
        advanceUntilIdle()

        assertEquals(TracksState.AVAILABLE, seen.last().tracksState)
        assertEquals(listOf("t1"), seen.last().tracks.map { it.id })
    }

    // -------------------------------------------------------------------------------- network-only

    @Test
    fun networkOnlyCatalogueIsPagedInMemoryAndPersistsNothing() = runTest {
        val h = Harness(this, serverIds = emptySet())
        h.sessionApi.serve { (1..1_201).map { "a$it" } }

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()

        assertEquals(listOf(0, 500, 1_000, 1_201), h.sessionApi.albumListOffsets)
        assertEquals(1_201, states.last().albums.size)
        assertFalse(states.last().isRefreshing)
        assertEquals(Freshness.FRESH, states.last().freshness)
        assertEquals(0, h.albumDao.writeCalls)
        assertEquals(0, h.songDao.writeCalls)
        assertEquals(0, h.tx.runs)
        assertNull(h.stateDao.get("A", SyncResource.ALBUM_CATALOGUE.name, "all"))
        assertEquals(0, h.api.totalCalls)
    }

    @Test
    fun networkOnlyEndsOnAnExactMultipleWithAnEmptyPage() = runTest {
        val h = Harness(this, serverIds = emptySet())
        h.sessionApi.serve { (1..1_000).map { "a$it" } }

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()

        assertEquals(listOf(0, 500, 1_000), h.sessionApi.albumListOffsets)
        assertEquals(1_000, states.last().albums.size)
    }

    @Test
    fun networkOnlyFailureReportsTheCodeWithoutWriting() = runTest {
        val h = Harness(this, serverIds = emptySet())
        h.sessionApi.albumListHandler = { networkFailure() }

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()

        val last = states.last()
        assertEquals("NETWORK", last.lastErrorCode)
        assertTrue(last.settled)
        assertTrue(last.loadFailed)
        assertEquals(0, h.albumDao.writeCalls)
    }

    @Test
    fun networkOnlyDetailEmitsLoadingThenTheAlbumAndPersistsNothing() = runTest {
        val h = Harness(this, serverIds = emptySet())
        h.sessionApi.albumHandler = { albumDetailCall("x", listOf("t1", "t2")) }

        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()

        assertEquals(listOf(TracksState.LOADING, TracksState.AVAILABLE), details.map { it.tracksState })
        assertEquals(listOf("t1", "t2"), details.last().tracks.map { it.id })
        assertEquals(0, h.albumDao.writeCalls)
        assertEquals(0, h.songDao.writeCalls)
        assertEquals(0, h.tx.runs)
        assertEquals(0, h.api.totalCalls)
    }

    @Test
    fun networkOnlyDetailMapsFailuresAndCode70() = runTest {
        val h = Harness(this, serverIds = emptySet())
        h.sessionApi.albumHandler = { networkFailure() }
        val failed = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()
        assertEquals(TracksState.UNAVAILABLE, failed.last().tracksState)

        h.sessionApi.albumHandler = { subsonicFailureCall(70) }
        val gone = h.collect(h.repo.observeAlbumDetail("y"))
        advanceUntilIdle()
        assertEquals(TracksState.REMOVED, gone.last().tracksState)
    }

    // -------------------------------------------------------------------------------- cached read bridges

    private class Delivered<T> {
        val calls = mutableListOf<T>()
        val consumer = java.util.function.Consumer<T> { calls += it }
    }

    /** Writes and remote calls so far: DAO writes, transactions and API calls. */
    private fun Harness.activity() =
        listOf(albumDao.writeCalls, songDao.writeCalls, tx.runs, api.albumCalls, sessionApi.albumCalls)

    @Test
    fun cachedAlbumTracksAreDeliveredOnTheMainDispatcherWithoutWriting() = runTest {
        val h = Harness(this)
        h.seedAlbumWithTracks("A", "x", "t1", "t2")
        h.seedAlbumWithTracks("B", "x", "other")
        // D-3 / DV-3: the cached tracks only count as the album once its own fetch succeeded.
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = hour)
        h.seedState("B", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = hour)
        val out = Delivered<List<Child>>()
        val before = h.activity()

        h.repo.cachedAlbumTracksAsync("x", out.consumer)
        assertTrue("nothing is delivered before the scope runs", out.calls.isEmpty())
        advanceUntilIdle()

        assertEquals(1, out.calls.size)
        assertEquals(listOf("t1", "t2"), out.calls.single().map { it.id })
        // The list is the caller's own: reordering it must be possible.
        java.util.Collections.shuffle(out.calls.single())
        assertEquals(before, h.activity())
    }

    @Test
    fun cachedAlbumTracksWithoutADetailSuccessAreEmptyDv3() = runTest {
        val h = Harness(this)
        // Track rows exist (for example starred songs) but the album itself was never fetched.
        h.seedAlbumWithTracks("A", "x", "starred1")
        val out = Delivered<List<Child>>()
        val before = h.activity()

        h.repo.cachedAlbumTracksAsync("x", out.consumer)
        advanceUntilIdle()

        assertEquals(listOf(emptyList<Child>()), out.calls)
        assertEquals(before, h.activity())
    }

    @Test
    fun cachedAlbumTracksAfterAFailedFetchOnlyAreStillEmptyDv3() = runTest {
        val h = Harness(this)
        h.seedAlbumWithTracks("A", "x", "starred1")
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = null, lastAttemptAgo = hour, error = "NETWORK")
        val out = Delivered<List<Child>>()

        h.repo.cachedAlbumTracksAsync("x", out.consumer)
        advanceUntilIdle()

        assertEquals(listOf(emptyList<Child>()), out.calls)
    }

    @Test
    fun cachedAlbumTracksOfASucceededDetailAreDeliveredEvenWhenStaleDv3() = runTest {
        val h = Harness(this)
        h.seedAlbumWithTracks("A", "x", "t1")
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = 30 * hour, error = "NETWORK")
        val out = Delivered<List<Child>>()

        h.repo.cachedAlbumTracksAsync("x", out.consumer)
        advanceUntilIdle()

        assertEquals(listOf("t1"), out.calls.single().map { it.id })
    }

    @Test
    fun cachedAlbumTracksWithNothingCachedAreEmpty() = runTest {
        val h = Harness(this)
        val out = Delivered<List<Child>>()
        val before = h.activity()

        h.repo.cachedAlbumTracksAsync("missing", out.consumer)
        advanceUntilIdle()

        assertEquals(listOf(emptyList<Child>()), out.calls)
        assertEquals(before, h.activity())
    }

    @Test
    fun cachedAlbumTracksWithoutAnActiveServerAreEmpty() = runTest {
        val h = Harness(this, activeId = null)
        h.seedAlbumWithTracks("A", "x", "t1")
        val out = Delivered<List<Child>>()
        val before = h.activity()

        h.repo.cachedAlbumTracksAsync("x", out.consumer)
        advanceUntilIdle()

        assertEquals(listOf(emptyList<Child>()), out.calls)
        assertEquals(before, h.activity())
    }

    @Test
    fun cachedAlbumTracksWithTheKillSwitchOffAreEmpty() = runTest {
        val h = Harness(this, offlineEnabled = false)
        h.seedAlbumWithTracks("A", "x", "t1")
        val out = Delivered<List<Child>>()
        val before = h.activity()

        h.repo.cachedAlbumTracksAsync("x", out.consumer)
        advanceUntilIdle()

        assertEquals(listOf(emptyList<Child>()), out.calls)
        assertEquals(before, h.activity())
    }

    @Test
    fun cachedAlbumTracksReadOnlyTheActiveServersPartition() = runTest {
        val h = Harness(this, serverIds = setOf("A", "B"), activeId = "B")
        h.seedAlbumWithTracks("A", "x", "a1")
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = hour)
        val out = Delivered<List<Child>>()

        h.repo.cachedAlbumTracksAsync("x", out.consumer)
        advanceUntilIdle()

        assertEquals(listOf(emptyList<Child>()), out.calls)
    }

    @Test
    fun cachedAlbumIsDeliveredWithExtrasAndWithoutWriting() = runTest {
        val h = Harness(this)
        h.albumDao.upsertAlbums(
            listOf(AlbumID3(id = "x", name = "Album X", genres = listOf(ItemGenre("Rock"))).toEntity("A", 1L)),
        )
        val before = h.activity()
        val out = Delivered<AlbumID3?>()

        h.repo.cachedAlbumAsync("x", out.consumer)
        assertTrue(out.calls.isEmpty())
        advanceUntilIdle()

        val album = out.calls.single()!!
        assertEquals("Album X", album.name)
        assertEquals("extras are included", listOf("Rock"), album.genres!!.map { it.name })
        assertEquals(before, h.activity())
    }

    @Test
    fun cachedAlbumWithNothingCachedIsNull() = runTest {
        val h = Harness(this)
        val out = Delivered<AlbumID3?>()
        val before = h.activity()

        h.repo.cachedAlbumAsync("missing", out.consumer)
        advanceUntilIdle()

        assertEquals(listOf<AlbumID3?>(null), out.calls)
        assertEquals(before, h.activity())
    }

    @Test
    fun cachedAlbumWithoutAnActiveServerIsNull() = runTest {
        val h = Harness(this, activeId = null)
        h.seedAlbumWithTracks("A", "x")
        val out = Delivered<AlbumID3?>()
        val before = h.activity()

        h.repo.cachedAlbumAsync("x", out.consumer)
        advanceUntilIdle()

        assertEquals(listOf<AlbumID3?>(null), out.calls)
        assertEquals(before, h.activity())
    }

    @Test
    fun cachedAlbumWithTheKillSwitchOffIsNull() = runTest {
        val h = Harness(this, offlineEnabled = false)
        h.seedAlbumWithTracks("A", "x")
        val out = Delivered<AlbumID3?>()
        val before = h.activity()

        h.repo.cachedAlbumAsync("x", out.consumer)
        advanceUntilIdle()

        assertEquals(listOf<AlbumID3?>(null), out.calls)
        assertEquals(before, h.activity())
    }

    // -------------------------------------------------------------------------------- orphan sweep

    @Test
    fun orphanSweepPurgesOnlyServersWithoutARow() = runTest {
        val dao = FakeLibraryMaintenanceDao().apply { cachedIds = listOf("A", "gone-1", "B", "gone-2") }
        val h = Harness(this, serverIds = setOf("A", "B"))
        val cleaner = LibraryCacheCleaner(h.coordinator, dao, h.serverDao, h.appScope, h.dispatchers)

        val purged = cleaner.sweepOrphans()

        assertEquals(2, purged)
        assertEquals(listOf("purgeServer(gone-1)", "purgeServer(gone-2)"), dao.calls)
    }

    @Test
    fun orphanSweepWithNothingCachedPurgesNothing() = runTest {
        val dao = FakeLibraryMaintenanceDao()
        val h = Harness(this)
        val cleaner = LibraryCacheCleaner(h.coordinator, dao, h.serverDao, h.appScope, h.dispatchers)

        assertEquals(0, cleaner.sweepOrphans())
        assertTrue(dao.calls.isEmpty())
    }

    // -------------------------------------------------------------------------------- album lists (Home)

    private suspend fun Harness.seedList(serverId: String, type: String, scope: String, vararg ids: String) {
        val key = AlbumListSynchronizer.listKey(type, scope)
        ids.forEachIndexed { index, id ->
            albumDao.upsertAlbums(listOf(entity(serverId, id, "$serverId-$id")))
            albumDao.upsertEntries(listOf(LibraryAlbumListEntryEntity(serverId, key, id, index, 1L)))
        }
    }

    private suspend fun Harness.seedListState(
        serverId: String,
        type: String,
        scope: String,
        lastSuccessAgo: Long,
    ) = seedState(serverId, SyncResource.ALBUM_LIST, AlbumListSynchronizer.listKey(type, scope), lastSuccessAgo = lastSuccessAgo)

    @Test
    fun freshAlbumListIsEmittedFromTheCacheInOrderWithoutARemoteCall() = runTest {
        val h = Harness(this)
        h.seedList("A", "newest", "all", "n2", "n1", "n3")
        h.seedListState("A", "newest", "all", lastSuccessAgo = hour / 2)

        val lists = h.collect(h.repo.observeAlbumList("newest"))
        advanceUntilIdle()

        assertEquals(listOf(listOf("n2", "n1", "n3")), lists.map { l -> l.map { it.id } })
        assertEquals(0, h.api.totalCalls)
    }

    @Test
    fun albumListsOfOtherTypesAreIndependent() = runTest {
        val h = Harness(this)
        h.seedList("A", "newest", "all", "n1")
        h.seedList("A", "recent", "all", "r1", "r2")
        h.seedListState("A", "newest", "all", lastSuccessAgo = hour / 2)
        h.seedListState("A", "recent", "all", lastSuccessAgo = hour / 2)

        val recent = h.collect(h.repo.observeAlbumList("recent"))
        advanceUntilIdle()

        assertEquals(listOf("r1", "r2"), recent.last().map { it.id })
    }

    @Test
    fun staleAlbumListShowsTheCacheWhileTheServerIsSilentThenUpdatesItself() = runTest {
        val h = Harness(this)
        h.seedList("A", "frequent", "all", "f1")
        h.seedListState("A", "frequent", "all", lastSuccessAgo = 2 * hour)
        h.api.albumListHandler = { FakeCall() } // never answers

        val lists = h.collect(h.repo.observeAlbumList("frequent"))
        runCurrent()

        assertEquals("the cache is on screen before the server answers", listOf("f1"), lists.first().map { it.id })
        assertEquals(listOf("frequent"), h.api.albumListTypes)
        assertEquals(1, lists.size)
    }

    @Test
    fun staleAlbumListUpdatesItselfWhenTheServerAnswers() = runTest {
        val h = Harness(this)
        h.seedList("A", "frequent", "all", "f1")
        h.seedListState("A", "frequent", "all", lastSuccessAgo = 2 * hour)
        h.api.serve { listOf("f9", "f1") }

        val lists = h.collect(h.repo.observeAlbumList("frequent"))
        advanceUntilIdle()

        assertEquals(listOf(listOf("f1"), listOf("f9", "f1")), lists.map { l -> l.map { it.id } })
    }

    @Test
    fun observingAnEmptyAlbumListRevalidatesOnceWithTheListParameters() = runTest {
        val h = Harness(this)
        h.api.serve { (1..30).map { "n$it" } }

        val lists = h.collect(h.repo.observeAlbumList("newest"))
        advanceUntilIdle()

        assertEquals(listOf("newest"), h.api.albumListTypes)
        assertEquals(listOf(20), h.api.albumListSizes)
        assertEquals(listOf(0), h.api.albumListOffsets)
        assertEquals((1..20).map { "n$it" }, lists.last().map { it.id })
    }

    @Test
    fun aFailedRevalidationKeepsTheCachedAlbumList() = runTest {
        val h = Harness(this)
        h.seedList("A", "recent", "all", "r1", "r2")
        h.seedListState("A", "recent", "all", lastSuccessAgo = 2 * hour)
        h.api.albumListHandler = { networkFailure() }

        val lists = h.collect(h.repo.observeAlbumList("recent"))
        advanceUntilIdle()

        assertEquals(1, h.api.albumListOffsets.size)
        assertEquals(listOf("r1", "r2"), lists.last().map { it.id })
        assertTrue(lists.none { it.isEmpty() })
        assertNotNull(h.store.get(SyncKey("A", SyncResource.ALBUM_LIST, "recent|all"))?.lastError)
    }

    @Test
    fun unchangedAlbumListEntitiesAreNotEmittedAgain() = runTest {
        val h = Harness(this)
        h.seedList("A", "newest", "all", "n1")
        h.seedListState("A", "newest", "all", lastSuccessAgo = hour / 2)

        val lists = h.collect(h.repo.observeAlbumList("newest"))
        advanceUntilIdle()
        h.albumDao.invalidate()
        h.albumDao.invalidate()
        advanceUntilIdle()

        assertEquals(1, lists.size)
    }

    @Test
    fun albumListFollowsTheActiveServer() = runTest {
        val h = Harness(this, serverIds = setOf("A", "B"))
        h.seedList("A", "newest", "all", "a1")
        h.seedList("B", "newest", "all", "b1", "b2")
        h.seedListState("A", "newest", "all", lastSuccessAgo = hour / 2)
        h.seedListState("B", "newest", "all", lastSuccessAgo = hour / 2)

        val lists = h.collect(h.repo.observeAlbumList("newest"))
        advanceUntilIdle()
        assertEquals(listOf("a1"), lists.last().map { it.id })

        h.active.value = "B"
        advanceUntilIdle()
        assertEquals(listOf("b1", "b2"), lists.last().map { it.id })

        h.active.value = null
        advanceUntilIdle()
        assertTrue(lists.last().isEmpty())
    }

    @Test
    fun albumListKeyFollowsTheMusicFolderWhenCollectedAgain() = runTest {
        val h = Harness(this)
        h.seedList("A", "newest", "all", "all1")
        h.seedList("A", "newest", "F1", "f1a", "f1b")
        h.seedListState("A", "newest", "all", lastSuccessAgo = hour / 2)
        h.api.serve { listOf("f1a", "f1b", "f1c") }

        val before = h.collect(h.repo.observeAlbumList("newest"))
        advanceUntilIdle()
        assertEquals(listOf("all1"), before.last().map { it.id })
        assertEquals(0, h.api.totalCalls)

        h.folderId = "F1"
        val after = h.collect(h.repo.observeAlbumList("newest"))
        advanceUntilIdle()

        // The folder-scoped list has no state yet: it is shown, then synced with the folder id.
        assertEquals(listOf("f1a", "f1b", "f1c"), after.last().map { it.id })
        assertEquals(listOf<String?>("F1"), h.api.albumListFolders)
        assertNotNull(h.store.get(SyncKey("A", SyncResource.ALBUM_LIST, "newest|F1")))
        assertEquals("the old folder's snapshot is untouched", 1, h.albumDao.countEntries("A", "newest|all"))
    }

    // -------------------------------------------------------------------------------- year range (LIB-005)

    private suspend fun Harness.seedYears(serverId: String, scopeName: String, vararg years: Pair<String, Int>) {
        years.forEachIndexed { index, (id, year) ->
            albumDao.upsertAlbums(listOf(AlbumID3(id = id, name = id, year = year).toEntity(serverId, 1L)))
            albumDao.upsertEntries(
                listOf(LibraryAlbumListEntryEntity(serverId, AlbumCatalogueSynchronizer.listKey(scopeName), id, index, 1L)),
            )
        }
    }

    @Test
    fun yearRangeIsTheCachedCatalogueOfTheActiveServerAndFolderAndStartsNoRequest() = runTest {
        val h = Harness(this, serverIds = setOf("A", "B"))
        h.seedYears("A", "all", "a1" to 1965, "a2" to 2021, "none" to 0, "typo" to 9999)
        h.seedYears("A", "F1", "f1" to 1930)
        h.seedYears("B", "all", "b1" to 1988)

        val years = h.collect(h.repo.observeCatalogueYearRange(h.reload))
        advanceUntilIdle()
        assertEquals(YearRange(1965, 2021), years.last())

        h.active.value = "B"
        advanceUntilIdle()
        assertEquals(YearRange(1988, 1988), years.last())

        h.active.value = "A"
        advanceUntilIdle()
        // Collected again, the music folder is read again.
        h.folderId = "F1"
        val folder = h.collect(h.repo.observeCatalogueYearRange(h.reload))
        advanceUntilIdle()
        assertEquals(YearRange(1930, 1930), folder.last())

        // The aggregate is a read: nothing was requested and nothing written.
        assertEquals(0, h.api.totalCalls + h.sessionApi.totalCalls)
    }

    @Test
    fun yearRangeFollowsTheCatalogueAsItFills() = runTest {
        val h = Harness(this)

        val years = h.collect(h.repo.observeCatalogueYearRange(h.reload))
        advanceUntilIdle()
        assertEquals(YearRange(null, null), years.last())
        assertFalse(years.last().hasYears)

        h.seedYears("A", "all", "a1" to 1975)
        advanceUntilIdle()
        assertEquals(YearRange(1975, 1975), years.last())

        h.albumDao.upsertAlbums(listOf(AlbumID3(id = "a2", name = "a2", year = 2002).toEntity("A", 1L)))
        h.albumDao.upsertEntries(listOf(LibraryAlbumListEntryEntity("A", listKey, "a2", 1, 1L)))
        advanceUntilIdle()
        assertEquals(YearRange(1975, 2002), years.last())
        // Equal consecutive answers are not delivered twice.
        assertEquals(years.distinct(), years)
    }

    @Test
    fun yearRangeHasNoYearsWithoutASessionOrAServerRowOrTheCache() = runTest {
        val noSession = Harness(this, activeId = null)
        noSession.seedYears("A", "all", "a1" to 1975)
        val none = noSession.collect(noSession.repo.observeCatalogueYearRange(noSession.reload))

        val noRow = Harness(this, serverIds = emptySet())
        noRow.seedYears("A", "all", "a1" to 1975)
        val gone = noRow.collect(noRow.repo.observeCatalogueYearRange(noRow.reload))

        val cacheOff = Harness(this, offlineEnabled = false)
        cacheOff.seedYears("A", "all", "a1" to 1975)
        val off = cacheOff.collect(cacheOff.repo.observeCatalogueYearRange(cacheOff.reload))
        advanceUntilIdle()

        assertEquals(listOf(YearRange(null, null)), none)
        assertEquals(listOf(YearRange(null, null)), gone)
        assertEquals(listOf(YearRange(null, null)), off)
    }

    @Test
    fun yearRangeBridgeDeliversTheAggregate() = runTest {
        val h = Harness(this)
        h.seedYears("A", "all", "a1" to 1971, "a2" to 1999)

        val live = h.repo.catalogueYearRangeLiveData()
        val seen = mutableListOf<YearRange>()
        live.observeForever { seen += it }
        advanceUntilIdle()

        assertEquals(YearRange(1971, 1999), seen.last())
    }

    @Test
    fun networkOnlyAlbumListFetchesOncePersistsNothingAndRefetchesOnRefresh() = runTest {
        val h = Harness(this, serverIds = emptySet(), activeId = "A")
        h.sessionApi.serve { listOf("x1", "x2") }

        val lists = h.collect(h.repo.observeAlbumList("frequent"))
        advanceUntilIdle()

        assertEquals(listOf(listOf("x1", "x2")), lists.map { l -> l.map { it.id } })
        assertEquals(listOf("frequent"), h.sessionApi.albumListTypes)
        assertEquals(0, h.api.totalCalls)
        assertEquals(0, h.albumDao.writeCalls)

        h.sessionApi.serve { listOf("x3") }
        assertEquals(SyncOutcome.Skipped("network-only"), h.repo.refreshAlbumList("frequent", force = true))
        advanceUntilIdle()

        assertEquals(listOf("x3"), lists.last().map { it.id })
        assertEquals(0, h.albumDao.writeCalls)
    }

    @Test
    fun networkOnlyAlbumListIsEmptyWhenTheRequestFails() = runTest {
        val h = Harness(this, offlineEnabled = false)
        h.sessionApi.albumListHandler = { networkFailure() }

        val lists = h.collect(h.repo.observeAlbumList("newest"))
        advanceUntilIdle()

        assertEquals(listOf(emptyList<String>()), lists.map { l -> l.map { it.id } })
        assertEquals("the kill switch keeps the sync out", 0, h.api.totalCalls)
    }

    @Test
    fun refreshAlbumListForceBypassesFreshnessAndTheCooldown() = runTest {
        val h = Harness(this)
        h.seedListState("A", "newest", "all", lastSuccessAgo = 1_000L)
        h.api.serve { listOf("n1") }

        assertEquals(SyncOutcome.Skipped("fresh"), h.repo.refreshAlbumList("newest", force = false))
        assertEquals(0, h.api.totalCalls)

        assertEquals(SyncOutcome.Success, h.repo.refreshAlbumList("newest", force = true))
        assertEquals(1, h.api.albumListOffsets.size)
    }

    @Test
    fun refreshAlbumListWithoutASessionIsSkipped() = runTest {
        val h = Harness(this, activeId = null)

        assertEquals(SyncOutcome.Skipped("no-session"), h.repo.refreshAlbumList("newest", force = true))
        assertEquals(0, h.api.totalCalls)
    }

    @Test
    fun albumListBridgesDeliverTheListAndForceARefresh() = runTest {
        val h = Harness(this)
        h.seedList("A", "newest", "all", "n1")
        h.seedListState("A", "newest", "all", lastSuccessAgo = hour / 2)
        h.api.serve { listOf("n7", "n1") }

        val live = h.repo.albumListLiveData("newest")
        val seen = mutableListOf<List<String?>>()
        live.observeForever { l -> seen += l.map { it.id } }
        advanceUntilIdle()
        assertEquals(listOf<List<String?>>(listOf("n1")), seen)

        h.repo.refreshAlbumListAsync("newest", force = true)
        advanceUntilIdle()

        assertEquals(listOf("n7", "n1"), seen.last())
    }

    // -------------------------------------------------------------------------------- Home's new releases (AOS-11)

    private val newReleases = AlbumListSynchronizer.NEW_RELEASES

    private suspend fun Harness.seedNewReleases(serverId: String, year: Int, scope: String, vararg ids: String) {
        val key = AlbumListSynchronizer.listKey(newReleases, scope, year)
        ids.forEachIndexed { index, id ->
            albumDao.upsertAlbums(listOf(entity(serverId, id, "$serverId-$id")))
            albumDao.upsertEntries(listOf(LibraryAlbumListEntryEntity(serverId, key, id, index, 1L)))
        }
    }

    private suspend fun Harness.seedNewReleasesState(serverId: String, year: Int, scope: String, lastSuccessAgo: Long, error: String? = null) =
        seedState(serverId, SyncResource.ALBUM_LIST, AlbumListSynchronizer.listKey(newReleases, scope, year), lastSuccessAgo = lastSuccessAgo, error = error)

    private fun released(id: String, day: Long) = AlbumID3(id = id, name = id, created = Date(day * 86_400_000L))

    /** The states of Home's New releases section, built as HomeViewModel builds them. */
    private fun Harness.newReleasesStates(offline: MutableLiveData<Boolean>): MutableList<SectionState> {
        val source = repo.albumListStateLiveData(newReleases)
        val items = source.map { if (it.settled) it.albums else null }
        val failed = source.map { if (it.settled) it.loadFailed else null }
        val seen = mutableListOf<SectionState>()
        SectionStateLiveData(items, failed, offline).observeForever { seen += it }
        return seen
    }

    @Test
    fun theNewReleasesReadTheSavedListOfTheYearAndFolderWithNoRequestWhileFresh() = runTest {
        val h = Harness(this)
        h.seedNewReleases("A", 2026, "all", "n2", "n1")
        h.seedNewReleases("A", 2025, "all", "old1")
        h.seedNewReleases("A", 2026, "F1", "other-folder")
        h.seedNewReleasesState("A", 2026, "all", lastSuccessAgo = hour / 2)

        val states = h.collect(h.repo.observeAlbumListState(newReleases))
        advanceUntilIdle()

        assertEquals(listOf("n2", "n1"), states.last().albums.map { it.id })
        assertTrue(states.last().settled)
        assertFalse(states.last().loadFailed)
        assertEquals(0, h.api.totalCalls)
    }

    @Test
    fun aStaleNewReleasesListIsShownThenReplacedByTheServersTwentyNewest() = runTest {
        val h = Harness(this)
        h.seedNewReleases("A", 2026, "all", "n1")
        h.seedNewReleasesState("A", 2026, "all", lastSuccessAgo = 2 * hour)
        h.api.albumListByYearHandler = { albumsCall((1L..30L).map { released("s$it", it) }) }

        val states = h.collect(h.repo.observeAlbumListState(newReleases))
        runCurrent()
        assertEquals("the saved list is on screen before the server answers", listOf("n1"), states.first().albums.map { it.id })

        advanceUntilIdle()

        assertEquals(listOf(Triple(2026, 2026, 500)), h.api.byYearRequests)
        assertEquals((30 downTo 11).map { "s$it" }, states.last().albums.map { it.id })
    }

    @Test
    fun theNewReleasesOfAnotherYearAreNotShownAndAreSyncedAfresh() = runTest {
        val h = Harness(this)
        h.seedNewReleases("A", 2025, "all", "last-year")
        h.seedNewReleasesState("A", 2025, "all", lastSuccessAgo = hour / 2)
        h.year = 2026
        h.api.albumListByYearHandler = { albumsCall(listOf(released("fresh", 1))) }

        val states = h.collect(h.repo.observeAlbumListState(newReleases))
        advanceUntilIdle()

        assertEquals(listOf("fresh"), states.last().albums.map { it.id })
        assertEquals(listOf(Triple(2026, 2026, 500)), h.api.byYearRequests)
        assertNotNull(h.store.get(SyncKey("A", SyncResource.ALBUM_LIST, "newReleases|2026|all")))
        assertEquals("last year's rows are left as they are", 1, h.albumDao.countEntries("A", "newReleases|2025|all"))
    }

    @Test
    fun theNewReleasesSectionShowsTheSavedListOfflineWithNoNotice() = runTest {
        val h = Harness(this)
        h.seedNewReleases("A", 2026, "all", "n1", "n2")
        h.seedNewReleasesState("A", 2026, "all", lastSuccessAgo = hour / 2)

        val states = h.newReleasesStates(MutableLiveData(true))
        advanceUntilIdle()

        assertEquals("the saved list, no notice", SectionState.DATA, states.last())
        assertEquals("nothing was asked of the server", 0, h.api.totalCalls)
    }

    @Test
    fun aFailedNewReleasesLoadKeepsTheSavedListWithTheNoticeOnlineAndWithoutItOffline() = runTest {
        val h = Harness(this)
        h.seedNewReleases("A", 2026, "all", "n1")
        h.seedNewReleasesState("A", 2026, "all", lastSuccessAgo = 2 * hour)
        h.api.albumListByYearHandler = { networkFailure() }
        val offline = MutableLiveData(false)

        val states = h.newReleasesStates(offline)
        advanceUntilIdle()

        assertEquals(SectionState.DATA_WITH_NOTICE, states.last())
        assertEquals("the saved list is kept", listOf("n1"), h.albumDao.entries.values.map { it.albumId })

        offline.value = true
        assertEquals(SectionState.DATA, states.last())
    }

    @Test
    fun aNewReleasesAnswerWithNoAlbumsIsNoContentAndAFailureWithNothingSavedIsNot() = runTest {
        val answered = Harness(this)
        answered.api.albumListByYearHandler = { albumsCall(emptyList()) }
        val answeredStates = answered.newReleasesStates(MutableLiveData(false))
        advanceUntilIdle()
        assertEquals(SectionState.EMPTY, answeredStates.last())
        assertFalse("loading is shown until the answer", SectionState.EMPTY == answeredStates.first())

        val failed = Harness(this)
        failed.api.albumListByYearHandler = { networkFailure() }
        val offline = MutableLiveData(false)
        val failedStates = failed.newReleasesStates(offline)
        advanceUntilIdle()
        assertEquals(SectionState.NOTICE_ONLY, failedStates.last())
        offline.value = true
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, failedStates.last())
    }

    @Test
    fun refreshingTheNewReleasesForcesTheRequestPastFreshness() = runTest {
        val h = Harness(this)
        h.seedNewReleasesState("A", 2026, "all", lastSuccessAgo = 1_000L)
        h.api.albumListByYearHandler = { albumsCall(listOf(released("n1", 1))) }

        assertEquals(SyncOutcome.Skipped("fresh"), h.repo.refreshAlbumList(newReleases, force = false))
        assertEquals(0, h.api.totalCalls)

        assertEquals(SyncOutcome.Success, h.repo.refreshAlbumList(newReleases, force = true))
        assertEquals(1, h.api.byYearRequests.size)
    }

    @Test
    fun theNetworkOnlyNewReleasesAskTheSessionForThisYearAndPersistNothing() = runTest {
        val h = Harness(this, serverIds = emptySet(), activeId = "A")
        h.sessionApi.albumListByYearHandler = { albumsCall((1L..25L).map { released("x$it", it) }) }

        val lists = h.collect(h.repo.observeAlbumListState(newReleases))
        advanceUntilIdle()

        assertEquals(listOf(Triple(2026, 2026, 500)), h.sessionApi.byYearRequests)
        assertEquals((25 downTo 6).map { "x$it" }, lists.last().albums.map { it.id })
        assertEquals(0, h.api.totalCalls)
        assertEquals(0, h.albumDao.writeCalls)
    }

    // -------------------------------------------------------------------------------- Library tab sample

    private val manyIds = (1..30).map { "a%02d".format(it) }.toTypedArray()

    @Test
    fun sampleIsPickedFromTheCacheAndCappedAtTheRequestedSize() = runTest {
        val h = Harness(this)
        h.seedFreshCatalogue("A", *manyIds)

        val samples = h.collect(h.repo.observeCatalogueSample(10, seed = 7L))
        advanceUntilIdle()

        val last = samples.last()
        assertEquals(10, last.albums.size)
        assertEquals("no duplicates", 10, last.albums.map { it.id }.toSet().size)
        assertTrue(last.albums.all { it.id in manyIds })
        assertTrue(last.settled)
        assertFalse(last.loadFailed)
        assertEquals("fresh cache: the sample makes no remote call", 0, h.api.totalCalls)
    }

    @Test
    fun aSmallCatalogueIsReturnedWhole() = runTest {
        val h = Harness(this)
        h.seedFreshCatalogue("A", "a1", "a2", "a3")

        val samples = h.collect(h.repo.observeCatalogueSample(10, seed = 1L))
        advanceUntilIdle()

        assertEquals(setOf("a1", "a2", "a3"), samples.last().albums.map { it.id }.toSet())
    }

    @Test
    fun theSamePickIsKeptWhenOnlyTheSyncStateChanges() = runTest {
        val h = Harness(this)
        h.seedCatalogue("A", *manyIds)
        h.seedState("A", SyncResource.ALBUM_CATALOGUE, "all", lastSuccessAgo = 13 * hour)
        h.api.scanHandler = { networkFailure() }
        h.api.albumListHandler = { networkFailure() }

        val samples = h.collect(h.repo.observeCatalogueSample(10, seed = 3L))
        advanceUntilIdle()

        // The sync went refreshing -> failed (state-only changes): the albums are the same ones,
        // and only the failure flag made a new emission.
        assertTrue(samples.size <= 2)
        val ids = samples.map { s -> s.albums.map { it.id } }.toSet()
        assertEquals("one pick for every state", 1, ids.size)
        assertTrue(samples.last().loadFailed)
        assertEquals(10, samples.last().albums.size)
    }

    @Test
    fun theSamePickIsKeptWhenTheFlowIsCollectedAgainWithTheSameSeed() = runTest {
        val h = Harness(this)
        h.seedFreshCatalogue("A", *manyIds)

        val first = h.collect(h.repo.observeCatalogueSample(10, seed = 42L))
        advanceUntilIdle()
        val second = h.collect(h.repo.observeCatalogueSample(10, seed = 42L))
        advanceUntilIdle()
        val third = h.collect(h.repo.observeCatalogueSample(10, seed = 43L))
        advanceUntilIdle()

        assertEquals(first.last().albums.map { it.id }, second.last().albums.map { it.id })
        assertTrue("another seed reshuffles", first.last().albums.map { it.id } != third.last().albums.map { it.id })
    }

    @Test
    fun theSampleIsPickedAgainWhenTheCachedListChanges() = runTest {
        val h = Harness(this)
        // No larger than the sample size, so every cached album is in the sample.
        h.seedFreshCatalogue("A", "a1", "a2", "a3")

        val samples = h.collect(h.repo.observeCatalogueSample(10, seed = 5L))
        advanceUntilIdle()
        assertEquals(setOf("a1", "a2", "a3"), samples.last().albums.map { it.id }.toSet())

        h.seedCatalogue("A", "new1")
        advanceTimeBy(1_000)
        advanceUntilIdle()

        assertTrue("new1" in samples.last().albums.map { it.id })
        assertEquals(setOf("a1", "a2", "a3", "new1"), samples.last().albums.map { it.id }.toSet())
    }

    @Test
    fun aPersistedErrorIsNotAFailureWhileASyncIsRunning() = runTest {
        val h = Harness(this)
        h.seedCatalogue("A", "a1", "a2")
        h.seedState("A", SyncResource.ALBUM_CATALOGUE, "all", lastSuccessAgo = 13 * hour, error = "NETWORK")
        h.api.scanHandler = { FakeCall() } // never answers: the sync stays in flight

        val samples = h.collect(h.repo.observeCatalogueSample(10, seed = 1L))
        runCurrent()

        assertEquals(1, h.api.scanCalls)
        assertEquals(setOf("a1", "a2"), samples.last().albums.map { it.id }.toSet())
        assertFalse("the error is from an earlier attempt", samples.last().loadFailed)
    }

    @Test
    fun theErrorComesBackWhenTheRefreshFailsAgain() = runTest {
        val h = Harness(this)
        h.seedCatalogue("A", "a1", "a2")
        h.seedState("A", SyncResource.ALBUM_CATALOGUE, "all", lastSuccessAgo = 13 * hour, error = "NETWORK")
        h.api.scanHandler = { networkFailure() }
        h.api.albumListHandler = { networkFailure() }

        val samples = h.collect(h.repo.observeCatalogueSample(10, seed = 1L))
        advanceUntilIdle()

        assertTrue(samples.last().loadFailed)
        assertEquals(2, samples.last().albums.size)
    }

    @Test
    fun theErrorIsGoneWhenTheRefreshSucceeds() = runTest {
        val h = Harness(this)
        h.seedCatalogue("A", "a1", "a2")
        h.seedState("A", SyncResource.ALBUM_CATALOGUE, "all", lastSuccessAgo = 13 * hour, error = "NETWORK")
        h.api.serve { listOf("a1", "a2") }

        val samples = h.collect(h.repo.observeCatalogueSample(10, seed = 1L))
        advanceUntilIdle()

        assertEquals(1, h.api.scanCalls)
        assertFalse(samples.last().loadFailed)
        assertTrue(samples.last().settled)
    }

    @Test
    fun anEmptyCacheWithAnErrorIsSettledAndFailed() = runTest {
        val h = Harness(this)
        h.api.scanHandler = { networkFailure() }
        h.api.albumListHandler = { networkFailure() }

        val samples = h.collect(h.repo.observeCatalogueSample(10, seed = 1L))
        advanceUntilIdle()

        assertEquals(AlbumSample(emptyList(), loadFailed = true, settled = true), samples.last())
    }

    @Test
    fun anAuthErrorCountsAsAFailureToo() = runTest {
        val h = Harness(this)
        h.seedCatalogue("A", "a1")
        h.seedState("A", SyncResource.ALBUM_CATALOGUE, "all", lastSuccessAgo = 1_000L, error = "AUTH")

        val samples = h.collect(h.repo.observeCatalogueSample(10, seed = 1L))
        advanceUntilIdle()

        assertTrue(samples.last().loadFailed)
        assertEquals(listOf("a1"), samples.last().albums.map { it.id })
    }

    @Test
    fun anEmptyCacheIsNotSettledWhileTheFirstLoadRuns() = runTest {
        val h = Harness(this)
        h.api.scanHandler = { FakeCall() } // never answers

        val samples = h.collect(h.repo.observeCatalogueSample(10, seed = 1L))
        runCurrent()

        assertEquals(AlbumSample(emptyList(), loadFailed = false, settled = false), samples.last())
    }

    @Test
    fun anEmptyCatalogueTheServerAnsweredIsSettledWithoutFailure() = runTest {
        val h = Harness(this)
        h.api.serve { emptyList() }

        val samples = h.collect(h.repo.observeCatalogueSample(10, seed = 1L))
        advanceUntilIdle()

        assertEquals(AlbumSample(emptyList(), loadFailed = false, settled = true), samples.last())
    }

    @Test
    fun noSessionIsSettledAndEmpty() = runTest {
        val h = Harness(this, activeId = null)

        val samples = h.collect(h.repo.observeCatalogueSample(10, seed = 1L))
        advanceUntilIdle()

        assertEquals(AlbumSample(emptyList(), loadFailed = false, settled = true), samples.last())
    }

    @Test
    fun networkOnlySampleComesFromTheSessionAndPersistsNothing() = runTest {
        val h = Harness(this, serverIds = emptySet(), activeId = "A")
        h.sessionApi.serve { manyIds.toList() }

        val samples = h.collect(h.repo.observeCatalogueSample(10, seed = 9L))
        advanceUntilIdle()

        assertFalse("not settled before the answer", samples.first().settled)
        assertEquals(10, samples.last().albums.size)
        assertTrue(samples.last().settled)
        assertEquals(0, h.albumDao.writeCalls)
    }

    @Test
    fun networkOnlyFailureIsFailedAndSettled() = runTest {
        val h = Harness(this, offlineEnabled = false)
        h.sessionApi.albumListHandler = { networkFailure() }

        val samples = h.collect(h.repo.observeCatalogueSample(10, seed = 9L))
        advanceUntilIdle()

        assertEquals(AlbumSample(emptyList(), loadFailed = true, settled = true), samples.last())
    }

    @Test
    fun catalogueSampleLiveDataBridgesTheFlowAndRefreshCatalogueAsyncForcesASync() = runTest {
        val h = Harness(this)
        h.seedFreshCatalogue("A", "a1", "a2")
        h.api.serve { listOf("a1", "a2", "a3") }

        val seen = mutableListOf<AlbumSample>()
        h.repo.catalogueSampleLiveData(10, 1L).observeForever { seen += it }
        advanceUntilIdle()
        assertEquals(setOf("a1", "a2"), seen.last().albums.map { it.id }.toSet())

        h.repo.refreshCatalogueAsync(force = true)
        advanceTimeBy(1_000)
        advanceUntilIdle()

        assertEquals(setOf("a1", "a2", "a3"), seen.last().albums.map { it.id }.toSet())
    }

    // -------------------------------------------------------------------------------- Home list state bridge

    @Test
    fun albumListStateComesFromTheCacheWithoutAFailure() = runTest {
        val h = Harness(this)
        h.seedList("A", "newest", "all", "n2", "n1")
        h.seedListState("A", "newest", "all", lastSuccessAgo = hour / 2)

        val states = h.collect(h.repo.observeAlbumListState("newest"))
        advanceUntilIdle()

        assertEquals(AlbumListState(states.last().albums, loadFailed = false, settled = true), states.last())
        assertEquals(listOf("n2", "n1"), states.last().albums.map { it.id })
        assertEquals("a fresh list makes no remote call", 0, h.api.totalCalls)
    }

    @Test
    fun albumListStateFailsWhenTheRevalidationFailsAndKeepsTheCachedAlbums() = runTest {
        val h = Harness(this)
        h.seedList("A", "recent", "all", "r1", "r2")
        h.seedListState("A", "recent", "all", lastSuccessAgo = 2 * hour)
        h.api.albumListHandler = { networkFailure() }

        val states = h.collect(h.repo.observeAlbumListState("recent"))
        advanceUntilIdle()

        assertTrue(states.last().loadFailed)
        assertTrue(states.last().settled)
        assertEquals(listOf("r1", "r2"), states.last().albums.map { it.id })
        assertTrue("the cached list is never emptied", states.none { it.albums.isEmpty() })
    }

    @Test
    fun albumListStateOfAnEmptyCacheWithAnErrorIsSettledAndFailed() = runTest {
        val h = Harness(this)
        h.api.albumListHandler = { networkFailure() }

        val states = h.collect(h.repo.observeAlbumListState("frequent"))
        advanceUntilIdle()

        assertEquals(AlbumListState(emptyList(), loadFailed = true, settled = true), states.last())
    }

    @Test
    fun aPersistedListErrorIsNotAFailureWhileASyncIsRunning() = runTest {
        val h = Harness(this)
        h.seedList("A", "frequent", "all", "f1")
        h.seedState("A", SyncResource.ALBUM_LIST, "frequent|all", lastSuccessAgo = 2 * hour, error = "NETWORK")
        h.api.albumListHandler = { FakeCall() } // never answers: the sync stays in flight

        val states = h.collect(h.repo.observeAlbumListState("frequent"))
        runCurrent()

        assertEquals(1, h.api.albumListOffsets.size)
        assertEquals(listOf("f1"), states.last().albums.map { it.id })
        assertFalse("the error is from an earlier attempt", states.last().loadFailed)
    }

    @Test
    fun theListErrorIsGoneWhenTheRefreshSucceeds() = runTest {
        val h = Harness(this)
        h.seedList("A", "newest", "all", "n1")
        h.seedState("A", SyncResource.ALBUM_LIST, "newest|all", lastSuccessAgo = 2 * hour, error = "NETWORK")
        h.api.serve { listOf("n9", "n1") }

        val states = h.collect(h.repo.observeAlbumListState("newest"))
        advanceUntilIdle()

        assertFalse(states.last().loadFailed)
        assertEquals(listOf("n9", "n1"), states.last().albums.map { it.id })
    }

    @Test
    fun anAuthErrorCountsAsAListFailureToo() = runTest {
        val h = Harness(this)
        h.seedList("A", "newest", "all", "n1")
        h.seedState("A", SyncResource.ALBUM_LIST, "newest|all", lastSuccessAgo = 1_000L, error = "AUTH")

        val states = h.collect(h.repo.observeAlbumListState("newest"))
        advanceUntilIdle()

        assertTrue(states.last().loadFailed)
    }

    @Test
    fun anEmptyListIsNotSettledWhileTheFirstLoadRuns() = runTest {
        val h = Harness(this)
        h.api.albumListHandler = { FakeCall() } // never answers

        val states = h.collect(h.repo.observeAlbumListState("newest"))
        runCurrent()

        assertEquals(AlbumListState(emptyList(), loadFailed = false, settled = false), states.last())
    }

    @Test
    fun anEmptyListTheServerAnsweredIsSettledWithoutFailure() = runTest {
        val h = Harness(this)
        h.api.serve { emptyList() }

        val states = h.collect(h.repo.observeAlbumListState("newest"))
        advanceUntilIdle()

        assertEquals(AlbumListState(emptyList(), loadFailed = false, settled = true), states.last())
    }

    @Test
    fun albumListStateWithoutASessionIsSettledAndEmpty() = runTest {
        val h = Harness(this, activeId = null)

        val states = h.collect(h.repo.observeAlbumListState("newest"))
        advanceUntilIdle()

        assertEquals(AlbumListState(emptyList(), loadFailed = false, settled = true), states.last())
    }

    @Test
    fun albumListStatesOfOtherTypesAreIndependent() = runTest {
        val h = Harness(this)
        h.seedList("A", "newest", "all", "n1")
        h.seedList("A", "recent", "all", "r1")
        h.seedState("A", SyncResource.ALBUM_LIST, "newest|all", lastSuccessAgo = 1_000L, error = "NETWORK")
        h.seedListState("A", "recent", "all", lastSuccessAgo = hour / 2)

        val newest = h.collect(h.repo.observeAlbumListState("newest"))
        val recent = h.collect(h.repo.observeAlbumListState("recent"))
        advanceUntilIdle()

        assertTrue(newest.last().loadFailed)
        assertFalse(recent.last().loadFailed)
    }

    @Test
    fun networkOnlyAlbumListStateIsSettledAfterTheAnswerAndPersistsNothing() = runTest {
        val h = Harness(this, serverIds = emptySet(), activeId = "A")
        h.sessionApi.serve { listOf("x1", "x2") }

        val states = h.collect(h.repo.observeAlbumListState("frequent"))
        advanceUntilIdle()

        assertEquals(listOf(AlbumListState(states.last().albums, loadFailed = false, settled = true)), states)
        assertEquals(listOf("x1", "x2"), states.last().albums.map { it.id })
        assertEquals(0, h.albumDao.writeCalls)
    }

    @Test
    fun networkOnlyAlbumListStateFailsWhenTheRequestFailsAndClearsTheFailureOnTheNextAttempt() = runTest {
        val h = Harness(this, offlineEnabled = false)
        h.sessionApi.albumListHandler = { networkFailure() }

        val states = h.collect(h.repo.observeAlbumListState("newest"))
        advanceUntilIdle()

        assertEquals(listOf(AlbumListState(emptyList(), loadFailed = true, settled = true)), states)

        h.sessionApi.serve { listOf("x3") }
        h.repo.refreshAlbumList("newest", force = true)
        advanceUntilIdle()

        assertEquals(
            "the stale failure is cleared when the new attempt starts, then the answer",
            listOf(
                AlbumListState(emptyList(), loadFailed = true, settled = true),
                AlbumListState(emptyList(), loadFailed = false, settled = true),
                AlbumListState(states.last().albums, loadFailed = false, settled = true),
            ),
            states,
        )
        assertEquals(listOf("x3"), states.last().albums.map { it.id })
    }

    @Test
    fun albumListStateBridgeDeliversStatesAndAForcedRefreshUpdatesIt() = runTest {
        val h = Harness(this)
        h.seedList("A", "newest", "all", "n1")
        h.seedListState("A", "newest", "all", lastSuccessAgo = hour / 2)
        h.api.serve { listOf("n7", "n1") }

        val seen = mutableListOf<AlbumListState>()
        h.repo.albumListStateLiveData("newest").observeForever { seen += it }
        advanceUntilIdle()
        assertEquals(listOf("n1"), seen.last().albums.map { it.id })

        h.repo.refreshAlbumListAsync("newest", force = true)
        advanceUntilIdle()

        assertEquals(listOf("n7", "n1"), seen.last().albums.map { it.id })
        assertFalse(seen.last().loadFailed)
    }

    @Test
    fun suspendingCachedAlbumTracksFollowTheSameRulesAsTheBridge() = runTest {
        val h = Harness(this)
        h.seedAlbumWithTracks("A", "x", "t1", "t2")
        h.seedAlbumWithTracks("A", "partial", "starred1")
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = hour)
        val before = h.activity()

        assertEquals(listOf("t1", "t2"), h.repo.cachedAlbumTracks("x").map { it.id })
        assertEquals("D-3: no detail success, no tracks", emptyList<Child>(), h.repo.cachedAlbumTracks("partial"))
        assertEquals(emptyList<Child>(), h.repo.cachedAlbumTracks("missing"))
        assertEquals("read-only", before, h.activity())
    }

    @Test
    fun suspendingCachedAlbumTracksAreEmptyWithoutAServerOrWithTheKillSwitchOff() = runTest {
        val noServer = Harness(this, activeId = null)
        noServer.seedAlbumWithTracks("A", "x", "t1")
        assertEquals(emptyList<Child>(), noServer.repo.cachedAlbumTracks("x"))

        val off = Harness(this, offlineEnabled = false)
        off.seedAlbumWithTracks("A", "x", "t1")
        off.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = hour)
        assertEquals(emptyList<Child>(), off.repo.cachedAlbumTracks("x"))
    }

    // -------------------------------------------------------------------------------- network-only pull

    /** A request that is answered when the test says so. */
    private class HeldCall(private val pending: FakeCall = FakeCall()) : Call<ApiResponse> by pending {
        private var callback: Callback<ApiResponse>? = null

        override fun enqueue(callback: Callback<ApiResponse>) {
            this.callback = callback
        }

        fun albums(vararg ids: String) = albumPageCall(ids.toList()).enqueue(callback!!)
    }

    /** Holds back the first page of every read of the network-only catalogue, in the order the reads ask. */
    private fun Harness.holdReads(): List<HeldCall> {
        val reads = mutableListOf<HeldCall>()
        sessionApi.albumListHandler = { offset ->
            if (offset > 0) albumPageCall(emptyList()) else HeldCall().also { reads += it }
        }
        return reads
    }

    private fun AlbumCatalogueUiState.ids() = albums.map { it.id }

    private fun TestScope.answer(read: HeldCall, vararg ids: String) {
        read.albums(*ids)
        advanceUntilIdle()
    }

    @Test
    fun aFolderChangeDuringAPullReadsTheNewFolderAndThePullsAnswerDoesNotReplaceIt() = runTest {
        val h = Harness(this, serverIds = emptySet())
        val reads = h.holdReads()
        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()
        answer(reads[0], "a1")
        val pull = h.appScope.async { h.repo.pullCatalogue() }
        advanceUntilIdle()

        h.folderId = "F2"
        h.reload.emit(Unit)
        advanceUntilIdle()

        assertEquals("the new folder is read", 3, reads.size)
        assertEquals("F2", h.sessionApi.albumListFolders.last())
        assertTrue(states.last().isRefreshing)
        answer(reads[2], "b1")
        answer(reads[1], "a2")
        assertEquals(listOf("b1"), states.last().ids())
        assertEquals(SyncOutcome.Success, pull.await())
    }

    @Test
    fun aReloadDuringAPullReadsAgainAndThePullsOlderAnswerIsNotShown() = runTest {
        val h = Harness(this, serverIds = emptySet())
        val reads = h.holdReads()
        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()
        answer(reads[0], "a1")
        h.appScope.async { h.repo.pullCatalogue() }
        advanceUntilIdle()

        h.reload.emit(Unit)
        advanceUntilIdle()
        assertEquals(3, reads.size)
        answer(reads[1], "older")

        assertEquals("the pull's answer is older than the read after the change", emptyList<String>(), states.last().ids())
        assertTrue(states.last().isRefreshing)
        answer(reads[2], "newer")
        assertEquals(listOf("newer"), states.last().ids())
    }

    @Test
    fun aCollectionStartedDuringAPullThatDeliversNothingHasItsOwnRead() = runTest {
        val h = Harness(this, serverIds = emptySet())
        val reads = h.holdReads()
        val pull = h.appScope.async { h.repo.pullCatalogue() }
        advanceUntilIdle()

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        val samples = h.collect(h.repo.observeCatalogueSample(1, 0L))
        advanceUntilIdle()
        pull.cancel()
        advanceUntilIdle()

        assertEquals("each collection reads for itself", 3, reads.size)
        assertTrue(states.last().isRefreshing)
        answer(reads[1], "a1")
        answer(reads[2], "a1")
        assertEquals(listOf("a1"), states.last().ids())
        assertEquals(listOf("a1"), samples.last().albums.map { it.id })
    }

    @Test
    fun aReconnectReadLeftToAPullIsMadeWhenThePullEndsWithoutAnAnswer() = runTest {
        val h = Harness(this, serverIds = emptySet())
        val reads = h.holdReads()
        h.goOffline()
        h.noNetwork = false
        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()
        val pull = h.appScope.async { h.repo.pullCatalogue() }
        advanceUntilIdle()

        h.comeBack()
        assertEquals("the running pull reads for the reconnect", 1, reads.size)
        pull.cancel()
        advanceUntilIdle()

        assertEquals(2, reads.size)
        answer(reads[1], "a1")
        assertEquals(listOf("a1"), states.last().ids())
    }

    @Test
    fun aReconnectReadsWhenTheRunningPullIsOlderThanTheCollectionWhichDoesNotShowItsAnswer() = runTest {
        val h = Harness(this, serverIds = emptySet())
        val reads = h.holdReads()
        h.goOffline()
        h.noNetwork = false
        h.appScope.async { h.repo.pullCatalogue() }
        advanceUntilIdle()
        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()

        h.comeBack()
        assertEquals(2, reads.size)
        answer(reads[1], "newer")
        answer(reads[0], "older")

        assertEquals(listOf("newer"), states.last().ids())
    }

    @Test
    fun aPullStartedAfterTheReadOfACollectionReplacesIt() = runTest {
        val h = Harness(this, serverIds = emptySet())
        val reads = h.holdReads()
        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()
        h.appScope.async { h.repo.pullCatalogue() }
        advanceUntilIdle()

        answer(reads[1], "newer")
        answer(reads[0], "older")

        assertEquals(listOf("newer"), states.last().ids())
        assertFalse(states.last().isRefreshing)
    }

    // -------------------------------------------------------------------------------- reconnect (P6-T4)

    /** Offline mode, with the revalidator's collector already running. */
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
    fun asyncSwitchRefreshCapturesEachFolderBeforeDispatch() = runTest {
        val h = Harness(this)
        h.api.serve { listOf("a1") }
        h.folderId = "F1"
        h.repo.refreshAlbumListAsync("newest", true)
        h.folderId = "F2"
        h.repo.refreshAlbumListAsync("newest", true)
        advanceUntilIdle()
        assertEquals(setOf("F1", "F2"), h.api.albumListFolders.toSet())
        assertEquals(1, h.albumDao.countEntries("A", "newest|F1"))
        assertEquals(1, h.albumDao.countEntries("A", "newest|F2"))
    }

    @Test
    fun offlineBindOfCatalogueAndListMakesNoRequestsUntilReconnect() = runTest {
        val h = Harness(this)
        h.api.serve { listOf("a1") }
        h.goOffline()
        h.collect(h.repo.observeCatalogue(h.reload))
        h.collect(h.repo.observeAlbumListState("newest"))
        advanceUntilIdle()
        assertEquals(0, h.api.totalCalls)
        h.comeBack()
        assertTrue(h.api.albumListTypes.contains("alphabeticalByName"))
        assertTrue(h.api.albumListTypes.contains("newest"))
    }

    @Test
    fun offlineNetworkOnlyBindWaitsForReconnect() = runTest {
        val h = Harness(this, offlineEnabled = false)
        h.sessionApi.serve { listOf("a1") }
        h.goOffline()
        h.collect(h.repo.observeCatalogue(h.reload))
        h.collect(h.repo.observeAlbumListState("newest"))
        advanceUntilIdle()
        assertEquals(0, h.sessionApi.totalCalls)
        h.comeBack()
        assertTrue(h.sessionApi.albumListTypes.contains("newest"))
        assertTrue(h.sessionApi.albumListOffsets.isNotEmpty())
    }

    @Test
    fun aFailedCatalogueIsForcedPastTheCooldownWhenOfflineModeEnds() = runTest {
        val h = Harness(this)
        h.seedCatalogue("A", "a1")
        h.seedState("A", SyncResource.ALBUM_CATALOGUE, "all", lastSuccessAgo = null, lastAttemptAgo = 1_000L, error = "network")
        h.api.serve { listOf("a1", "a2") }
        h.goOffline()

        h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()
        assertEquals("the normal sync is inside the cool-down", 0, h.api.albumListOffsets.size)

        h.comeBack()

        assertEquals("one forced pass: its page and the empty one past it", listOf(0, 2), h.api.albumListOffsets)
        assertNotNull(h.store.get(h.catalogueKey("A"))!!.lastSuccessAt)
    }

    @Test
    fun aFailedAlbumDetailIsForcedWhenOfflineModeEnds() = runTest {
        val h = Harness(this)
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = null, lastAttemptAgo = 1_000L, error = "network")
        h.api.albumHandler = { albumDetailCall("x", listOf("t1")) }
        h.goOffline()

        h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()
        assertEquals(0, h.api.albumCalls)

        h.comeBack()

        assertEquals(1, h.api.albumCalls)
        assertEquals(listOf("x"), h.api.albumIds)
    }

    @Test
    fun aFailedAlbumListIsForcedWhenOfflineModeEnds() = runTest {
        val h = Harness(this)
        h.seedState("A", SyncResource.ALBUM_LIST, AlbumListSynchronizer.listKey("newest", "all"), lastSuccessAgo = null, lastAttemptAgo = 1_000L, error = "network")
        h.api.serve { listOf("n1") }
        h.goOffline()

        h.collect(h.repo.observeAlbumListState("newest"))
        advanceUntilIdle()
        assertEquals(0, h.api.albumListOffsets.size)

        h.comeBack()

        assertEquals(listOf("newest"), h.api.albumListTypes)
    }

    @Test
    fun aHealthyFreshAlbumKeyMakesNoRequestWhenOfflineModeEnds() = runTest {
        val h = Harness(this)
        h.seedFreshCatalogue("A", "a1")
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = hour)
        h.goOffline()

        h.collect(h.repo.observeCatalogue(h.reload))
        h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()
        h.comeBack()

        assertEquals(0, h.api.totalCalls)
    }

    @Test
    fun anAlbumFlowThatIsNoLongerCollectedMakesNoRequestWhenOfflineModeEnds() = runTest {
        val h = Harness(this)
        h.seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = null, lastAttemptAgo = 1_000L, error = "network")
        h.api.albumHandler = { albumDetailCall("x", listOf("t1")) }
        h.goOffline()
        val job = launch { h.repo.observeAlbumDetail("x").collect { } }
        advanceUntilIdle()

        job.cancel()
        advanceUntilIdle()
        h.comeBack()

        assertEquals(0, h.api.albumCalls)
    }
}
