package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.album.AlbumSample
import com.gesaracino.cithara.library.artist.ArtistSample
import com.gesaracino.cithara.library.catalogue.CatalogueState
import com.gesaracino.cithara.repository.DirectoryRepository
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.util.Preferences
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import java.util.function.Function

class LibraryViewModelSavedSectionsTest {
    @get:Rule val instant = InstantTaskExecutorRule()
    private val offline = MutableLiveData(false)
    private val playlists = MutableLiveData(snapshot(emptyList(), settled = false))
    private val genres = MutableLiveData(CatalogueState<Genre>("s", emptyList(), false, true, false, null, 1L))
    private var playlistRefreshes = 0
    private var genreRefreshes = 0
    private fun snapshot(rows: List<Playlist>, settled: Boolean = true, failed: Boolean = false) =
        CatalogueState("s", rows, false, settled, failed, null, if (settled) 1L else null)
    private fun model(): LibraryViewModel = mockStatic(Preferences::class.java).use { prefs ->
        prefs.`when`<String?> { Preferences.getActiveMusicFolderId() }.thenReturn(null)
        LibraryViewModel(mock(Application::class.java), mock(DirectoryRepository::class.java),
            offline, 0,
            Function<Long, LiveData<AlbumSample>> { MutableLiveData() },
            Function<Long, LiveData<ArtistSample>> { MutableLiveData() }, genres, { genreRefreshes++ },
            playlists, { playlistRefreshes++ }, java.util.function.BooleanSupplier { true }, pullEnvironment())
    }
    private fun <T> LiveData<T>.current(): T { var result: T? = null; observeForever { result = it }; return result!! }

    @Test fun savedAndEmptyStatesFollowOneSnapshot() {
        val vm = model()
        assertEquals(SectionState.LOADING, vm.playlistState.current())
        playlists.value = snapshot(listOf(Playlist("a")), failed = true)
        assertEquals(SectionState.DATA_WITH_NOTICE, vm.playlistState.current())
        offline.value = true
        assertEquals(SectionState.DATA, vm.playlistState.current())
        // Deliberate change (OUX-2.01): the last answer was empty (lastSuccessAt set), so offline it is No content.
        playlists.value = snapshot(emptyList())
        assertEquals(SectionState.EMPTY, vm.playlistState.current())
        // Never answered: still the offline text.
        playlists.value = CatalogueState("s", emptyList(), false, true, false, null, null)
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, vm.playlistState.current())
        playlists.value = snapshot(emptyList())
        offline.value = false
        assertEquals(SectionState.EMPTY, vm.playlistState.current())
    }

    @Test fun repeatedSnapshotAndConnectivityValuesDoNotRepeatSectionState() {
        val vm = model()
        val seen = mutableListOf<SectionState>()
        vm.playlistState.observeForever { seen += it }
        playlists.value = snapshot(emptyList(), settled = false)
        offline.value = false
        assertEquals(listOf(SectionState.LOADING), seen)
        playlists.value = snapshot(listOf(Playlist("a")))
        playlists.value = snapshot(listOf(Playlist("a")))
        assertEquals(listOf(SectionState.LOADING, SectionState.DATA), seen)
    }

    @Test fun pullForcesOnlyRequestedCatalogueAndSampleFollowsRows() {
        val vm = model()
        playlists.value = snapshot((1..12).map { Playlist("p$it") })
        val sample = vm.getPlaylistSample(mock(androidx.lifecycle.LifecycleOwner::class.java)).current()
        assertEquals(10, sample.size)
        assertEquals(0, playlistRefreshes)
        vm.refreshPlaylistSample(mock(androidx.lifecycle.LifecycleOwner::class.java))
        assertEquals(1, playlistRefreshes)
        assertEquals(0, genreRefreshes)
        playlists.value = snapshot(emptyList())
        assertTrue(vm.getPlaylistSample(mock(androidx.lifecycle.LifecycleOwner::class.java)).current().isEmpty())
    }
}
