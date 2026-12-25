package com.gesaracino.cithara.library.starred

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.interfaces.StarCallback
import com.gesaracino.cithara.library.album.AlbumCatalogueSynchronizer
import com.gesaracino.cithara.library.album.AlbumListSynchronizer
import com.gesaracino.cithara.library.album.FakeRemoteProvider
import com.gesaracino.cithara.library.album.FakeServerApi
import com.gesaracino.cithara.library.album.artistIndexCall
import com.gesaracino.cithara.library.album.starredCall
import com.gesaracino.cithara.library.outbox.OutboxTestSupport as P4
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.library.album.fakeAlbum
import com.gesaracino.cithara.library.album.toEntity
import com.gesaracino.cithara.library.artist.ArtistIndexSynchronizer
import com.gesaracino.cithara.library.artist.toEntity
import com.gesaracino.cithara.library.favorites.FavoriteIntentWriter
import com.gesaracino.cithara.library.favorites.FavoriteOutboxProcessor
import com.gesaracino.cithara.library.favorites.FavoriteSender
import com.gesaracino.cithara.library.remote.LibraryApi
import com.gesaracino.cithara.library.sync.RoomTransactionRunner
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/**
 * REM-005 / OBR-003 (R-1): the album-list, album-catalogue and artist-index syncs keep the STORED `starred`
 * (likes belong to the starred pass and the page refreshes). REAL synchronizers, real Room, real
 * FavoriteIntentWriter and FavoriteOutboxProcessor, real StarredSynchronizer; only the server answers are fakes.
 * A row that is not stored yet takes the server's value, unless a like is queued for it (then the queued intent).
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class StarPreservationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val serverId = "A"
    private val starTime = 1_700_000_000_000L
    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var changes: ServerChangeCounter
    private lateinit var store: SyncStateStore
    private val api = FakeServerApi()
    private var clock = 1_000_000L

    @Before fun setUp() {
        db = TestDatabases.inMemory(context)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        changes = ServerChangeCounter(scope)
        store = SyncStateStore(db.librarySyncStateDao()) { clock }
        db.serverDao().insertNew(P4.server(serverId))
    }
    @After fun tearDown() { scope.cancelAndJoinBlocking(); db.close() }

    private fun starredAlbum(id: String) = fakeAlbum(id).also { it.starred = Date(starTime) }
    private fun plainArtist(id: String) = ArtistID3(id = id, name = "Artist $id", albumCount = 1, starred = null)
    private fun starredArtist(id: String) = ArtistID3(id = id, name = "Artist $id", albumCount = 1, starred = Date(starTime))

    private fun coordinator() = SyncCoordinator(scope)
    private fun listSync(provider: FakeRemoteProvider) = AlbumListSynchronizer(db.libraryAlbumDao(), db.serverDao(), store, SyncPolicy(),
        coordinator(), provider, RoomTransactionRunner(db), folderIdFor = { null }, currentYear = { 2026 }, clock = { clock },
        userItemStateDao = db.userItemStateDao())
    private fun catalogueSync(provider: FakeRemoteProvider) = AlbumCatalogueSynchronizer(db.libraryAlbumDao(), db.serverDao(), store, SyncPolicy(),
        coordinator(), provider, RoomTransactionRunner(db), folderIdFor = { null }, clock = { clock })
    private fun indexSync(provider: FakeRemoteProvider) = ArtistIndexSynchronizer(db.libraryArtistDao(), db.serverDao(), store, SyncPolicy(),
        coordinator(), provider, RoomTransactionRunner(db), ServerChangeCounter(), folderIdFor = { null }, clock = { clock })

    /** Holds the read of a list until released (a read that started before an acknowledgement). */
    private class Gated(val inner: LibraryApi) : LibraryApi by inner {
        val reached = CountDownLatch(1)
        val release = CountDownLatch(1)
        override fun albumList2(type: String, size: Int, offset: Int, musicFolderId: String?): Call<ApiResponse> {
            val call = inner.albumList2(type, size, offset, musicFolderId) // the answer as the server had it when the read started
            reached.countDown(); release.await(30, TimeUnit.SECONDS); return call
        }
        override fun artists(musicFolderId: String?): Call<ApiResponse> {
            val call = inner.artists(musicFolderId)
            reached.countDown(); release.await(30, TimeUnit.SECONDS); return call
        }
    }

    private fun writer() = FavoriteIntentWriter(db, changes, {}, scope, P4.io, now = { 5_000L }, activeServer = { serverId })

    private suspend fun unstarThroughProductionPath(album: String?, artist: String?) {
        val saved = CompletableDeferred<Boolean>()
        writer().enqueue(serverId, changes.current(serverId), null, album, artist, false, null, Consumer { saved.complete(it.saved) })
        assertTrue(withTimeout(20_000) { saved.await() })
    }

    private suspend fun albumStarred() = db.libraryAlbumDao().getAlbum(serverId, "al1")!!.starred
    private suspend fun artistStarred() = db.libraryArtistDao().observeStarred(serverId).first().firstOrNull { it.id == "ar1" }?.starred

    private suspend fun seedAlbum() { db.libraryAlbumDao().upsertAlbums(listOf(starredAlbum("al1").toEntity(serverId, 1))) }
    private suspend fun seedArtist() { db.libraryArtistDao().upsertArtists(listOf(starredArtist("ar1").toEntity(serverId, 1))) }

    /** R-1: pending unstar of an album, then the Home list sync answers it as still starred. */
    @Test fun albumListSyncKeepsAPendingUnstar() = runBlocking {
        seedAlbum(); unstarThroughProductionPath("al1", null)
        assertNull("sanity: unstarred locally with a pending row", albumStarred())
        assertEquals(1, db.favoriteDao().getForServer(serverId).size)
        api.albumsByType = mapOf("newest" to listOf(starredAlbum("al1")))
        listSync(FakeRemoteProvider(mapOf(serverId to api))).sync(serverId, "newest", null, true)
        assertNull("the album must stay unstarred while the unstar is pending", albumStarred())
    }

    /** R-1: same for the album catalogue sync. */
    @Test fun albumCatalogueSyncKeepsAPendingUnstar() = runBlocking {
        seedAlbum(); unstarThroughProductionPath("al1", null)
        api.albums = listOf(starredAlbum("al1"))
        catalogueSync(FakeRemoteProvider(mapOf(serverId to api))).sync(serverId, true)
        assertNull("the album must stay unstarred while the unstar is pending", albumStarred())
    }

    /** R-1: same for the artist index sync. */
    @Test fun artistIndexSyncKeepsAPendingUnstar() = runBlocking {
        seedArtist(); unstarThroughProductionPath(null, "ar1")
        assertNull("sanity: unstarred locally", artistStarred())
        api.artistsHandler = { artistIndexCall(listOf(listOf(starredArtist("ar1")))) }
        indexSync(FakeRemoteProvider(mapOf(serverId to api))).sync(serverId, true)
        assertNull("the artist must stay unstarred while the unstar is pending", artistStarred())
    }

    private fun processor() = FavoriteOutboxProcessor(db.favoriteDao(), object : FavoriteSender {
        override fun star(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback) = error("legacy sender used")
        override fun unstar(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback) = error("legacy sender used")
    }, SyncCoordinator(scope), {}, activeServerId = MutableStateFlow(serverId), scope = scope, dispatchers = P4.io,
        serverSend = { _, _, _ -> ApiOutcome.Ok }, changes = changes)

    /**
     * R-1 variant: the read started BEFORE the acknowledgement of the unstar (so the server still showed the album as
     * starred), and is committed AFTER it (the pending row is gone). The server did unstar it.
     */
    @Test fun albumListReadStartedBeforeTheAcknowledgementDoesNotRestar() = runBlocking {
        seedAlbum(); unstarThroughProductionPath("al1", null)
        api.albumsByType = mapOf("newest" to listOf(starredAlbum("al1"))) // the answer as it was when the read started
        val gated = Gated(api)
        val sync = scope.async { listSync(FakeRemoteProvider(mapOf(serverId to gated))).sync(serverId, "newest", null, true) }
        assertTrue(withContext(Dispatchers.IO) { gated.reached.await(20, TimeUnit.SECONDS) })
        processor().flush() // the unstar is delivered and acknowledged; the row is deleted
        assertEquals("sanity: the acknowledgement removed the row", 0, db.favoriteDao().getForServer(serverId).size)
        gated.release.countDown()
        withTimeout(30_000) { sync.await() }
        assertNull("a read that started before the acknowledgement must not bring the star back", albumStarred())
    }

    /** R-1 variant for the artist index. */
    @Test fun artistIndexReadStartedBeforeTheAcknowledgementDoesNotRestar() = runBlocking {
        seedArtist(); unstarThroughProductionPath(null, "ar1")
        api.artistsHandler = { artistIndexCall(listOf(listOf(starredArtist("ar1")))) }
        val gated = Gated(api)
        val sync = scope.async { indexSync(FakeRemoteProvider(mapOf(serverId to gated))).sync(serverId, true) }
        assertTrue(withContext(Dispatchers.IO) { gated.reached.await(20, TimeUnit.SECONDS) })
        processor().flush()
        assertEquals(0, db.favoriteDao().getForServer(serverId).size)
        gated.release.countDown()
        withTimeout(30_000) { sync.await() }
        assertNull("a read that started before the acknowledgement must not bring the star back", artistStarred())
    }

    private fun starredSync(provider: FakeRemoteProvider) = StarredSynchronizer(db.libraryAlbumDao(), db.libraryArtistDao(), db.librarySongDao(),
        db.favoriteDao(), db.serverDao(), store, SyncPolicy(), coordinator(), provider, RoomTransactionRunner(db), P4.io, { clock })

    private suspend fun likeThroughProductionPath(album: String?, artist: String?) {
        val saved = CompletableDeferred<Boolean>()
        writer().enqueue(serverId, changes.current(serverId), null, album, artist, true, null, Consumer { saved.complete(it.saved) })
        assertTrue(withTimeout(20_000) { saved.await() })
    }

    private suspend fun runListPass() { api.albumsByType = mapOf("newest" to listOf(starredAlbum("al1")))
        listSync(FakeRemoteProvider(mapOf(serverId to api))).sync(serverId, "newest", null, true) }
    private suspend fun runCataloguePass() { api.albums = listOf(starredAlbum("al1"))
        catalogueSync(FakeRemoteProvider(mapOf(serverId to api))).sync(serverId, true) }
    private suspend fun runIndexPass() { api.artistsHandler = { artistIndexCall(listOf(listOf(starredArtist("ar1")))) }
        indexSync(FakeRemoteProvider(mapOf(serverId to api))).sync(serverId, true) }

    /** Initial catalogue population and the first synchronization of a new server: new rows get the server's value. */
    @Test fun newRowsTakeTheServersStarredValue() = runBlocking {
        runListPass(); assertEquals(starTime, albumStarred())
        db.libraryAlbumDao().deleteAlbumCascade(serverId, "al1"); assertNull(db.libraryAlbumDao().getAlbum(serverId, "al1"))
        runCataloguePass(); assertEquals(starTime, albumStarred())
        runIndexPass(); assertEquals(starTime, artistStarred())
    }

    /** A new row with a queued unlike takes the queued intent, not the server's older answer. */
    @Test fun aNewRowWithAQueuedUnlikeIsNotStarred() = runBlocking {
        db.favoriteDao().insert(Favorite(5_000L, null, "al1", null, false, serverId))
        db.favoriteDao().insert(Favorite(5_001L, null, null, "ar1", false, serverId))
        runListPass(); assertNull(albumStarred())
        runIndexPass(); assertNull(artistStarred())
    }

    /** A new row with a queued like is starred at the like's time, even when the server does not have it starred yet. */
    @Test fun aNewRowWithAQueuedLikeIsStarredAtItsTime() = runBlocking {
        db.favoriteDao().insert(Favorite(5_000L, null, "al1", null, true, serverId))
        db.favoriteDao().insert(Favorite(5_001L, null, null, "ar1", true, serverId))
        api.albumsByType = mapOf("newest" to listOf(fakeAlbum("al1")))
        listSync(FakeRemoteProvider(mapOf(serverId to api))).sync(serverId, "newest", null, true)
        assertEquals(5_000L, albumStarred())
        api.artistsHandler = { artistIndexCall(listOf(listOf(plainArtist("ar1")))) }
        indexSync(FakeRemoteProvider(mapOf(serverId to api))).sync(serverId, true)
        assertEquals(5_001L, artistStarred())
    }

    /** Pending likes are never reverted by the three passes (the server still answers "not starred"). */
    @Test fun aPendingLikeIsNeverRevertedByTheThreePasses() = runBlocking {
        db.libraryAlbumDao().upsertAlbums(listOf(fakeAlbum("al1").toEntity(serverId, 1)))
        db.libraryArtistDao().upsertArtists(listOf(plainArtist("ar1").toEntity(serverId, 1)))
        likeThroughProductionPath("al1", null); likeThroughProductionPath(null, "ar1")
        val liked = albumStarred(); assertNotNull(liked); assertNotNull(artistStarred())
        api.albumsByType = mapOf("newest" to listOf(fakeAlbum("al1"))); api.albums = listOf(fakeAlbum("al1"))
        listSync(FakeRemoteProvider(mapOf(serverId to api))).sync(serverId, "newest", null, true)
        catalogueSync(FakeRemoteProvider(mapOf(serverId to api))).sync(serverId, true)
        api.artistsHandler = { artistIndexCall(listOf(listOf(plainArtist("ar1")))) }
        indexSync(FakeRemoteProvider(mapOf(serverId to api))).sync(serverId, true)
        assertEquals(liked, albumStarred()); assertNotNull(artistStarred())
    }

    /** Reconnection after offline changes: the like is delivered, and the passes keep it before and after. */
    @Test fun reconnectionAfterOfflineChangesKeepsTheLike() = runBlocking {
        db.libraryAlbumDao().upsertAlbums(listOf(fakeAlbum("al1").toEntity(serverId, 1)))
        likeThroughProductionPath("al1", null)
        val liked = albumStarred(); assertNotNull(liked)
        api.albumsByType = mapOf("newest" to listOf(fakeAlbum("al1")))
        listSync(FakeRemoteProvider(mapOf(serverId to api))).sync(serverId, "newest", null, true)
        assertEquals(liked, albumStarred())
        processor().flush(); assertEquals(0, db.favoriteDao().getForServer(serverId).size)
        listSync(FakeRemoteProvider(mapOf(serverId to api))).sync(serverId, "newest", null, true) // a stale answer after the acknowledgement
        assertEquals("a late answer after the acknowledgement never reverts the like", liked, albumStarred())
    }

    /** The documented trade-off: another client's change shows with the starred pass, not with an album-list or index pass. */
    @Test fun aChangeMadeByAnotherClientShowsWithTheStarredPassOnly() = runBlocking {
        db.libraryAlbumDao().upsertAlbums(listOf(fakeAlbum("al1").toEntity(serverId, 1)))          // stored: not starred
        seedArtist()                                                                              // stored: starred
        runListPass()
        api.artistsHandler = { artistIndexCall(listOf(listOf(plainArtist("ar1")))) }
        indexSync(FakeRemoteProvider(mapOf(serverId to api))).sync(serverId, true)
        assertNull("another client starred it: not with the list pass", albumStarred())
        assertEquals("another client unstarred it: not with the index pass", starTime, artistStarred())
        api.starredHandler = { starredCall(albums = listOf(starredAlbum("al1")), artists = emptyList()) }
        assertEquals(com.gesaracino.cithara.library.sync.SyncOutcome.Success, starredSync(FakeRemoteProvider(mapOf(serverId to api))).sync(serverId, true))
        assertEquals("the starred pass shows it", starTime, albumStarred())
        assertNull("the starred pass shows the unstar", artistStarred())
    }
}
