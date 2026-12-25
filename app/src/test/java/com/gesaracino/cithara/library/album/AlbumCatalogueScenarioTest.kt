package com.gesaracino.cithara.library.album

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.library.entity.LibraryAlbumEntity
import com.gesaracino.cithara.database.library.entity.LibraryAlbumListEntryEntity
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import com.gesaracino.cithara.library.fakes.FakeLibraryAlbumDao
import com.gesaracino.cithara.library.fakes.FakeLibrarySongDao
import com.gesaracino.cithara.library.fakes.FakeLibrarySyncStateDao
import com.gesaracino.cithara.library.fakes.FakeRemoteProvider
import com.gesaracino.cithara.library.fakes.FakeServerDao
import com.gesaracino.cithara.library.fakes.PassThroughTransactionRunner
import com.gesaracino.cithara.library.fakes.ScriptedLibraryApi
import com.gesaracino.cithara.library.fakes.albumPageCall
import com.gesaracino.cithara.library.remote.FakeCall
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.httpErrorCall
import com.gesaracino.cithara.library.remote.okApiResponse
import com.gesaracino.cithara.library.remote.successCall
import com.gesaracino.cithara.library.sync.Freshness
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncScopes
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.AlbumWithSongsID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.DiscTitle
import com.gesaracino.cithara.testutil.MainDispatcherRule
import java.io.IOException
import java.util.concurrent.TimeUnit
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
import kotlinx.coroutines.test.advanceUntilIdle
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

