package com.gesaracino.cithara.library.album

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.DEVICE_WAIT_MILLIS
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.database.countRows
import com.gesaracino.cithara.database.library.dao.LibrarySongDao
import com.gesaracino.cithara.database.library.entity.LibraryAlbumListEntryEntity
import com.gesaracino.cithara.database.library.entity.LibrarySongEntity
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

/**
 * [AlbumLibraryRepository.refreshAlbum] and [AlbumLibraryRepository.observeAlbumDetail] against a
 * real in-memory [AppDatabase], real DAOs and [RoomTransactionRunner]; only the network is faked.
 * Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class AlbumDetailRefreshTest {

    private val serverId = "srv-a"

    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var store: SyncStateStore
    private val api = FakeServerApi()
    private var clock = 1_000_000L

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

    private fun repository(
        songDao: LibrarySongDao = db.librarySongDao(),
        coordinator: SyncCoordinator = SyncCoordinator(scope),
    ): AlbumLibraryRepository {
        val tx = RoomTransactionRunner(db)
        val provider = FakeRemoteProvider(mapOf(serverId to api))
        return AlbumLibraryRepository(
            albumDao = db.libraryAlbumDao(),
            songDao = songDao,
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
                clock = { clock },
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
                clock = { clock },
            ),
            remoteFactory = provider,
            tx = tx,
            activeServerId = MutableStateFlow(serverId),
            folderIdFor = { null },
            scope = scope,
            clock = { clock },
            userItemStateDao = db.userItemStateDao(),
        )
    }

    private fun detailKey(albumId: String) = SyncKey(serverId, SyncResource.ALBUM_DETAIL, albumId)

    private fun count(table: String) = db.countRows(table, serverId)

    /** Songs table with a failure injected after the album upsert, inside the same transaction. */
    private fun failingSongDao(): LibrarySongDao {
        val real = db.librarySongDao()
        return object : LibrarySongDao by real {
            override suspend fun replaceAlbumTracks(serverId: String, albumId: String, songs: List<LibrarySongEntity>) {
                throw IOException("injected failure after the album upsert")
            }
        }
    }

    @Test
    fun successWritesTheAlbumItsTracksAndTheSuccessStateTogether() = runBlocking {
        api.albumHandler = { albumDetailCall("al1", listOf("t1", "t2", "t3")) }

        val outcome = repository().refreshAlbum("al1", force = false)

        assertEquals(SyncOutcome.Success, outcome)
        assertEquals(1, count("library_album"))
        assertEquals(3, count("library_song"))
        val album = db.libraryAlbumDao().getAlbum(serverId, "al1")!!
        assertEquals("X album al1", album.name)
        val state = store.get(detailKey("al1"))!!
        assertEquals(clock, state.lastSuccessAt)
        assertEquals(clock, state.lastFullPassAt)
        assertNull(state.lastError)
        assertEquals(listOf("t1", "t2", "t3"), db.librarySongDao().observeAlbumTracks(serverId, "al1").first().map { it.song.id })
    }

    @Test
    fun theServersRatingsOfTheAlbumAndItsTracksLandInTheRatingTable() = runBlocking {
        api.albumHandler = { albumDetailCall("al1", listOf("t1", "t2"), albumRating = 4, trackRatings = mapOf("t1" to 5)) }

        assertEquals(SyncOutcome.Success, repository().refreshAlbum("al1", force = false))

        val dao = db.userItemStateDao()
        assertEquals(4, dao.get(serverId, "ALBUM", "al1")!!.rating)
        assertEquals(5, dao.get(serverId, "SONG", "t1")!!.rating)
        assertNull(dao.get(serverId, "SONG", "t2")) // no rating: no row
        val shown = db.librarySongDao().observeAlbumTracks(serverId, "al1").first().associate { it.song.id to it.rating }
        assertEquals(mapOf("t1" to 5, "t2" to null), shown)
    }

    @Test
    fun aRatingAcknowledgedAfterTheRefreshStartedSurvivesTheAnswer() = runBlocking {
        // The rating is acknowledged while the request is in flight; the answer it began before reports the old value.
        api.albumHandler = {
            runBlocking { db.userItemStateDao().confirm(serverId, "SONG", "t1", 5, now = clock + 1) }
            albumDetailCall("al1", listOf("t1"), trackRatings = mapOf("t1" to 1))
        }

        assertEquals(SyncOutcome.Success, repository().refreshAlbum("al1", force = false))

        assertEquals(5, db.userItemStateDao().get(serverId, "SONG", "t1")!!.rating)
    }

    @Test
    fun aFailureInsideTheTransactionLeavesNothingHalfWritten() = runBlocking {
        api.albumHandler = { albumDetailCall("al1", listOf("t1", "t2")) }

        val outcome = repository(failingSongDao()).refreshAlbum("al1", force = false)

        assertTrue("expected a failure but got $outcome", outcome is SyncOutcome.Failed)
        assertEquals("the album upsert was rolled back", 0, count("library_album"))
        assertEquals(0, count("library_song"))
        assertNull("no success state", store.get(detailKey("al1"))?.lastSuccessAt)
    }

    @Test
    fun aFailureInsideTheTransactionKeepsWhatWasThereBefore() = runBlocking {
        api.albumHandler = { albumDetailCall("al1", listOf("t1", "t2")) }
        assertEquals(SyncOutcome.Success, repository().refreshAlbum("al1", force = false))
        val before = store.get(detailKey("al1"))!!

        clock += 1_000
        api.albumHandler = { albumDetailCall("al1", listOf("t9"), label = "Y") }
        val outcome = repository(failingSongDao()).refreshAlbum("al1", force = true)

        assertTrue(outcome is SyncOutcome.Failed)
        assertEquals("X album al1", db.libraryAlbumDao().getAlbum(serverId, "al1")!!.name)
        assertEquals(listOf("t1", "t2"), db.librarySongDao().observeAlbumTracks(serverId, "al1").first().map { it.song.id })
        assertEquals(before.lastSuccessAt, store.get(detailKey("al1"))!!.lastSuccessAt)
    }

    @Test
    fun code70CascadesAndLeavesOtherAlbumsAlone() = runBlocking {
        api.albumHandler = { id -> albumDetailCall(id, listOf("$id-t1", "$id-t2")) }
        val repo = repository()
        assertEquals(SyncOutcome.Success, repo.refreshAlbum("al1", force = false))
        assertEquals(SyncOutcome.Success, repo.refreshAlbum("al2", force = false))
        // al1 is also a row of the catalogue.
        db.libraryAlbumDao().upsertEntries(
            listOf(LibraryAlbumListEntryEntity(serverId, "catalogue|all", "al1", 0, 1L)),
        )

        clock += 1_000
        api.albumHandler = { subsonicErrorCall(70) }
        val outcome = repo.refreshAlbum("al1", force = true)

        assertTrue(outcome is SyncOutcome.Failed)
        assertNull(db.libraryAlbumDao().getAlbum(serverId, "al1"))
        assertEquals(0, db.librarySongDao().observeAlbumTracks(serverId, "al1").first().size)
        assertNull(store.get(detailKey("al1")))
        assertEquals(0, db.libraryAlbumDao().countEntries(serverId, "catalogue|all"))
        assertNotNull(db.libraryAlbumDao().getAlbum(serverId, "al2"))
        assertEquals(2, db.librarySongDao().observeAlbumTracks(serverId, "al2").first().size)
        assertNotNull(store.get(detailKey("al2"))!!.lastSuccessAt)
        // The page learns about it.
        assertEquals(
            TracksState.REMOVED,
            withTimeout(DEVICE_WAIT_MILLIS) { repo.observeAlbumDetail("al1").first { it.tracksState == TracksState.REMOVED } }.tracksState,
        )
    }

    @Test
    fun aFailureKeepsTheExistingRowsAndRecordsTheError() = runBlocking {
        api.albumHandler = { albumDetailCall("al1", listOf("t1", "t2")) }
        val repo = repository()
        assertEquals(SyncOutcome.Success, repo.refreshAlbum("al1", force = false))
        val successAt = store.get(detailKey("al1"))!!.lastSuccessAt

        clock += 1_000
        api.albumHandler = { timeoutCall() }
        val outcome = repo.refreshAlbum("al1", force = true)

        assertTrue(outcome is SyncOutcome.Failed)
        assertEquals(1, count("library_album"))
        assertEquals(2, count("library_song"))
        val state = store.get(detailKey("al1"))!!
        assertEquals("NETWORK", state.lastError)
        assertEquals(successAt, state.lastSuccessAt)

        clock += 1_000
        api.albumHandler = { httpErrorCall(500) }
        assertTrue(repo.refreshAlbum("al1", force = true) is SyncOutcome.Failed)
        assertEquals("HTTP_500", store.get(detailKey("al1"))!!.lastError)
        assertEquals(2, count("library_song"))
        // The page still has its tracks.
        val detail = withTimeout(DEVICE_WAIT_MILLIS) { repo.observeAlbumDetail("al1").first { it.tracksState != TracksState.LOADING } }
        assertEquals(TracksState.AVAILABLE, detail.tracksState)
        assertEquals(2, detail.tracks.size)
    }

    @Test
    fun observingTheAlbumRefreshesItAndEmitsTheNewRows() = runBlocking {
        // AC-11: the page is fed by Room, so the refresh shows up without the caller doing anything.
        api.albumHandler = { albumDetailCall("al1", listOf("t1", "t2")) }
        val coordinator = SyncCoordinator(scope)
        val repo = repository(coordinator = coordinator)

        val detail = withTimeout(DEVICE_WAIT_MILLIS) {
            // Room re-queries the album, tracks and state independently, so a combination can be
            // transiently incomplete: wait for the complete one.
            repo.observeAlbumDetail("al1").first { it.tracksState == TracksState.AVAILABLE && it.album != null && it.tracks.size == 2 }
        }

        assertEquals("X album al1", detail.album!!.name)
        assertEquals(listOf("t1", "t2"), detail.tracks.map { it.id })
        assertEquals("observation triggered exactly one fetch", listOf("al1"), api.albumIds)

        // A later forced refresh with changed data is emitted to an already open observer.
        val observer = CoroutineScope(Dispatchers.Default)
        try {
            val seen = MutableStateFlow<AlbumDetail?>(null)
            observer.launchCollect(repo, "al1", seen)
            // The observer's own revalidation must not swallow the forced refresh (see forcedRefreshWhenIdle).
            withTimeout(DEVICE_WAIT_MILLIS) { seen.first { it != null } }
            clock += 1_000
            api.albumHandler = { albumDetailCall("al1", listOf("t1", "t2", "t3"), label = "Y") }
            val outcome = forcedRefreshWhenIdle(coordinator, detailKey("al1")) { repo.refreshAlbum("al1", force = true) }
            assertEquals("the forced refresh fetched", SyncOutcome.Success, outcome)
            val updated = withTimeout(DEVICE_WAIT_MILLIS) { seen.first { it?.tracks?.size == 3 && it.album?.name == "Y album al1" } }!!
            assertEquals("Y album al1", updated.album!!.name)
        } finally {
            observer.cancelAndJoinBlocking()
        }
    }

    private fun CoroutineScope.launchCollect(
        repo: AlbumLibraryRepository,
        albumId: String,
        into: MutableStateFlow<AlbumDetail?>,
    ) {
        launch { repo.observeAlbumDetail(albumId).collect { into.value = it } }
    }
}
