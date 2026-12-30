package com.gesaracino.cithara.library.server

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.core.coroutines.DefaultDispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.database.library.entity.LibraryAlbumListEntryEntity
import com.gesaracino.cithara.database.library.entity.LibraryArtistEntity
import com.gesaracino.cithara.database.library.entity.LibraryArtistListEntryEntity
import com.gesaracino.cithara.database.library.entity.LibraryGenreEntity
import com.gesaracino.cithara.database.library.entity.LibrarySyncStateEntity
import com.gesaracino.cithara.library.album.AlbumCatalogueSynchronizer
import com.gesaracino.cithara.library.album.AlbumLibraryRepository
import com.gesaracino.cithara.library.album.AlbumListSynchronizer
import com.gesaracino.cithara.library.album.toEntity
import com.gesaracino.cithara.library.album.toSongEntity
import com.gesaracino.cithara.library.artist.ArtistIndexSynchronizer
import com.gesaracino.cithara.library.artist.ArtistLibraryRepository
import com.gesaracino.cithara.library.catalogue.CatalogueRepository
import com.gesaracino.cithara.library.genre.GenreStore
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.LibraryRemoteProvider
import com.gesaracino.cithara.library.starred.StarredRepository
import com.gesaracino.cithara.library.starred.StarredSynchronizer
import com.gesaracino.cithara.library.sync.ReconnectRevalidator
import com.gesaracino.cithara.library.sync.RoomTransactionRunner
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.library.sync.SyncPolicy
import com.gesaracino.cithara.library.sync.SyncResource
import com.gesaracino.cithara.library.sync.SyncStateStore
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Date

/**
 * BS-004-005: a screen that stays open while the user switches the server shows the saved content
 * of the server switched to, nothing where that server has nothing saved, and the first server's
 * content again on the way back, all without a network. Every case runs the screen's own
 * repository over a real database, with two servers whose identifiers are equal.
 */
@RunWith(AndroidJUnit4::class)
class ServerSwitchOnOpenScreensTest {
    private val active = MutableStateFlow<String?>(A)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var db: AppDatabase

    private val noServer = object : LibraryRemoteProvider {
        override suspend fun forServer(serverId: String): LibraryRemoteDataSource? = null
    }

    private val changes by lazy { ServerChangeCounter(scope) }
    private val stateStore by lazy { SyncStateStore(db.librarySyncStateDao()) }
    private val coordinator by lazy { SyncCoordinator(scope) }
    private val tx by lazy { RoomTransactionRunner(db) }

    private val albumRepository by lazy {
        AlbumLibraryRepository(
            db.libraryAlbumDao(), db.librarySongDao(), db.serverDao(), stateStore, SyncPolicy(), coordinator,
            AlbumCatalogueSynchronizer(db.libraryAlbumDao(), db.serverDao(), stateStore, SyncPolicy(), coordinator, noServer, tx, folderIdFor = { null }),
            AlbumListSynchronizer(db.libraryAlbumDao(), db.serverDao(), stateStore, SyncPolicy(), coordinator, noServer, tx, folderIdFor = { null }),
            noServer, tx, activeServerId = active, folderIdFor = { null }, currentServerId = { active.value },
            offlineEnabled = true, scope = scope, dispatchers = DefaultDispatcherProvider, isOffline = { true },
        )
    }

    private val artistRepository by lazy {
        ArtistLibraryRepository(
            db.libraryArtistDao(), db.libraryAlbumDao(), db.librarySongDao(), db.serverDao(), stateStore, SyncPolicy(), coordinator,
            ArtistIndexSynchronizer(db.libraryArtistDao(), db.serverDao(), stateStore, SyncPolicy(), coordinator, noServer, tx, changes, folderIdFor = { null }),
            noServer, tx, activeServerId = active, folderIdFor = { null },
            offlineEnabled = true, scope = scope, dispatchers = DefaultDispatcherProvider, isOffline = { true },
        )
    }

    private val starredRepository by lazy {
        StarredRepository(
            db.libraryAlbumDao(), db.libraryArtistDao(), db.librarySongDao(), db.serverDao(), stateStore, coordinator,
            StarredSynchronizer(
                db.libraryAlbumDao(), db.libraryArtistDao(), db.librarySongDao(), db.favoriteDao(), db.serverDao(),
                stateStore, SyncPolicy(), coordinator, noServer, tx,
            ),
            activeServerId = active, offlineEnabled = true, scope = scope,
        )
    }

    @Before
    fun setUp() {
        db = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        listOf(A, B, EMPTY).forEach { db.serverDao().insert(Server(it, it, "user", "password", "http://$it.example", 1L, isLowSecurity = false, clientCert = null)) }
        save(A, "A", loadedAt = 10L, year = 1990)
        save(B, "B", loadedAt = 20L, year = 2000)
    }

    @After
    fun tearDown() {
        scope.cancelAndJoinBlocking()
        db.close()
    }

    @Test
    fun albumsScreen() = follows("album") {
        albumRepository.observeCatalogue(flowOf(Unit)).map { state -> state.albums.map { it.name } }
    }

    @Test
    fun homeAlbumRow() = follows("album") {
        albumRepository.observeAlbumList("newest").map { albums -> albums.map { it.name } }
    }

    @Test
    fun decadesOfTheCatalogue() = follows({ listOf(if (it == "A") 1990 else 2000) }, listOf<Int?>(null)) {
        albumRepository.observeCatalogueYearRange().map { listOf(it.minYear) }
    }

    @Test
    fun albumPage() = follows({ listOf("$it album", "$it song") }, emptyList<String?>()) {
        albumRepository.observeAlbumDetail("al-1").map { detail -> listOfNotNull(detail.album?.name) + detail.tracks.map { it.title } }
    }

