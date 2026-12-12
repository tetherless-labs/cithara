package com.gesaracino.cithara.perf

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.LibraryTestData
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.countRows
import com.gesaracino.cithara.library.album.AlbumCatalogueSynchronizer
import com.gesaracino.cithara.library.album.AlbumLibraryRepository
import com.gesaracino.cithara.library.album.AlbumListSynchronizer
import com.gesaracino.cithara.library.album.FakeRemoteProvider
import com.gesaracino.cithara.library.album.fakeAlbum
import com.gesaracino.cithara.library.album.insertTestServer
import com.gesaracino.cithara.library.album.toEntity
import com.gesaracino.cithara.library.sync.RoomTransactionRunner
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncStateStore
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Large-library measurements of the album catalogue (P7-T4, D-7): 50 000 albums on a **file**
 * database, because the size is part of the question. Opt-in (`perf=true`); a budget miss is
 * reported, never failed. Fake data, generated page by page.
 *
 * - (a) `catalogue_sync_50k`: the full client-side sync, 100 pages of 500, total and per page.
 * - (b) `catalogue_db_growth_50k`: the size of the database file after (a).
 * - (c) `catalogue_flow_first_emission_50k`: the first emission of the flow the album list screen
 *   collects, cold (new connection, new repository), with 50 000 cached albums, mapping included.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class CatalogueScalePerfTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val server = "srv-perf"
    private val total = 50_000
    private val pageSize = 500
    private val dbName = "room-perf-catalogue-test.db"

    private val databases = mutableListOf<AppDatabase>()
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        assumePerfEnabled()
        context.deleteDatabase(dbName)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After
    fun tearDown() {
        if (::scope.isInitialized) scope.cancel()
        databases.forEach { it.close() }
        context.deleteDatabase(dbName)
    }

    private fun openDatabase(): AppDatabase = TestDatabases.buildProduction(context, dbName).also { databases += it }

    /** Writes [count] albums and their list entries straight through the DAO, one page at a time. */
    private suspend fun seedCatalogue(db: AppDatabase, count: Int, now: Long) {
        var offset = 0
        while (offset < count) {
            val end = min(offset + pageSize, count)
            val ids = (offset until end).map { "album-%06d".format(it) }
            db.libraryAlbumDao().upsertPage(
                albums = ids.map { fakeAlbum(it).toEntity(server, now) },
                entries = ids.mapIndexed { i, id ->
                    LibraryTestData.entry(server, AlbumCatalogueSynchronizer.listKey("all"), id, offset + i, 1L)
                },
            )
            offset = end
        }
    }

    @Test
    fun catalogueSyncAndDatabaseGrowth50k() = runBlocking {
        val db = openDatabase()
        db.insertTestServer(server)
        val api = GeneratedCatalogueApi(total)
        val synchronizer = AlbumCatalogueSynchronizer(
            albumDao = db.libraryAlbumDao(),
            serverDao = db.serverDao(),
            stateStore = SyncStateStore(db.librarySyncStateDao()),
            policy = SyncPolicy(),
            coordinator = SyncCoordinator(scope),
            remoteFactory = FakeRemoteProvider(mapOf(server to api)),
            tx = RoomTransactionRunner(db),
            folderIdFor = { null },
            pageSize = pageSize,
        )

        val start = System.nanoTime()
        val outcome = synchronizer.sync(server, force = true)
        val end = System.nanoTime()

        // Functional checks: these are the only things that may fail the test.
        assertEquals(SyncOutcome.Success, outcome)
        assertEquals(total, db.countRows("library_album", server))
        assertEquals(total, db.countRows("library_album_list_entry", server))
        assertEquals("100 data pages and one more for the empty end", total / pageSize + 1, api.offsets.size)

        // Per-page time: from the start of one page request to the start of the next (the last one to
        // the end of the sync, which also holds the sweep). It includes generating the page.
        val starts = api.requestStarts.toList()
        val perPage = starts.indices.map { i -> (if (i + 1 < starts.size) starts[i + 1] else end) - starts[i] }
        val totalMs = nanosToMs(end - start)
        reportPerf(
            "catalogue_sync_50k",
            "albums=$total pages=${api.offsets.size} total_ms=$totalMs per_page_ms(min/med/max)=${minMedianMax(perPage)}",
            measuredMs = totalMs,
            budgetMs = 90_000,
            extra = "of_which_page_generation_ms=${nanosToMs(api.generationNanos)}",
        )

        // (b) The size of the file. Fold the write-ahead log in first, so the main file holds everything.
        db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        val sqlite = db.openHelper.readableDatabase
        val pageCount = sqlite.query("PRAGMA page_count").use { it.moveToFirst(); it.getLong(0) }
        val pageBytes = sqlite.query("PRAGMA page_size").use { it.moveToFirst(); it.getLong(0) }
        val bytes = pageCount * pageBytes
        assertTrue("the database must have grown", bytes > 0)
        reportPerfMb(
            "catalogue_db_growth_50k",
            "page_count=$pageCount page_size=$pageBytes bytes=$bytes file_bytes=${context.getDatabasePath(dbName).length()}",
            megabytes = bytes / (1024.0 * 1024.0),
            budgetMb = 80.0,
        )
    }

    @Test
    fun catalogueFlowFirstEmissionCold50k() = runBlocking {
        // Seed with one connection, then close it: the measured run opens the file again, cold.
        val seedDb = openDatabase()
        seedDb.insertTestServer(server)
        val now = System.currentTimeMillis()
        seedCatalogue(seedDb, total, now)
        SyncStateStore(seedDb.librarySyncStateDao()) { now }.apply {
            val key = com.gesaracino.cithara.library.sync.SyncKey(server, com.gesaracino.cithara.library.sync.SyncResource.ALBUM_CATALOGUE, "all")
            beginAttempt(key)
            markSuccess(key, fullPass = true, changeToken = "token-1")
        }
        assertEquals(total, seedDb.countRows("library_album", server))
        seedDb.close()
        databases.remove(seedDb)

        val db = openDatabase()
        val store = SyncStateStore(db.librarySyncStateDao())
        val coordinator = SyncCoordinator(scope)
        val tx = RoomTransactionRunner(db)
        val provider = FakeRemoteProvider(emptyMap()) // fresh cache: the revalidation makes no request
        val repository = AlbumLibraryRepository(
            albumDao = db.libraryAlbumDao(),
            songDao = db.librarySongDao(),
            serverDao = db.serverDao(),
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = coordinator,
            synchronizer = AlbumCatalogueSynchronizer(
                albumDao = db.libraryAlbumDao(),
                serverDao = db.serverDao(),
                stateStore = store,
                policy = SyncPolicy(),
                coordinator = coordinator,
                remoteFactory = provider,
                tx = tx,
                folderIdFor = { null },
            ),
            listSynchronizer = AlbumListSynchronizer(
                albumDao = db.libraryAlbumDao(),
                serverDao = db.serverDao(),
                stateStore = store,
                policy = SyncPolicy(),
                coordinator = coordinator,
                remoteFactory = provider,
                tx = tx,
                folderIdFor = { null },
            ),
            remoteFactory = provider,
            tx = tx,
            activeServerId = MutableStateFlow(server),
            folderIdFor = { null },
            currentServerId = { server },
            offlineEnabled = true,
            scope = scope,
        )

        val start = System.nanoTime()
        val first = withTimeout(120_000) { repository.observeCatalogue(flowOf(Unit)).first() }
        val coldNanos = System.nanoTime() - start

        assertEquals(total, first.albums.size)
        assertEquals(com.gesaracino.cithara.library.album.CatalogueMode.CACHED, first.mode)
        // A second collection in the same process, for comparison.
        val warmStart = System.nanoTime()
        val again = withTimeout(120_000) { repository.observeCatalogue(flowOf(Unit)).first() }
        val warmNanos = System.nanoTime() - warmStart
        assertEquals(total, again.albums.size)

        val coldMs = nanosToMs(coldNanos)
        reportPerf(
            "catalogue_flow_first_emission_50k",
            "albums=$total first_emission_ms=$coldMs",
            measuredMs = coldMs,
            budgetMs = 1_500,
            extra = "second_collection_ms=${nanosToMs(warmNanos)}",
        )
    }
}
