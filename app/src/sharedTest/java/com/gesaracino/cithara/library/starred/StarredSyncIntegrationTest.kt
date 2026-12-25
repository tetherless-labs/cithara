package com.gesaracino.cithara.library.starred

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.interfaces.StarCallback
import com.gesaracino.cithara.library.favorites.FavoriteIntentWriter
import com.gesaracino.cithara.library.favorites.FavoriteOutboxProcessor
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.favorites.FavoriteSender
import com.gesaracino.cithara.library.favorites.StarOutcomeCallback
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.DEVICE_WAIT_MILLIS
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.countRows
import com.gesaracino.cithara.database.library.dao.LibrarySongDao
import com.gesaracino.cithara.database.library.entity.LibrarySongEntity
import com.gesaracino.cithara.library.album.AlbumCatalogueSynchronizer
import com.gesaracino.cithara.library.album.AlbumLibraryRepository
import com.gesaracino.cithara.library.album.AlbumListSynchronizer
import com.gesaracino.cithara.library.album.FakeRemoteProvider
import com.gesaracino.cithara.library.album.FakeServerApi
import com.gesaracino.cithara.library.album.TracksState
import com.gesaracino.cithara.library.album.albumDetailCall
import com.gesaracino.cithara.library.album.timeoutCall
import com.gesaracino.cithara.library.album.artistIndexCall
import com.gesaracino.cithara.library.album.starredCall
import com.gesaracino.cithara.library.artist.ArtistIndexSynchronizer
import com.gesaracino.cithara.library.sync.RoomTransactionRunner
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import java.io.IOException
import java.util.Date
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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
import java.util.function.Consumer

