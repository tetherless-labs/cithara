package com.gesaracino.cithara.library.sync

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.DEVICE_WAIT_SECONDS
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.countRows
import com.gesaracino.cithara.library.album.AlbumCatalogueSynchronizer
import com.gesaracino.cithara.library.album.AlbumLibraryRepository
import com.gesaracino.cithara.library.album.AlbumListSynchronizer
import com.gesaracino.cithara.library.album.FakeRemoteProvider
import com.gesaracino.cithara.library.album.FakeServerApi
import com.gesaracino.cithara.library.album.Gate
import com.gesaracino.cithara.library.album.GatedAlbumListApi
import com.gesaracino.cithara.library.album.artistIndexCall
import com.gesaracino.cithara.library.album.awaitCondition
import com.gesaracino.cithara.library.album.fakeAlbum
import com.gesaracino.cithara.library.album.insertTestServer
import com.gesaracino.cithara.library.album.starredCall
import com.gesaracino.cithara.library.artist.ArtistIndexSynchronizer
import com.gesaracino.cithara.library.starred.StarredSynchronizer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import com.gesaracino.cithara.library.sync.ServerChangeCounter

/**
 * S12 at graph level: the foreground (`AlbumLibraryRepository.refreshCatalogue`) and the
 * background (`LibrarySyncRunner.run`) share one [SyncCoordinator], so they make **one** remote
 * pass between them; and two servers syncing into one database at the same time each keep their own
 * complete partition. One real in-memory [AppDatabase], the real synchronizers, only the network is
 * fake (its album pages are held by a [Gate]). The runner is built like `LibraryGraph.syncRunner`.
 * Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class ForegroundAndBackgroundSyncTest {

    private val serverA = "srv-a"
    private val serverB = "srv-b"
    private val pageSize = 2

    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var store: SyncStateStore
    private lateinit var coordinator: SyncCoordinator
    private val clock = 1_000_000L

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        store = SyncStateStore(db.librarySyncStateDao()) { clock }
        coordinator = SyncCoordinator(scope)
        db.insertTestServer(serverA)
        db.insertTestServer(serverB)
    }

    @After
    fun tearDown() {
        scope.cancelAndJoinBlocking()
        db.close()
    }

    /** A fake server of [albums] whose album pages wait at [gate]; scan status, starred and artists answer at once. */
    private fun gatedServer(albums: List<String>, label: String, gate: Gate): Pair<FakeServerApi, GatedAlbumListApi> {
        val api = FakeServerApi(albums.map { fakeAlbum(it, label) })
        api.starredHandler = { starredCall() }
        api.artistsHandler = { artistIndexCall(emptyList()) }
        return api to GatedAlbumListApi(api, gate)
    }

    private fun synchronizers(provider: FakeRemoteProvider): Synchronizers {
        val tx = RoomTransactionRunner(db)
        val catalogue = AlbumCatalogueSynchronizer(
            albumDao = db.libraryAlbumDao(),
            serverDao = db.serverDao(),
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = coordinator,
            remoteFactory = provider,
            tx = tx,
            folderIdFor = { null },
            clock = { clock },
            pageSize = pageSize,
        )
        val list = AlbumListSynchronizer(
            albumDao = db.libraryAlbumDao(),
            serverDao = db.serverDao(),
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = coordinator,
            remoteFactory = provider,
            tx = tx,
            folderIdFor = { null },
            clock = { clock },
        )
        val artists = ArtistIndexSynchronizer(
            artistDao = db.libraryArtistDao(),
            serverDao = db.serverDao(),
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = coordinator,
            remoteFactory = provider,
            tx = tx,
            changes = ServerChangeCounter(),
            folderIdFor = { null },
            clock = { clock },
        )
        val starred = StarredSynchronizer(
            albumDao = db.libraryAlbumDao(),
            artistDao = db.libraryArtistDao(),
            songDao = db.librarySongDao(),
            favoriteDao = db.favoriteDao(),
            serverDao = db.serverDao(),
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = coordinator,
            remoteFactory = provider,
            tx = tx,
            clock = { clock },
        )
        return Synchronizers(catalogue, list, artists, starred)
    }

    private class Synchronizers(
        val catalogue: AlbumCatalogueSynchronizer,
        val list: AlbumListSynchronizer,
        val artists: ArtistIndexSynchronizer,
        val starred: StarredSynchronizer,
    )

    private fun repository(provider: FakeRemoteProvider, s: Synchronizers, active: String) = AlbumLibraryRepository(
        albumDao = db.libraryAlbumDao(),
        songDao = db.librarySongDao(),
        serverDao = db.serverDao(),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = coordinator,
        synchronizer = s.catalogue,
        listSynchronizer = s.list,
        remoteFactory = provider,
        tx = RoomTransactionRunner(db),
        activeServerId = MutableStateFlow(active),
        folderIdFor = { null },
        currentServerId = { active },
        offlineEnabled = true,
        scope = scope,
        clock = { clock },
    )

    /**
     * Built like `LibraryGraph.syncRunner`: the real synchronizers, not forced, with the existence
     * check on the IO dispatcher. The outbox flush is not under test (it has no server to call).
     */
    private fun runner(s: Synchronizers, active: String, onCatalogueStep: () -> Unit = {}) = LibrarySyncRunner(
        activeServerId = { active },
        serverExists = { id -> withContext(Dispatchers.IO) { db.serverDao().getById(id) != null } },
        flushOutbox = { SyncOutcome.Success },
        syncStarred = { id -> s.starred.sync(id, force = false) },
        syncAlbumCatalogue = { id -> onCatalogueStep(); s.catalogue.sync(id, force = false) },
        syncArtistIndex = { id -> s.artists.sync(id, force = false) },
        syncPlaylistCatalogue = { SyncOutcome.Success },
        syncGenreIndex = { SyncOutcome.Success },
    )

    private fun catalogueKey(serverId: String) = SyncKey(serverId, SyncResource.ALBUM_CATALOGUE, "all")

    private fun albumNames(serverId: String): List<String> =
        db.query(
            "SELECT a.name FROM library_album_list_entry e JOIN library_album a " +
                "ON a.server_id = e.server_id AND a.id = e.album_id " +
                "WHERE e.server_id = ? AND e.list_key = 'catalogue|all' ORDER BY e.position",
            arrayOf<Any?>(serverId),
        ).use { c ->
            val names = mutableListOf<String>()
            while (c.moveToNext()) names += c.getString(0)
            names
        }

    @Test
    fun aForegroundRefreshAndABackgroundRunAtTheSameTimeMakeOneRemotePass() = runBlocking {
        val gate = Gate()
        val (fake, gated) = gatedServer(listOf("a1", "a2", "a3"), "A", gate) // pages: [a1 a2] [a3] []
        val provider = FakeRemoteProvider(mapOf(serverA to gated))
        val s = synchronizers(provider)
        val repo = repository(provider, s, serverA)
        val backgroundReachedTheCatalogue = CountDownLatch(1)
        val runner = runner(s, serverA) { backgroundReachedTheCatalogue.countDown() }

        // The screen asks for the catalogue and its first page request is in flight...
        val foreground = async(Dispatchers.Default) { repo.refreshCatalogue(force = false) }
        awaitCondition("the foreground pass to reach its first page") { gate.arrivals == 1 }
        assertTrue(catalogueKey(serverA) in coordinator.running.value)

        // ...when the background run for the same server starts (the catch-up job).
        val background = async(Dispatchers.Default) { runner.run(serverA) }
        assertTrue(backgroundReachedTheCatalogue.await(DEVICE_WAIT_SECONDS, TimeUnit.SECONDS))
        delay(150) // time to join the pass in flight
        assertEquals("still one request: the run joined the pass", 1, fake.offsets.size)

        gate.open()

        assertEquals(SyncOutcome.Success, foreground.await())
        assertEquals(LibrarySyncRunner.RunResult.SUCCESS, background.await())
        assertEquals("one remote pass: pages 0 and 2 and the empty one past them", listOf(0, 2, 3), fake.offsets.toList())
        assertEquals("one attempt began", 1L, store.get(catalogueKey(serverA))!!.generation)
        assertEquals(listOf("A album a1", "A album a2", "A album a3"), albumNames(serverA))
        assertEquals(3, db.countRows("library_album", serverA))
        assertEquals(3, db.countRows("library_album_list_entry", serverA))
        assertTrue(coordinator.running.value.isEmpty())
    }

    @Test
    fun twoServersSyncingAtTheSameTimeEachEndWithTheirOwnCompletePartition() = runBlocking {
        val gateA = Gate()
        val gateB = Gate()
        // The same album ids on both servers, with different content, so a cross write would show.
        val (fakeA, gatedA) = gatedServer(listOf("a1", "a2", "a3"), "A", gateA)
        val (fakeB, gatedB) = gatedServer(listOf("a1", "a2", "a3", "a4", "a5"), "B", gateB)
        val provider = FakeRemoteProvider(mapOf(serverA to gatedA, serverB to gatedB))
        val s = synchronizers(provider)

        val syncA = async(Dispatchers.Default) { s.catalogue.sync(serverA, force = false) }
        val syncB = async(Dispatchers.Default) { s.catalogue.sync(serverB, force = false) }
        awaitCondition("both passes to be in flight") { gateA.arrivals == 1 && gateB.arrivals == 1 }
        assertEquals(
            "two keys run at the same time",
            setOf(catalogueKey(serverA), catalogueKey(serverB)),
            coordinator.running.value,
        )

        gateB.open()
        gateA.open()

        assertEquals(SyncOutcome.Success, syncA.await())
        assertEquals(SyncOutcome.Success, syncB.await())
        assertEquals(listOf(0, 2, 3), fakeA.offsets.toList())
        assertEquals(listOf(0, 2, 4, 5), fakeB.offsets.toList())
        assertEquals(listOf("A album a1", "A album a2", "A album a3"), albumNames(serverA))
        assertEquals(listOf("B album a1", "B album a2", "B album a3", "B album a4", "B album a5"), albumNames(serverB))
        assertEquals(3, db.countRows("library_album", serverA))
        assertEquals(5, db.countRows("library_album", serverB))
        assertEquals(3, db.countRows("library_album_list_entry", serverA))
        assertEquals(5, db.countRows("library_album_list_entry", serverB))
        assertEquals("no row of another server", 8, db.countRows("library_album"))
        for (server in listOf(serverA, serverB)) {
            val state = store.get(catalogueKey(server))!!
            assertEquals(1L, state.generation)
            assertEquals(clock, state.lastSuccessAt)
        }
    }
}
