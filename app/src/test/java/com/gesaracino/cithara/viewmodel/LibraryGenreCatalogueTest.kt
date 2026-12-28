package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.album.AlbumSample
import com.gesaracino.cithara.library.artist.ArtistSample
import com.gesaracino.cithara.library.catalogue.CatalogueState
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.repository.DirectoryRepository
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.ui.section.SectionState
import com.gesaracino.cithara.util.Preferences
import java.util.function.Consumer
import java.util.function.Function
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockStatic

class LibraryGenreCatalogueTest {
    @get:Rule val instant = InstantTaskExecutorRule()

    @Test fun sampleUsesSharedRowsAndPullReshufflesAndForces() {
        val genres = (1..40).map { Genre("genre-$it") }
        val catalogue = MutableLiveData(CatalogueState("a", genres, false, true, false, null, 100))
        val playlists = MutableLiveData(CatalogueState("a", emptyList<Playlist>(), false, true, false, null, 100))
        var forces = 0
        val model = mockStatic(Preferences::class.java).use { prefs ->
            prefs.`when`<String?> { Preferences.getActiveMusicFolderId() }.thenReturn(null)
            LibraryViewModel(mock(Application::class.java), mock(DirectoryRepository::class.java),
                MutableLiveData(false), 0,
                Function<Long, LiveData<AlbumSample>> { MutableLiveData() },
                Function<Long, LiveData<ArtistSample>> { MutableLiveData() },
                catalogue, Consumer<Consumer<SyncOutcome>> { forces++ }, playlists, Consumer { }, java.util.function.BooleanSupplier { true }, pullEnvironment())
        }
        val owner = mock(LifecycleOwner::class.java)
        var sample = emptyList<Genre>()
        var state: SectionState? = null
        model.getGenreSample(owner).observeForever { sample = it }
        model.genreState.observeForever { state = it }
        assertEquals(15, sample.size)
        assertEquals(SectionState.DATA, state)
        assertEquals(0, forces)
        val original = sample.map { it.genre }
        model.refreshGenreSample(owner)
        assertEquals(1, forces)
        assertNotEquals(original, sample.map { it.genre })
        catalogue.value = CatalogueState("a", emptyList(), false, true, false, null, 101)
        assertEquals(SectionState.EMPTY, state)
    }
}
