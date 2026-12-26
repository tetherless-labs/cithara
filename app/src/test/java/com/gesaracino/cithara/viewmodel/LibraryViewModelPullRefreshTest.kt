package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.LibraryGraph
import com.gesaracino.cithara.library.album.AlbumLibraryRepository
import com.gesaracino.cithara.library.album.AlbumSample
import com.gesaracino.cithara.library.artist.ArtistLibraryRepository
import com.gesaracino.cithara.library.artist.ArtistSample
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.sync.RefreshResult
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.repository.DirectoryRepository
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.util.Preferences
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import org.mockito.Mockito.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.function.Function

class LibraryViewModelPullRefreshTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    @Test
    fun libraryPullForcesAlbumCatalogueAndArtistIndexOnceWithoutOpeningShowAll() {
        val albumRepository = mock(AlbumLibraryRepository::class.java)
        val artistRepository = mock(ArtistLibraryRepository::class.java)
        val playlistRepository = mock(PlaylistRepository::class.java).also {
            whenever(it.playlistUpdateTrigger).thenReturn(MutableLiveData())
            whenever(it.savedPlaylists).thenReturn(MutableLiveData(emptyList<Playlist>()))
        }
        val model = mockStatic(Preferences::class.java).use { prefs ->
            prefs.`when`<String?> { Preferences.getActiveMusicFolderId() }.thenReturn(null)
            LibraryViewModel(
                mock(Application::class.java),
                mock(DirectoryRepository::class.java),
                MutableLiveData(false),
                0L,
                Function<Long, LiveData<AlbumSample>> { MutableLiveData() },
                Function<Long, LiveData<ArtistSample>> { MutableLiveData() },
                MutableLiveData(com.gesaracino.cithara.library.catalogue.CatalogueState<Genre>("s", emptyList(), false, true, false, null, 1L)), {},
                MutableLiveData(com.gesaracino.cithara.library.catalogue.CatalogueState<Playlist>("s", emptyList(), false, true, false, null, 1L)), {},
            )
        }

        mockStatic(LibraryGraph::class.java).use { graph ->
            graph.`when`<AlbumLibraryRepository> { LibraryGraph.albumRepository }.thenReturn(albumRepository)
            graph.`when`<ArtistLibraryRepository> { LibraryGraph.artistRepository }.thenReturn(artistRepository)

            model.refreshCatalogueAndArtistIndex()

            verify(albumRepository, times(1)).refreshCatalogueAsync(true)
            verify(artistRepository, times(1)).refreshArtistIndexAsync(true)
        }
    }

    @Test
    fun aLibrarySwitchForcesBothCataloguesOnceAndDefersAnOfflineSwitchUntilReconnect() {
        val albumRepository = mock(AlbumLibraryRepository::class.java)
        val artistRepository = mock(ArtistLibraryRepository::class.java)
        val playlistRepository = mock(PlaylistRepository::class.java).also {
            whenever(it.playlistUpdateTrigger).thenReturn(MutableLiveData())
            whenever(it.savedPlaylists).thenReturn(MutableLiveData(emptyList<Playlist>()))
        }
        val offline = MutableLiveData(false)
        var activeFolderId: String? = null
        var genreRefreshes = 0
        var playlistRefreshes = 0
        val owner = mock(LifecycleOwner::class.java)

        mockStatic(Preferences::class.java).use { prefs ->
            prefs.`when`<String?> { Preferences.getServerId() }.thenReturn("server-1")
            prefs.`when`<String?> { Preferences.getActiveMusicFolderId() }.thenAnswer { activeFolderId }
            val model = LibraryViewModel(
                mock(Application::class.java),
                mock(DirectoryRepository::class.java),
                offline,
                0L,
                Function<Long, LiveData<AlbumSample>> { MutableLiveData() },
                Function<Long, LiveData<ArtistSample>> { MutableLiveData() },
                MutableLiveData(com.gesaracino.cithara.library.catalogue.CatalogueState<Genre>("s", emptyList(), false, true, false, null, 1L)), { genreRefreshes++ },
                MutableLiveData(com.gesaracino.cithara.library.catalogue.CatalogueState<Playlist>("s", emptyList(), false, true, false, null, 1L)), { playlistRefreshes++ },
            )

            mockStatic(LibraryGraph::class.java).use { graph ->
                graph.`when`<AlbumLibraryRepository> { LibraryGraph.albumRepository }.thenReturn(albumRepository)
                graph.`when`<ArtistLibraryRepository> { LibraryGraph.artistRepository }.thenReturn(artistRepository)

                // Null (all folders) to a specific folder dispatches one forced refresh each.
                activeFolderId = "folder-1"
                model.reloadIfMusicFolderChanged(owner)
                verify(albumRepository, times(1)).refreshCatalogueAsync(true)
                verify(artistRepository, times(1)).refreshArtistIndexAsync(true)

                // Re-reading the same folder does not dispatch a second pair.
                model.reloadIfMusicFolderChanged(owner)
                verify(albumRepository, times(1)).refreshCatalogueAsync(true)
                verify(artistRepository, times(1)).refreshArtistIndexAsync(true)

                // A second switch while offline waits without issuing forced requests.
                offline.value = true
                activeFolderId = "folder-2"
                model.reloadIfMusicFolderChanged(owner)
                verify(albumRepository, times(1)).refreshCatalogueAsync(true)
                verify(artistRepository, times(1)).refreshArtistIndexAsync(true)

                // The live offline state is restored, then the reconnect count releases both once.
                offline.value = false
                model.onReconnects(owner, 1L)
                verify(albumRepository, times(2)).refreshCatalogueAsync(true)
                verify(artistRepository, times(2)).refreshArtistIndexAsync(true)
                model.onReconnects(owner, 1L)
                verify(albumRepository, times(2)).refreshCatalogueAsync(true)
                verify(artistRepository, times(2)).refreshArtistIndexAsync(true)
                org.junit.Assert.assertEquals(0, genreRefreshes)
                org.junit.Assert.assertEquals(0, playlistRefreshes)
            }
        }
    }

    private fun startedOwner(): LifecycleOwner = object : LifecycleOwner {
        val registry = androidx.lifecycle.LifecycleRegistry.createUnsafe(this).also { it.currentState = androidx.lifecycle.Lifecycle.State.STARTED }
        override val lifecycle: androidx.lifecycle.Lifecycle get() = registry
    }

    /** The "Show music directories" setting, read by the model each time it matters. */
    private var foldersVisible = true

    private class Pull {
        val prepares = mutableListOf<java.util.function.Consumer<Boolean>>()
        val backOnlines = mutableListOf<Runnable>()
        val albums = mutableListOf<java.util.function.Consumer<SyncOutcome>>()
        val artists = mutableListOf<java.util.function.Consumer<SyncOutcome>>()
        val genres = mutableListOf<java.util.function.Consumer<SyncOutcome>>()
        val playlists = mutableListOf<java.util.function.Consumer<SyncOutcome>>()
        val folders = mutableListOf<java.util.function.Consumer<Boolean>>()
        val foldersFromServer = mutableListOf<Boolean>()
    }

    /** Runs [body] with a model whose five parts of a pull wait for the test to end them. */
    private fun withPull(body: (LibraryViewModel, Pull) -> Unit) {
        val pull = Pull()
        val albumRepository = mock(AlbumLibraryRepository::class.java)
        val artistRepository = mock(ArtistLibraryRepository::class.java)
        org.mockito.Mockito.doAnswer { pull.albums += it.arguments[1] as java.util.function.Consumer<SyncOutcome>; null }
            .`when`(albumRepository).refreshCatalogueAsync(org.mockito.kotlin.eq(true), org.mockito.kotlin.any())
        org.mockito.Mockito.doAnswer { pull.artists += it.arguments[1] as java.util.function.Consumer<SyncOutcome>; null }
            .`when`(artistRepository).refreshArtistIndexAsync(org.mockito.kotlin.eq(true), org.mockito.kotlin.any())
        val directory = mock(DirectoryRepository::class.java)
        whenever(directory.getMusicFolders(org.mockito.kotlin.any(), org.mockito.kotlin.any())).thenAnswer {
            pull.foldersFromServer += it.arguments[0] as Boolean
            pull.folders += it.arguments[1] as java.util.function.Consumer<Boolean>
            MutableLiveData<List<com.gesaracino.cithara.subsonic.models.MusicFolder>>()
        }
        val model = mockStatic(Preferences::class.java).use { prefs ->
            prefs.`when`<String?> { Preferences.getActiveMusicFolderId() }.thenReturn(null)
            LibraryViewModel(
                mock(Application::class.java), directory, MutableLiveData(false), 0L,
                Function<Long, LiveData<AlbumSample>> { MutableLiveData() },
                Function<Long, LiveData<ArtistSample>> { MutableLiveData() },
                MutableLiveData(com.gesaracino.cithara.library.catalogue.CatalogueState<Genre>("s", emptyList(), false, true, false, null, 1L)),
                { pull.genres += it },
                MutableLiveData(com.gesaracino.cithara.library.catalogue.CatalogueState<Playlist>("s", emptyList(), false, true, false, null, 1L)),
                { pull.playlists += it },
                java.util.function.BiConsumer<java.util.function.Consumer<Boolean>, Runnable> { done, backOnline ->
                    pull.prepares += done
                    pull.backOnlines += backOnline
                },
                java.util.function.BooleanSupplier { foldersVisible },
            )
        }
        mockStatic(LibraryGraph::class.java).use { graph ->
            graph.`when`<AlbumLibraryRepository> { LibraryGraph.albumRepository }.thenReturn(albumRepository)
            graph.`when`<ArtistLibraryRepository> { LibraryGraph.artistRepository }.thenReturn(artistRepository)
            body(model, pull)
        }
    }

    @Test
    fun aReportingPullProbesFirstThenRequestsAllFiveSectionsAndReportsOnceTheWorstResult() = withPull { model, pull ->
        val owner = startedOwner()
        val results = mutableListOf<RefreshResult>()

        model.refreshAll(owner) { results += it }
        org.junit.Assert.assertEquals(0, pull.albums.size)
        pull.prepares.single().accept(true)

        // Albums, artists, genres, playlists and the Music folders are all asked again (SCR-14).
        org.junit.Assert.assertEquals(1, pull.albums.size)
        org.junit.Assert.assertEquals(1, pull.artists.size)
        org.junit.Assert.assertEquals(1, pull.genres.size)
        org.junit.Assert.assertEquals(1, pull.playlists.size)
        org.junit.Assert.assertEquals(1, pull.folders.size)

        pull.albums.single().accept(SyncOutcome.Success)
        pull.artists.single().accept(SyncOutcome.Skipped("offline"))
        pull.genres.single().accept(SyncOutcome.Failed(RemoteError.Http(501)))
        pull.playlists.single().accept(SyncOutcome.Success)
        org.junit.Assert.assertTrue(results.isEmpty())
        pull.folders.single().accept(true)

        org.junit.Assert.assertEquals(listOf(RefreshResult.FAILED), results)
    }

    @Test
    fun aReportingPullWithoutANetworkRequestsNothingAndReportsOffline() = withPull { model, pull ->
        val results = mutableListOf<RefreshResult>()

        model.refreshAll(startedOwner()) { results += it }
        pull.prepares.single().accept(false)

        org.junit.Assert.assertEquals(listOf(RefreshResult.OFFLINE), results)
        org.junit.Assert.assertTrue(pull.albums.isEmpty() && pull.folders.isEmpty() && pull.genres.isEmpty())
    }

    @Test
    fun anOfflinePullEndsAtOnceAndRequestsAllFiveSectionsQuietlyWhenTheServerAnswers() = withPull { model, pull ->
        val results = mutableListOf<RefreshResult>()

        model.refreshAll(startedOwner()) { results += it }
        pull.prepares.single().accept(false)
        org.junit.Assert.assertEquals(listOf(RefreshResult.OFFLINE), results)
        org.junit.Assert.assertTrue(pull.albums.isEmpty())

        pull.backOnlines.single().run()
        org.junit.Assert.assertEquals(1, pull.albums.size)
        org.junit.Assert.assertEquals(1, pull.artists.size)
        org.junit.Assert.assertEquals(1, pull.genres.size)
        org.junit.Assert.assertEquals(1, pull.playlists.size)
        org.junit.Assert.assertEquals(1, pull.folders.size)
        pull.albums.single().accept(SyncOutcome.Success)
        pull.artists.single().accept(SyncOutcome.Success)
        pull.genres.single().accept(SyncOutcome.Success)
        pull.playlists.single().accept(SyncOutcome.Success)
        pull.folders.single().accept(true)
        org.junit.Assert.assertEquals(listOf(RefreshResult.OFFLINE), results)
    }

    @Test
    fun aBackOnlineCallbackAfterTheModelIsClearedDoesNothing() = withPull { model, pull ->
        model.refreshAll(startedOwner()) { }
        pull.prepares.single().accept(false)
        model.onCleared()

        pull.backOnlines.single().run()

        org.junit.Assert.assertTrue(pull.albums.isEmpty() && pull.folders.isEmpty() && pull.genres.isEmpty())
    }

    @Test
    fun aReportingPullThatAllSucceedsIsDone() = withPull { model, pull ->
        val results = mutableListOf<RefreshResult>()

        model.refreshAll(startedOwner()) { results += it }
        pull.prepares.single().accept(true)
        pull.albums.single().accept(SyncOutcome.Success)
        pull.artists.single().accept(SyncOutcome.Skipped("fresh"))
        pull.genres.single().accept(SyncOutcome.Success)
        pull.playlists.single().accept(SyncOutcome.Success)
        pull.folders.single().accept(false)

        org.junit.Assert.assertEquals(listOf(RefreshResult.DONE), results)
    }

    @Test
    fun aPullWithTheMusicDirectoriesHiddenNeverRequestsThemAndEndsWithTheFourOtherParts() = withPull { model, pull ->
        foldersVisible = false
        val results = mutableListOf<RefreshResult>()

        model.refreshAll(startedOwner()) { results += it }
        pull.prepares.single().accept(true)

        org.junit.Assert.assertTrue(pull.folders.isEmpty())
        org.junit.Assert.assertEquals(listOf(1, 1, 1, 1), listOf(pull.albums.size, pull.artists.size, pull.genres.size, pull.playlists.size))
        pull.albums.single().accept(SyncOutcome.Success)
        pull.artists.single().accept(SyncOutcome.Success)
        pull.genres.single().accept(SyncOutcome.Success)
        org.junit.Assert.assertTrue(results.isEmpty())
        pull.playlists.single().accept(SyncOutcome.Success)

        org.junit.Assert.assertEquals(listOf(RefreshResult.DONE), results)
        org.junit.Assert.assertTrue(pull.folders.isEmpty())
    }

    @Test
    fun aQuietBackOnlinePullWithTheMusicDirectoriesHiddenDoesNotRequestThemEither() = withPull { model, pull ->
        foldersVisible = false

        model.refreshAll(startedOwner()) { }
        pull.prepares.single().accept(false)
        pull.backOnlines.single().run()

        org.junit.Assert.assertEquals(1, pull.albums.size)
        org.junit.Assert.assertEquals(1, pull.playlists.size)
        org.junit.Assert.assertTrue(pull.folders.isEmpty())
    }

    @Test
    fun aPullWithTheMusicDirectoriesShownAndTheirLoadFailingIsFailed() = withPull { model, pull ->
        val results = mutableListOf<RefreshResult>()

        model.refreshAll(startedOwner()) { results += it }
        pull.prepares.single().accept(true)
        pull.albums.single().accept(SyncOutcome.Success)
        pull.artists.single().accept(SyncOutcome.Success)
        pull.genres.single().accept(SyncOutcome.Success)
        pull.playlists.single().accept(SyncOutcome.Success)
        org.junit.Assert.assertTrue(results.isEmpty())
        pull.folders.single().accept(true)

        org.junit.Assert.assertEquals(listOf(RefreshResult.FAILED), results)
    }

    @Test
    fun aReconnectReloadsFailedMusicDirectoriesOnlyWhileTheSettingIsOn() = withPull { model, pull ->
        val owner = startedOwner()
        model.refreshAll(owner) { }
        pull.prepares.single().accept(true)
        pull.folders.single().accept(true)

        foldersVisible = false
        model.onReconnects(owner, 1L)
        org.junit.Assert.assertEquals(1, pull.folders.size)

        foldersVisible = true
        model.onReconnects(owner, 2L)
        org.junit.Assert.assertEquals(2, pull.folders.size)
        org.junit.Assert.assertEquals("the pull asks the server, the reload does not", listOf(true, false), pull.foldersFromServer)
    }
}
