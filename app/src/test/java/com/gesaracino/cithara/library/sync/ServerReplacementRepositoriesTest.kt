package com.gesaracino.cithara.library.sync

import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.dao.FavoriteDao
import com.gesaracino.cithara.library.album.*
import com.gesaracino.cithara.library.artist.*
import com.gesaracino.cithara.library.fakes.*
import com.gesaracino.cithara.library.starred.StarredRepository
import com.gesaracino.cithara.library.starred.StarredSynchronizer
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Favorite
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.testutil.MainDispatcherRule
import java.util.Date
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Repository-level replacement scenario using the same registry and coordinator as production. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ServerReplacementRepositoriesTest {
    @get:Rule(order = 0) val instant = InstantTaskExecutorRule()
    @get:Rule(order = 1) val main = MainDispatcherRule()

    private class EmptyFavorites : FavoriteDao {
        override fun markRefused(serverId: String, timestamp: Long, code: String): Int = 0
        override fun clearRefusal(serverId: String, timestamp: Long): Int = 0
        override fun maxTimestamp(): Long = getAll().maxOfOrNull { it.timestamp } ?: 0L
        override fun getAll(): List<Favorite> = emptyList()
        override fun getForServer(serverId: String): List<Favorite> = emptyList()
        override fun insert(favorite: Favorite) = Unit
        override fun delete(favorite: Favorite) = Unit
        override fun deleteAll() = Unit
    }

    @Test fun explicitRefreshUpdatesEachRepositoryWithoutAutomaticReplacementDetection() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dispatchers = object : DispatcherProvider {
            override val main = dispatcher
            override val default = dispatcher
            override val io = dispatcher
        }
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val albums = FakeLibraryAlbumDao()
            val artists = FakeLibraryArtistDao(albumDao = albums)
            val songs = FakeLibrarySongDao()
            val serverDao = FakeServerDao("A")
            val stateDao = FakeLibrarySyncStateDao()
            val clock = { 10_000_000L + testScheduler.currentTime }
            val stateStore = SyncStateStore(stateDao, clock)
            val policy = SyncPolicy()
            val coordinator = SyncCoordinator(scope)
            val tx = PassThroughTransactionRunner()
            val api = ScriptedLibraryApi()
            val provider = com.gesaracino.cithara.library.fakes.FakeRemoteProvider(api, setOf("A"))
            val active = MutableStateFlow<String?>("A")
            var version = "old"
            api.serve { listOf("catalogue-$version") }
            api.artistsHandler = { artistIndexCall(listOf(listOf("index-$version"))) }
            api.albumHandler = { id -> com.gesaracino.cithara.library.fakes.albumDetailCall(id, listOf("track-$version")) }
            api.artistHandler = { id -> artistDetailCall(id, listOf("artist-album-$version")) }
            api.starredHandler = { starredCall(albums = listOf(AlbumID3(id = "star-$version", name = "Star", starred = Date(1)))) }
            val catalogueSync = AlbumCatalogueSynchronizer(albums, serverDao, stateStore, policy, coordinator, provider, tx,
                folderIdFor = { null }, dispatchers = dispatchers, clock = clock)
            val listSync = AlbumListSynchronizer(albums, serverDao, stateStore, policy, coordinator, provider, tx,
                folderIdFor = { null }, dispatchers = dispatchers, clock = clock)
            val indexSync = ArtistIndexSynchronizer(artists, serverDao, stateStore, policy, coordinator, provider, tx, ServerChangeCounter(),
                folderIdFor = { null }, dispatchers = dispatchers, clock = clock)
            val starredSync = StarredSynchronizer(albums, artists, songs, EmptyFavorites(), serverDao, stateStore, policy,
                coordinator, provider, tx, dispatchers = dispatchers, clock = clock)
            val albumRepo = AlbumLibraryRepository(albums, songs, serverDao, stateStore, policy, coordinator, catalogueSync,
                listSync, provider, tx, activeServerId = active, folderIdFor = { null }, currentServerId = { "A" },
                offlineEnabled = true, scope = scope, dispatchers = dispatchers, clock = clock)
            val artistRepo = ArtistLibraryRepository(artists, albums, songs, serverDao, stateStore, policy, coordinator,
                indexSync, provider, tx, activeServerId = active, folderIdFor = { null }, offlineEnabled = true,
                scope = scope, dispatchers = dispatchers, clock = clock)
            val starredRepo = StarredRepository(albums, artists, songs, serverDao, stateStore, coordinator, starredSync,
                activeServerId = active, offlineEnabled = true, scope = scope, dispatchers = dispatchers)
            var catalogue: List<String?> = emptyList(); var list: List<String?> = emptyList()
            var albumTracks: List<String?> = emptyList(); var index: List<String?> = emptyList()
            var artistAlbums: List<String?> = emptyList(); var starred: List<String?> = emptyList()
            scope.launch { albumRepo.observeCatalogue(flowOf(Unit)).collect { catalogue = it.albums.map { album -> album.id } } }
            scope.launch { albumRepo.observeAlbumList("recent").collect { list = it.map { album -> album.id } } }
            scope.launch { albumRepo.observeAlbumDetail("detail").collect { albumTracks = it.tracks.map { track -> track.id } } }
            scope.launch { artistRepo.observeArtistIndex(flowOf(Unit)).collect { index = it.artists.map { artist -> artist.id } } }
            scope.launch { artistRepo.observeArtistDetail("artist-detail").collect { artistAlbums = it.albums.map { album -> album.id } } }
            scope.launch { starredRepo.observeStarredAlbums().collect { starred = it.map { album -> album.id } } }
            advanceUntilIdle()
            assertEquals(listOf("catalogue-old"), catalogue)
            assertEquals(listOf("catalogue-old"), list)
            assertEquals(listOf("track-old"), albumTracks)
            assertEquals(listOf("index-old"), index)
            assertEquals(listOf("artist-album-old"), artistAlbums)
            assertEquals(listOf("star-old"), starred)
            // A changed remote library alone triggers no fingerprint request or refresh.
            val callsBefore = api.totalCalls
            version = "new"
            advanceUntilIdle()
            assertEquals(callsBefore, api.totalCalls)
            assertEquals(listOf("catalogue-old"), catalogue)

            val forced = listOf(
                async { albumRepo.refreshCatalogue(true) },
                async { albumRepo.refreshAlbumList("recent", true) },
                async { albumRepo.refreshAlbum("detail", true) },
                async { artistRepo.refreshArtistIndex(true) },
                async { artistRepo.refreshArtist("artist-detail", true) },
                async { starredRepo.refresh(true) },
            )
            advanceUntilIdle(); forced.forEach { assertEquals(SyncOutcome.Success, it.await()) }
            assertEquals(listOf("catalogue-new"), catalogue)
            assertEquals(listOf("catalogue-new"), list)
            assertEquals(listOf("track-new"), albumTracks)
            assertEquals(listOf("index-new"), index)
            assertEquals(listOf("artist-album-new"), artistAlbums)
            assertEquals(listOf("star-new"), starred)
        } finally { scope.cancel() }
    }
}
