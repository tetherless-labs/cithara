package com.gesaracino.cithara.library.artist

import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.library.dao.LibrarySyncStateDao
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import com.gesaracino.cithara.library.fakes.FakeLibraryArtistDao
import com.gesaracino.cithara.library.fakes.FakeLibrarySyncStateDao
import com.gesaracino.cithara.library.fakes.FakeRemoteProvider
import com.gesaracino.cithara.library.fakes.FakeServerDao
import com.gesaracino.cithara.library.fakes.ScriptedLibraryApi
import com.gesaracino.cithara.library.fakes.artistIndexCall
import com.gesaracino.cithara.library.remote.FakeCall
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.remote.failedApiResponse
import com.gesaracino.cithara.library.remote.httpErrorCall
import com.gesaracino.cithara.library.remote.okApiResponse
import com.gesaracino.cithara.library.remote.rawResponse
import com.gesaracino.cithara.library.remote.successCall
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.library.sync.TransactionRunner
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.ArtistsID3
import com.gesaracino.cithara.subsonic.models.IndexID3
import java.io.IOException
import java.util.concurrent.TimeUnit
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
import retrofit2.Response

/**
 * Control flow of [ArtistIndexSynchronizer]: which remote calls happen, in which order, and what
 * is written or deleted. Data correctness against real Room is covered by
 * `ArtistIndexSyncIntegrationTest`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ArtistIndexSynchronizerTest {
    private val serverId = "srv"
    private val key = SyncKey(serverId, SyncResource.ARTIST_INDEX, "all")
    private val listKey = ArtistIndexSynchronizer.listKey("all")
    private val now = 10_000_000_000L
    private val hour = TimeUnit.HOURS.toMillis(1)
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

    /** Records every state write ("state:success=..") into [events]. */
    private class RecordingStateDao(
        private val events: MutableList<String>,
        private val delegate: FakeLibrarySyncStateDao = FakeLibrarySyncStateDao(),
    ) : LibrarySyncStateDao by delegate {
        override suspend fun upsert(state: LibrarySyncStateEntity) {
            val kind = if (state.lastSuccessAt != null && state.lastError == null) "success" else "attempt"
            events += "state:$kind:fullPass=${state.lastFullPassAt}:token=${state.changeToken}"
            delegate.upsert(state)
        }
    }

    private inner class Harness(
        testScope: TestScope,
        folderId: String? = null,
        knownServers: Set<String> = setOf(serverId),
    ) {
        val dispatcher: CoroutineDispatcher = StandardTestDispatcher(testScope.testScheduler)
        val events = mutableListOf<String>()
        val api = ScriptedLibraryApi()
        val artistDao = FakeLibraryArtistDao(events)
        val serverDao = FakeServerDao(serverId)
        val stateDao = RecordingStateDao(events)
        val tx = RecordingTx(events)
        val provider = FakeRemoteProvider(api, knownServers)
        var clock = now
        val store = SyncStateStore(stateDao) { clock }
        val coordinatorScope = CoroutineScope(SupervisorJob() + dispatcher).also { scopes += it }
        val synchronizer = ArtistIndexSynchronizer(
            artistDao = artistDao,
            serverDao = serverDao,
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = SyncCoordinator(coordinatorScope),
            remoteFactory = provider,
            tx = tx,
            changes = ServerChangeCounter(),
            folderIdFor = { folderId },
            dispatchers = object : DispatcherProvider {
                override val main = dispatcher
                override val default = dispatcher
                override val io = dispatcher
            },
            clock = { clock },
        )

        suspend fun state(): LibrarySyncStateEntity? = store.get(key)
        suspend fun seed(state: LibrarySyncStateEntity) = stateDao.upsert(state).also { events.clear() }
        fun serve(count: Int, lastModified: Long? = 1L) {
            api.artistsHandler = { artistIndexCall(listOf((1..count).map { "ar$it" }), lastModified) }
        }
    }

    private fun state(
        lastAttemptAt: Long? = null,
        lastSuccessAt: Long? = null,
        lastFullPassAt: Long? = null,
        changeToken: String? = null,
        generation: Long = 0L,
    ) = LibrarySyncStateEntity(
        serverId = serverId,
        resource = SyncResource.ARTIST_INDEX.name,
        scope = "all",
        lastAttemptAt = lastAttemptAt,
        lastSuccessAt = lastSuccessAt,
        lastFullPassAt = lastFullPassAt,
        lastError = null,
        generation = generation,
        changeToken = changeToken,
    )

    private fun staleSeed(token: String? = "1000", fullPassAt: Long = now - hour) =
        state(lastAttemptAt = now - 13 * hour, lastSuccessAt = now - 13 * hour, lastFullPassAt = fullPassAt, changeToken = token, generation = 4)

    private fun assertNoArtistWrites(h: Harness) {
        assertEquals(0, h.artistDao.writeCalls)
        assertTrue(h.artistDao.artists.isEmpty())
        assertTrue(h.artistDao.entries.isEmpty())
    }

    @Test
    fun freshMakesNoRemoteCallsAndNoWrites() = runTest {
        val h = Harness(this)
        h.seed(state(lastAttemptAt = now - hour, lastSuccessAt = now - hour, lastFullPassAt = now - hour))

        val outcome = h.synchronizer.sync(serverId, force = false)

        assertEquals(SyncOutcome.Skipped("fresh"), outcome)
        assertEquals(0, h.api.totalCalls)
        assertEquals(0, h.provider.forServerCalls)
        assertNoArtistWrites(h)
        assertEquals(0, h.tx.runs)
    }

    @Test
    fun cooldownMakesNoRemoteCallsAndNoWritesUnlessForced() = runTest {
        val h = Harness(this)
        h.serve(3)
        h.seed(state(lastAttemptAt = now - 5_000, lastSuccessAt = null)) // failed 5 s ago

        assertEquals(SyncOutcome.Skipped("cooldown"), h.synchronizer.sync(serverId, force = false))
        assertEquals(0, h.api.totalCalls)
        assertNoArtistWrites(h)

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = true))
        assertEquals(1, h.api.artistsFolders.size)
        assertEquals(3, h.artistDao.entries.size)
    }

    @Test
    fun noServerMakesNoCallsAndNoWrites() = runTest {
        val h = Harness(this, knownServers = emptySet())

        assertEquals(SyncOutcome.Skipped("no-server"), h.synchronizer.sync(serverId, force = true))

        assertEquals(0, h.api.totalCalls)
        assertNoArtistWrites(h)
        assertNull(h.state())
        assertEquals(0, h.tx.runs)
    }

    @Test
    fun unchangedTokenWithRecentFullPassWritesNothingToTheArtistTables() = runTest {
        val h = Harness(this)
        val fullPassAt = now - TimeUnit.DAYS.toMillis(1)
        h.seed(staleSeed(token = "1000", fullPassAt = fullPassAt))
        h.serve(5, lastModified = 1000L)

        val outcome = h.synchronizer.sync(serverId, force = false)

        assertEquals(SyncOutcome.Success, outcome)
        assertEquals("one request, the token comes with it", 1, h.api.artistsFolders.size)
        assertNoArtistWrites(h)
        assertTrue(h.artistDao.sweeps.isEmpty())
        assertTrue(h.artistDao.orphanSweeps.isEmpty())
        val after = h.state()!!
        assertEquals(now, after.lastSuccessAt)
        assertEquals("full pass time kept", fullPassAt, after.lastFullPassAt)
        assertEquals("1000", after.changeToken)
        assertEquals("generation untouched: no attempt was begun", 4L, after.generation)
    }

    @Test
    fun unchangedTokenButOldFullPassRunsFullPass() = runTest {
        val h = Harness(this)
        h.seed(staleSeed(token = "1000", fullPassAt = now - TimeUnit.DAYS.toMillis(8)))
        h.serve(2, lastModified = 1000L)

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        assertEquals(2, h.artistDao.entries.size)
        assertEquals(1, h.artistDao.sweeps.size)
    }

    @Test
    fun differentTokenRunsFullPassAndStoresTheNewToken() = runTest {
        val h = Harness(this)
        h.seed(staleSeed(token = "1000"))
        h.serve(2, lastModified = 2000L)

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        assertEquals(2, h.artistDao.entries.size)
        val after = h.state()!!
        assertEquals("2000", after.changeToken)
        assertEquals(now, after.lastFullPassAt)
    }

    @Test
    fun nullTokenAlwaysRunsAFullPass() = runTest {
        val h = Harness(this)
        h.seed(staleSeed(token = "1000"))
        h.serve(2, lastModified = null)

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        assertEquals(1, h.artistDao.sweeps.size)
        assertNull(h.state()!!.changeToken)
    }

    @Test
    fun successIsOneTransactionWithUpsertSweepOrphansAndMarkSuccessInOrder() = runTest {
        val h = Harness(this)
        h.serve(3, lastModified = 777L)

        val outcome = h.synchronizer.sync(serverId, force = false)

        assertEquals(SyncOutcome.Success, outcome)
        assertEquals(1, h.tx.runs)
        assertEquals(
            listOf(
                "state:attempt:fullPass=null:token=null", // beginAttempt, before the transaction
                "tx-begin",
                "upsertPage",
                "upsertArtists",
                "upsertEntries",
                "deleteEntriesOlderThan",
                "deleteOrphanArtists",
                "state:success:fullPass=$now:token=777",
                "tx-end",
            ),
            h.events,
        )
        assertEquals(listOf(FakeLibraryArtistDao.Sweep(serverId, listKey, 1L)), h.artistDao.sweeps)
        assertEquals(listOf(serverId), h.artistDao.orphanSweeps)
        assertEquals(1, h.artistDao.pages.size)
        val after = h.state()!!
        assertEquals(now, after.lastSuccessAt)
        assertEquals(now, after.lastFullPassAt)
        assertEquals("777", after.changeToken)
        assertEquals(1L, after.generation)
        assertNull(after.lastError)
    }

    @Test
    fun theOrphanSweepKeepsStarredArtistsOutsideTheIndexDv4() = runTest {
        val h = Harness(this)
        h.serve(2)
        h.artistDao.upsertArtists(
            listOf(
                ArtistID3(id = "starredElsewhere", starred = java.util.Date(5)).toEntity(serverId, 1L),
                ArtistID3(id = "plainElsewhere").toEntity(serverId, 1L),
            ),
        )

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        assertEquals(setOf("ar1", "ar2", "starredElsewhere"), h.artistDao.artists.keys.map { it.second }.toSet())
    }

    @Test
    fun entriesCarryTheListKeyPositionAndGeneration() = runTest {
        val h = Harness(this)
        h.serve(4)

        h.synchronizer.sync(serverId, force = false)

        val entries = h.artistDao.entries.values.sortedBy { it.position }
        assertEquals(listOf("ar1", "ar2", "ar3", "ar4"), entries.map { it.artistId })
        assertEquals(listOf(0, 1, 2, 3), entries.map { it.position })
        assertTrue(entries.all { it.syncGeneration == 1L && it.listKey == listKey && it.serverId == serverId })
        assertTrue(h.artistDao.artists.values.all { it.updatedAt == now })
    }

    private suspend fun assertFailureWritesNothing(h: Harness, expected: RemoteError, code: String) {
        val outcome = h.synchronizer.sync(serverId, force = false)

        assertEquals(SyncOutcome.Failed(expected), outcome)
        assertEquals(code, h.state()!!.lastError)
        assertNull(h.state()!!.lastSuccessAt)
        assertNoArtistWrites(h)
        assertTrue(h.artistDao.sweeps.isEmpty())
        assertTrue(h.artistDao.orphanSweeps.isEmpty())
        assertEquals(0, h.tx.runs)
    }

    @Test
    fun networkFailureMarksFailureWithoutDeletes() = runTest {
        val h = Harness(this)
        h.api.artistsHandler = { FakeCall(failure = IOException("boom")) }

        assertFailureWritesNothing(h, RemoteError.Network, "NETWORK")
    }

    @Test
    fun authFailureIsTreatedLikeAnyFailure() = runTest {
        val h = Harness(this)
        h.api.artistsHandler = { successCall(failedApiResponse(40)) }

        assertFailureWritesNothing(h, RemoteError.Subsonic(40), "AUTH")
    }

    @Test
    fun malformedFailureMarksFailureWithoutDeletes() = runTest {
        val h = Harness(this)
        h.api.artistsHandler = { successCall(okApiResponse()) } // no artists wrapper

        assertFailureWritesNothing(h, RemoteError.Malformed, "MALFORMED")
    }

    @Test
    fun httpFailureMarksFailureWithoutDeletes() = runTest {
        val h = Harness(this)
        h.api.artistsHandler = { httpErrorCall(503) }

        assertFailureWritesNothing(h, RemoteError.Http(503), "HTTP_503")
    }

    @Test
    fun failureKeepsPreviouslyCachedRowsAndLastSuccess() = runTest {
        val h = Harness(this)
        h.serve(3)
        h.synchronizer.sync(serverId, force = true)
        val writesAfterFirst = h.artistDao.writeCalls
        val successAt = h.state()!!.lastSuccessAt
        h.clock += 13 * hour
        h.api.artistsHandler = { httpErrorCall(500) }

        val outcome = h.synchronizer.sync(serverId, force = false)

        assertEquals(SyncOutcome.Failed(RemoteError.Http(500)), outcome)
        assertEquals(writesAfterFirst, h.artistDao.writeCalls)
        assertEquals(3, h.artistDao.entries.size)
        assertEquals(successAt, h.state()!!.lastSuccessAt)
        assertEquals("HTTP_500", h.state()!!.lastError)
    }

    @Test
    fun aFailureRecordsTheAttemptAndKeepsTheLastSuccess() = runTest {
        val h = Harness(this)
        h.serve(3)
        h.synchronizer.sync(serverId, force = true)
        val successAt = h.state()!!.lastSuccessAt
        h.clock += 13 * hour
        h.api.artistsHandler = { httpErrorCall(500) }

        assertTrue(h.synchronizer.sync(serverId, force = false) is SyncOutcome.Failed)

        val after = h.state()!!
        assertEquals("the attempt is recorded, or the cooldown can never apply", h.clock, after.lastAttemptAt)
        assertEquals(successAt, after.lastSuccessAt)
        assertEquals("HTTP_500", after.lastError)
    }

    @Test
    fun aFailureWithoutAnyPriorStateRecordsTheAttempt() = runTest {
        val h = Harness(this)
        h.api.artistsHandler = { FakeCall(failure = IOException("boom")) }

        assertTrue(h.synchronizer.sync(serverId, force = false) is SyncOutcome.Failed)

        assertEquals(now, h.state()!!.lastAttemptAt)
        assertNull(h.state()!!.lastSuccessAt)
    }

    @Test
    fun aSecondSyncWithinTheCooldownAfterAFailureMakesNoRemoteCall() = runTest {
        val h = Harness(this)
        h.api.artistsHandler = { successCall(failedApiResponse(40)) }

        assertTrue(h.synchronizer.sync(serverId, force = false) is SyncOutcome.Failed)
        assertEquals(1, h.api.artistsFolders.size)

        h.clock += 29_000
        assertEquals(SyncOutcome.Skipped("cooldown"), h.synchronizer.sync(serverId, force = false))
        assertEquals(1, h.api.artistsFolders.size)
        assertEquals(1, h.provider.forServerCalls)
    }

    @Test
    fun afterTheCooldownTheSyncTriesAgain() = runTest {
        val h = Harness(this)
        h.api.artistsHandler = { FakeCall(failure = IOException("boom")) }
        assertTrue(h.synchronizer.sync(serverId, force = false) is SyncOutcome.Failed)

        h.clock += 31_000
        assertTrue(h.synchronizer.sync(serverId, force = false) is SyncOutcome.Failed)

        assertEquals(2, h.api.artistsFolders.size)
        assertEquals(h.clock, h.state()!!.lastAttemptAt)
    }

    @Test
    fun forceBypassesFreshCooldownAndToken() = runTest {
        val h = Harness(this)
        h.seed(state(lastAttemptAt = now - 1_000, lastSuccessAt = now - 1_000, lastFullPassAt = now - 1_000, changeToken = "1"))
        h.serve(2, lastModified = 1L)

        assertEquals(SyncOutcome.Skipped("fresh"), h.synchronizer.sync(serverId, force = false))
        assertEquals(0, h.api.totalCalls)

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = true))

        assertEquals("unchanged token does not skip a forced sync", 2, h.artistDao.entries.size)
        assertEquals(1, h.artistDao.sweeps.size)
        assertEquals(now, h.state()!!.lastFullPassAt)
    }

    @Test
    fun forceBypassesTheCooldown() = runTest {
        val h = Harness(this)
        h.serve(2)
        h.seed(state(lastAttemptAt = now - 1_000, lastSuccessAt = null))

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = true))
        assertEquals(1, h.api.artistsFolders.size)
    }

    @Test
    fun twoConcurrentSyncsMakeOneRequest() = runTest {
        val h = Harness(this)
        h.serve(10)

        val first = async { h.synchronizer.sync(serverId, force = false) }
        val second = async { h.synchronizer.sync(serverId, force = false) }
        advanceUntilIdle()

        assertEquals(SyncOutcome.Success, first.await())
        assertEquals(SyncOutcome.Success, second.await())
        assertEquals(1, h.api.artistsFolders.size)
        assertEquals(1, h.provider.forServerCalls)
        assertEquals(1, h.tx.runs)
        assertEquals(1, h.artistDao.sweeps.size)
    }

    @Test
    fun indexOrderIsPreservedAcrossGroups() = runTest {
        val h = Harness(this)
        h.api.artistsHandler = {
            artistIndexCall(listOf(listOf("b1", "b2"), listOf("a1"), listOf("z1", "c1")))
        }

        h.synchronizer.sync(serverId, force = false)

        val ordered = h.artistDao.entries.values.sortedBy { it.position }
        assertEquals(listOf("b1", "b2", "a1", "z1", "c1"), ordered.map { it.artistId })
        assertEquals((0..4).toList(), ordered.map { it.position })
    }

    @Test
    fun nullGroupListsAndNullIdsAreSkippedWithContiguousPositions() = runTest {
        val h = Harness(this)
        h.api.artistsHandler = {
            artistIndexCall(listOf(listOf("a1", null, "a2"), null, listOf(null), listOf("a3")))
        }

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        val ordered = h.artistDao.entries.values.sortedBy { it.position }
        assertEquals(listOf("a1", "a2", "a3"), ordered.map { it.artistId })
        assertEquals(listOf(0, 1, 2), ordered.map { it.position })
        assertEquals(3, h.artistDao.artists.size)
    }

    @Test
    fun emptyIndexIsAValidCompletePass() = runTest {
        val h = Harness(this)
        h.api.artistsHandler = {
            successCall(okApiResponse { artists = ArtistsID3() }) // wrapper without indices
        }

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        assertEquals(1, h.tx.runs)
        assertEquals(1, h.artistDao.sweeps.size)
        assertEquals(0, h.artistDao.entries.size)
    }

    @Test
    fun error70OnGetArtistsIsAnEmptyIndexAndACompletePass() = runTest {
        val h = Harness(this)
        h.api.artistsHandler = { successCall(failedApiResponse(70)) } // Navidrome, empty library

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        assertEquals("the second answer is asked for", 1, h.api.scanCalls)
        assertEquals(listOf("alphabeticalByName"), h.api.albumListTypes)
        assertEquals(listOf(1), h.api.albumListSizes)
        assertEquals(1, h.tx.runs)
        assertEquals(1, h.artistDao.sweeps.size)
        assertEquals(0, h.artistDao.entries.size)
        assertNull(h.state()!!.lastError)
        assertNotNull(h.state()!!.lastSuccessAt)
    }

    @Test
    fun error70OnGetArtistsDeletesExactlyWhatAnExplicitEmptyIndexDeletes() = runTest {
        val explicit = Harness(this)
        explicit.api.artistsHandler = { successCall(okApiResponse { artists = ArtistsID3() }) }
        val notFound = Harness(this)
        notFound.api.artistsHandler = { successCall(failedApiResponse(70)) }

        explicit.synchronizer.sync(serverId, force = false)
        notFound.synchronizer.sync(serverId, force = false)

        assertEquals(explicit.artistDao.sweeps, notFound.artistDao.sweeps)
        assertEquals(explicit.artistDao.orphanSweeps, notFound.artistDao.orphanSweeps)
        assertEquals(explicit.state()!!.lastFullPassAt, notFound.state()!!.lastFullPassAt)
    }

    @Test
    fun error50OnGetArtistsStaysAFailureWithItsOwnCode() = runTest {
        val h = Harness(this)
        h.api.artistsHandler = { successCall(failedApiResponse(50)) }

        assertFailureWritesNothing(h, RemoteError.Subsonic(50), "SUBSONIC_50")
    }

    @Test
    fun duplicateIdKeepsTheFirstOccurrenceAndPositionsStayContiguous() = runTest {
        val h = Harness(this)
        h.api.artistsHandler = {
            FakeCall(
                response = Response.success(
                    okApiResponse {
                        artists = ArtistsID3().apply {
                            indices = listOf(
                                IndexID3().apply {
                                    artists = listOf(
                                        ArtistID3(id = "a1", name = "First a1"),
                                        ArtistID3(id = "a2", name = "Two"),
                                        ArtistID3(id = "a1", name = "Second a1"),
                                    )
                                },
                                IndexID3().apply { artists = listOf(ArtistID3(id = "a3", name = "Three")) },
                            )
                        }
                    },
                    rawResponse(200),
                ),
            )
        }

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        val ordered = h.artistDao.entries.values.sortedBy { it.position }
        assertEquals(listOf("a1", "a2", "a3"), ordered.map { it.artistId })
        assertEquals(listOf(0, 1, 2), ordered.map { it.position })
        assertEquals("First a1", h.artistDao.artists[serverId to "a1"]!!.name)
        assertEquals(3, h.artistDao.artists.size)
    }

    @Test
    fun serverDeletedBeforeTheWriteWritesNothing() = runTest {
        val h = Harness(this)
        h.api.artistsHandler = {
            h.serverDao.remove(serverId) // deleted while the request was in flight
            artistIndexCall(listOf(listOf("a1", "a2")), 5L)
        }

        val outcome = h.synchronizer.sync(serverId, force = false)

        assertEquals(SyncOutcome.Skipped("server-gone"), outcome)
        assertNoArtistWrites(h)
        assertEquals(0, h.tx.runs)
        assertTrue(h.artistDao.sweeps.isEmpty())
        assertNull(h.state()!!.lastSuccessAt)
    }

    @Test
    fun theServerIsCheckedImmediatelyBeforeTheTransactionNotInsideIt() = runTest {
        val h = Harness(this)
        h.serve(2)

        h.synchronizer.sync(serverId, force = false)

        assertEquals("one check, before the transaction", 1, h.serverDao.getByIdCalls)
    }

    @Test
    fun listKeyFormat() {
        assertEquals("artist_index|all", ArtistIndexSynchronizer.listKey("all"))
        assertEquals("artist_index|folder-1", ArtistIndexSynchronizer.listKey("folder-1"))
    }

    @Test
    fun noFolderUsesTheAllScopeAndPassesNullToTheServer() = runTest {
        val h = Harness(this)
        h.serve(2)

        h.synchronizer.sync(serverId, force = false)

        assertEquals(listOf<String?>(null), h.api.artistsFolders)
        assertEquals(2, h.artistDao.countEntries(serverId, "artist_index|all"))
        assertNotNull(h.store.get(key))
    }

    @Test
    fun folderScopeSelectsTheListKeyTheStateKeyAndTheRequest() = runTest {
        val h = Harness(this, folderId = "folder-1")
        h.serve(3)

        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = false))

        assertEquals(listOf<String?>("folder-1"), h.api.artistsFolders)
        assertEquals(3, h.artistDao.countEntries(serverId, "artist_index|folder-1"))
        assertNotNull(h.store.get(SyncKey(serverId, SyncResource.ARTIST_INDEX, "folder-1")))
        assertNull(h.store.get(key))
    }

    @Test
    fun secondPassGetsANewGenerationSoTheSweepRemovesVanishedArtists() = runTest {
        val h = Harness(this)
        var total = 5
        h.api.artistsHandler = { artistIndexCall(listOf((1..total).map { "ar$it" })) }
        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = true))

        total = 3
        assertEquals(SyncOutcome.Success, h.synchronizer.sync(serverId, force = true))

        assertEquals(listOf(1L, 2L), h.artistDao.sweeps.map { it.generation })
        assertEquals(3, h.artistDao.countEntries(serverId, listKey))
        assertEquals(setOf("ar1", "ar2", "ar3"), h.artistDao.artists.keys.map { it.second }.toSet())
    }

    @Test
    fun anArtistWithADetailStateSurvivesTheSweepAfterLeavingTheIndex() = runTest {
        val h = Harness(this)
        var ids = listOf("ar1", "ar2")
        h.api.artistsHandler = { artistIndexCall(listOf(ids)) }
        h.synchronizer.sync(serverId, force = true)
        h.artistDao.detailProtected += serverId to "ar2"

        ids = listOf("ar1")
        h.synchronizer.sync(serverId, force = true)

        assertEquals(setOf("ar1", "ar2"), h.artistDao.artists.keys.map { it.second }.toSet())
        assertEquals(listOf("ar1"), h.artistDao.entries.values.map { it.artistId })
    }
}
