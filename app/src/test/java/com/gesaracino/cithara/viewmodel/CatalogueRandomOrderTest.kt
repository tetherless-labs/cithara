package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.album.AlbumCatalogueSource
import com.gesaracino.cithara.library.album.AlbumCatalogueUiState
import com.gesaracino.cithara.library.artist.ArtistCatalogueSource
import com.gesaracino.cithara.library.artist.ArtistCatalogueUiState
import com.gesaracino.cithara.library.catalogue.CatalogueState
import com.gesaracino.cithara.library.sync.RefreshOrigin
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Genre
import com.gesaracino.cithara.testutil.MainDispatcherRule
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import java.util.function.Consumer

/**
 * The Random order of the Albums, Artists and Genres catalogues (OUX-2.11): a view model keeps one
 * seed, so the same rows (again, in another order, or as new objects) give the same order, only a
 * new pick of Random changes it, and the list it is given is never changed.
 */
class CatalogueRandomOrderTest {
    @get:Rule(order = 0) val instantTaskExecutorRule = InstantTaskExecutorRule()
    @get:Rule(order = 1) val mainDispatcherRule = MainDispatcherRule()

    private val application = mock(Application::class.java)

    private val albumSource = object : AlbumCatalogueSource {
        override fun observeCatalogue(reload: Flow<Unit>): Flow<AlbumCatalogueUiState> = emptyFlow()
        override suspend fun refreshCatalogue(force: Boolean, origin: RefreshOrigin): SyncOutcome = SyncOutcome.Success
    }
    private val artistSource = object : ArtistCatalogueSource {
        override fun observeArtistIndex(reload: Flow<Unit>): Flow<ArtistCatalogueUiState> = emptyFlow()
        override suspend fun refreshArtistIndex(force: Boolean, origin: RefreshOrigin): SyncOutcome = SyncOutcome.Success
    }

    private fun albumModel() = AlbumCatalogueViewModel(application, albumSource, MutableStateFlow(false), "a", mapOf("a" to 1L), null, 0L, pullEnvironment())
    private fun artistModel() = ArtistCatalogueViewModel(application, artistSource, MutableStateFlow(false), 0L, "a", mapOf("a" to 1L), null, pullEnvironment())
    private fun genreModel() = GenreCatalogueViewModel(
        application,
        MutableLiveData<CatalogueState<Genre>>(),
        MutableLiveData(false),
        { _: Consumer<SyncOutcome> -> },
    )

    private fun albums() = (1..40).map { AlbumID3().apply { id = "album-%02d".format(it) } }
    private fun artists() = (1..40).map { ArtistID3().apply { id = "artist-%02d".format(it) } }
    private fun genres() = (1..40).map { Genre("genre-%02d".format(it)) }

    @Test
    fun albumsKeepTheirRandomOrderForTheSameRowsInAnyOrderAndAsNewObjects() {
        val model = albumModel()
        val first = model.randomOrder(albums()).map { it.id }

        assertEquals(first, model.randomOrder(albums()).map { it.id })
        assertEquals(first, model.randomOrder(albums().reversed()).map { it.id })
        assertEquals(albums().map { it.id }.toSet(), first.toSet())
        assertNotEquals(albums().map { it.id }, first)
    }

    @Test
    fun albumsGetAnotherOrderOnlyWhenRandomIsPickedAgain() {
        val model = albumModel()
        val first = model.randomOrder(albums()).map { it.id }
        model.reshuffle()
        val second = model.randomOrder(albums()).map { it.id }

        assertNotEquals(first, second)
        assertEquals(second, model.randomOrder(albums()).map { it.id })
    }

    @Test
    fun albumsAreNotChangedByTheShuffle() {
        val input = albums()
        val before = input.map { it.id }

        albumModel().randomOrder(input)

        assertEquals(before, input.map { it.id })
    }

    @Test
    fun artistsKeepTheirRandomOrderChangeItOnReshuffleAndAreNotChanged() {
        val model = artistModel()
        val input = artists()
        val before = input.map { it.id }
        val first = model.randomOrder(input).map { it.id }

        assertEquals(before, input.map { it.id })
        assertEquals(first, model.randomOrder(artists().reversed()).map { it.id })
        assertNotEquals(before, first)
        model.reshuffle()
        assertNotEquals(first, model.randomOrder(artists()).map { it.id })
    }

    @Test
    fun genresKeepTheirRandomOrderChangeItOnReshuffleAndAreNotChanged() {
        val model = genreModel()
        val input = genres()
        val before = input.map { it.genre }
        val first = model.randomOrder(input).map { it.genre }

        assertEquals(before, input.map { it.genre })
        assertEquals(first, model.randomOrder(genres().reversed()).map { it.genre })
        assertNotEquals(before, first)
        model.reshuffle()
        assertNotEquals(first, model.randomOrder(genres()).map { it.genre })
    }

    @Test
    fun anEmptyOrMissingListGivesAnEmptyList() {
        assertTrue(albumModel().randomOrder(emptyList()).isEmpty())
        assertTrue(RandomOrder.shuffled<String>(null, 1L, compareBy { it }).isEmpty())
    }
}
