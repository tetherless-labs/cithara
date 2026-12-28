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
import com.gesaracino.cithara.util.Preferences
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic
import java.util.function.Function

class LibraryViewModelPlaylistDeleteTest {
    @get:Rule val instant = InstantTaskExecutorRule()
    private fun state(rows: List<Playlist>) = CatalogueState("s", rows, false, true, false, null, 1L)
    @Test fun deletionIsReflectedBySharedSnapshotWithoutAnotherFetch() {
        val source = MutableLiveData(state(listOf(Playlist("a"), Playlist("b"))))
        var refreshes = 0
        val model = mockStatic(Preferences::class.java).use { prefs ->
            prefs.`when`<String?> { Preferences.getActiveMusicFolderId() }.thenReturn(null)
            LibraryViewModel(mock(Application::class.java), mock(DirectoryRepository::class.java),
                MutableLiveData(false), 0, Function<Long, LiveData<AlbumSample>> { MutableLiveData() },
                Function<Long, LiveData<ArtistSample>> { MutableLiveData() },
                MutableLiveData(CatalogueState<Genre>("s", emptyList(), false, true, false, null, 1L)), {}, source, { refreshes++ }, java.util.function.BooleanSupplier { true }, pullEnvironment())
        }
        var ids = emptyList<String>()
        model.getPlaylistSample(mock(androidx.lifecycle.LifecycleOwner::class.java)).observeForever { ids = it.map(Playlist::id) }
        assertEquals(setOf("a", "b"), ids.toSet())
        source.value = state(listOf(Playlist("a")))
        assertEquals(listOf("a"), ids)
        assertEquals(0, refreshes)
    }
}
