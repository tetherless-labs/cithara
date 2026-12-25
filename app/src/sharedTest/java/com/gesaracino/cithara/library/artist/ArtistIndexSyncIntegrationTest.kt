package com.gesaracino.cithara.library.artist

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.countRows
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import com.gesaracino.cithara.library.album.FakeRemoteProvider
import com.gesaracino.cithara.library.album.FakeServerApi
import com.gesaracino.cithara.library.album.artistIndexCall
import com.gesaracino.cithara.library.album.fakeArtist
import com.gesaracino.cithara.library.album.httpErrorCall
import com.gesaracino.cithara.library.album.subsonicErrorCall
import com.gesaracino.cithara.library.album.timeoutCall
import com.gesaracino.cithara.library.sync.RoomTransactionRunner
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.ArtistID3
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call

/**
 * [ArtistIndexSynchronizer] against a real in-memory [AppDatabase], real DAOs and
 * [RoomTransactionRunner]; only the network is faked. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class ArtistIndexSyncIntegrationTest {

    private val serverA = "srv-a"
    private val serverB = "srv-b"
    private val listKey = ArtistIndexSynchronizer.listKey("all")

    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var store: SyncStateStore
    private val apis = HashMap<String, FakeServerApi>()
    private val indexes = HashMap<String, List<List<ArtistID3>>>()
    private val tokens = HashMap<String, Long?>()
    private var clock = 1_000_000L

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        store = SyncStateStore(db.librarySyncStateDao()) { clock }
        addServer(serverA)
    }

    @After
    fun tearDown() {
        scope.cancelAndJoinBlocking()
        db.close()
    }

    private fun addServer(id: String): FakeServerApi {
        db.serverDao().insert(
            Server(
                serverId = id,
                serverName = "Server $id",
                username = "test-user",
                password = "test-pass",
                address = "https://music.test.invalid",                timestamp = 1L,
                isLowSecurity = false,
                clientCert = null,
            ),
        )
        indexes[id] = emptyList()
        tokens[id] = 1L
        return FakeServerApi().also { api ->
            api.artistsHandler = { artistIndexCall(indexes.getValue(id), tokens[id]) }
            apis[id] = api
        }
    }

    private fun synchronizer() = ArtistIndexSynchronizer(
        artistDao = db.libraryArtistDao(),
        serverDao = db.serverDao(),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = SyncCoordinator(scope),
        remoteFactory = FakeRemoteProvider(apis),
        tx = RoomTransactionRunner(db),
        changes = ServerChangeCounter(),
        folderIdFor = { null },
        clock = { clock },
    )

    // Unstarred: the orphan sweep deliberately keeps starred artists (the starred sync owns them).
    private fun artists(range: IntRange, label: String = "X") =
        range.map { fakeArtist("ar$it", label, starredAt = null) }

    /** Serves [list] as one `index` group per [groupSize] artists. */
    private fun serve(serverId: String, list: List<ArtistID3>, groupSize: Int = 100) {
        indexes[serverId] = list.chunked(groupSize)
    }

    private fun key(serverId: String, resource: SyncResource = SyncResource.ARTIST_INDEX, scope: String = "all") =
        SyncKey(serverId, resource, scope)

    private fun count(table: String, serverId: String? = null) = db.countRows(table, serverId)

    private fun snapshot(table: String, orderBy: String, serverId: String? = null): List<String> {
        val where = if (serverId == null) "" else " WHERE server_id = ?"
        val args: Array<Any?>? = if (serverId == null) null else arrayOf(serverId)
        return db.query("SELECT * FROM $table$where ORDER BY $orderBy", args).use { cursor ->
            val rows = mutableListOf<String>()
            while (cursor.moveToNext()) {
                rows += (0 until cursor.columnCount).joinToString("|") { i ->
                    val value = when (cursor.getType(i)) {
                        android.database.Cursor.FIELD_TYPE_NULL -> "NULL"
                        android.database.Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(i).contentToString()
                        else -> cursor.getString(i)
                    }
                    "${cursor.getColumnName(i)}=$value"
                }
            }
            rows
        }
    }

    private fun artistSnapshot(serverId: String? = null) = snapshot("library_artist", "server_id, id", serverId)

    private fun entrySnapshot(serverId: String? = null) =
        snapshot("library_artist_list_entry", "server_id, list_key, artist_id", serverId)

    private suspend fun orderedIds(serverId: String): List<String> =
        db.libraryArtistDao().observeList(serverId, listKey).first().map { it.id }

    @Test
    fun completeSyncStoresTheWholeIndexInServerOrderAndMarksSuccess() = runBlocking {
        // Server order is not alphabetical by id: groups B, A, C.
        indexes[serverA] = listOf(
            listOf(fakeArtist("ar9"), fakeArtist("ar2")),
            listOf(fakeArtist("ar5")),
            listOf(fakeArtist("ar1"), fakeArtist("ar7")),
        )
        tokens[serverA] = 4242L

        val outcome = synchronizer().sync(serverA, force = false)

        assertEquals(SyncOutcome.Success, outcome)
        assertEquals(1, apis.getValue(serverA).artistsFolders.size)
        assertEquals(5, db.libraryArtistDao().countEntries(serverA, listKey))
        assertEquals(5, count("library_artist", serverA))
        assertEquals(listOf("ar9", "ar2", "ar5", "ar1", "ar7"), orderedIds(serverA))
        val state = store.get(key(serverA))!!
        assertEquals(clock, state.lastSuccessAt)
        assertEquals(clock, state.lastFullPassAt)
        assertEquals("4242", state.changeToken)
        assertNull(state.lastError)
        // A faithful copy of the server's artist.
        val first = db.libraryArtistDao().getArtist(serverA, "ar9")!!
        assertEquals("X artist ar9", first.name)
        assertEquals("ar-ar9", first.coverArtId)
        assertEquals(3, first.albumCount)
        assertEquals(1_700_000_000_000L, first.starred)
        assertEquals(clock, first.updatedAt)
    }

    @Test
    fun entryCountEqualsTheServerCountForALargerIndex() = runBlocking {
        serve(serverA, artists(1..1234))

        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = false))

        assertEquals(1234, db.libraryArtistDao().countEntries(serverA, listKey))
        assertEquals((1..1234).map { "ar$it" }, orderedIds(serverA))
    }

    @Test
    fun aServerSideRemovalDisappearsAfterAForcedSync() = runBlocking {
        serve(serverA, artists(1..10))
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = false))

        serve(serverA, artists(1..10).filter { it.id != "ar4" && it.id != "ar10" })
        clock += 1_000
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = true))

        assertEquals(8, db.libraryArtistDao().countEntries(serverA, listKey))
        assertEquals(8, count("library_artist", serverA))
        assertNull(db.libraryArtistDao().getArtist(serverA, "ar4"))
        assertNull(db.libraryArtistDao().getArtist(serverA, "ar10"))
        assertEquals(listOf("ar1", "ar2", "ar3", "ar5", "ar6", "ar7", "ar8", "ar9"), orderedIds(serverA))
    }

    @Test
    fun aServerSideRemovalDisappearsAfterATokenChangedSync() = runBlocking {
        serve(serverA, artists(1..10))
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = false))

        serve(serverA, artists(1..9))
        tokens[serverA] = 2L
        clock += TimeUnit.HOURS.toMillis(13) // past the 12 h TTL
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = false))

        assertEquals(9, count("library_artist", serverA))
        assertNull(db.libraryArtistDao().getArtist(serverA, "ar10"))
        assertEquals("2", store.get(key(serverA))!!.changeToken)
    }

    @Test
    fun reorderingTheIndexIsReflectedInThePositions() = runBlocking {
        serve(serverA, artists(1..4))
        synchronizer().sync(serverA, force = false)

        serve(serverA, artists(1..4).reversed())
        clock += 1_000
        synchronizer().sync(serverA, force = true)

        assertEquals(listOf("ar4", "ar3", "ar2", "ar1"), orderedIds(serverA))
    }

    @Test
    fun anArtistWithASuccessfulDetailStateSurvivesTheSweepAndOneWithoutIsDeleted() = runBlocking {
        serve(serverA, artists(1..3))
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = false))
        db.librarySyncStateDao().upsert(
            LibrarySyncStateEntity(
                serverId = serverA,
                resource = SyncResource.ARTIST_DETAIL.name,
                scope = "ar2",
                lastAttemptAt = clock,
                lastSuccessAt = clock,
                lastFullPassAt = null,
                lastError = null,
                generation = 1L,
                changeToken = null,
            ),
        )

        // The server no longer lists ar2 and ar3.
        serve(serverA, artists(1..1))
        clock += 1_000
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = true))

        assertEquals(listOf("ar1"), orderedIds(serverA))
        assertNotNull(db.libraryArtistDao().getArtist(serverA, "ar1"))
        assertNotNull("ar2 has a successful ARTIST_DETAIL state", db.libraryArtistDao().getArtist(serverA, "ar2"))
        assertNull("ar3 has none", db.libraryArtistDao().getArtist(serverA, "ar3"))
    }

    @Test
    fun syncingServerBNeverChangesServerARows() = runBlocking {
        val b = addServer(serverB)
        serve(serverA, artists(1..30, "A"))
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = false))
        val artistsA = artistSnapshot(serverA)
        val entriesA = entrySnapshot(serverA)
        assertEquals(30, count("library_artist", serverA))

        // Same artist ids, different data, fewer artists.
        serve(serverB, artists(1..10, "B"))
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverB, force = false))
        assertEquals(10, count("library_artist", serverB))
        assertEquals(artistsA, artistSnapshot(serverA))
        assertEquals(entriesA, entrySnapshot(serverA))

        // B shrinks: the sweeps of B must not touch A either.
        serve(serverB, artists(1..4, "B"))
        clock += 1_000
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverB, force = true))
        assertEquals(4, count("library_artist", serverB))
        assertEquals(artistsA, artistSnapshot(serverA))
        assertEquals(entriesA, entrySnapshot(serverA))
        assertEquals("B artist ar1", db.libraryArtistDao().getArtist(serverB, "ar1")!!.name)
        assertEquals("A artist ar1", db.libraryArtistDao().getArtist(serverA, "ar1")!!.name)
        assertEquals("B was requested twice", 2, b.artistsFolders.size)
    }

    private fun runFailureCase(call: () -> Call<ApiResponse>, expectedError: String) = runBlocking {
        serve(serverA, artists(1..50))
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = false))
        val stateBefore = store.get(key(serverA))!!
        val artistsBefore = artistSnapshot()
        val entriesBefore = entrySnapshot()

        apis.getValue(serverA).artistsHandler = { call() }
        clock += 1_000
        val outcome = synchronizer().sync(serverA, force = true)

        assertTrue("expected a failure but got $outcome", outcome is SyncOutcome.Failed)
        assertEquals(expectedError, (outcome as SyncOutcome.Failed).error.code)
        // Byte for byte: nothing was written, bookkeeping columns included.
        assertEquals(artistsBefore, artistSnapshot())
        assertEquals(entriesBefore, entrySnapshot())
        val stateAfter = store.get(key(serverA))!!
        assertEquals(stateBefore.lastSuccessAt, stateAfter.lastSuccessAt)
        assertEquals(stateBefore.lastFullPassAt, stateAfter.lastFullPassAt)
        assertEquals(stateBefore.changeToken, stateAfter.changeToken)
        assertEquals(expectedError, stateAfter.lastError)
        // The failed attempt is recorded, so the failure cooldown applies.
        assertEquals(clock, stateAfter.lastAttemptAt)
    }

    @Test fun http500ChangesNothing() = runFailureCase({ httpErrorCall(500) }, "HTTP_500")
    @Test fun timeoutChangesNothing() = runFailureCase({ timeoutCall() }, "NETWORK")
    @Test fun subsonicErrorChangesNothing() = runFailureCase({ subsonicErrorCall(10) }, "SUBSONIC_10")
    @Test fun authErrorChangesNothing() = runFailureCase({ subsonicErrorCall(40) }, "AUTH")

    @Test
    fun unchangedTokenWritesNothingToTheArtistTables() = runBlocking {
        serve(serverA, artists(1..20))
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = false))
        val before = store.get(key(serverA))!!
        val artistsBefore = artistSnapshot()
        val entriesBefore = entrySnapshot()

        // Stale (13 h), same server token, a new clock: only the bookkeeping moves.
        clock += TimeUnit.HOURS.toMillis(13)
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = false))

        assertEquals("updated_at unchanged", artistsBefore, artistSnapshot())
        assertEquals(entriesBefore, entrySnapshot())
        val after = store.get(key(serverA))!!
        assertEquals(clock, after.lastSuccessAt)
        assertEquals(before.lastFullPassAt, after.lastFullPassAt)
        assertEquals(before.changeToken, after.changeToken)
        assertEquals(before.generation, after.generation)
        assertEquals(2, apis.getValue(serverA).artistsFolders.size)
    }

    @Test
    fun theIndexOfAFolderScopeIsKeptApartFromTheAllScope() = runBlocking {
        serve(serverA, artists(1..5))
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = false))

        val folderSynchronizer = ArtistIndexSynchronizer(
            artistDao = db.libraryArtistDao(),
            serverDao = db.serverDao(),
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = SyncCoordinator(scope),
            remoteFactory = FakeRemoteProvider(apis),
            tx = RoomTransactionRunner(db),
            changes = ServerChangeCounter(),
            folderIdFor = { "f1" },
            clock = { clock },
        )
        serve(serverA, artists(1..2))
        assertEquals(SyncOutcome.Success, folderSynchronizer.sync(serverA, force = false))

        assertEquals(5, db.libraryArtistDao().countEntries(serverA, "artist_index|all"))
        assertEquals(2, db.libraryArtistDao().countEntries(serverA, "artist_index|f1"))
        assertEquals(listOf<String?>(null, "f1"), apis.getValue(serverA).artistsFolders)
        assertEquals("artists of either scope stay", 5, count("library_artist", serverA))
        assertNotNull(store.get(key(serverA, scope = "f1")))
    }

    // ---- Measurement (plan §12): large index in one transaction ----

    @Test
    fun fiveThousandArtistsPerformanceSmoke() = runBlocking {
        val list = artists(1..5000)
        indexes[serverA] = list.chunked(5000 / 26 + 1) // 26 index groups

        val startNanos = System.nanoTime()
        val outcome = synchronizer().sync(serverA, force = false)
        val millis = (System.nanoTime() - startNanos) / 1_000_000

        val rows = count("library_artist", serverA)
        val entries = db.libraryArtistDao().countEntries(serverA, listKey)
        val message = "5000-artist sync: outcome=$outcome groups=${indexes.getValue(serverA).size} requests=1 " +
            "durationMs=$millis artistRows=$rows entryRows=$entries"
        Log.i("ArtistIndexSyncPerf", message)
        println("ArtistIndexSyncPerf $message")

        assertEquals(26, indexes.getValue(serverA).size)
        assertEquals(SyncOutcome.Success, outcome)
        assertEquals(1, apis.getValue(serverA).artistsFolders.size)
        assertEquals(5000, rows)
        assertEquals(5000, entries)
        assertTrue("sync took ${millis}ms", millis < 10_000)
    }
}
