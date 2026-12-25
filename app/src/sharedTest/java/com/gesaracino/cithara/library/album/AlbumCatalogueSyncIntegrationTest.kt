package com.gesaracino.cithara.library.album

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
import com.gesaracino.cithara.library.sync.RoomTransactionRunner
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.base.ApiResponse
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
 * [AlbumCatalogueSynchronizer] against a real in-memory [AppDatabase], real DAOs and
 * [RoomTransactionRunner]; only the network is faked. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class AlbumCatalogueSyncIntegrationTest {

    private val serverA = "srv-a"
    private val serverB = "srv-b"
    private val listKey = AlbumCatalogueSynchronizer.listKey("all")

    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var storeA: SyncStateStore
    private val apis = HashMap<String, FakeServerApi>()
    private var clock = 1_000_000L

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        storeA = SyncStateStore(db.librarySyncStateDao()) { clock }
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
        return FakeServerApi().also { apis[id] = it }
    }

    private fun synchronizer(pageSize: Int = 500) = AlbumCatalogueSynchronizer(
        albumDao = db.libraryAlbumDao(),
        serverDao = db.serverDao(),
        stateStore = storeA,
        policy = SyncPolicy(),
        coordinator = SyncCoordinator(scope),
        remoteFactory = FakeRemoteProvider(apis),
        tx = RoomTransactionRunner(db),
        folderIdFor = { null },
        clock = { clock },
        pageSize = pageSize,
        userItemStateDao = db.userItemStateDao(),
    )

    private fun albums(range: IntRange, label: String = "X") = range.map { fakeAlbum("a$it", label) }

    private fun key(serverId: String) = SyncKey(serverId, SyncResource.ALBUM_CATALOGUE, "all")

    private fun count(table: String, serverId: String? = null) = db.countRows(table, serverId)

    /** Every row of [table] as text, in a stable order, without the columns in [exclude]. */
    private fun snapshot(
        table: String,
        orderBy: String,
        serverId: String? = null,
        exclude: Set<String> = emptySet(),
    ): List<String> {
        val where = if (serverId == null) "" else " WHERE server_id = ?"
        val args: Array<Any?>? = if (serverId == null) null else arrayOf(serverId)
        return db.query("SELECT * FROM $table$where ORDER BY $orderBy", args).use { cursor ->
            val rows = mutableListOf<String>()
            while (cursor.moveToNext()) {
                rows += (0 until cursor.columnCount)
                    .filter { cursor.getColumnName(it) !in exclude }
                    .joinToString("|") { i ->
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

    private fun albumSnapshot(serverId: String? = null, exclude: Set<String> = emptySet()) =
        snapshot("library_album", "server_id, id", serverId, exclude)

    private fun entrySnapshot(serverId: String? = null, exclude: Set<String> = emptySet()) =
        snapshot("library_album_list_entry", "server_id, list_key, album_id", serverId, exclude)

    @Test
    fun theServersAlbumRatingsLandInTheRatingTable() = runBlocking {
        apis.getValue(serverA).albums = listOf(fakeAlbum("a1").also { it.userRating = 5 }, fakeAlbum("a2"))

        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = false))

        assertEquals(5, db.userItemStateDao().get(serverA, "ALBUM", "a1")!!.rating)
        assertNull(db.userItemStateDao().get(serverA, "ALBUM", "a2"))
    }

    @Test
    fun completePassStoresTheWholeCatalogueAndMarksSuccess() = runBlocking {
        val server = apis.getValue(serverA)
        server.albums = albums(1..1201)

        val outcome = synchronizer().sync(serverA, force = false)

        assertEquals(SyncOutcome.Success, outcome)
        assertEquals(1201, db.libraryAlbumDao().countEntries(serverA, listKey))
        assertEquals(1201, count("library_album", serverA))
        assertEquals(listOf(0, 500, 1000, 1201), server.offsets)
        val state = storeA.get(key(serverA))!!
        assertEquals(clock, state.lastSuccessAt)
        assertEquals(clock, state.lastFullPassAt)
        assertEquals("token-1", state.changeToken)
        assertNull(state.lastError)
        // The first row is a faithful copy of the server's album.
        val first = db.libraryAlbumDao().getAlbum(serverA, "a1")!!
        assertEquals("X album a1", first.name)
        assertEquals(1_700_000_000_000L, first.created)
        // Positions follow the server order.
        val ordered = db.libraryAlbumDao().observeList(serverA, listKey).first()
        assertEquals((1..1201).map { "a$it" }, ordered.map { it.id })
    }

    // ---- AC-5: a failed sync never changes what is stored ----

    private fun runFailureCase(failOffset: Int, call: () -> Call<ApiResponse>, expectedError: String) =
        runBlocking {
            val server = apis.getValue(serverA)
            server.albums = albums(1..700)
            assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = false))
            val stateBefore = storeA.get(key(serverA))!!
            // Same album data, fixed bookkeeping columns: a page written before the failure may
            // refresh `updated_at` and the entry generation, nothing else may differ.
            val bookkeeping = setOf("updated_at", "sync_generation")
            val albumsBefore = albumSnapshot(serverA)
            val entriesBefore = entrySnapshot(serverA)
            val albumsBeforeData = albumSnapshot(serverA, bookkeeping)
            val entriesBeforeData = entrySnapshot(serverA, bookkeeping)

            server.failAt = failOffset to call
            clock += 1_000
            val outcome = synchronizer().sync(serverA, force = true)

            assertTrue("expected a failure but got $outcome", outcome is SyncOutcome.Failed)
            assertEquals(expectedError, (outcome as SyncOutcome.Failed).error.code)
            assertEquals(700, count("library_album", serverA))
            assertEquals(700, db.libraryAlbumDao().countEntries(serverA, listKey))
            assertEquals(albumsBeforeData, albumSnapshot(serverA, bookkeeping))
            assertEquals(entriesBeforeData, entrySnapshot(serverA, bookkeeping))
            if (failOffset == 0) {
                // Nothing was written at all: byte-identical, bookkeeping columns included.
                assertEquals(albumsBefore, albumSnapshot(serverA))
                assertEquals(entriesBefore, entrySnapshot(serverA))
            }
            val stateAfter = storeA.get(key(serverA))!!
            assertEquals(stateBefore.lastSuccessAt, stateAfter.lastSuccessAt)
            assertEquals(stateBefore.lastFullPassAt, stateAfter.lastFullPassAt)
            assertEquals(stateBefore.changeToken, stateAfter.changeToken)
            assertEquals(expectedError, stateAfter.lastError)
        }

    @Test fun http500OnFirstPageChangesNothing() = runFailureCase(0, { httpErrorCall(500) }, "HTTP_500")
    @Test fun http500OnSecondPageChangesNothing() = runFailureCase(500, { httpErrorCall(500) }, "HTTP_500")
    @Test fun timeoutOnFirstPageChangesNothing() = runFailureCase(0, { timeoutCall() }, "NETWORK")
    @Test fun timeoutOnSecondPageChangesNothing() = runFailureCase(500, { timeoutCall() }, "NETWORK")
    @Test fun subsonicErrorOnFirstPageChangesNothing() = runFailureCase(0, { subsonicErrorCall(10) }, "SUBSONIC_10")
    @Test fun subsonicErrorOnSecondPageChangesNothing() = runFailureCase(500, { subsonicErrorCall(10) }, "SUBSONIC_10")

    // ---- AC-6 / AC-7: interruption deletes nothing, the next complete pass deletes exactly the gone albums ----

    @Test
    fun interruptedPassDeletesNothingAndTheNextCompletePassDeletesExactlyTheGoneAlbums() = runBlocking {
        val server = apis.getValue(serverA)
        server.albums = albums(1..1200)
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = false))
        assertEquals(1200, count("library_album", serverA))

        // The server dropped a1..a100. The next pass is interrupted after page 1 (k = 1).
        server.albums = albums(101..1200)
        server.failAt = 500 to { timeoutCall() }
        clock += 1_000
        val interrupted = synchronizer().sync(serverA, force = true)

        assertTrue(interrupted is SyncOutcome.Failed)
        assertEquals("AC-6: 0 rows deleted", 1200, count("library_album", serverA))
        assertEquals("AC-6: 0 entries deleted", 1200, db.libraryAlbumDao().countEntries(serverA, listKey))
        assertNotNull(db.libraryAlbumDao().getAlbum(serverA, "a1"))

        // The retry completes: exactly the 100 albums the server no longer has go away.
        server.failAt = null
        clock += 1_000
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = true))

        assertEquals("AC-7", 1100, count("library_album", serverA))
        assertEquals(1100, db.libraryAlbumDao().countEntries(serverA, listKey))
        assertNull(db.libraryAlbumDao().getAlbum(serverA, "a1"))
        assertNull(db.libraryAlbumDao().getAlbum(serverA, "a100"))
        assertNotNull(db.libraryAlbumDao().getAlbum(serverA, "a101"))
        assertNotNull(db.libraryAlbumDao().getAlbum(serverA, "a1200"))
    }

    // ---- AC-8: servers are isolated ----

    @Test
    fun syncingServerBNeverChangesServerARows() = runBlocking {
        val a = apis.getValue(serverA)
        val b = addServer(serverB)
        a.albums = albums(1..30, "A")
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = false))
        val albumsA = albumSnapshot(serverA)
        val entriesA = entrySnapshot(serverA)
        assertEquals(30, count("library_album", serverA))

        // Same album ids, different data, fewer albums.
        b.albums = albums(1..10, "B").map { it.apply { year = 1999 } }
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverB, force = false))
        assertEquals(10, count("library_album", serverB))
        assertEquals(albumsA, albumSnapshot(serverA))
        assertEquals(entriesA, entrySnapshot(serverA))

        // B shrinks again: the sweep of B must not touch A either.
        b.albums = albums(1..4, "B")
        clock += 1_000
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverB, force = true))
        assertEquals(4, count("library_album", serverB))
        assertEquals(albumsA, albumSnapshot(serverA))
        assertEquals(entriesA, entrySnapshot(serverA))
        assertEquals("B album a1", db.libraryAlbumDao().getAlbum(serverB, "a1")!!.name)
        assertEquals("A album a1", db.libraryAlbumDao().getAlbum(serverA, "a1")!!.name)
    }

    // ---- ALBUM_DETAIL survivor ----

    @Test
    fun albumWithSuccessfulDetailStateSurvivesTheSweepAndOneWithoutIsDeleted() = runBlocking {
        val server = apis.getValue(serverA)
        server.albums = albums(1..3)
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = false))
        db.librarySyncStateDao().upsert(
            LibrarySyncStateEntity(
                serverId = serverA,
                resource = SyncResource.ALBUM_DETAIL.name,
                scope = "a2",
                lastAttemptAt = clock,
                lastSuccessAt = clock,
                lastFullPassAt = null,
                lastError = null,
                generation = 1L,
                changeToken = null,
            ),
        )

        // The server no longer lists a2 and a3.
        server.albums = albums(1..1)
        clock += 1_000
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = true))

        assertEquals(1, db.libraryAlbumDao().countEntries(serverA, listKey))
        assertNotNull(db.libraryAlbumDao().getAlbum(serverA, "a1"))
        assertNotNull("a2 has a successful ALBUM_DETAIL state", db.libraryAlbumDao().getAlbum(serverA, "a2"))
        assertNull("a3 has none", db.libraryAlbumDao().getAlbum(serverA, "a3"))
    }

    // ---- Performance smoke ----

    @Test
    fun fiveThousandAlbumsPerformanceSmoke() = runBlocking {
        val server = apis.getValue(serverA)
        server.albums = albums(1..5000)

        val startNanos = System.nanoTime()
        val outcome = synchronizer().sync(serverA, force = false)
        val millis = (System.nanoTime() - startNanos) / 1_000_000

        val rows = count("library_album", serverA)
        val entries = db.libraryAlbumDao().countEntries(serverA, listKey)
        val message = "5000-album sync: outcome=$outcome requests=${server.offsets.size} (10 data pages + 1 empty) " +
            "durationMs=$millis albumRows=$rows entryRows=$entries"
        Log.i("AlbumSyncPerf", message)
        println("AlbumSyncPerf $message")

        assertEquals(SyncOutcome.Success, outcome)
        // 10 pages of data, plus the empty `{}` page that ends a list whose size is a multiple of 500.
        assertEquals((0 until 5000 step 500).toList() + 5000, server.offsets)
        assertEquals(5000, rows)
        assertEquals(5000, entries)
    }
}
