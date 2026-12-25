package com.gesaracino.cithara.library.album

import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import com.gesaracino.cithara.library.fakes.FakeLibraryAlbumDao
import com.gesaracino.cithara.library.fakes.FakeLibrarySyncStateDao
import com.gesaracino.cithara.library.fakes.FakeRemoteProvider
import com.gesaracino.cithara.library.fakes.FakeServerDao
import com.gesaracino.cithara.library.fakes.PassThroughTransactionRunner
import com.gesaracino.cithara.library.fakes.ScriptedLibraryApi
import com.gesaracino.cithara.library.fakes.albumPageCall
import com.gesaracino.cithara.library.fakes.scanCall
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.remote.failedApiResponse
import com.gesaracino.cithara.library.remote.okApiResponse
import com.gesaracino.cithara.library.remote.successCall
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.subsonic.models.AlbumID3
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * Control flow of [AlbumCatalogueSynchronizer]: which remote calls happen, in which order, and
 * what is written or deleted. Data correctness against real Room is covered by
 * `AlbumCatalogueSyncIntegrationTest`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AlbumCatalogueSynchronizerTest {
    private val serverId = "srv"
    private val key = SyncKey(serverId, SyncResource.ALBUM_CATALOGUE, "all")
    private val listKey = AlbumCatalogueSynchronizer.listKey("all")
    private val now = 10_000_000_000L
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    private inner class Harness(
        testScope: TestScope,
        folderId: String? = null,
        pageSize: Int = 500,
        knownServers: Set<String> = setOf(serverId),
    ) {
        val dispatcher: CoroutineDispatcher = StandardTestDispatcher(testScope.testScheduler)
        val api = ScriptedLibraryApi()
        val albumDao = FakeLibraryAlbumDao()
        val serverDao = FakeServerDao(serverId)
        val stateDao = FakeLibrarySyncStateDao()
        val tx = PassThroughTransactionRunner()
        val provider = FakeRemoteProvider(api, knownServers)
        var clock = now
        val store = SyncStateStore(stateDao) { clock }
        val coordinatorScope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes += it }
        val synchronizer = AlbumCatalogueSynchronizer(
            albumDao = albumDao,
            serverDao = serverDao,
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = SyncCoordinator(coordinatorScope),
            remoteFactory = provider,
            tx = tx,
            folderIdFor = { folderId },
            dispatchers = object : DispatcherProvider {
                override val main = dispatcher
                override val default = dispatcher
                override val io = dispatcher
            },
            clock = { clock },
            pageSize = pageSize,
        )

        suspend fun state(): LibrarySyncStateEntity? = store.get(key)
        suspend fun seed(state: LibrarySyncStateEntity) = stateDao.upsert(state)
        fun serve(count: Int) = api.serve { (1..count).map { "a$it" } }
    }

    private fun state(
        lastAttemptAt: Long? = null,
        lastSuccessAt: Long? = null,
        lastFullPassAt: Long? = null,
        changeToken: String? = null,
        generation: Long = 0L,
    ) = LibrarySyncStateEntity(
        serverId = serverId,
        resource = SyncResource.ALBUM_CATALOGUE.name,
        scope = "all",
        lastAttemptAt = lastAttemptAt,
        lastSuccessAt = lastSuccessAt,
        lastFullPassAt = lastFullPassAt,
        lastError = null,
        generation = generation,
        changeToken = changeToken,
    )

    private val hour = TimeUnit.HOURS.toMillis(1)

    @Test
    fun freshMakesNoRemoteCalls() = runTest {
        val h = Harness(this)
        h.seed(state(lastAttemptAt = now - hour, lastSuccessAt = now - hour, lastFullPassAt = now - hour))

        val outcome = h.synchronizer.sync(serverId, force = false)

        assertEquals(SyncOutcome.Skipped("fresh"), outcome)
        assertEquals(0, h.api.totalCalls)
        assertEquals(0, h.provider.forServerCalls)
    }

    @Test
    fun cooldownMakesNoRemoteCallsUnlessForced() = runTest {
        val h = Harness(this)
        h.serve(3)
        // The last attempt failed 5 seconds ago.
        h.seed(state(lastAttemptAt = now - 5_000, lastSuccessAt = null))

        assertEquals(SyncOutcome.Skipped("cooldown"), h.synchronizer.sync(serverId, force = false))
        assertEquals(0, h.api.totalCalls)

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = true))
        assertTrue(h.api.albumListOffsets.isNotEmpty())
    }

    @Test
    fun noServerMakesNoCalls() = runTest {
        val h = Harness(this, knownServers = emptySet())

        assertEquals(SyncOutcome.Skipped("no-server"), h.synchronizer.sync(serverId, force = true))
        assertEquals(0, h.api.totalCalls)
        assertEquals(0, h.albumDao.pages.size)
        assertNull(h.state())
    }

    @Test
    fun unchangedTokenWithRecentFullPassCostsOneScanStatusCall() = runTest {
        val h = Harness(this)
        val fullPassAt = now - TimeUnit.DAYS.toMillis(1)
        // Stale (13 hours old) but the server did not change since the last full pass.
        h.seed(state(lastAttemptAt = now - 13 * hour, lastSuccessAt = now - 13 * hour, lastFullPassAt = fullPassAt, changeToken = "T1"))
        h.api.scanHandler = { scanCall(scanning = false, lastScan = "T1") }

        val outcome = h.synchronizer.sync(serverId, force = false)

        assertEquals(SyncOutcome.Success, outcome)
        assertEquals(1, h.api.scanCalls)
        assertTrue(h.api.albumListOffsets.isEmpty())
        val after = h.state()!!
        assertEquals(now, after.lastSuccessAt)
        assertEquals("full pass time kept", fullPassAt, after.lastFullPassAt)
        assertEquals("T1", after.changeToken)
        assertTrue(h.albumDao.sweeps.isEmpty())
    }

    @Test
    fun unchangedTokenButOldFullPassRunsFullPass() = runTest {
        val h = Harness(this)
        h.seed(state(lastAttemptAt = now - 13 * hour, lastSuccessAt = now - 13 * hour, lastFullPassAt = now - TimeUnit.DAYS.toMillis(8), changeToken = "T1"))
        h.api.scanHandler = { scanCall(scanning = false, lastScan = "T1") }
        h.serve(2)

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))
        assertEquals(listOf(0, 2), h.api.albumListOffsets)
    }

    @Test
    fun differentTokenRunsFullPassAndStoresNewToken() = runTest {
        val h = Harness(this)
        h.seed(state(lastAttemptAt = now - 13 * hour, lastSuccessAt = now - 13 * hour, lastFullPassAt = now - hour, changeToken = "T1"))
        h.api.scanHandler = { scanCall(scanning = false, lastScan = "T2") }
        h.serve(2)

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        assertEquals(listOf(0, 2), h.api.albumListOffsets)
        assertEquals("T2", h.state()!!.changeToken)
        assertEquals(2, h.api.scanCalls) // before and after (scan guard)
    }

    @Test
    fun nullTokenRunsFullPassWithoutScanGuard() = runTest {
        val h = Harness(this)
        h.seed(state(lastAttemptAt = now - 13 * hour, lastSuccessAt = now - 13 * hour, lastFullPassAt = now - hour, changeToken = "T1"))
        h.api.scanHandler = { scanCall(scanning = false, lastScan = null) }
        h.serve(2)

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        assertEquals(listOf(0, 2), h.api.albumListOffsets)
        assertEquals(1, h.api.scanCalls)
        assertNull(h.state()!!.changeToken)
    }

    @Test
    fun scanStatusFailureOtherThanAuthContinuesWithFullPass() = runTest {
        val h = Harness(this)
        h.api.scanHandler = { successCall(failedApiResponse(70)) }
        h.serve(2)

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        assertEquals(listOf(0, 2), h.api.albumListOffsets)
        assertEquals("no token, so no scan guard", 1, h.api.scanCalls)
        assertEquals(1, h.albumDao.sweeps.size)
    }

    @Test
    fun error50OnScanStatusIsNoSignInFailureAndContinuesWithFullPass() = runTest {
        val h = Harness(this)
        h.api.scanHandler = { successCall(failedApiResponse(50)) }
        h.serve(2)

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        assertEquals(listOf(0, 2), h.api.albumListOffsets)
        assertEquals("no token, so no scan guard", 1, h.api.scanCalls)
        assertEquals(1, h.albumDao.sweeps.size)
        assertNull(h.state()!!.lastError)
        assertNull(h.state()!!.changeToken)
    }

    @Test
    fun error50OnScanStatusNeverUsesTheStoredChangeToken() = runTest {
        val h = Harness(this)
        h.seed(state(lastAttemptAt = now - 13 * hour, lastSuccessAt = now - 13 * hour, lastFullPassAt = now - hour, changeToken = "T1"))
        h.api.scanHandler = { successCall(failedApiResponse(50)) }
        h.serve(2)

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        assertEquals("the pass runs although the stored token is recent", listOf(0, 2), h.api.albumListOffsets)
        assertNull(h.state()!!.changeToken)
    }

    @Test
    fun anOkAnswerWithoutTheAlbumList2WrapperIsAFailureThatSweepsNothing() = runTest {
        val h = Harness(this)
        h.api.albumListHandler = { successCall(okApiResponse()) }

        assertEquals(SyncOutcome.Failed(RemoteError.Malformed), h.synchronizer.sync(serverId, force = false))

        assertEquals(listOf(0), h.api.albumListOffsets)
        assertEquals(0, h.albumDao.sweeps.size)
        assertEquals("MALFORMED", h.state()!!.lastError)
        assertNull(h.state()!!.lastSuccessAt)
    }

    @Test
    fun aMissingWrapperDeletesNothingWhereAnExplicitEmptyListSweeps() = runTest {
        val explicit = Harness(this)
        explicit.serve(0) // "albumList2":{}
        val missing = Harness(this)
        missing.api.albumListHandler = { successCall(okApiResponse()) } // no albumList2 at all

        explicit.synchronizer.sync(serverId, force = false)
        missing.synchronizer.sync(serverId, force = false)

        assertEquals(1, explicit.albumDao.sweeps.size)
        assertNotNull(explicit.state()!!.lastFullPassAt)
        assertEquals(0, missing.albumDao.sweeps.size)
        assertEquals("not even an empty page is written", 0, missing.albumDao.pages.size)
        assertNull(missing.state()!!.lastFullPassAt)
    }

    @Test
    fun scanningServerDoesNotUseChangeToken() = runTest {
        val h = Harness(this)
        h.seed(state(lastAttemptAt = now - 13 * hour, lastSuccessAt = now - 13 * hour, lastFullPassAt = now - hour, changeToken = "T1"))
        h.api.scanHandler = { scanCall(scanning = true, lastScan = "T1") }
        h.serve(2)

        h.synchronizer.sync(serverId, force = false)

        assertEquals(listOf(0, 2), h.api.albumListOffsets)
    }

    @Test
    fun theOrphanSweepKeepsStarredAlbumsOutsideTheCatalogueDv4() = runTest {
        val h = Harness(this)
        h.api.scanHandler = { scanCall(scanning = false, lastScan = "T9") }
        h.serve(2)
        // Rows outside the catalogue list: one starred (kept), one plain (swept).
        h.albumDao.upsertAlbums(
            listOf(
                AlbumID3(id = "starredElsewhere", starred = java.util.Date(5)).toEntity(serverId, 1L),
                AlbumID3(id = "plainElsewhere").toEntity(serverId, 1L),
            ),
        )

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        assertEquals(setOf("a1", "a2", "starredElsewhere"), h.albumDao.albums.keys.map { it.second }.toSet())
    }

    @Test
    fun albums1201ArePagedAndSweptOnceWithTheGeneration() = runTest {
        val h = Harness(this)
        h.api.scanHandler = { scanCall(scanning = false, lastScan = "T9") }
        h.serve(1201)

        val outcome = h.synchronizer.sync(serverId, force = false)

        assertEquals(SyncOutcome.Success, outcome)
        assertEquals(listOf(0, 500, 1000, 1201), h.api.albumListOffsets)
        assertEquals(listOf(500, 500, 500, 500), h.api.albumListSizes)
        assertEquals(listOf(500, 500, 201), h.albumDao.pages.map { it.size })
        assertEquals(listOf(FakeLibraryAlbumDao.Sweep(serverId, listKey, 1L)), h.albumDao.sweeps)
        assertEquals(listOf(serverId), h.albumDao.orphanSweeps)
        assertEquals(1201, h.albumDao.countEntries(serverId, listKey))
        assertEquals(1201, h.albumDao.albums.size)
        // Positions follow the server order and every entry carries the generation.
        val entries = h.albumDao.entries.values.sortedBy { it.position }
        assertEquals((0..1200).toList(), entries.map { it.position })
        assertEquals("a1", entries.first().albumId)
        assertEquals("a1201", entries.last().albumId)
        assertTrue(entries.all { it.syncGeneration == 1L && it.listKey == listKey })
        val after = h.state()!!
        assertEquals(now, after.lastSuccessAt)
        assertEquals(now, after.lastFullPassAt)
        assertEquals("T9", after.changeToken)
        assertNull(after.lastError)
    }

    @Test
    fun exactly1000AlbumsNeedAThirdCallThatReturnsEmpty() = runTest {
        val h = Harness(this)
        h.serve(1000)

        val outcome = h.synchronizer.sync(serverId, force = false)

        assertEquals(SyncOutcome.Success, outcome)
        assertEquals(listOf(0, 500, 1000), h.api.albumListOffsets)
        assertEquals(1000, h.albumDao.countEntries(serverId, listKey))
        assertEquals(1, h.albumDao.sweeps.size)
    }

    @Test
    fun emptyCatalogueIsAValidCompletePass() = runTest {
        val h = Harness(this)
        h.serve(0)

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        assertEquals(listOf(0), h.api.albumListOffsets)
        assertEquals(1, h.albumDao.sweeps.size)
    }

    @Test
    fun albumsWithoutIdAreDroppedButKeepTheirPositionSlot() = runTest {
        // A page of 3 with pageSize 3 is full, so a second (empty) call follows.
        val h = Harness(this, pageSize = 3)
        h.api.albumListHandler = { offset ->
            albumPageCall(if (offset == 0) listOf("a1", null, "a3") else emptyList())
        }

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        val entries = h.albumDao.entries.values.sortedBy { it.position }
        assertEquals(listOf("a1", "a3"), entries.map { it.albumId })
        assertEquals(listOf(0, 2), entries.map { it.position })
    }

    @Test
    fun failureOnPage2MarksFailureAndNeverSweeps() = runTest {
        val h = Harness(this)
        h.api.albumListHandler = { offset ->
            if (offset == 0) albumPageCall((1..500).map { "a$it" }) else successCall(failedApiResponse(10))
        }

        val outcome = h.synchronizer.sync(serverId, force = false)

        assertEquals(SyncOutcome.Failed(RemoteError.Subsonic(10)), outcome)
        assertEquals(listOf(0, 500), h.api.albumListOffsets)
        assertTrue(h.albumDao.sweeps.isEmpty())
        assertTrue(h.albumDao.orphanSweeps.isEmpty())
        assertEquals(1, h.albumDao.pages.size)
        val after = h.state()!!
        assertEquals("SUBSONIC_10", after.lastError)
        assertNull(after.lastSuccessAt)
        assertNull(after.lastFullPassAt)
        assertEquals(1L, after.generation)
    }

    @Test
    fun notNetworkFreshPageIsAFailureWithoutSweep() = runTest {
        val h = Harness(this)
        h.api.albumListHandler = { albumPageCall(listOf("a1"), fromNetwork = false) }

        val outcome = h.synchronizer.sync(serverId, force = false)

        assertEquals(SyncOutcome.Failed(RemoteError.NotNetworkFresh), outcome)
        assertTrue(h.albumDao.sweeps.isEmpty())
        assertTrue(h.albumDao.pages.isEmpty())
        assertEquals("NOT_NETWORK_FRESH", h.state()!!.lastError)
    }

    @Test
    fun authOnScanStatusFailsWithoutFetchingPages() = runTest {
        val h = Harness(this)
        h.api.scanHandler = { successCall(failedApiResponse(40)) }

        val outcome = h.synchronizer.sync(serverId, force = false)

        assertEquals(SyncOutcome.Failed(RemoteError.Subsonic(40)), outcome)
        assertEquals("AUTH", (outcome as SyncOutcome.Failed).error.code)
        assertTrue(h.api.albumListOffsets.isEmpty())
        assertEquals("AUTH", h.state()!!.lastError)
    }

    @Test
    fun authOnScanStatusIsThrottledByTheCooldown() = runTest {
        val h = Harness(this)
        h.api.scanHandler = { successCall(failedApiResponse(40)) }

        assertTrue(h.synchronizer.sync(serverId, force = false) is SyncOutcome.Failed)
        assertNotNull("the attempt is recorded, or the cooldown can never apply", h.state()!!.lastAttemptAt)
        assertEquals(1, h.api.scanCalls)

        // 29 s later: still inside the 30 s cooldown, so no remote call at all.
        h.clock += 29_000
        assertEquals(SyncOutcome.Skipped("cooldown"), h.synchronizer.sync(serverId, force = false))
        assertEquals(1, h.api.scanCalls)
        assertEquals(1, h.api.totalCalls)

        // After the cooldown it tries again.
        h.clock += 2_000
        assertTrue(h.synchronizer.sync(serverId, force = false) is SyncOutcome.Failed)
        assertEquals(2, h.api.scanCalls)
    }

    @Test
    fun scanningAtTheEndSkipsTheSweepAndKeepsTheUnitStale() = runTest {
        val h = Harness(this)
        var scans = 0
        h.api.scanHandler = { scanCall(scanning = ++scans > 1, lastScan = "T1") }
        h.serve(10)

        val outcome = h.synchronizer.sync(serverId, force = false)

        assertEquals(SyncOutcome.Skipped("scan-in-progress"), outcome)
        assertEquals(2, h.api.scanCalls)
        assertTrue(h.albumDao.sweeps.isEmpty())
        assertEquals(1, h.albumDao.pages.size)
        assertNull(h.state()!!.lastSuccessAt)
    }

    @Test
    fun tokenChangedDuringThePassSkipsTheSweep() = runTest {
        val h = Harness(this)
        var scans = 0
        h.api.scanHandler = { scanCall(scanning = false, lastScan = if (++scans == 1) "T1" else "T2") }
        h.serve(10)

        assertEquals(SyncOutcome.Skipped("scan-in-progress"), h.synchronizer.sync(serverId, force = false))
        assertTrue(h.albumDao.sweeps.isEmpty())
        assertNull(h.state()!!.lastSuccessAt)
    }

    @Test
    fun serverRemovedBetweenPagesStopsWithoutFurtherWrites() = runTest {
        val h = Harness(this)
        h.api.albumListHandler = { offset ->
            if (offset == 0) {
                albumPageCall((1..500).map { "a$it" })
            } else {
                h.serverDao.remove(serverId) // deleted while page 2 was in flight
                albumPageCall((501..600).map { "a$it" })
            }
        }

        val outcome = h.synchronizer.sync(serverId, force = false)

        assertEquals(SyncOutcome.Skipped("server-gone"), outcome)
        assertEquals(listOf(0, 500), h.api.albumListOffsets)
        assertEquals("only page 1 was written", 1, h.albumDao.pages.size)
        assertEquals(500, h.albumDao.albums.size)
        assertTrue(h.albumDao.sweeps.isEmpty())
        assertNull(h.state()!!.lastSuccessAt)
    }

    @Test
    fun serverRemovedBeforeTheSweepWritesNothingMore() = runTest {
        val h = Harness(this)
        h.api.albumListHandler = { offset ->
            if (offset == 0) {
                albumPageCall((1..10).map { "a$it" })
            } else {
                albumPageCall(emptyList())
            }
        }
        // The page past the ten albums is empty, so the loop ends there. Remove the server during the scan guard.
        h.api.scanHandler = {
            if (h.api.scanCalls == 2) h.serverDao.remove(serverId)
            scanCall(scanning = false, lastScan = "T1")
        }

        val outcome = h.synchronizer.sync(serverId, force = false)

        assertEquals(SyncOutcome.Skipped("server-gone"), outcome)
        assertTrue(h.albumDao.sweeps.isEmpty())
        assertNull(h.state()!!.lastSuccessAt)
    }

    @Test
    fun twoConcurrentSyncsRunOnePass() = runTest {
        val h = Harness(this)
        h.serve(10)

        val first = async { h.synchronizer.sync(serverId, force = false) }
        val second = async { h.synchronizer.sync(serverId, force = false) }
        advanceUntilIdle()

        assertEquals(SyncOutcome.Success, first.await())
        assertEquals(SyncOutcome.Success, second.await())
        assertEquals(1, h.api.scanCalls)
        assertEquals(listOf(0, 10), h.api.albumListOffsets)
        assertEquals(1, h.provider.forServerCalls)
        assertEquals(1, h.albumDao.sweeps.size)
    }

    @Test
    fun folderScopeSelectsTheListKeyAndTheStateKey() = runTest {
        val h = Harness(this, folderId = "folder-1")
        h.serve(3)

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        assertEquals("catalogue|folder-1", AlbumCatalogueSynchronizer.listKey("folder-1"))
        assertEquals(3, h.albumDao.countEntries(serverId, "catalogue|folder-1"))
        assertNotNull(h.store.get(SyncKey(serverId, SyncResource.ALBUM_CATALOGUE, "folder-1")))
        assertNull(h.store.get(key))
    }

    @Test
    fun secondPassGetsANewGenerationSoTheSweepRemovesVanishedAlbums() = runTest {
        val h = Harness(this)
        var total = 5
        h.api.serve { (1..total).map { "a$it" } }
        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = true))

        total = 3
        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = true))

        assertEquals(listOf(1L, 2L), h.albumDao.sweeps.map { it.generation })
        assertEquals(3, h.albumDao.countEntries(serverId, listKey))
        assertEquals(setOf("a1", "a2", "a3"), h.albumDao.albums.keys.map { it.second }.toSet())
    }
}
