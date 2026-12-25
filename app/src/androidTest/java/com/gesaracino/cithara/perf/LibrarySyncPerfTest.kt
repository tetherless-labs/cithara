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
import com.gesaracino.cithara.library.album.FakeRemoteProvider
import com.gesaracino.cithara.library.album.FakeServerApi
import com.gesaracino.cithara.library.album.artistIndexCall
import com.gesaracino.cithara.library.album.fakeAlbum
import com.gesaracino.cithara.library.album.fakeArtist
import com.gesaracino.cithara.library.album.insertTestServer
import com.gesaracino.cithara.library.album.scanCall
import com.gesaracino.cithara.library.album.starredCall
import com.gesaracino.cithara.library.album.toEntity
import com.gesaracino.cithara.library.artist.ArtistIndexSynchronizer
import com.gesaracino.cithara.library.artist.toEntity as toArtistEntity
import com.gesaracino.cithara.library.starred.StarredSynchronizer
import com.gesaracino.cithara.library.sync.LibrarySyncRunner
import com.gesaracino.cithara.library.sync.RoomTransactionRunner
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncKey
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import java.util.Date
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Large-library measurements of the artist index, the starred sync and a background run (P7-T4,
 * D-7). Opt-in (`perf=true`); a budget miss is reported, never failed. Fake data.
 *
 * - (d) `artist_index_sync_10k`: one `getArtists` answer with 10 000 artists, 26 index groups, into
 *   an in-memory database.
 * - (e) `starred_sync_5k_songs_2k_albums_1k_artists`: one `getStarred2` answer with 5 000 songs,
 *   2 000 albums and 1 000 artists; the whole write is one transaction. In-memory database.
 * - (f) `background_run_unchanged_tokens`: a [LibrarySyncRunner] built like `LibraryGraph.syncRunner`
 *   over a **file** database that holds a 50 000-album catalogue, a 10 000-artist index and the
 *   starred data of (e), with the change tokens unchanged.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class LibrarySyncPerfTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val server = "srv-perf"
    private val dbName = "room-perf-background-run-test.db"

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

    private fun inMemory(): AppDatabase = TestDatabases.inMemory(context).also { databases += it }

    private fun fileDatabase(): AppDatabase = TestDatabases.buildProduction(context, dbName).also { databases += it }

    /** 26 index groups holding [count] artists in all (unstarred, so the orphan sweep treats them like any index artist). */
    private fun artistGroups(count: Int): List<List<ArtistID3>> {
        val groups = List(26) { ArrayList<ArtistID3>() }
        for (i in 0 until count) groups[i % 26] += fakeArtist("artist-%05d".format(i), starredAt = null)
        return groups
    }

    private fun starredAlbums(count: Int): List<AlbumID3> =
        (0 until count).map { fakeAlbum("starred-album-%05d".format(it)).also { a -> a.starred = Date(1_700_000_000_000L + it) } }

    private fun starredArtists(count: Int): List<ArtistID3> =
        (0 until count).map { fakeArtist("starred-artist-%05d".format(it)) }

    private fun starredSongs(count: Int): List<Child> =
        (0 until count).map {
            Child(id = "starred-song-%05d".format(it), title = "Song $it", track = it % 20 + 1, discNumber = 1).also { c ->
                c.album = "Album ${it % 400}"
                c.albumId = "starred-album-%05d".format(it % 2_000)
                c.artist = "Artist"
                c.artistId = "starred-artist-%05d".format(it % 1_000)
                c.duration = 200
                c.starred = Date(1_700_000_000_000L + it)
            }
        }

    private fun fakeStarredApi(): FakeServerApi {
        val api = FakeServerApi()
        val response = starredCall(starredAlbums(2_000), starredArtists(1_000), starredSongs(5_000))
        api.starredHandler = { response }
        return api
    }

    private fun starredSynchronizer(db: AppDatabase, store: SyncStateStore, coordinator: SyncCoordinator, api: FakeServerApi, clock: () -> Long) =
        StarredSynchronizer(
            albumDao = db.libraryAlbumDao(),
            artistDao = db.libraryArtistDao(),
            songDao = db.librarySongDao(),
            favoriteDao = db.favoriteDao(),
            serverDao = db.serverDao(),
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = coordinator,
            remoteFactory = FakeRemoteProvider(mapOf(server to api)),
            tx = RoomTransactionRunner(db),
            clock = clock,
        )

    @Test
    fun artistIndexSync10k() = runBlocking {
        val db = inMemory()
        db.insertTestServer(server)
        val api = FakeServerApi()
        val response = artistIndexCall(artistGroups(10_000))
        api.artistsHandler = { response }
        val synchronizer = ArtistIndexSynchronizer(
            artistDao = db.libraryArtistDao(),
            serverDao = db.serverDao(),
            stateStore = SyncStateStore(db.librarySyncStateDao()),
            policy = SyncPolicy(),
            coordinator = SyncCoordinator(scope),
            remoteFactory = FakeRemoteProvider(mapOf(server to api)),
            tx = RoomTransactionRunner(db),
            changes = ServerChangeCounter(),
            folderIdFor = { null },
        )

        val start = System.nanoTime()
        val outcome = synchronizer.sync(server, force = true)
        val ms = nanosToMs(System.nanoTime() - start)

        assertEquals(SyncOutcome.Success, outcome)
        assertEquals(10_000, db.countRows("library_artist", server))
        assertEquals(10_000, db.countRows("library_artist_list_entry", server))
        reportPerf("artist_index_sync_10k", "artists=10000 total_ms=$ms", measuredMs = ms, budgetMs = 15_000)
    }

    @Test
    fun starredSync5kSongs2kAlbums1kArtists() = runBlocking {
        val db = inMemory()
        db.insertTestServer(server)
        val api = fakeStarredApi()
        val store = SyncStateStore(db.librarySyncStateDao())
        val synchronizer = starredSynchronizer(db, store, SyncCoordinator(scope), api, System::currentTimeMillis)

        val start = System.nanoTime()
        val outcome = synchronizer.sync(server, force = true)
        val ms = nanosToMs(System.nanoTime() - start)

        assertEquals(SyncOutcome.Success, outcome)
        assertEquals(5_000, db.countRows("library_song", server))
        assertEquals(2_000, db.countRows("library_album", server))
        assertEquals(1_000, db.countRows("library_artist", server))
        reportPerf(
            "starred_sync_5k_songs_2k_albums_1k_artists",
            "songs=5000 albums=2000 artists=1000 total_ms=$ms",
            measuredMs = ms,
            budgetMs = 10_000,
        )
    }

    @Test
    fun backgroundRunWithUnchangedTokens() = runBlocking {
        val db = fileDatabase()
        db.insertTestServer(server)
        var now = System.currentTimeMillis()
        val clock: () -> Long = { now }
        val store = SyncStateStore(db.librarySyncStateDao(), clock)
        val coordinator = SyncCoordinator(scope)
        val tx = RoomTransactionRunner(db)

        // The data of an earlier, complete session: 50 000 albums and 10 000 artists written straight
        // through the DAOs (a page at a time), with their success and change token recorded.
        val catalogueKey = SyncKey(server, SyncResource.ALBUM_CATALOGUE, "all")
        val artistKey = SyncKey(server, SyncResource.ARTIST_INDEX, "all")
        var offset = 0
        while (offset < 50_000) {
            val end = min(offset + 500, 50_000)
            val ids = (offset until end).map { "album-%06d".format(it) }
            db.libraryAlbumDao().upsertPage(
                albums = ids.map { fakeAlbum(it).toEntity(server, now) },
                entries = ids.mapIndexed { i, id -> LibraryTestData.entry(server, AlbumCatalogueSynchronizer.listKey("all"), id, offset + i, 1L) },
            )
            offset = end
        }
        store.beginAttempt(catalogueKey)
        store.markSuccess(catalogueKey, fullPass = true, changeToken = "token-1")
        offset = 0
        val groups = artistGroups(10_000)
        val artistResponse = artistIndexCall(groups, lastModified = 1L)
        val artists = groups.flatten()
        while (offset < artists.size) {
            val end = min(offset + 500, artists.size)
            db.libraryArtistDao().upsertPage(
                artists = artists.subList(offset, end).map { it.toArtistEntity(server, now) },
                entries = (offset until end).map { LibraryTestData.artistEntry(server, ArtistIndexSynchronizer.listKey("all"), artists[it].id!!, it, 1L) },
            )
            offset = end
        }
        store.beginAttempt(artistKey)
        store.markSuccess(artistKey, fullPass = true, changeToken = "1")

        // The server: same tokens as the stored ones, so nothing may be paged; the starred answer is the data of (e).
        val api = fakeStarredApi()
        api.token = "token-1"
        api.artistsHandler = { artistResponse }
        val provider = FakeRemoteProvider(mapOf(server to api))
        val starred = starredSynchronizer(db, store, coordinator, api, clock)
        assertEquals(SyncOutcome.Success, starred.sync(server, force = true))

        val catalogue = AlbumCatalogueSynchronizer(
            albumDao = db.libraryAlbumDao(),
            serverDao = db.serverDao(),
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = coordinator,
            remoteFactory = provider,
            tx = tx,
            folderIdFor = { null },
            clock = clock,
        )
        val artistIndex = ArtistIndexSynchronizer(
            artistDao = db.libraryArtistDao(),
            serverDao = db.serverDao(),
            stateStore = store,
            policy = SyncPolicy(),
            coordinator = coordinator,
            remoteFactory = provider,
            tx = tx,
            changes = ServerChangeCounter(),
            folderIdFor = { null },
            clock = clock,
        )
        // Built like LibraryGraph.syncRunner. The outbox flush is not measured here (empty outbox, no network).
        val runner = LibrarySyncRunner(
            activeServerId = { server },
            serverExists = { id -> withContext(Dispatchers.IO) { db.serverDao().getById(id) != null } },
            flushOutbox = { SyncOutcome.Success },
            syncStarred = { id -> starred.sync(id, force = false) },
            syncAlbumCatalogue = { id -> catalogue.sync(id, force = false) },
            syncArtistIndex = { id -> artistIndex.sync(id, force = false) },
            syncPlaylistCatalogue = { SyncOutcome.Success },
            syncGenreIndex = { SyncOutcome.Success },
        )

        val generationBefore = store.get(catalogueKey)!!.generation
        // The next background run, 13 hours later: the catalogue, the index and the starred data are
        // stale by their TTL, so every step really runs, and the tokens decide what is skipped.
        now += TimeUnit.HOURS.toMillis(13)
        val start = System.nanoTime()
        val result = runner.run(server)
        val ms = nanosToMs(System.nanoTime() - start)

        assertEquals(LibrarySyncRunner.RunResult.SUCCESS, result)
        assertEquals("the catalogue was skipped by its token: no page was requested", 0, api.offsets.size)
        assertEquals("no new attempt of the catalogue", generationBefore, store.get(catalogueKey)!!.generation)
        assertEquals(50_000, db.countRows("library_album_list_entry", server))
        assertEquals(10_000, db.countRows("library_artist_list_entry", server))
        assertEquals("the starred step ran again", 2, api.starredCalls)
        assertEquals(5_000, db.countRows("library_song", server))
        reportPerf(
            "background_run_unchanged_tokens",
            "catalogue_albums=50000 index_artists=10000 starred_songs=5000 total_ms=$ms",
            measuredMs = ms,
            budgetMs = 5_000,
            extra = "steps=outbox,starred(full),catalogue(token-skip),artist_index(token-skip)",
        )
    }
}
