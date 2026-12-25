package com.gesaracino.cithara.library.artist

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
import com.gesaracino.cithara.database.library.dao.LibraryArtistDao
import com.gesaracino.cithara.database.library.entity.LibraryAlbumListEntryEntity
import com.gesaracino.cithara.library.album.AlbumCatalogueSynchronizer
import com.gesaracino.cithara.library.album.FakeRemoteProvider
import com.gesaracino.cithara.library.album.FakeServerApi
import com.gesaracino.cithara.library.album.artistDetailCall
import com.gesaracino.cithara.library.album.artistIndexCall
import com.gesaracino.cithara.library.album.forcedRefreshWhenIdle
import com.gesaracino.cithara.library.album.fakeAlbum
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
 * [ArtistLibraryRepository.refreshArtist] and [ArtistLibraryRepository.observeArtistDetail]
 * against a real in-memory [AppDatabase], real DAOs and [RoomTransactionRunner]; only the network
 * is faked. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class ArtistDetailRefreshTest {

    private val serverId = "srv-a"
    private val indexListKey = ArtistIndexSynchronizer.listKey("all")
    private val catalogueListKey = AlbumCatalogueSynchronizer.listKey("all")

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

    private val coordinator by lazy { SyncCoordinator(scope) }
    private val provider by lazy { FakeRemoteProvider(mapOf(serverId to api)) }
    private val tx by lazy { RoomTransactionRunner(db) }

    private fun indexSynchronizer() = ArtistIndexSynchronizer(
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

    private fun catalogueSynchronizer() = AlbumCatalogueSynchronizer(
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

    private fun repository(artistDao: LibraryArtistDao = db.libraryArtistDao()) = ArtistLibraryRepository(
        artistDao = artistDao,
        albumDao = db.libraryAlbumDao(),
        songDao = db.librarySongDao(),
        serverDao = db.serverDao(),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = coordinator,
        indexSynchronizer = indexSynchronizer(),
        remoteFactory = provider,
        tx = tx,
        activeServerId = MutableStateFlow(serverId),
        folderIdFor = { null },
        scope = scope,
        clock = { clock },
        userItemStateDao = db.userItemStateDao(),
    )

    private fun detailKey(artistId: String) = SyncKey(serverId, SyncResource.ARTIST_DETAIL, artistId)

    private fun count(table: String) = db.countRows(table, serverId)

    private suspend fun albumEntries(artistId: String) =
        db.libraryAlbumDao().countEntries(serverId, ArtistLibraryRepository.albumsListKey(artistId))

    /** Artists table with a failure injected after the artist and album upserts, inside the same transaction. */
    private fun failingArtistDao(): LibraryArtistDao {
        val real = db.libraryArtistDao()
        return object : LibraryArtistDao by real {
            override suspend fun replaceArtistAlbums(
                serverId: String,
                listKey: String,
                entries: List<LibraryAlbumListEntryEntity>,
            ) {
                throw IOException("injected failure after the artist and album upserts")
            }
        }
    }

    @Test
    fun successWritesTheArtistItsAlbumsTheEntriesAndTheSuccessStateTogether() = runBlocking {
        api.artistHandler = { id -> artistDetailCall(id, listOf(fakeAlbum("al1"), fakeAlbum("al2"), fakeAlbum("al3"))) }

        val outcome = repository().refreshArtist("ar1", force = false)

        assertEquals(SyncOutcome.Success, outcome)
        assertEquals(1, count("library_artist"))
        assertEquals(3, count("library_album"))
        assertEquals(3, albumEntries("ar1"))
        val artist = db.libraryArtistDao().getArtist(serverId, "ar1")!!
        assertEquals("X artist ar1", artist.name)
        assertEquals(3, artist.albumCount)
        val state = store.get(detailKey("ar1"))!!
        assertEquals(clock, state.lastSuccessAt)
        assertEquals(clock, state.lastFullPassAt)
        assertNull(state.lastError)
        // Server order is kept.
        val ordered = db.libraryAlbumDao().observeList(serverId, "artist|ar1").first()
        assertEquals(listOf("al1", "al2", "al3"), ordered.map { it.id })
        assertEquals("the artist is not a row of the artist index", 0, db.libraryArtistDao().countEntries(serverId, indexListKey))
    }

    @Test
    fun theServersAlbumRatingsOfTheArtistLandInTheRatingTable() = runBlocking {
        api.artistHandler = { id -> artistDetailCall(id, listOf(fakeAlbum("al1").also { it.userRating = 2 }, fakeAlbum("al2"))) }

        assertEquals(SyncOutcome.Success, repository().refreshArtist("ar1", force = false))

        assertEquals(2, db.userItemStateDao().get(serverId, "ALBUM", "al1")!!.rating)
        assertNull(db.userItemStateDao().get(serverId, "ALBUM", "al2"))
    }

    @Test
    fun aFailureInsideTheTransactionLeavesNothingHalfWritten() = runBlocking {
        api.artistHandler = { id -> artistDetailCall(id, listOf(fakeAlbum("al1"), fakeAlbum("al2"))) }

        val outcome = repository(failingArtistDao()).refreshArtist("ar1", force = false)

        assertTrue("expected a failure but got $outcome", outcome is SyncOutcome.Failed)
        assertEquals("the artist upsert was rolled back", 0, count("library_artist"))
        assertEquals("the album upsert was rolled back", 0, count("library_album"))
        assertEquals(0, albumEntries("ar1"))
        assertNull("no success state", store.get(detailKey("ar1"))?.lastSuccessAt)
    }

    @Test
    fun theAlbumsOfAnArtistSurviveTheAlbumCatalogueSweep() = runBlocking {
        // F-9: the catalogue sweep keeps albums that any list references, here artist|ar1.
        val server = api
        server.albums = listOf(fakeAlbum("c1"), fakeAlbum("al1"), fakeAlbum("al2"), fakeAlbum("orphan"))
        assertEquals(SyncOutcome.Success, catalogueSynchronizer().sync(serverId, force = false))
        assertEquals(4, count("library_album"))

        api.artistHandler = { id -> artistDetailCall(id, listOf(fakeAlbum("al1"), fakeAlbum("al2"))) }
        assertEquals(SyncOutcome.Success, repository().refreshArtist("ar1", force = false))

        // The server catalogue no longer lists al1, al2 and orphan.
        clock += 1_000
        server.albums = listOf(fakeAlbum("c1"))
        server.token = "token-2"
        assertEquals(SyncOutcome.Success, catalogueSynchronizer().sync(serverId, force = true))

        assertEquals(1, db.libraryAlbumDao().countEntries(serverId, catalogueListKey))
        val remaining = db.libraryAlbumDao().observeList(serverId, "artist|ar1").first().map { it.id }
        assertEquals("the artist's albums survived the sweep", listOf("al1", "al2"), remaining)
        assertNotNull(db.libraryAlbumDao().getAlbum(serverId, "c1"))
        assertNotNull(db.libraryAlbumDao().getAlbum(serverId, "al1"))
        assertNotNull(db.libraryAlbumDao().getAlbum(serverId, "al2"))
        assertNull("an album no list references is swept", db.libraryAlbumDao().getAlbum(serverId, "orphan"))
        assertEquals(3, count("library_album"))
    }

    @Test
    fun code70CascadesTheArtistAndKeepsItsAlbums() = runBlocking {
        api.artistsHandler = { artistIndexCall(listOf(listOf(fakeArtist("ar1"), fakeArtist("ar2")))) }
        api.artistHandler = { id -> artistDetailCall(id, listOf(fakeAlbum("$id-al1"), fakeAlbum("$id-al2"))) }
        val repo = repository()
        assertEquals(SyncOutcome.Success, indexSynchronizer().sync(serverId, force = false))
        assertEquals(SyncOutcome.Success, repo.refreshArtist("ar1", force = false))
        assertEquals(SyncOutcome.Success, repo.refreshArtist("ar2", force = false))
        assertEquals(2, db.libraryArtistDao().countEntries(serverId, indexListKey))
        // The saved top songs and info of the artist page (AOS-2): both artists have some.
        val extras = db.libraryArtistExtrasDao()
        extras.saveInfo(serverId, "ar1", "{}", 1L)
        extras.saveTopSongs(serverId, "ar1", "[]", 1L)
        extras.saveTopSongs(serverId, "ar2", "[]", 1L)

        clock += 1_000
        api.artistHandler = { subsonicErrorCall(70) }
        val outcome = repo.refreshArtist("ar1", force = true)

        assertTrue(outcome is SyncOutcome.Failed)
        assertNull("the saved extras of the artist go with it", extras.get(serverId, "ar1"))
        assertNotNull("the other artist's extras stay", extras.get(serverId, "ar2"))
        assertNull(db.libraryArtistDao().getArtist(serverId, "ar1"))
        assertEquals("index entry gone", 1, db.libraryArtistDao().countEntries(serverId, indexListKey))
        assertEquals("artist|ar1 entries gone", 0, albumEntries("ar1"))
        assertNull("detail state gone", store.get(detailKey("ar1")))
        // The albums are not deleted: other lists may reference them.
        assertNotNull(db.libraryAlbumDao().getAlbum(serverId, "ar1-al1"))
        assertNotNull(db.libraryAlbumDao().getAlbum(serverId, "ar1-al2"))
        assertEquals(4, count("library_album"))
        // The other artist is untouched.
        assertNotNull(db.libraryArtistDao().getArtist(serverId, "ar2"))
        assertEquals(2, albumEntries("ar2"))
        assertNotNull(store.get(detailKey("ar2"))!!.lastSuccessAt)
        // The page learns about it.
        assertEquals(
            AlbumsState.REMOVED,
            withTimeout(DEVICE_WAIT_MILLIS) { repo.observeArtistDetail("ar1").first { it.albumsState == AlbumsState.REMOVED } }.albumsState,
        )
    }

    @Test
    fun aFailureKeepsTheExistingRowsAndRecordsTheError() = runBlocking {
        api.artistHandler = { id -> artistDetailCall(id, listOf(fakeAlbum("al1"), fakeAlbum("al2"))) }
        val repo = repository()
        assertEquals(SyncOutcome.Success, repo.refreshArtist("ar1", force = false))
        val successAt = store.get(detailKey("ar1"))!!.lastSuccessAt

        clock += 1_000
        api.artistHandler = { timeoutCall() }
        val outcome = repo.refreshArtist("ar1", force = true)

        assertTrue(outcome is SyncOutcome.Failed)
        assertEquals(1, count("library_artist"))
        assertEquals(2, count("library_album"))
        assertEquals(2, albumEntries("ar1"))
        val state = store.get(detailKey("ar1"))!!
        assertEquals("NETWORK", state.lastError)
        assertEquals(successAt, state.lastSuccessAt)

        clock += 1_000
        api.artistHandler = { httpErrorCall(500) }
        assertTrue(repo.refreshArtist("ar1", force = true) is SyncOutcome.Failed)
        assertEquals("HTTP_500", store.get(detailKey("ar1"))!!.lastError)
        assertEquals(2, albumEntries("ar1"))
        // The page still has its albums.
        val detail = withTimeout(DEVICE_WAIT_MILLIS) { repo.observeArtistDetail("ar1").first { it.albumsState != AlbumsState.LOADING } }
        assertEquals(AlbumsState.AVAILABLE, detail.albumsState)
        assertEquals(2, detail.albums.size)
    }

    @Test
    fun observingTheArtistRefreshesItAndEmitsTheNewRows() = runBlocking {
        // AC-11: the page is fed by Room, so the refresh shows up without the caller doing anything.
        api.artistHandler = { id ->
            artistDetailCall(id, listOf(fakeAlbum("al1").also { it.releaseTypes = listOf("Album") }, fakeAlbum("al2")))
        }
        val repo = repository()

        val detail = withTimeout(DEVICE_WAIT_MILLIS) {
            // Room re-queries the artist, albums and state independently, so a combination can be
            // transiently incomplete: wait for the complete one.
            repo.observeArtistDetail("ar1").first { it.albumsState == AlbumsState.AVAILABLE && it.artist != null && it.albums.size == 2 }
        }

        assertEquals("X artist ar1", detail.artist!!.name)
        assertEquals(listOf("al1", "al2"), detail.albums.map { it.id })
        assertEquals("extras survive the round trip (D-7)", listOf("Album"), detail.albums.first().releaseTypes)
        assertEquals("observation triggered exactly one fetch", listOf("ar1"), api.artistIds)

        // A later forced refresh with changed data is emitted to an already open observer.
        val observer = CoroutineScope(Dispatchers.Default)
        try {
            val seen = MutableStateFlow<ArtistDetail?>(null)
            observer.launch { repo.observeArtistDetail("ar1").collect { seen.value = it } }
            // The observer's own revalidation must not swallow the forced refresh (see forcedRefreshWhenIdle).
            withTimeout(DEVICE_WAIT_MILLIS) { seen.first { it != null } }
            clock += 1_000
            api.artistHandler = { id -> artistDetailCall(id, listOf(fakeAlbum("al1"), fakeAlbum("al2"), fakeAlbum("al3")), label = "Y") }
            val outcome = forcedRefreshWhenIdle(coordinator, detailKey("ar1")) { repo.refreshArtist("ar1", force = true) }
            assertEquals("the forced refresh fetched", SyncOutcome.Success, outcome)
            val updated = withTimeout(DEVICE_WAIT_MILLIS) { seen.first { it?.albums?.size == 3 && it.artist?.name == "Y artist ar1" } }!!
            assertEquals(listOf("al1", "al2", "al3"), updated.albums.map { it.id })
        } finally {
            observer.cancelAndJoinBlocking()
        }
    }
}
