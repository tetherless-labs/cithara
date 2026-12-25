package com.gesaracino.cithara.library.album

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.countRows
import com.gesaracino.cithara.library.remote.LibraryApi
import com.gesaracino.cithara.library.sync.Freshness
import com.gesaracino.cithara.library.sync.RoomTransactionRunner
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumID3
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call

/**
 * S7, app restart during a sync (parent scenario 16.2, S7; AC-6 at app level). The sync runs
 * against a real **file** database, with a fake API that serves page 1 and then never answers
 * page 2. The coordinator's scope is cancelled mid-page, which is what a killed process looks
 * like to the database: the file keeps whatever was committed, and everything in memory is gone
 * (coordinator, synchronizer, repository, the `running` flag). A **new** graph over the same file
 * then syncs again. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class CatalogueRestartDuringSyncTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val server = "srv-restart"
    private val listKey = AlbumCatalogueSynchronizer.listKey("all")
    private val key = SyncKey(server, SyncResource.ALBUM_CATALOGUE, "all")
    private val pageSize = 2
    private val hour = TimeUnit.HOURS.toMillis(1)
    private val dbName = "room-restart-during-sync-test.db"

    private val databases = mutableListOf<AppDatabase>()
    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancelAndJoinBlocking() }
        databases.forEach { it.close() }
        context.deleteDatabase(dbName)
    }

    /** One "process": a database connection to the file, and the sync objects built over it. */
    private inner class Graph(startClock: Long, val api: PagedApi) {
        val db: AppDatabase = TestDatabases.buildProduction(context, dbName).also { databases += it }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default).also { scopes += it }
        var clock = startClock
        val store = SyncStateStore(db.librarySyncStateDao()) { clock }
        val coordinator = SyncCoordinator(scope)
        val synchronizer = AlbumCatalogueSynchronizer(
            albumDao = db.libraryAlbumDao(),
            serverDao = db.serverDao(),
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = coordinator,
            remoteFactory = FakeRemoteProvider(mapOf(server to api)),
            tx = RoomTransactionRunner(db),
            folderIdFor = { null },
            clock = { clock },
            pageSize = pageSize,
        )

        /** Simulates the process death: the scope dies with a request in flight, then the connection closes. */
        fun die() {
            scope.cancelAndJoinBlocking()
            awaitCondition("the interrupted sync job to finish") { coordinator.running.value.isEmpty() }
            db.close()
        }

        fun entries(): List<Entry> =
            db.query(
                "SELECT album_id, position, sync_generation FROM library_album_list_entry " +
                    "WHERE server_id = ? AND list_key = ? ORDER BY position, album_id",
                arrayOf<Any?>(server, listKey),
            ).use { c ->
                val rows = mutableListOf<Entry>()
                while (c.moveToNext()) rows += Entry(c.getString(0), c.getInt(1), c.getLong(2))
                rows
            }
    }

    private data class Entry(val albumId: String, val position: Int, val generation: Long)

    /**
     * Serves [albums] page by page like a server. From [blockFromOffset] on, a page request never
     * answers, so the pass is stuck mid-way until the scope is cancelled.
     */
    private class PagedApi(
        private val albums: List<AlbumID3>,
        private val token: String,
        private val blockFromOffset: Int? = null,
    ) : LibraryApi {
        val offsets = CopyOnWriteArrayList<Int>()

        override fun albumList2(type: String, size: Int, offset: Int, musicFolderId: String?): Call<ApiResponse> {
            offsets += offset
            if (blockFromOffset != null && offset >= blockFromOffset) return FakeCall()
            return albumPageCall(albums.drop(offset).take(size))
        }

        override fun albumList2ByYear(fromYear: Int, toYear: Int, size: Int, musicFolderId: String?): Call<ApiResponse> = throw UnsupportedOperationException()
        override fun scanStatus(): Call<ApiResponse> = scanCall(scanning = false, lastScan = token)
        override fun album(id: String): Call<ApiResponse> = throw UnsupportedOperationException()
        override fun artists(musicFolderId: String?): Call<ApiResponse> = throw UnsupportedOperationException()
        override fun artist(id: String): Call<ApiResponse> = throw UnsupportedOperationException()
        override fun starred2(): Call<ApiResponse> = throw UnsupportedOperationException()
    }

    private fun albums(vararg ids: String) = ids.map { fakeAlbum(it) }

    private fun openDatabase(): AppDatabase {
        // A leftover from a crashed run would carry rows of an earlier test.
        context.deleteDatabase(dbName)
        return TestDatabases.buildProduction(context, dbName).also { db ->
            db.insertTestServer(server)
            db.close()
        }
    }

    @Test
    fun restartDuringTheFirstPassKeepsTheStoredPageAndTheNextPassCompletesFromOffsetZero() = runBlocking {
        openDatabase()
        val remote = albums("a1", "a2", "a3", "a4", "a5") // pages: [a1 a2] [a3 a4] [a5]

        // Process 1: page 1 is stored, then the request for page 2 hangs and the process dies.
        val first = Graph(startClock = 1_000_000L, api = PagedApi(remote, token = "t1", blockFromOffset = 2))
        val interrupted = async(Dispatchers.Default) { first.synchronizer.sync(server, force = false) }
        awaitCondition("the request for page 2") { first.api.offsets.contains(2) }
        first.die()
        assertEquals("the caller of a cancelled job is told so", SyncOutcome.Skipped("cancelled"), interrupted.await())

        val survivor = Graph(startClock = 1_000_000L + 60_000L, api = PagedApi(remote, token = "t1"))
        try {
            // What the file holds after the death: page 1 only, nothing deleted, no success recorded.
            assertEquals(2, survivor.db.countRows("library_album", server))
            assertEquals(listOf(Entry("a1", 0, 1L), Entry("a2", 1, 1L)), survivor.entries())
            val state = survivor.store.get(key)!!
            assertNull("a pass that never completed has no success time", state.lastSuccessAt)
            assertNull(state.lastFullPassAt)
            assertEquals(1L, state.generation)
            assertNotNull("the attempt is recorded", state.lastAttemptAt)
            assertEquals(Freshness.NEVER, SyncPolicy().freshness(state, survivor.clock))

            // Nothing says "running": that flag is in memory only, and the new coordinator starts empty.
            assertTrue(survivor.coordinator.running.value.isEmpty())

            // Process 2 (a minute later, past the failure cool-down): the sync starts over.
            assertEquals(SyncOutcome.Success, survivor.synchronizer.sync(server, force = false))

            assertEquals("the second pass starts at offset 0", listOf(0, 2, 4, 5), survivor.api.offsets.toList())
            assertEquals(
                "every album once, in server order, all of the new generation",
                (1..5).map { Entry("a$it", it - 1, 2L) },
                survivor.entries(),
            )
            assertEquals(5, survivor.db.countRows("library_album", server))
            val done = survivor.store.get(key)!!
            assertEquals("generation + 1", 2L, done.generation)
            assertEquals(survivor.clock, done.lastSuccessAt)
            assertNull(done.lastError)
            assertEquals(Freshness.FRESH, SyncPolicy().freshness(done, survivor.clock))
        } finally {
            survivor.scope.cancelAndJoinBlocking()
        }
    }

    @Test
    fun restartDuringARefreshOfACachedCatalogueNeverSweepsBeforeTheCompletePass() = runBlocking {
        openDatabase()
        val start = 1_000_000L

        // A complete pass in an earlier session: a1..a5.
        val earlier = Graph(startClock = start, api = PagedApi(albums("a1", "a2", "a3", "a4", "a5"), token = "t1"))
        assertEquals(SyncOutcome.Success, earlier.synchronizer.sync(server, force = false))
        val firstSuccessAt = earlier.store.get(key)!!.lastSuccessAt
        assertEquals(start, firstSuccessAt)
        assertEquals(5, earlier.db.countRows("library_album", server))
        earlier.scope.cancelAndJoinBlocking()
        earlier.db.close()

        // The server changed (a2 and a5 are gone, a6 is new; the change token moved) and the data
        // is stale: the refresh stores page 1 and hangs on page 2, and the process dies.
        val changed = albums("a1", "a3", "a4", "a6") // pages: [a1 a3] [a4 a6] []
        val staleAt = start + 13 * hour
        val second = Graph(startClock = staleAt, api = PagedApi(changed, token = "t2", blockFromOffset = 2))
        val interrupted = async(Dispatchers.Default) { second.synchronizer.sync(server, force = false) }
        awaitCondition("the request for page 2") { second.api.offsets.contains(2) }
        second.die()
        interrupted.await()

        val survivor = Graph(startClock = staleAt + 60_000L, api = PagedApi(changed, token = "t2"))
        try {
            // No row lost, nothing swept: the vanished albums are still there until a pass completes.
            assertEquals(
                listOf("a1", "a2", "a3", "a4", "a5"),
                survivor.entries().map { it.albumId }.sorted(),
            )
            assertEquals(5, survivor.db.countRows("library_album", server))
            assertEquals(
                "the stored page carries the new generation, the rest still the old one",
                mapOf("a1" to 2L, "a3" to 2L, "a2" to 1L, "a4" to 1L, "a5" to 1L),
                survivor.entries().associate { it.albumId to it.generation },
            )

            // Freshness is read from last_success_at: the interrupted attempt did not move it.
            val state = survivor.store.get(key)!!
            assertEquals(firstSuccessAt, state.lastSuccessAt)
            assertEquals(2L, state.generation)
            assertEquals(Freshness.STALE, SyncPolicy().freshness(state, survivor.clock))
            assertTrue(survivor.coordinator.running.value.isEmpty())

            assertEquals(SyncOutcome.Success, survivor.synchronizer.sync(server, force = false))

            assertEquals("offset 0 again", listOf(0, 2, 4), survivor.api.offsets.toList())
            assertEquals(
                "the complete pass swept the gone albums and nothing is listed twice",
                listOf(Entry("a1", 0, 3L), Entry("a3", 1, 3L), Entry("a4", 2, 3L), Entry("a6", 3, 3L)),
                survivor.entries(),
            )
            assertEquals("the orphan albums went with the sweep", 4, survivor.db.countRows("library_album", server))
            val done = survivor.store.get(key)!!
            assertEquals("generation + 1 again", 3L, done.generation)
            assertEquals(survivor.clock, done.lastSuccessAt)
            assertEquals(Freshness.FRESH, SyncPolicy().freshness(done, survivor.clock))
        } finally {
            survivor.scope.cancelAndJoinBlocking()
        }
    }
}