/**
 * The starred sync and the starred lists against a real in-memory [AppDatabase], real DAOs and
 * [RoomTransactionRunner]; only the network is faked. The SQL used is plain SQLite 3.9 (Android 7):
 * `UPDATE ... SET starred = ?`, `IS NULL` / `IS NOT NULL`, `NOT EXISTS`. Fake data only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class StarredSyncIntegrationTest {

    private val serverA = "srv-a"
    private val serverB = "srv-b"

    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var store: SyncStateStore
    private val apis = HashMap<String, FakeServerApi>()
    private var clock = 10_000_000_000L

    @Before
    fun setUp() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        db = TestDatabases.inMemory(context)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        store = SyncStateStore(db.librarySyncStateDao()) { clock }
        addServer(serverA)
        addServer(serverB)
    }

    @After
    fun tearDown() {
        scope.cancelAndJoinBlocking()
        db.close()
    }

    private fun addServer(id: String) {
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
        apis[id] = FakeServerApi().also { it.starredHandler = { starredCall() } }
    }

    private val coordinator by lazy { SyncCoordinator(scope) }
    private val provider by lazy { FakeRemoteProvider(apis) }
    private val tx by lazy { RoomTransactionRunner(db) }

    private fun synchronizer(songDao: LibrarySongDao = db.librarySongDao()) = StarredSynchronizer(
        albumDao = db.libraryAlbumDao(),
        artistDao = db.libraryArtistDao(),
        songDao = songDao,
        favoriteDao = db.favoriteDao(),
        serverDao = db.serverDao(),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = coordinator,
        remoteFactory = provider,
        tx = tx,
        clock = { clock },
        userItemStateDao = db.userItemStateDao(),
    )

    private fun album(id: String, starredAt: Long? = null, label: String = "X") =
        AlbumID3(id = id, name = "$label album $id", artistId = "ar-$id", starred = starredAt?.let(::Date))

    private fun artist(id: String, starredAt: Long? = null, label: String = "X") =
        ArtistID3(id = id, name = "$label artist $id", albumCount = 1, starred = starredAt?.let(::Date))

    private fun song(id: String, albumId: String = "al1", starredAt: Long? = null, label: String = "X") =
        Child(id = id, title = "$label song $id", albumId = albumId, track = 1, starred = starredAt?.let(::Date))

    private fun serve(serverId: String, albums: List<AlbumID3> = emptyList(), artists: List<ArtistID3> = emptyList(), songs: List<Child> = emptyList()) {
        apis.getValue(serverId).starredHandler = { starredCall(albums, artists, songs) }
    }

    private fun stateKey(serverId: String) = SyncKey(serverId, SyncResource.STARRED, "all")

    /** `table|server|id|starred` of every row of the three tables, in a stable order. */
    private fun starredSnapshot(): List<String> {
        val out = mutableListOf<String>()
        for (table in listOf("library_album", "library_artist", "library_song")) {
            db.query("SELECT server_id, id, starred FROM $table ORDER BY server_id, id", null).use { c ->
                while (c.moveToNext()) {
                    out += "$table|${c.getString(0)}|${c.getString(1)}|${if (c.isNull(2)) "NULL" else c.getLong(2).toString()}"
                }
            }
        }
        return out
    }

    private fun starredIds(table: String, serverId: String): List<String> =
        db.query("SELECT id FROM $table WHERE server_id = ? AND starred IS NOT NULL ORDER BY starred DESC, id", arrayOf<Any?>(serverId)).use { c ->
            val ids = mutableListOf<String>()
            while (c.moveToNext()) ids += c.getString(0)
            ids
        }

    // ------------------------------------------------------------------------------ the sync

    @Test
    fun theServersRatingsOfStarredAlbumsAndSongsLandInTheRatingTable() = runBlocking {
        val rated = album("a1", 1_000L).also { it.userRating = 3 }
        val unrated = album("a2", 1_000L).also { it.userRating = 0 }
        serve(serverA, albums = listOf(rated, unrated), songs = listOf(song("s1", starredAt = 1_000L).also { it.userRating = 5 }, song("s2", starredAt = 1_000L)))

        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = true))

        val dao = db.userItemStateDao()
        assertEquals(3, dao.get(serverA, "ALBUM", "a1")!!.rating)
        assertNull(dao.get(serverA, "ALBUM", "a2"))
        assertEquals(5, dao.get(serverA, "SONG", "s1")!!.rating)
        assertNull(dao.get(serverA, "SONG", "s2"))
        assertNull(dao.get(serverB, "SONG", "s1"))
        // The starred song list shows the stars, a queued rating included.
        dao.setPending(serverA, "SONG", "s2", 4)
        val shown = db.librarySongDao().observeStarred(serverA).first().associate { it.song.id to it.rating }
        assertEquals(mapOf("s1" to 5, "s2" to 4), shown)
    }

    @Test
    fun theSyncClearsOldStarsSetsTheServersAndKeepsEveryRow() = runBlocking {
        // A previous pass starred old1; the server now stars new1 and keeps k1.
        serve(serverA, albums = listOf(album("old1", 1_000L), album("k1", 2_000L)), artists = listOf(artist("oldAr", 1_000L)), songs = listOf(song("oldS", starredAt = 1_000L)))
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = true))
        assertEquals(listOf("k1", "old1"), starredIds("library_album", serverA).sorted())

        serve(serverA, albums = listOf(album("k1", 5_000L), album("new1", 9_000L)), artists = listOf(artist("ar1", 4_000L)), songs = listOf(song("s1", starredAt = 3_000L)))
        clock += TimeUnit.HOURS.toMillis(2)
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = false))

        assertEquals(listOf("new1", "k1"), starredIds("library_album", serverA))
        assertEquals(listOf("ar1"), starredIds("library_artist", serverA))
        assertEquals(listOf("s1"), starredIds("library_song", serverA))
        // The rows of what is no longer starred stay (cached pages may use them).
        assertEquals(3, db.countRows("library_album", serverA))
        assertEquals(2, db.countRows("library_artist", serverA))
        assertEquals(2, db.countRows("library_song", serverA))
        assertEquals(clock, store.get(stateKey(serverA))!!.lastSuccessAt)
    }

    @Test
    fun anEmptyStarred2ClearsEveryStarOfThatServerOnly() = runBlocking {
        serve(serverA, albums = listOf(album("a1", 1_000L)), artists = listOf(artist("ar1", 1_000L)), songs = listOf(song("s1", starredAt = 1_000L)))
        serve(serverB, albums = listOf(album("a1", 7_000L)))
        synchronizer().sync(serverA, force = true)
        synchronizer().sync(serverB, force = true)

        serve(serverA) // "starred2":{}
        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = true))

        assertTrue(starredIds("library_album", serverA).isEmpty())
        assertTrue(starredIds("library_artist", serverA).isEmpty())
        assertTrue(starredIds("library_song", serverA).isEmpty())
        assertEquals(listOf("a1"), starredIds("library_album", serverB))
    }

    @Test
    fun scopedPendingRowsWinWhileUnscopedLegacyRowsRemainUnresolved() = runBlocking {
        serve(serverA, albums = listOf(album("starredOnServer", 5_000L)), songs = listOf(song("s2", starredAt = 5_000L)))
        // Rows that exist before the sync, so a pending star has something to mark.
        db.librarySongDao().upsertSongs(listOf(com.gesaracino.cithara.database.LibraryTestData.song(serverA, "legacySong", albumId = "al9")))
        db.libraryArtistDao().upsertArtists(listOf(com.gesaracino.cithara.database.LibraryTestData.artist(serverA, "ar1")))
        val favorites = db.favoriteDao()
        favorites.insert(Favorite(111L, null, "starredOnServer", null, false, serverA)) // pending unstar of a starred album
        favorites.insert(Favorite(222L, "legacySong", null, null, true, null)) // legacy row, pending star
        favorites.insert(Favorite(333L, null, null, "ar1", true, serverA)) // pending star the server does not know
        favorites.insert(Favorite(444L, "s2", null, null, true, serverB)) // another server's change: ignored

        assertEquals(SyncOutcome.Success, synchronizer().sync(serverA, force = true))

        assertTrue("pending unstar wins", starredIds("library_album", serverA).isEmpty())
        // The unscoped legacy row is retained but cannot be projected onto this account.
        assertEquals(listOf("s2"), starredIds("library_song", serverA))
        assertEquals(listOf("ar1"), starredIds("library_artist", serverA))
        // The outbox is only read.
        assertEquals(4, favorites.all.size)
    }

    /** A01: a synthetic server records both its state and what the cached list can show. */
    @Test
    fun favoriteWriteFailuresAcrossAProcessRestart() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = "favorite-write-failures.db"
        db.close()
        context.deleteDatabase(file)
        db = TestDatabases.buildProduction(context, file)
        addServer(serverA)
        db.librarySongDao().upsertSongs(listOf(com.gesaracino.cithara.database.LibraryTestData.song(serverA, "song", albumId = "album")))
        db.favoriteDao().insert(Favorite(111L, "song", null, null, true, serverA))

        var serverStarred = false
        var mode = "offline"
        var attempts = 0
        var now = 1_000L
        val sender = object : FavoriteSender {
            override fun star(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback) {
                when (mode) {
                    "offline" -> (starCallback as StarOutcomeCallback).onOutcome(ApiOutcome.CacheOnly)
                    "refused" -> { attempts++; (starCallback as StarOutcomeCallback).onOutcome(ApiOutcome.NotAuthorized) }
                    "applied-timeout" -> { attempts++; serverStarred = true /* response lost */ }
                    else -> { attempts++; serverStarred = true; starCallback.onSuccess() }
                }
            }
            override fun unstar(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback) = error("unexpected unstar")
        }
        val dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.IO
            override val default: CoroutineDispatcher = Dispatchers.IO
            override val io: CoroutineDispatcher = Dispatchers.IO
        }
        fun processor() = FavoriteOutboxProcessor(
            favoriteDao = db.favoriteDao(), sender = sender, coordinator = SyncCoordinator(scope),
            onFlushed = {}, activeServerId = MutableStateFlow(serverA), scope = scope,
            dispatchers = dispatchers, answerTimeoutMillis = 50L, nowMillis = { now },
        )
        suspend fun snapshot(): Triple<List<String>, Int, Boolean> {
            serve(serverA, songs = if (serverStarred) listOf(song("song", starredAt = 111L)) else emptyList())
            val sync = StarredSynchronizer(
                albumDao = db.libraryAlbumDao(), artistDao = db.libraryArtistDao(), songDao = db.librarySongDao(),
                favoriteDao = db.favoriteDao(), serverDao = db.serverDao(),
                stateStore = SyncStateStore(db.librarySyncStateDao()) { clock }, policy = SyncPolicy(),
                coordinator = SyncCoordinator(scope), remoteFactory = provider, tx = RoomTransactionRunner(db), clock = { clock },
            )
            assertEquals(SyncOutcome.Success, sync.sync(serverA, force = true))
            return Triple(starredIds("library_song", serverA), db.favoriteDao().getForServer(serverA).size, serverStarred)
        }
        try {
            var outbox = processor()
            assertEquals(SyncOutcome.Failed(RemoteError.NotNetworkFresh), outbox.flush())
            assertEquals(Triple(listOf("song"), 1, false), snapshot())
            assertEquals(0, attempts)

            // Only the database file and the synthetic server survive process death.
            scope.cancelAndJoinBlocking()
            db.close()
            db = TestDatabases.buildProduction(context, file)
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            outbox = processor()
            assertEquals(Triple(listOf("song"), 1, false), snapshot())

            mode = "refused"
            assertEquals(SyncOutcome.Failed(RemoteError.Subsonic(50)), outbox.flush())
            assertEquals(Triple(listOf("song"), 1, false), snapshot())
            assertEquals(1, attempts)

            mode = "applied-timeout"
            now += 1_000_000L
            assertEquals(SyncOutcome.Failed(RemoteError.Network), outbox.flush())
            assertEquals(Triple(listOf("song"), 1, true), snapshot())
            assertEquals(2, attempts)

            mode = "ok"
            now += 1_000_000L
            assertEquals(SyncOutcome.Success, outbox.flush())
            assertEquals(Triple(listOf("song"), 0, true), snapshot())
            assertEquals(3, attempts)
        } finally {
            scope.cancelAndJoinBlocking()
            db.close()
            context.deleteDatabase(file)
        }
    }

    @Test
    fun staleStarredReadCannotUndoConfirmedLocalIntent() = runBlocking {
        db.librarySongDao().upsertSongs(listOf(com.gesaracino.cithara.database.LibraryTestData.song(serverA, "song", albumId = "album")))
        val response = starredCall()
        val waiting = CompletableDeferred<retrofit2.Callback<com.gesaracino.cithara.subsonic.base.ApiResponse>>()
        apis.getValue(serverA).starredHandler = {
            object : retrofit2.Call<com.gesaracino.cithara.subsonic.base.ApiResponse> by response {
                override fun enqueue(callback: retrofit2.Callback<com.gesaracino.cithara.subsonic.base.ApiResponse>) {
                    waiting.complete(callback)
                }
            }
        }
        val oldRead = async { synchronizer().sync(serverA, force = true) }
        val callback = withTimeout(DEVICE_WAIT_MILLIS) { waiting.await() }
        val changes = ServerChangeCounter(scope)
        val dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.IO
            override val default: CoroutineDispatcher = Dispatchers.IO
            override val io: CoroutineDispatcher = Dispatchers.IO
        }
        val saved = CompletableDeferred<Boolean>()
        val writer = FavoriteIntentWriter(db, changes, {}, scope, dispatchers, activeServer = { serverA })
        writer.enqueue(serverA, changes.current(serverA), "song", null, null, true, null, Consumer { saved.complete(it.saved) })
        assertTrue(withTimeout(DEVICE_WAIT_MILLIS) { saved.await() })
        val processor = FavoriteOutboxProcessor(db.favoriteDao(), object : FavoriteSender {
            override fun star(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback) = error("not used")
            override fun unstar(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback) = error("not used")
        }, SyncCoordinator(scope), {}, MutableStateFlow(serverA), scope, dispatchers,
            serverSend = { _, _, _ -> ApiOutcome.Ok }, changes = changes)
        assertEquals(SyncOutcome.Success, processor.flush())
        assertTrue(db.favoriteDao().getForServer(serverA).isEmpty())
        response.enqueue(callback)
        assertEquals(SyncOutcome.Skipped("favorite-changed"), withTimeout(DEVICE_WAIT_MILLIS) { oldRead.await() })
        assertEquals(listOf("song"), starredIds("library_song", serverA))
    }

    // ---------------------------------------------------------------------------- atomicity

    @Test
    fun aFailureInsideTheTransactionLeavesEveryStarredColumnUnchanged() = runBlocking {
        serve(serverA, albums = listOf(album("a1", 1_000L)), artists = listOf(artist("ar1", 1_000L)), songs = listOf(song("s1", starredAt = 1_000L)))
        synchronizer().sync(serverA, force = true)
        val before = starredSnapshot()
        val stateBefore = store.get(stateKey(serverA))!!

        // The next answer would clear everything and star other items. The failure comes from the
        // last upsert of the transaction, after the clears and the album and artist upserts.
        serve(serverA, albums = listOf(album("a2", 8_000L)), artists = listOf(artist("ar2", 8_000L)), songs = listOf(song("s2", starredAt = 8_000L)))
        clock += TimeUnit.HOURS.toMillis(2)
        val real = db.librarySongDao()
        val failing = object : LibrarySongDao by real {
            override suspend fun upsertSongs(songs: List<LibrarySongEntity>) {
                throw IOException("injected failure after the album and artist upserts")
            }
        }

        val outcome = synchronizer(failing).sync(serverA, force = false)

        assertTrue("expected a failure but got $outcome", outcome is SyncOutcome.Failed)
        assertEquals("clears and upserts were rolled back", before, starredSnapshot())
        val stateAfter = store.get(stateKey(serverA))!!
        assertEquals("no success state was written", stateBefore.lastSuccessAt, stateAfter.lastSuccessAt)
    }

    @Test
    fun aFailureWhileReapplyingPendingRowsLeavesEveryStarredColumnUnchanged() = runBlocking {
        serve(serverA, albums = listOf(album("a1", 1_000L)))
        synchronizer().sync(serverA, force = true)
        val before = starredSnapshot()
        db.favoriteDao().insert(Favorite(5L, "s1", null, null, true, serverA))
        serve(serverA, albums = listOf(album("a2", 8_000L)), songs = listOf(song("s1", starredAt = 1L)))
        clock += TimeUnit.HOURS.toMillis(2)
        val real = db.librarySongDao()
        val failing = object : LibrarySongDao by real {
            override suspend fun setStarred(serverId: String, id: String, starred: Long?) {
                throw IOException("injected failure in the re-apply step")
            }
        }

        val outcome = synchronizer(failing).sync(serverA, force = false)

        assertTrue(outcome is SyncOutcome.Failed)
        assertEquals(before, starredSnapshot())
    }

    @Test
    fun aFailedRequestChangesNothingAndRecordsTheAttempt() = runBlocking {
        serve(serverA, albums = listOf(album("a1", 1_000L)))
        synchronizer().sync(serverA, force = true)
        val before = starredSnapshot()

        apis.getValue(serverA).starredHandler = { timeoutCall() }
        clock += TimeUnit.HOURS.toMillis(2)
        val outcome = synchronizer().sync(serverA, force = false)

        assertTrue(outcome is SyncOutcome.Failed)
        assertEquals(before, starredSnapshot())
        val state = store.get(stateKey(serverA))!!
        assertEquals("NETWORK", state.lastError)
        assertEquals(clock, state.lastAttemptAt)
    }

    // ------------------------------------------------------------------------------- isolation

    @Test
    fun starredListsAreIsolatedPerServerAndFollowTheActiveServer() = runBlocking {
        serve(serverA, albums = listOf(album("x", 3_000L, label = "A"), album("y", 2_000L, label = "A")), artists = listOf(artist("x", 1_000L, label = "A")), songs = listOf(song("x", starredAt = 1_000L, label = "A")))
        serve(serverB, albums = listOf(album("x", 9_000L, label = "B")), songs = listOf(song("z", starredAt = 5_000L, label = "B")))
        val sync = synchronizer()
        sync.sync(serverA, force = true)
        sync.sync(serverB, force = true)
        // Syncing B did not touch A's stars.
        assertEquals(listOf("x", "y"), starredIds("library_album", serverA))

        val active = MutableStateFlow<String?>(serverA)
        val repo = StarredRepository(
            albumDao = db.libraryAlbumDao(),
            artistDao = db.libraryArtistDao(),
            songDao = db.librarySongDao(),
            serverDao = db.serverDao(),
            stateStore = store,
            coordinator = coordinator,
            synchronizer = sync,
            activeServerId = active,
            scope = scope,
        )

        val albumsA = withTimeout(DEVICE_WAIT_MILLIS) { repo.observeStarredAlbums().first { it.isNotEmpty() } }
        assertEquals(listOf("x", "y"), albumsA.map { it.id })
        assertEquals(listOf("A album x", "A album y"), albumsA.map { it.name })
        assertEquals(listOf("x"), withTimeout(DEVICE_WAIT_MILLIS) { repo.observeStarredArtists().first { it.isNotEmpty() } }.map { it.id })
        assertEquals(listOf("x"), withTimeout(DEVICE_WAIT_MILLIS) { repo.observeStarredSongs().first { it.isNotEmpty() } }.map { it.id })

        active.value = serverB
        val albumsB = withTimeout(DEVICE_WAIT_MILLIS) { repo.observeStarredAlbums().first { it.isNotEmpty() } }
        assertEquals(listOf("B album x"), albumsB.map { it.name })
        assertTrue(withTimeout(DEVICE_WAIT_MILLIS) { repo.observeStarredArtists().first() }.isEmpty())
        assertEquals(listOf("z"), withTimeout(DEVICE_WAIT_MILLIS) { repo.observeStarredSongs().first { it.isNotEmpty() } }.map { it.id })
    }

    // ------------------------------------------------------------------------------------- DV-4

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

    @Test
    fun theCatalogueAndIndexSweepsKeepStarredRowsOutsideTheLists() = runBlocking {
        // Starred on the server but outside the catalogue and the index; one plain orphan of each kind.
        serve(serverA, albums = listOf(album("starredAl", 5_000L)), artists = listOf(artist("starredAr", 5_000L)))
        synchronizer().sync(serverA, force = true)
        db.libraryAlbumDao().upsertAlbums(listOf(com.gesaracino.cithara.database.LibraryTestData.album(serverA, "plainAl")))
        db.libraryArtistDao().upsertArtists(listOf(com.gesaracino.cithara.database.LibraryTestData.artist(serverA, "plainAr")))
        val api = apis.getValue(serverA)
        api.albums = listOf(AlbumID3(id = "c1", name = "Catalogue album"))
        api.artistsHandler = { artistIndexCall(listOf(listOf(ArtistID3(id = "i1", name = "Index artist", albumCount = 1)))) }

        assertEquals(SyncOutcome.Success, catalogueSynchronizer().sync(serverA, force = true))
        assertEquals(SyncOutcome.Success, indexSynchronizer().sync(serverA, force = true))

        assertNotNull("starred album survives the catalogue sweep", db.libraryAlbumDao().getAlbum(serverA, "starredAl"))
        assertNotNull("starred artist survives the index sweep", db.libraryArtistDao().getArtist(serverA, "starredAr"))
        assertNull(db.libraryAlbumDao().getAlbum(serverA, "plainAl"))
        assertNull(db.libraryArtistDao().getArtist(serverA, "plainAr"))
        assertNotNull(db.libraryAlbumDao().getAlbum(serverA, "c1"))
        assertNotNull(db.libraryArtistDao().getArtist(serverA, "i1"))

        // Unstarred on the server: the rows are orphans again and the next sweeps remove them.
        serve(serverA)
        clock += TimeUnit.HOURS.toMillis(2)
        synchronizer().sync(serverA, force = true)
        catalogueSynchronizer().sync(serverA, force = true)
        indexSynchronizer().sync(serverA, force = true)

        assertNull(db.libraryAlbumDao().getAlbum(serverA, "starredAl"))
        assertNull(db.libraryArtistDao().getArtist(serverA, "starredAr"))
    }

    // ------------------------------------------------------------------------------------- D-3

    private fun albumRepository(): AlbumLibraryRepository = AlbumLibraryRepository(
        albumDao = db.libraryAlbumDao(),
        songDao = db.librarySongDao(),
        serverDao = db.serverDao(),
        stateStore = store,
        policy = SyncPolicy(),
        coordinator = coordinator,
        synchronizer = catalogueSynchronizer(),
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
        activeServerId = MutableStateFlow(serverA),
        folderIdFor = { null },
        currentServerId = { serverA },
        favoriteDao = db.favoriteDao(),
        scope = scope,
        dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.Default
            override val default: CoroutineDispatcher = Dispatchers.Default
            override val io: CoroutineDispatcher = Dispatchers.IO
        },
        clock = { clock },
    )

    @Test
    fun albumDetailReappliesPendingAlbumAndSongDecisions() = runBlocking {
        db.favoriteDao().insert(Favorite(10L, null, "al1", null, true, serverA))
        db.favoriteDao().insert(Favorite(11L, "t1", null, null, true, serverA))
        apis.getValue(serverA).albumHandler = { albumDetailCall("al1", listOf("t1")) }

        assertTrue(albumRepository().refreshAlbum("al1", force = true) is SyncOutcome.Success)
        assertNotNull(db.libraryAlbumDao().getAlbum(serverA, "al1")?.starred)
        assertTrue(starredIds("library_song", serverA).contains("t1"))
    }

    @Test
    fun anAlbumWithStarredSongsButNoDetailSuccessIsUnavailableWithNoTracksWhenNotRefreshing() = runBlocking {
        serve(serverA, albums = listOf(album("al1", 5_000L)), songs = listOf(song("s1", "al1", starredAt = 4_000L)))
        synchronizer().sync(serverA, force = true)
        assertEquals(1, db.countRows("library_song", serverA))
        // The album fetch failed a moment ago: nothing runs now (cool-down), and nothing ever succeeded.
        val api = apis.getValue(serverA)
        api.albumHandler = { timeoutCall() }
        val repo = albumRepository()
        repo.refreshAlbum("al1", force = true)
        val calls = api.albumIds.size

        val detail = withTimeout(DEVICE_WAIT_MILLIS) { repo.observeAlbumDetail("al1").first { it.tracksState != TracksState.LOADING } }

        assertEquals(TracksState.UNAVAILABLE, detail.tracksState)
        assertTrue("the starred song is not shown as the album", detail.tracks.isEmpty())
        assertNotNull(detail.album)
        assertEquals("cool-down: no new request", calls, api.albumIds.size)

        // The bridge the player and menus use agrees.
        val delivered = CompletableDeferred<List<Child>>()
        repo.cachedAlbumTracksAsync("al1", Consumer { delivered.complete(it) })
        assertTrue(withTimeout(DEVICE_WAIT_MILLIS) { delivered.await() }.isEmpty())
    }

    @Test
    fun theFullTrackListAppearsOnlyAfterTheAlbumItselfWasFetched() = runBlocking {
        serve(serverA, albums = listOf(album("al1", 5_000L)), songs = listOf(song("s1", "al1", starredAt = 4_000L)))
        synchronizer().sync(serverA, force = true)
        apis.getValue(serverA).albumHandler = { id -> albumDetailCall(id, listOf("t1", "t2", "s1")) }
        val repo = albumRepository()

        val detail = withTimeout(DEVICE_WAIT_MILLIS) {
            repo.observeAlbumDetail("al1").first { it.tracksState == TracksState.AVAILABLE && it.tracks.size == 3 }
        }

        assertEquals(setOf("t1", "t2", "s1"), detail.tracks.map { it.id }.toSet())
        assertNotNull(store.get(SyncKey(serverA, SyncResource.ALBUM_DETAIL, "al1"))!!.lastSuccessAt)
    }
}