    @Test
    fun artistsScreen() = follows("artist") {
        artistRepository.observeArtistIndex(flowOf(Unit)).map { state -> state.artists.map { it.name } }
    }

    @Test
    fun artistPage() = follows({ listOf("$it artist", "$it album") }, emptyList<String?>()) {
        artistRepository.observeArtistDetail("ar-1").map { detail -> listOfNotNull(detail.artist?.name) + detail.albums.map { it.name } }
    }

    @Test
    fun starredAlbums() = follows("album") { starredRepository.observeStarredAlbums().map { albums -> albums.map { it.name } } }

    @Test
    fun starredArtists() = follows("artist") { starredRepository.observeStarredArtists().map { artists -> artists.map { it.name } } }

    @Test
    fun starredSongs() = follows("song") { starredRepository.observeStarredSongs().map { songs -> songs.map { it.title } } }

    @Test
    fun savedGenres() = follows("genre") {
        GenreStore(db.libraryGenreDao(), active).observeSaved().map { genres -> genres.map { it.genre } }
    }

    /**
     * The genre and playlist screens. Each server has its own time of load, so that the state the
     * screen clears to at a switch is told apart from the saved state of the server switched to.
     */
    @Test
    fun savedCatalogueOfPlaylists() {
        db.librarySyncStateDao().also { dao ->
            runBlocking { dao.upsert(loaded(EMPTY, SyncResource.PLAYLIST_CATALOGUE, "all", 30L)) }
        }
        val repository = CatalogueRepository<Playlist>(
            SyncResource.PLAYLIST_CATALOGUE, active, { active.value },
            db.playlistCatalogueDao()::observe, db.playlistCatalogueDao()::getAll,
            stateStore, coordinator, tx, changes,
            ReconnectRevalidator(ReconnectRevalidator.NEVER_RECONNECTS, scope, stateStore::get, coordinator::isForcedPassRunning),
            isOffline = { true }, sync = { _, _, _ -> SyncOutcome.Skipped("offline") }, scope = scope,
        )
        follows<List<String?>>(
            expected = { server ->
                when (server) {
                    A -> listOf("10", "A playlist")
                    B -> listOf("20", "B playlist")
                    else -> listOf("30")
                }
            },
        ) { repository.observe().map { state -> listOfNotNull(state.lastSuccessAt?.toString()) + state.rows.map { it.name } } }
    }

    // ---- the check ----

    /** [follows] for a list whose only value is "<mark> <kind>". */
    private fun follows(kind: String, screen: () -> Flow<List<String?>>) =
        follows({ listOf<String?>("$it $kind") }, emptyList(), screen)

    private fun <T> follows(ofMark: (String) -> T, nothing: T, screen: () -> Flow<T>) =
        follows({ server -> if (server == EMPTY) nothing else ofMark(if (server == A) "A" else "B") }, screen)

    /** One screen, opened on A and kept open over the switches to B, to the server with nothing saved and back. */
    private fun <T> follows(expected: (server: String) -> T, screen: () -> Flow<T>): Unit = runBlocking {
        val shown = MutableStateFlow<Any?>(NOTHING_YET)
        val open = scope.launch { screen().collect { shown.value = it } }
        for ((step, server) in listOf("first" to A, "switched" to B, "switched to a server with nothing saved" to EMPTY, "back" to A)) {
            active.value = server
            withTimeoutOrNull(10_000) { shown.first { it == expected(server) } }
            assertEquals("$step: the screen shows the saved content of $server", expected(server), shown.value)
        }
        open.cancel()
    }

    // ---- what one server saved ----

    private fun loaded(server: String, resource: SyncResource, scope: String, at: Long) =
        LibrarySyncStateEntity(server, resource.name, scope, at, at, at, null, 1L, null)

    private fun save(server: String, mark: String, loadedAt: Long, year: Int) = runBlocking {
        val star = Date(loadedAt)
        val album = AlbumID3(id = "al-1", name = "$mark album", artistId = "ar-1", year = year, starred = star)
        db.libraryAlbumDao().upsertPage(
            listOf(album.toEntity(server, 1L)),
            listOf(
                AlbumCatalogueSynchronizer.listKey("all"),
                AlbumListSynchronizer.listKey("newest", "all"),
                ArtistLibraryRepository.albumsListKey("ar-1"),
            ).map { LibraryAlbumListEntryEntity(server, it, "al-1", 0, 1L) },
        )
        db.libraryArtistDao().upsertPage(
            listOf(LibraryArtistEntity(server, "ar-1", "$mark artist", null, 1, loadedAt, 1L)),
            listOf(LibraryArtistListEntryEntity(server, ArtistIndexSynchronizer.listKey("all"), "ar-1", 0, 1L)),
        )
        val song = Child("so-1").apply {
            title = "$mark song"
            albumId = "al-1"
            starred = star
        }
        db.librarySongDao().upsertSongs(listOf(song.toSongEntity(server, null, 1L)))
        db.libraryGenreDao().insertAll(listOf(LibraryGenreEntity(server, "$mark genre", 1, 1, 0)))
        db.playlistCatalogueDao().upsertAllFor(server, listOf(Playlist("pl-1", "$mark playlist")))
        val states = db.librarySyncStateDao()
        states.upsert(loaded(server, SyncResource.ALBUM_DETAIL, "al-1", loadedAt))
        states.upsert(loaded(server, SyncResource.ARTIST_DETAIL, "ar-1", loadedAt))
        states.upsert(loaded(server, SyncResource.PLAYLIST_CATALOGUE, "all", loadedAt))
    }

    private companion object {
        const val A = "srv-a"
        const val B = "srv-b"
        const val EMPTY = "srv-c"
        val NOTHING_YET = Any()
    }
}
