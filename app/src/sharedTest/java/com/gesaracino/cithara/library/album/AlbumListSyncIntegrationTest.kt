package com.gesaracino.cithara.library.album

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.countRows
import com.gesaracino.cithara.database.library.dao.LibraryAlbumDao
import com.gesaracino.cithara.library.sync.RoomTransactionRunner
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.model.Server
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.Date

/**
 * [AlbumListSynchronizer] against a real in-memory [AppDatabase], real DAOs and
 * [RoomTransactionRunner]; only the network is faked. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class AlbumListSyncIntegrationTest {

    private val serverId = "srv-a"
    private val listKey = AlbumListSynchronizer.listKey("newest", "all")
    private val catalogueKey = AlbumCatalogueSynchronizer.listKey("all")

    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var store: SyncStateStore
    private val api = FakeServerApi()
    private var clock = 1_000_000L
    private var year = 2026

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        store = SyncStateStore(db.librarySyncStateDao()) { clock }
        db.serverDao().insert(
            Server(
                serverId = serverId,
                serverName = "Server A",
                username = "test-user",
                password = "test-pass",
                address = "https://music.test.invalid",                timestamp = 1L,
                isLowSecurity = false,
                clientCert = null,
            ),
        )
    }

    @After
    fun tearDown() {
        scope.cancelAndJoinBlocking()
        db.close()
    }

    private val coordinator by lazy { SyncCoordinator(scope) }

    private fun listSynchronizer(albumDao: LibraryAlbumDao = db.libraryAlbumDao()) = AlbumListSynchronizer(
        albumDao = albumDao,
        serverDao = db.serverDao(),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = coordinator,
        remoteFactory = FakeRemoteProvider(mapOf(serverId to api)),
        tx = RoomTransactionRunner(db),
        folderIdFor = { null },
        currentYear = { year },
        clock = { clock },
        userItemStateDao = db.userItemStateDao(),
    )

    private fun catalogueSynchronizer() = AlbumCatalogueSynchronizer(
        albumDao = db.libraryAlbumDao(),
        serverDao = db.serverDao(),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = coordinator,
        remoteFactory = FakeRemoteProvider(mapOf(serverId to api)),
        tx = RoomTransactionRunner(db),
        folderIdFor = { null },
        clock = { clock },
    )

    private fun albums(vararg ids: String) = ids.map { fakeAlbum(it) }

    private fun listIds(): List<String> = runBlocking { db.libraryAlbumDao().observeList(serverId, listKey).first().map { it.id } }

    private fun albumIds(): Set<String> = runBlocking {
        db.query("SELECT id FROM library_album WHERE server_id = ?", arrayOf<Any?>(serverId)).use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(0)) }
        }
    }

    private fun listState() = runBlocking { store.get(SyncKey(serverId, SyncResource.ALBUM_LIST, listKey)) }

    /** A DAO whose `deleteEntriesOlderThan` fails, after the page was upserted in the same transaction. */
    private fun failingSweepDao(): LibraryAlbumDao {
        val real = db.libraryAlbumDao()
        return object : LibraryAlbumDao by real {
            override suspend fun deleteEntriesOlderThan(serverId: String, listKey: String, generation: Long): Int {
                throw IOException("injected failure after the upsert")
            }
        }
    }

    @Test
    fun successStoresTheListInServerOrder() = runBlocking {
        api.albumsByType = mapOf("newest" to albums("n3", "n1", "n2"))

        assertEquals(SyncOutcome.Success, listSynchronizer().sync(serverId, "newest", force = false))

        assertEquals(listOf("n3", "n1", "n2"), listIds())
        assertEquals(listOf("newest"), api.types)
        assertEquals(listOf(0), api.offsets)
        assertEquals(setOf("n1", "n2", "n3"), albumIds())
        assertEquals(clock, listState()!!.lastSuccessAt)
    }

    @Test
    fun theServersAlbumRatingsLandInTheRatingTable() = runBlocking {
        api.albumsByType = mapOf("newest" to listOf(fakeAlbum("n1").also { it.userRating = 4 }, fakeAlbum("n2")))

        assertEquals(SyncOutcome.Success, listSynchronizer().sync(serverId, "newest", force = false))

        assertEquals(4, db.userItemStateDao().get(serverId, "ALBUM", "n1")!!.rating)
        assertEquals(null, db.userItemStateDao().get(serverId, "ALBUM", "n2"))
    }

    @Test
    fun theSnapshotIsAtomic() = runBlocking {
        api.albumsByType = mapOf("newest" to albums("n1", "n2"))
        assertEquals(SyncOutcome.Success, listSynchronizer().sync(serverId, "newest", force = false))
        val entriesBefore = db.countRows("library_album_list_entry", serverId)
        val successBefore = listState()!!.lastSuccessAt

        // The new snapshot fails after its albums and entries were written, in the same transaction.
        api.albumsByType = mapOf("newest" to albums("n9", "n8", "n1"))
        clock += 1_000
        val failed = listSynchronizer(failingSweepDao()).sync(serverId, "newest", force = true)

        assertTrue("expected a failure but got $failed", failed is SyncOutcome.Failed)
        assertEquals("the old snapshot is intact", listOf("n1", "n2"), listIds())
        assertEquals("no album of the new snapshot leaked", setOf("n1", "n2"), albumIds())
        assertEquals(entriesBefore, db.countRows("library_album_list_entry", serverId))
        assertEquals("success was not recorded", successBefore, listState()!!.lastSuccessAt)

        // The same sync with a healthy DAO replaces the snapshot as a whole.
        clock += 1_000
        assertEquals(SyncOutcome.Success, listSynchronizer().sync(serverId, "newest", force = true))
        assertEquals(listOf("n9", "n8", "n1"), listIds())
        assertEquals(3, db.libraryAlbumDao().countEntries(serverId, listKey))
    }

    @Test
    fun aRequestFailureKeepsTheSnapshot() = runBlocking {
        api.albumsByType = mapOf("newest" to albums("n1", "n2"))
        listSynchronizer().sync(serverId, "newest", force = false)

        api.failAt = 0 to { timeoutCall() }
        clock += 1_000
        val outcome = listSynchronizer().sync(serverId, "newest", force = true)

        assertTrue(outcome is SyncOutcome.Failed)
        assertEquals(listOf("n1", "n2"), listIds())
        assertEquals("NETWORK", listState()!!.lastError)
        assertNotNull(listState()!!.lastSuccessAt)
    }

    @Test
    fun anAlbumReferencedByAListSurvivesACatalogueSweep() = runBlocking {
        // l1..l3 are in the "newest" list only. The catalogue holds c1..c2 and does not know them.
        api.albumsByType = mapOf("newest" to albums("l1", "l2", "l3"), "alphabeticalByName" to albums("c1", "c2"))
        assertEquals(SyncOutcome.Success, listSynchronizer().sync(serverId, "newest", force = false))

        clock += 1_000
        assertEquals(SyncOutcome.Success, catalogueSynchronizer().sync(serverId, force = true))

        assertEquals("the sweep ran: catalogue entries are in place", 2, db.libraryAlbumDao().countEntries(serverId, catalogueKey))
        assertEquals(setOf("l1", "l2", "l3", "c1", "c2"), albumIds())
        assertEquals(listOf("l1", "l2", "l3"), listIds())

        // Once the list no longer references l2 and l3, the next catalogue sweep collects them.
        api.albumsByType = mapOf("newest" to albums("l1"), "alphabeticalByName" to albums("c1", "c2"))
        clock += 1_000
        assertEquals(SyncOutcome.Success, listSynchronizer().sync(serverId, "newest", force = true))
        assertEquals("the list sync does not sweep albums", setOf("l1", "l2", "l3", "c1", "c2"), albumIds())

        clock += 1_000
        assertEquals(SyncOutcome.Success, catalogueSynchronizer().sync(serverId, force = true))
        assertEquals(setOf("l1", "c1", "c2"), albumIds())
        assertEquals(listOf("l1"), listIds())
    }

    @Test
    fun aListAlbumThatIsAlsoInTheCatalogueKeepsBothEntries() = runBlocking {
        api.albumsByType = mapOf("newest" to albums("x1", "x2"), "alphabeticalByName" to albums("x1", "x2", "x3"))
        listSynchronizer().sync(serverId, "newest", force = false)
        clock += 1_000
        catalogueSynchronizer().sync(serverId, force = true)

        assertEquals(listOf("x1", "x2"), listIds())
        assertEquals(3, db.libraryAlbumDao().countEntries(serverId, catalogueKey))
        assertEquals(setOf("x1", "x2", "x3"), albumIds())
    }

    // ---- the new releases (AOS-11): no new table, the same entries under a key with the year

    private fun releaseKey(year: Int) = AlbumListSynchronizer.listKey(AlbumListSynchronizer.NEW_RELEASES, "all", year)

    private fun releaseIds(year: Int): List<String> =
        runBlocking { db.libraryAlbumDao().observeList(serverId, releaseKey(year)).first().map { it.id } }

    private fun released(id: String, day: Long) = fakeAlbum(id).also { it.created = Date(day * 86_400_000L) }

    @Test
    fun theNewReleasesAreSavedUnderTheYearsKeySortedByCreatedAndCutAtTwenty() = runBlocking {
        api.byYearAlbums = (1L..30L).map { released("r$it", it) }

        assertEquals(SyncOutcome.Success, listSynchronizer().sync(serverId, AlbumListSynchronizer.NEW_RELEASES, force = false))

        assertEquals((30 downTo 11).map { "r$it" }, releaseIds(2026))
        assertEquals(listOf(2026 to 2026), api.byYearRequests)
        assertEquals(20, db.libraryAlbumDao().countEntries(serverId, "newReleases|2026|all"))
        assertEquals("only the 20 albums are saved", 20, albumIds().size)
        val state = runBlocking { store.get(SyncKey(serverId, SyncResource.ALBUM_LIST, "newReleases|2026|all")) }
        assertEquals(clock, state!!.lastSuccessAt)
    }

    @Test
    fun aNewYearSavesAListOfItsOwnAndASecondSyncReplacesTheYearsEntries() = runBlocking {
        api.byYearAlbums = listOf(released("a", 1), released("b", 2))
        listSynchronizer().sync(serverId, AlbumListSynchronizer.NEW_RELEASES, force = false)

        api.byYearAlbums = listOf(released("b", 2), released("c", 3))
        clock += 1_000
        listSynchronizer().sync(serverId, AlbumListSynchronizer.NEW_RELEASES, force = true)
        assertEquals("the second answer replaced the first", listOf("c", "b"), releaseIds(2026))

        year = 2027
        api.byYearAlbums = listOf(released("n", 1))
        clock += 1_000
        listSynchronizer().sync(serverId, AlbumListSynchronizer.NEW_RELEASES, force = false)

        assertEquals(listOf("n"), releaseIds(2027))
        assertEquals("last year's list is left as it was", listOf("c", "b"), releaseIds(2026))
    }

    @Test
    fun anAlbumOfTheNewReleasesSurvivesACatalogueSweepAndTheServersPurgeTakesTheEntriesAndTheAlbums() = runBlocking {
        api.albumsByType = mapOf("alphabeticalByName" to albums("c1", "c2"))
        api.byYearAlbums = listOf(released("r1", 2), released("r2", 1))
        listSynchronizer().sync(serverId, AlbumListSynchronizer.NEW_RELEASES, force = false)

        clock += 1_000
        assertEquals(SyncOutcome.Success, catalogueSynchronizer().sync(serverId, force = true))

        assertEquals("the sweep ran: the catalogue is in place", 2, db.libraryAlbumDao().countEntries(serverId, catalogueKey))
        assertEquals("the new releases are kept by their entries", setOf("r1", "r2", "c1", "c2"), albumIds())
        assertEquals(listOf("r1", "r2"), releaseIds(2026))

        // Once the list no longer holds r2, the next catalogue sweep collects it.
        api.byYearAlbums = listOf(released("r1", 2))
        clock += 1_000
        listSynchronizer().sync(serverId, AlbumListSynchronizer.NEW_RELEASES, force = true)
        clock += 1_000
        catalogueSynchronizer().sync(serverId, force = true)
        assertEquals(setOf("r1", "c1", "c2"), albumIds())

        db.libraryMaintenanceDao().purgeServer(serverId)
        assertEquals(0, db.countRows("library_album_list_entry", serverId))
        assertEquals(0, db.countRows("library_album", serverId))
        assertEquals(0, db.countRows("library_sync_state", serverId))
    }
}