/**
 * Scenario gap tests of Phase 7 (P7-T1) for the album catalogue and the album page, over the fake
 * DAOs and a scripted API on virtual time: S2 (progressive pages), S9 (server switch), S10 (no empty
 * list on a failing refresh), S17 (music-folder switch) and AC-14 (disc titles offline). The data
 * correctness against real Room is covered by the shared integration tests.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AlbumCatalogueScenarioTest {
    @get:Rule(order = 0) val instantTaskRule = InstantTaskExecutorRule()
    @get:Rule(order = 1) val mainRule = MainDispatcherRule()

    private val base = 10_000_000_000L
    private val hour = TimeUnit.HOURS.toMillis(1)
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    /** A call that parks its callback until [release], so a request can stay in flight. */
    private class HeldCall(private val answer: Call<ApiResponse>) : Call<ApiResponse> by answer {
        private var held: Callback<ApiResponse>? = null
        val isHeld: Boolean get() = held != null

        override fun enqueue(callback: Callback<ApiResponse>) {
            held = callback
        }

        fun release() {
            val callback = held ?: return
            held = null
            answer.enqueue(callback)
        }
    }

    private inner class Harness(
        val testScope: TestScope,
        serverIds: Set<String> = setOf("A"),
        activeId: String? = "A",
        pageSize: Int = 500,
    ) {
        val dispatcher: CoroutineDispatcher = StandardTestDispatcher(testScope.testScheduler)
        val dispatchers = object : DispatcherProvider {
            override val main = dispatcher
            override val default = dispatcher
            override val io = dispatcher
        }

        val api = ScriptedLibraryApi()
        val albumDao = FakeLibraryAlbumDao()
        val songDao = FakeLibrarySongDao()
        val serverDao = FakeServerDao(*serverIds.toTypedArray())
        val stateDao = FakeLibrarySyncStateDao()
        val tx = PassThroughTransactionRunner()
        val provider = FakeRemoteProvider(api, serverIds)

        /** The selected music folder, read by the repository and by the synchronizers. */
        var folderId: String? = null
        val clock: () -> Long = { base + testScope.testScheduler.currentTime }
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
            folderIdFor = { folderId },
            dispatchers = dispatchers,
            clock = clock,
            pageSize = pageSize,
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
            dispatchers = dispatchers,
            clock = clock,
        )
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
            sessionRemote = { LibraryRemoteDataSource(ScriptedLibraryApi()) },
            currentServerId = { active.value },
            offlineEnabled = true,
            scope = appScope,
            dispatchers = dispatchers,
            clock = clock,
        )
        val reload = MutableSharedFlow<Unit>(replay = 1).apply { tryEmit(Unit) }

        fun <T> collect(flow: Flow<T>): MutableList<T> {
            val out = mutableListOf<T>()
            collectScope.launch { flow.collect { out += it } }
            return out
        }

        suspend fun seedCatalogue(serverId: String, vararg ids: String, scope: String = "all") {
            ids.forEachIndexed { index, id ->
                albumDao.upsertAlbums(listOf(entity(serverId, id, "$serverId-$id")))
                albumDao.upsertEntries(
                    listOf(LibraryAlbumListEntryEntity(serverId, AlbumCatalogueSynchronizer.listKey(scope), id, index, 1L)),
                )
            }
        }

        suspend fun seedState(serverId: String, resource: SyncResource, scope: String, lastSuccessAgo: Long) {
            val now = clock()
            stateDao.upsert(
                LibrarySyncStateEntity(
                    serverId = serverId,
                    resource = resource.name,
                    scope = scope,
                    lastAttemptAt = now - lastSuccessAgo,
                    lastSuccessAt = now - lastSuccessAgo,
                    lastFullPassAt = now - lastSuccessAgo,
                    lastError = null,
                    generation = 1L,
                    changeToken = null,
                ),
            )
        }

        suspend fun seedCatalogueWithState(serverId: String, vararg ids: String, ago: Long) {
            seedCatalogue(serverId, *ids)
            seedState(serverId, SyncResource.ALBUM_CATALOGUE, "all", ago)
        }
    }

    private fun entity(serverId: String, id: String, name: String): LibraryAlbumEntity =
        AlbumID3(id = id, name = name).toEntity(serverId, 1L)

    private fun networkFailure() = FakeCall(failure = IOException("offline"))

    private fun List<AlbumCatalogueUiState>.names() = map { state -> state.albums.map { it.name } }

    // ----------------------------------------------------------------------------------- S2

    @Test
    fun s2_theCatalogueFlowEmitsPageOneBeforeThePassCompletes() = runTest {
        val h = Harness(this, pageSize = 2)
        val page2 = HeldCall(albumPageCall(listOf("a3")))
        h.api.albumListHandler = { offset ->
            when (offset) {
                0 -> albumPageCall(listOf("a1", "a2"))
                2 -> page2
                else -> albumPageCall(emptyList())
            }
        }

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()

        // Page 2 is still in flight: the screen already shows page 1, and says it is refreshing.
        assertTrue("the request for page 2 is held", page2.isHeld)
        val whileRunning = states.toList()
        assertEquals(listOf("a1", "a2"), whileRunning.last().albums.map { it.id })
        assertTrue(whileRunning.last().isRefreshing)
        assertNull("no success is recorded before the pass completes", whileRunning.last().lastSuccessAt)
        assertTrue("a3 is not shown yet", whileRunning.none { s -> s.albums.any { it.id == "a3" } })

        page2.release()
        advanceUntilIdle()

        // The pass completes: the same flow carries the whole catalogue and the success.
        val done = states.last()
        assertEquals(listOf("a1", "a2", "a3"), done.albums.map { it.id })
        assertFalse(done.isRefreshing)
        assertEquals(Freshness.FRESH, done.freshness)
        assertNotNull(done.lastSuccessAt)
        assertEquals("one pass: pages 0 and 2 and the empty one past them", listOf(0, 2, 3), h.api.albumListOffsets)
    }

    // ----------------------------------------------------------------------------------- S9

    @Test
    fun s9_switchingBackFromBToAEmitsAsCacheAlsoWhileOfflineAndNeverAnEmptyList() = runTest {
        val h = Harness(this, serverIds = setOf("A", "B"))
        // Both caches are stale, so each switch tries the network; the network is down.
        h.seedCatalogueWithState("A", "1", "2", ago = 13 * hour)
        h.seedCatalogueWithState("B", "1", "2", "3", ago = 13 * hour)
        h.api.scanHandler = { networkFailure() }
        h.api.albumListHandler = { networkFailure() }

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()
        assertEquals(listOf("A-1", "A-2"), states.last().albums.map { it.name })

        h.active.value = "B"
        advanceUntilIdle()
        assertEquals(listOf("B-1", "B-2", "B-3"), states.last().albums.map { it.name })

        val beforeSwitchBack = states.size
        h.active.value = "A"
        advanceUntilIdle()

        // Back on A, offline: A's own cache, with the error of the failed attempt, never an empty list.
        val afterSwitchBack = states.drop(beforeSwitchBack)
        assertTrue(afterSwitchBack.isNotEmpty())
        assertTrue("every emission has A's rows", afterSwitchBack.all { it.albums.map { a -> a.name } == listOf("A-1", "A-2") })
        assertEquals("NETWORK", afterSwitchBack.last().lastErrorCode)
        assertEquals(Freshness.STALE, afterSwitchBack.last().freshness)
        assertTrue(afterSwitchBack.last().settled)
        assertEquals("nothing was deleted by the failures", 0, h.albumDao.sweeps.size)
    }

    @Test
    fun s9_switchingTheServerWhileASyncOfAIsInFlightWritesOnlyRowsOfA() = runTest {
        val h = Harness(this, serverIds = setOf("A", "B"), pageSize = 2)
        h.seedCatalogueWithState("B", "b1", "b2", ago = hour) // fresh: B's flow starts no sync
        val page2 = HeldCall(albumPageCall(listOf("a3")))
        h.api.albumListHandler = { offset ->
            when (offset) {
                0 -> albumPageCall(listOf("a1", "a2"))
                2 -> page2
                else -> albumPageCall(emptyList())
            }
        }
        val bAlbumsBefore = h.albumDao.albums.filterKeys { it.first == "B" }.toMap()
        val bEntriesBefore = h.albumDao.entries.filterKeys { it.first == "B" }.toMap()
        val bStateBefore = h.store.get(SyncKey("B", SyncResource.ALBUM_CATALOGUE, "all"))

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()
        assertTrue("A's sync is in flight with page 1 written", page2.isHeld)
        assertEquals(setOf("a1", "a2"), h.albumDao.albums.keys.filter { it.first == "A" }.map { it.second }.toSet())

        // The user switches to B while A's sync is still running.
        h.active.value = "B"
        advanceUntilIdle()
        val afterSwitch = states.size
        assertEquals(listOf("B-b1", "B-b2"), states.last().albums.map { it.name })

        // A's sync finishes in the background.
        page2.release()
        advanceUntilIdle()

        assertTrue("every page the sync wrote belongs to A", h.albumDao.pages.flatten().all { it.serverId == "A" })
        assertEquals(setOf("a1", "a2", "a3"), h.albumDao.albums.keys.filter { it.first == "A" }.map { it.second }.toSet())
        assertEquals("B's albums are untouched", bAlbumsBefore, h.albumDao.albums.filterKeys { it.first == "B" })
        assertEquals("B's list entries are untouched", bEntriesBefore, h.albumDao.entries.filterKeys { it.first == "B" })
        assertEquals("the sweep ran for A only", setOf("A"), h.albumDao.sweeps.map { it.serverId }.toSet())
        assertNotNull(h.store.get(SyncKey("A", SyncResource.ALBUM_CATALOGUE, "all"))!!.lastSuccessAt)
        assertEquals("B's state is untouched", bStateBefore, h.store.get(SyncKey("B", SyncResource.ALBUM_CATALOGUE, "all")))
        // The screen shows B only, from the switch on.
        assertTrue(
            states.drop(afterSwitch - 1).flatMap { it.albums }.none { it.name!!.startsWith("A-") || it.id!!.startsWith("a") },
        )
    }

    // ----------------------------------------------------------------------------------- S10

    @Test
    fun s10_aFailingRefreshNeverMakesTheCatalogueFlowEmitAnEmptyList() = runTest {
        val h = Harness(this)
        h.seedCatalogueWithState("A", "a1", "a2", ago = 13 * hour)
        h.api.scanHandler = { networkFailure() }
        h.api.albumListHandler = { networkFailure() }

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()

        assertNeverEmptyAfterTheFirstNonEmpty(states)
        assertEquals(listOf("a1", "a2"), states.last().albums.map { it.id })
        assertEquals("NETWORK", states.last().lastErrorCode)
        assertTrue("the refresh really ran and failed", h.api.albumListOffsets.isNotEmpty())
    }

    @Test
    fun s10_aFailureOnPageTwoAfterAGoodPageOneNeverMakesTheCatalogueFlowEmitAnEmptyList() = runTest {
        val h = Harness(this, pageSize = 2)
        h.seedCatalogueWithState("A", "a1", "a2", "a3", "a4", ago = 13 * hour)
        h.api.albumListHandler = { offset ->
            if (offset == 0) albumPageCall(listOf("a1", "a2")) else httpErrorCall(500)
        }

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()

        assertNeverEmptyAfterTheFirstNonEmpty(states)
        assertEquals("nothing was swept: the cached rows stay", listOf("a1", "a2", "a3", "a4"), states.last().albums.map { it.id })
        assertEquals("HTTP_500", states.last().lastErrorCode)
        assertEquals(0, h.albumDao.sweeps.size)
        assertEquals(listOf(0, 2), h.api.albumListOffsets)
    }

    private fun assertNeverEmptyAfterTheFirstNonEmpty(states: List<AlbumCatalogueUiState>) {
        val first = states.indexOfFirst { it.albums.isNotEmpty() }
        assertTrue("the cache must be emitted", first >= 0)
        val empties = states.drop(first).count { it.albums.isEmpty() }
        assertEquals("emissions with an empty list after the first non-empty one (of ${states.size}: ${states.names()})", 0, empties)
    }

    // ----------------------------------------------------------------------------------- S17

    @Test
    fun s17_aMusicFolderSwitchEmitsTheNewFoldersListSyncsOnceAndKeepsThePreviousFoldersEntries() = runTest {
        val h = Harness(this)
        h.seedCatalogueWithState("A", "all1", "all2", ago = hour) // the "all" scope is fresh
        h.api.serve { listOf("f1a", "f1b", "f1c") }

        val states = h.collect(h.repo.observeCatalogue(h.reload))
        advanceUntilIdle()
        assertEquals(listOf("A-all1", "A-all2"), states.last().albums.map { it.name })
        assertEquals("fresh: no request yet", 0, h.api.totalCalls)
        val allSuccessAt = h.store.get(SyncKey("A", SyncResource.ALBUM_CATALOGUE, "all"))!!.lastSuccessAt

        // The user picks music folder F1.
        val beforeSwitch = states.size
        h.folderId = "F1"
        h.reload.tryEmit(Unit)
        advanceUntilIdle()

        val afterSwitch = states.drop(beforeSwitch)
        assertTrue("something was emitted for the new scope", afterSwitch.isNotEmpty())
        assertTrue(
            "the old folder's list is never shown under the new scope",
            afterSwitch.flatMap { it.albums }.none { it.id!!.startsWith("all") },
        )
        assertEquals("the new folder's list", listOf("f1a", "f1b", "f1c"), states.last().albums.map { it.id })
        assertEquals(Freshness.FRESH, states.last().freshness)

        // One sync, for the new scope, with the folder id.
        assertEquals(listOf(0, 3), h.api.albumListOffsets)
        assertEquals(listOf<String?>("F1", "F1"), h.api.albumListFolders)
        val folderKey = SyncKey("A", SyncResource.ALBUM_CATALOGUE, SyncScopes.folder("F1"))
        assertNotNull(h.store.get(folderKey)!!.lastSuccessAt)

        // The previous folder keeps its list entries and its state.
        assertEquals(2, h.albumDao.countEntries("A", AlbumCatalogueSynchronizer.listKey("all")))
        assertEquals(3, h.albumDao.countEntries("A", AlbumCatalogueSynchronizer.listKey("F1")))
        assertEquals(allSuccessAt, h.store.get(SyncKey("A", SyncResource.ALBUM_CATALOGUE, "all"))!!.lastSuccessAt)
        assertEquals("nothing was swept", 0, h.albumDao.sweeps.count { it.listKey == AlbumCatalogueSynchronizer.listKey("all") })
    }

    // ----------------------------------------------------------------------------------- AC-14

    private val discTitles = listOf(DiscTitle(1, "Side A"), DiscTitle(2, "Side B"))

    private fun discPairs(album: AlbumID3?) = album?.discTitles?.map { it.disc to it.title }

    private suspend fun Harness.seedAlbumWithDiscs() {
        albumDao.upsertAlbums(listOf(AlbumID3(id = "x", name = "Disc Album", discTitles = discTitles).toEntity("A", 1L)))
        songDao.upsertSongs(
            listOf(
                Child(id = "t1", title = "Track 1", track = 1, discNumber = 1).toSongEntity("A", "x", 1L),
                Child(id = "t2", title = "Track 2", track = 1, discNumber = 2).toSongEntity("A", "x", 1L),
            ),
        )
        seedState("A", SyncResource.ALBUM_DETAIL, "x", lastSuccessAgo = 25 * hour)
    }

    @Test
    fun ac14_discTitlesSurviveInTheCachedAlbumDetailWhenTheRefreshFails() = runTest {
        val h = Harness(this)
        h.seedAlbumWithDiscs()
        h.api.albumHandler = { networkFailure() }

        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()

        assertEquals("the stale album is refreshed once, and the refresh fails", 1, h.api.albumCalls)
        assertEquals("NETWORK", h.store.get(SyncKey("A", SyncResource.ALBUM_DETAIL, "x"))!!.lastError)
        val expected = listOf(1 to "Side A", 2 to "Side B")
        assertTrue(details.isNotEmpty())
        // Every emission, not only the last one, carries the disc titles and the tracks of both discs.
        for (detail in details) {
            assertEquals(expected, discPairs(detail.album))
            assertEquals(TracksState.AVAILABLE, detail.tracksState)
            assertEquals(listOf(1, 2), detail.tracks.map { it.discNumber })
        }
    }

    @Test
    fun ac14_discTitlesThatTheServerSentArePersistedAndEmittedFromRoom() = runTest {
        val h = Harness(this)
        val withDiscs = successCall(
            okApiResponse {
                album = AlbumWithSongsID3(
                    songs = listOf(
                        Child(id = "t1", title = "Track 1", track = 1, discNumber = 1),
                        Child(id = "t2", title = "Track 2", track = 1, discNumber = 2),
                    ),
                ).also {
                    it.id = "x"
                    it.name = "Disc Album"
                    it.discTitles = discTitles
                }
            },
        )
        h.api.albumHandler = { withDiscs }

        val details = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()

        // The stored entity carries them, and the flow emits that stored album.
        val stored = h.albumDao.albums["A" to "x"]!!
        assertNotNull(stored.extrasJson)
        val expected = listOf(1 to "Side A", 2 to "Side B")
        assertEquals(expected, discPairs(details.last().album))
        assertEquals(TracksState.AVAILABLE, details.last().tracksState)

        // A second collection starts from the cache alone (fresh: no request) and still has them.
        val again = h.collect(h.repo.observeAlbumDetail("x"))
        advanceUntilIdle()
        assertEquals(1, h.api.albumCalls)
        assertEquals(expected, discPairs(again.last().album))
    }
}
