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
import com.gesaracino.cithara.library.fakes.albumsCall
import com.gesaracino.cithara.library.fakes.subsonicFailureCall
import com.gesaracino.cithara.library.remote.FakeCall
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
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Date
import java.util.concurrent.TimeUnit

/**
 * Control flow of [AlbumListSynchronizer] over fake DAOs and a scripted API. Atomicity and data
 * correctness against real Room are covered by `AlbumListSyncIntegrationTest`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AlbumListSynchronizerTest {
    private val serverId = "srv"
    private val now = 10_000_000_000L
    private val hour = TimeUnit.HOURS.toMillis(1)
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
    }

    private inner class Harness(
        testScope: TestScope,
        var folderId: String? = null,
        knownServers: Set<String> = setOf(serverId),
        serverRows: Array<String> = arrayOf(serverId),
    ) {
        val dispatcher: CoroutineDispatcher = StandardTestDispatcher(testScope.testScheduler)
        val api = ScriptedLibraryApi()
        val albumDao = FakeLibraryAlbumDao()
        val serverDao = FakeServerDao(*serverRows)
        val stateDao = FakeLibrarySyncStateDao()
        val tx = PassThroughTransactionRunner()
        val provider = FakeRemoteProvider(api, knownServers)
        var clock = now

        /** The current year, as the synchronizer reads it for the new releases. */
        var year = 2026
        val store = SyncStateStore(stateDao) { clock }
        private val coordinatorScope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes += it }
        val synchronizer = AlbumListSynchronizer(
            albumDao = albumDao,
            serverDao = serverDao,
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = SyncCoordinator(coordinatorScope),
            remoteFactory = provider,
            tx = tx,
            folderIdFor = { folderId },
            currentYear = { year },
            dispatchers = object : DispatcherProvider {
                override val main = dispatcher
                override val default = dispatcher
                override val io = dispatcher
            },
            clock = { clock },
        )

        /** The key of a list; the new releases are of [year] (this year unless said). */
        fun key(type: String = "newest", scope: String = "all", year: Int = this.year) =
            SyncKey(serverId, SyncResource.ALBUM_LIST, AlbumListSynchronizer.listKey(type, scope, year))

        suspend fun state(type: String = "newest", scope: String = "all", year: Int = this.year) = store.get(key(type, scope, year))

        suspend fun seed(type: String = "newest", scope: String = "all", lastAttemptAgo: Long?, lastSuccessAgo: Long?, generation: Long = 1L, year: Int = this.year) =
            stateDao.upsert(
                LibrarySyncStateEntity(
                    serverId = serverId,
                    resource = SyncResource.ALBUM_LIST.name,
                    scope = AlbumListSynchronizer.listKey(type, scope, year),
                    lastAttemptAt = lastAttemptAgo?.let { now - it },
                    lastSuccessAt = lastSuccessAgo?.let { now - it },
                    lastFullPassAt = lastSuccessAgo?.let { now - it },
                    lastError = null,
                    generation = generation,
                    changeToken = null,
                ),
            )

        /** The ids of the entries of one list, in position order. */
        fun ids(type: String = "newest", scope: String = "all", year: Int = this.year): List<String> =
            albumDao.entries.values
                .filter { it.listKey == AlbumListSynchronizer.listKey(type, scope, year) }
                .sortedBy { it.position }
                .map { it.albumId }
    }

    @Test
    fun successWritesTheListInServerOrderWithOneRequest() = runTest {
        val h = Harness(this)
        h.api.albumListHandler = { albumPageCall(listOf("c", "a", "b")) }

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, "newest", force = false))

        assertEquals(listOf("c", "a", "b"), h.ids())
        assertEquals(listOf(0, 1, 2), h.albumDao.entries.values.map { it.position })
        assertEquals(setOf("a", "b", "c"), h.albumDao.albums.keys.map { it.second }.toSet())
        assertEquals(listOf("newest"), h.api.albumListTypes)
        assertEquals(listOf(AlbumListSynchronizer.LIST_SIZE), h.api.albumListSizes)
        assertEquals(listOf(0), h.api.albumListOffsets)
        assertEquals(listOf<String?>(null), h.api.albumListFolders)
        assertEquals("no scan status call", 0, h.api.scanCalls)
        assertNotNull(h.state()!!.lastSuccessAt)
        assertNull(h.state()!!.lastError)
    }

    @Test
    fun theSnapshotIsWrittenInOneTransactionAndNoOrphanSweepRuns() = runTest {
        val h = Harness(this)
        h.api.albumListHandler = { albumPageCall(listOf("a", "b")) }

        h.synchronizer.sync(serverId, "recent", force = false)

        assertEquals(1, h.tx.runs)
        assertEquals(1, h.albumDao.pages.size)
        assertEquals(listOf("recent|all"), h.albumDao.sweeps.map { it.listKey })
        assertTrue("the catalogue sync owns the orphan sweep", h.albumDao.orphanSweeps.isEmpty())
    }

    @Test
    fun aSecondSyncReplacesTheEntries() = runTest {
        val h = Harness(this)
        h.api.albumListHandler = { albumPageCall(listOf("a", "b", "c")) }
        h.synchronizer.sync(serverId, "newest", force = true)

        h.api.albumListHandler = { albumPageCall(listOf("c", "d")) }
        h.synchronizer.sync(serverId, "newest", force = true)

        assertEquals(listOf("c", "d"), h.ids())
        assertEquals("the generation advanced", 2L, h.state()!!.generation)
        assertEquals(setOf(2L), h.albumDao.entries.values.map { it.syncGeneration }.toSet())
    }

    @Test
    fun aFailureKeepsEveryRowAndRecordsTheCode() = runTest {
        val h = Harness(this)
        h.api.albumListHandler = { albumPageCall(listOf("a", "b")) }
        h.synchronizer.sync(serverId, "newest", force = true)
        val writesBefore = h.albumDao.writeCalls

        h.api.albumListHandler = { FakeCall(failure = IOException("offline")) }
        val outcome = h.synchronizer.sync(serverId, "newest", force = true)

        assertTrue(outcome is SyncOutcome.Failed)
        assertEquals(listOf("a", "b"), h.ids())
        assertEquals(writesBefore, h.albumDao.writeCalls)
        assertNotNull(h.state()!!.lastError)
        assertNotNull("the last success is kept", h.state()!!.lastSuccessAt)
    }

    @Test
    fun aSubsonicErrorKeepsTheRowsToo() = runTest {
        val h = Harness(this)
        h.api.albumListHandler = { albumPageCall(listOf("a")) }
        h.synchronizer.sync(serverId, "newest", force = true)

        h.api.albumListHandler = { subsonicFailureCall(40) }
        val outcome = h.synchronizer.sync(serverId, "newest", force = true)

        assertTrue(outcome is SyncOutcome.Failed)
        assertEquals(listOf("a"), h.ids())
    }

    @Test
    fun anEmptySuccessfulAnswerEmptiesTheList() = runTest {
        val h = Harness(this)
        h.api.albumListHandler = { albumPageCall(listOf("a")) }
        h.synchronizer.sync(serverId, "recent", force = true)

        h.api.albumListHandler = { albumPageCall(emptyList()) }
        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, "recent", force = true))

        assertTrue(h.ids("recent").isEmpty())
    }

    @Test
    fun duplicatesAndAlbumsWithoutAnIdAreDropped() = runTest {
        val h = Harness(this)
        h.api.albumListHandler = { albumPageCall(listOf("a", null, "a", "b")) }

        h.synchronizer.sync(serverId, "newest", force = true)

        assertEquals(listOf("a", "b"), h.ids())
        assertEquals(listOf(0, 1), h.albumDao.entries.values.map { it.position })
    }

    @Test
    fun freshMakesNoRemoteCalls() = runTest {
        val h = Harness(this)
        h.seed(lastAttemptAgo = hour - 1, lastSuccessAgo = hour - 1)

        assertEquals(SyncOutcome.Skipped("fresh"), h.synchronizer.sync(serverId, "newest", force = false))

        assertEquals(0, h.api.totalCalls)
        assertEquals(0, h.provider.forServerCalls)
    }

    @Test
    fun staleIsSynced() = runTest {
        val h = Harness(this)
        h.api.albumListHandler = { albumPageCall(listOf("a")) }
        h.seed(lastAttemptAgo = hour + 1, lastSuccessAgo = hour + 1)

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, "newest", force = false))
        assertEquals(1, h.api.albumListOffsets.size)
    }

    @Test
    fun cooldownMakesNoRemoteCall() = runTest {
        val h = Harness(this)
        h.seed(lastAttemptAgo = 5_000L, lastSuccessAgo = null)

        assertEquals(SyncOutcome.Skipped("cooldown"), h.synchronizer.sync(serverId, "newest", force = false))
        assertEquals(0, h.api.totalCalls)
    }

    @Test
    fun forceBypassesFreshnessAndTheCooldown() = runTest {
        val h = Harness(this)
        h.api.albumListHandler = { albumPageCall(listOf("a")) }

        h.seed(lastAttemptAgo = 1_000L, lastSuccessAgo = 1_000L)
        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, "newest", force = true))

        h.seed(lastAttemptAgo = 5_000L, lastSuccessAgo = null)
        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, "newest", force = true))
        assertEquals(2, h.api.albumListOffsets.size)
    }

    @Test
    fun theFolderScopeIsPartOfTheKeyAndTheRequest() = runTest {
        val h = Harness(this, folderId = "F1")
        h.api.albumListHandler = { albumPageCall(listOf("a")) }

        h.synchronizer.sync(serverId, "frequent", force = true)

        assertEquals(listOf<String?>("F1"), h.api.albumListFolders)
        assertEquals(listOf("a"), h.ids("frequent", "F1"))
        assertNotNull(h.state("frequent", "F1"))
        assertNull(h.state("frequent", "all"))

        // After a folder change the other snapshot is a separate unit: stale and untouched.
        h.folderId = null
        h.api.albumListHandler = { albumPageCall(listOf("z")) }
        h.synchronizer.sync(serverId, "frequent", force = false)

        assertEquals(listOf("z"), h.ids("frequent", "all"))
        assertEquals(listOf("a"), h.ids("frequent", "F1"))
        assertEquals("frequent|all", AlbumListSynchronizer.listKey("frequent", "all"))
    }

    @Test
    fun typesAreSeparateUnits() = runTest {
        val h = Harness(this)
        h.api.albumListHandler = { albumPageCall(listOf("a")) }
        h.synchronizer.sync(serverId, "newest", force = false)

        assertEquals(SyncOutcome.Skipped("fresh"), h.synchronizer.sync(serverId, "newest", force = false))
        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, "recent", force = false))
        assertEquals(listOf("newest", "recent"), h.api.albumListTypes)
    }

    @Test
    fun anUnsupportedTypeIsSkipped() = runTest {
        val h = Harness(this)

        assertEquals(SyncOutcome.Skipped("unsupported-type"), h.synchronizer.sync(serverId, "byYear", force = true))
        assertEquals(0, h.api.totalCalls)
    }

    @Test
    fun noServerMakesNoCallsAndWritesNothing() = runTest {
        val h = Harness(this, knownServers = emptySet())

        assertEquals(SyncOutcome.Skipped("no-server"), h.synchronizer.sync(serverId, "newest", force = true))

        assertEquals(0, h.api.totalCalls)
        assertEquals(0, h.albumDao.writeCalls)
        assertNull(h.state())
    }

    @Test
    fun aServerRowThatIsGoneWritesNothing() = runTest {
        val h = Harness(this, serverRows = emptyArray())
        h.api.albumListHandler = { albumPageCall(listOf("a")) }

        assertEquals(SyncOutcome.Skipped("server-gone"), h.synchronizer.sync(serverId, "newest", force = true))

        assertEquals(0, h.albumDao.writeCalls)
        assertEquals(0, h.tx.runs)
    }

    // ---- the new releases (AOS-11)

    private val newReleases = AlbumListSynchronizer.NEW_RELEASES

    /** An album of this year's answer: [day] is the day of its `created` (null: no date). */
    private fun released(id: String?, day: Long?) = AlbumID3(id = id, name = "Album $id", created = day?.let { Date(it * 86_400_000L) })

    @Test
    fun theNewReleasesAskForThisYearUpTo500AlbumsAndNothingElse() = runTest {
        val h = Harness(this, folderId = "F1")
        h.api.albumListByYearHandler = { albumsCall(listOf(released("a", 1))) }

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, newReleases, force = false))

        assertEquals(listOf(Triple(2026, 2026, 500)), h.api.byYearRequests)
        assertEquals("the music folder goes with it", listOf<String?>("F1"), h.api.byYearFolders)
        assertEquals("no other album list was asked", 0, h.api.albumListOffsets.size)
        assertEquals(listOf("a"), h.ids(newReleases, "F1"))
    }

    @Test
    fun theNewReleasesAreSortedByCreatedNewestFirstWithNoDateLastAndCutAt20() = runTest {
        val h = Harness(this)
        val answer = (1L..25L).map { released("a$it", it) } + released("none", null) + released("dup", 10) + released("dup", 99) + released(null, 100)
        h.api.albumListByYearHandler = { albumsCall(answer) }

        h.synchronizer.sync(serverId, newReleases, force = false)

        val ids = h.ids(newReleases)
        assertEquals(AlbumListSynchronizer.LIST_SIZE, ids.size)
        assertEquals("the newest first", listOf("a25", "a24", "a23", "a22", "a21"), ids.take(5))
        assertEquals("the first 20 of the sorted answer are kept", listOf("a8", "a7"), ids.takeLast(2))
        assertEquals("a repeated id is kept once, at its first place", 1, ids.count { it == "dup" })
        assertTrue("an album with no id is not saved", ids.none { it == "null" })
        assertTrue("the album with no date is past the cut", "none" !in ids)
    }

    @Test
    fun anAlbumWithNoDateIsLastAndKeptWhenThereIsRoom() = runTest {
        val h = Harness(this)
        h.api.albumListByYearHandler = { albumsCall(listOf(released("none", null), released("old", 1), released("new", 5))) }

        h.synchronizer.sync(serverId, newReleases, force = false)

        assertEquals(listOf("new", "old", "none"), h.ids(newReleases))
    }

    @Test
    fun theKeyHoldsTheYearAndAFolder() = runTest {
        assertEquals("newReleases|2026|all", AlbumListSynchronizer.listKey(newReleases, "all", 2026))
        assertEquals("newReleases|2026|F1", AlbumListSynchronizer.listKey(newReleases, "F1", 2026))
        assertEquals("the other lists have no year", "newest|all", AlbumListSynchronizer.listKey("newest", "all", 2026))
        assertEquals("newest|all", AlbumListSynchronizer.listKey("newest", "all"))
        assertTrue(runCatching { AlbumListSynchronizer.listKey(newReleases, "all") }.isFailure)
    }

    @Test
    fun aNewYearStartsAListOfItsOwnAndLeavesTheLastYearsRows() = runTest {
        val h = Harness(this)
        h.api.albumListByYearHandler = { albumsCall(listOf(released("y1", 1), released("y2", 2))) }
        h.synchronizer.sync(serverId, newReleases, force = false)

        h.year = 2027
        h.clock += 10 * 60_000 // ten minutes later: the last year's list is fresh, this year's does not exist
        h.api.albumListByYearHandler = { albumsCall(listOf(released("n1", 1))) }
        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, newReleases, force = false))

        assertEquals(listOf(Triple(2026, 2026, 500), Triple(2027, 2027, 500)), h.api.byYearRequests)
        assertEquals(listOf("n1"), h.ids(newReleases, year = 2027))
        assertEquals(listOf("y2", "y1"), h.ids(newReleases, year = 2026))
        assertNotNull(h.state(newReleases, year = 2026))
        assertNotNull(h.state(newReleases, year = 2027))
        assertEquals("the key a reader builds follows the year", "newReleases|2027|all", h.synchronizer.listKeyFor(newReleases, "all"))
        assertEquals("the other lists ignore the year", "newest|all", h.synchronizer.listKeyFor("newest", "all"))
    }

    @Test
    fun theNewReleasesAreFreshForAnHourAndStaleAfterIt() = runTest {
        val h = Harness(this)
        h.seed(newReleases, lastAttemptAgo = hour - 1, lastSuccessAgo = hour - 1)

        assertEquals(SyncOutcome.Skipped("fresh"), h.synchronizer.sync(serverId, newReleases, force = false))
        assertEquals(0, h.api.totalCalls)

        h.seed(newReleases, lastAttemptAgo = hour + 1, lastSuccessAgo = hour + 1)
        h.api.albumListByYearHandler = { albumsCall(listOf(released("a", 1))) }
        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, newReleases, force = false))
        assertEquals(1, h.api.byYearRequests.size)
    }

    @Test
    fun aFailedNewReleasesRequestKeepsTheSavedListAndRecordsTheCode() = runTest {
        val h = Harness(this)
        h.api.albumListByYearHandler = { albumsCall(listOf(released("a", 1), released("b", 2))) }
        h.synchronizer.sync(serverId, newReleases, force = true)
        val writesBefore = h.albumDao.writeCalls

        h.api.albumListByYearHandler = { FakeCall(failure = IOException("offline")) }
        val outcome = h.synchronizer.sync(serverId, newReleases, force = true)

        assertTrue(outcome is SyncOutcome.Failed)
        assertEquals(listOf("b", "a"), h.ids(newReleases))
        assertEquals(writesBefore, h.albumDao.writeCalls)
        assertNotNull(h.state(newReleases)!!.lastError)
        assertNotNull(h.state(newReleases)!!.lastSuccessAt)
    }

    @Test
    fun anEmptyNewReleasesAnswerEmptiesTheListAndIsASuccess() = runTest {
        val h = Harness(this)
        h.api.albumListByYearHandler = { albumsCall(listOf(released("a", 1))) }
        h.synchronizer.sync(serverId, newReleases, force = true)

        h.api.albumListByYearHandler = { albumsCall(emptyList()) }
        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, newReleases, force = true))

        assertTrue(h.ids(newReleases).isEmpty())
        assertNotNull(h.state(newReleases)!!.lastSuccessAt)
    }

    @Test
    fun theOtherListsStillAskTheirOwnTypeForTwentyAndNeverByYear() = runTest {
        val h = Harness(this)
        h.api.albumListHandler = { albumPageCall(listOf("a")) }

        h.synchronizer.sync(serverId, "frequent", force = true)

        assertEquals(listOf("frequent"), h.api.albumListTypes)
        assertEquals(listOf(20), h.api.albumListSizes)
        assertTrue(h.api.byYearRequests.isEmpty())
    }
}
