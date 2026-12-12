package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.MutableLiveData
import com.gesaracino.cithara.library.artist.AlbumsState
import com.gesaracino.cithara.library.artist.ArtistDetail
import com.gesaracino.cithara.library.artist.ArtistLibraryRepository
import com.gesaracino.cithara.repository.AlbumRepository
import com.gesaracino.cithara.repository.ArtistRepository
import com.gesaracino.cithara.repository.FavoriteRepository
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.testutil.noSavedArtistExtras
import com.gesaracino.cithara.ui.section.SectionState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever

/**
 * Albums and Appears on follow the section rule (`SectionAvailability`), from the one artist load:
 * `AlbumsState.LOADING` is "not finished", `AVAILABLE` "answered", `UNAVAILABLE` "failed", and
 * `REMOVED` still reaches the page, which closes itself.
 */
class ArtistPageAlbumsSectionTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private class Owner : LifecycleOwner {
        private val registry = LifecycleRegistry.createUnsafe(this).also { it.currentState = Lifecycle.State.STARTED }
        override val lifecycle: Lifecycle get() = registry
    }

    // Each artist load gets its own flow, as in the app; the test drives the latest one.
    private var detail = MutableLiveData<ArtistDetail>()
    private val library = mock(ArtistLibraryRepository::class.java).also { repo ->
        whenever(repo.artistDetailLiveData(any())).thenAnswer { MutableLiveData<ArtistDetail>().also { detail = it } }
    }
    private val offline = MutableLiveData(false)

    private val viewModel = ArtistPageViewModel(
        mock(Application::class.java), mock(AlbumRepository::class.java), mock(ArtistRepository::class.java),
        mock(FavoriteRepository::class.java), { library }, { noSavedArtistExtras() }, offline, 0L,
    )

    private val artist = ArtistID3(id = "r1", name = "Artist r1")
    private val albums = mutableListOf<SectionState>()
    private val appearsOn = mutableListOf<SectionState>()
    private val removed = mutableListOf<AlbumsState?>()

    private fun showPage() {
        viewModel.setArtist(artist)
        viewModel.fetchCategorizedAlbums(Owner())
        viewModel.albumsSectionState.observeForever { albums += it }
        viewModel.appearsOnSectionState.observeForever { appearsOn += it }
        viewModel.albumsState.observeForever { removed += it }
    }

    private fun own(id: String) = AlbumID3(id = id, name = id, artistId = "r1", year = 2000)
    private fun other(id: String) = AlbumID3(id = id, name = id, artistId = "someone else", year = 2001)

    private fun emit(state: AlbumsState, vararg list: AlbumID3) {
        detail.value = ArtistDetail(artist, list.toList(), state)
    }

    @Test
    fun thePageStartsLoadingOnline() {
        showPage()

        assertEquals(SectionState.LOADING, albums.last())
        assertEquals(SectionState.LOADING, appearsOn.last())
    }

    @Test
    fun loadingWithNothingCachedStaysLoading() {
        showPage()

        emit(AlbumsState.LOADING)

        assertEquals(SectionState.LOADING, albums.last())
        assertEquals(SectionState.LOADING, appearsOn.last())
    }

    @Test
    fun anAvailableArtistWithOwnAlbumsIsDataAndAppearsOnIsNoContent() {
        showPage()

        emit(AlbumsState.AVAILABLE, own("a1"), own("a2"))

        assertEquals(SectionState.DATA, albums.last())
        assertEquals("never hidden for being empty", SectionState.EMPTY, appearsOn.last())
    }

    @Test
    fun anAvailableArtistWithOnlyAlbumsItAppearsOnHasNoContentForAlbums() {
        showPage()

        emit(AlbumsState.AVAILABLE, other("x1"))

        assertEquals(SectionState.EMPTY, albums.last())
        assertEquals(SectionState.DATA, appearsOn.last())
    }

    @Test
    fun anAvailableArtistWithNoAlbumsAtAllIsNoContentForBoth() {
        showPage()

        emit(AlbumsState.AVAILABLE)

        assertEquals(SectionState.EMPTY, albums.last())
        assertEquals(SectionState.EMPTY, appearsOn.last())
    }

    @Test
    fun anUnavailableArtistOnlineIsCouldntUpdateForBoth() {
        showPage()

        emit(AlbumsState.UNAVAILABLE)

        assertEquals(SectionState.NOTICE_ONLY, albums.last())
        assertEquals(SectionState.NOTICE_ONLY, appearsOn.last())
    }

    @Test
    fun anUnavailableArtistWithSavedAlbumsShowsThemAsSavedOnlyOfflineAndOnline() {
        showPage()
        offline.value = true

        detail.value = ArtistDetail(artist, emptyList(), AlbumsState.UNAVAILABLE, listOf(own("a1"), own("a2")))

        assertEquals(SectionState.DATA_SAVED_ONLY, albums.last())
        assertEquals("Appears on has no saved copy: unchanged", SectionState.UNAVAILABLE_OFFLINE, appearsOn.last())
        assertEquals(listOf("a1", "a2"), viewModel.mapOfAlbums.value!!.values.flatten().mapNotNull { it.id }.sorted())

        offline.value = false
        assertEquals("a part of the artist's albums says so also online", SectionState.DATA_SAVED_ONLY, albums.last())
    }

    @Test
    fun theSavedAlbumsGiveWayToTheArtistsOwnListOnceItIsFetched() {
        showPage()
        offline.value = true
        detail.value = ArtistDetail(artist, emptyList(), AlbumsState.UNAVAILABLE, listOf(own("a1")))
        assertEquals(SectionState.DATA_SAVED_ONLY, albums.last())

        offline.value = false
        emit(AlbumsState.AVAILABLE, own("a1"), own("a2"))

        assertEquals(SectionState.DATA, albums.last())
    }

    @Test
    fun anUnavailableArtistWithNoSavedAlbumsKeepsTheOfflineText() {
        showPage()
        offline.value = true

        detail.value = ArtistDetail(artist, emptyList(), AlbumsState.UNAVAILABLE, emptyList())

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, albums.last())
    }

    @Test
    fun anUnavailableArtistOfflineIsOfflineForBoth() {
        showPage()
        offline.value = true

        emit(AlbumsState.UNAVAILABLE)

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, albums.last())
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, appearsOn.last())
    }

    @Test
    fun anArtistNeverOpenedOnlineAndSeenOfflineIsOfflineBeforeAnyAnswer() {
        showPage()

        offline.value = true

        assertEquals(SectionState.UNAVAILABLE_OFFLINE, albums.last())
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, appearsOn.last())
    }

    @Test
    fun anAvailableArtistOfflineShowsItsSavedAlbumsAlone() {
        showPage()
        offline.value = true

        emit(AlbumsState.AVAILABLE, own("a1"), other("x1"))

        assertEquals("the toolbar says Offline already", SectionState.DATA, albums.last())
        assertEquals(SectionState.DATA, appearsOn.last())
    }

    @Test
    fun anAvailableArtistOfflineWithNoAlbumsIsOffline() {
        showPage()
        offline.value = true

        emit(AlbumsState.AVAILABLE)

        // The rule (SectionAvailability): no data and offline is the offline message, whatever the last load said.
        assertEquals(SectionState.UNAVAILABLE_OFFLINE, albums.last())
    }

    @Test
    fun aRetryAfterAFailureIsLoadingAgain() {
        showPage()
        emit(AlbumsState.UNAVAILABLE)

        emit(AlbumsState.LOADING)

        assertEquals(SectionState.LOADING, albums.last())
        assertEquals(SectionState.LOADING, appearsOn.last())
    }

    @Test
    fun theAlbumsComeAfterAFailedAttemptWhenTheArtistIsFetched() {
        showPage()
        emit(AlbumsState.UNAVAILABLE)

        emit(AlbumsState.AVAILABLE, own("a1"))

        assertEquals(SectionState.DATA, albums.last())
    }

    @Test
    fun aRemovedArtistStillReachesThePageSoItCanCloseItself() {
        showPage()

        emit(AlbumsState.REMOVED)

        assertEquals(AlbumsState.REMOVED, removed.last())
    }

    @Test
    fun theNextArtistStartsLoadingWhateverTheLastOneShowed() {
        showPage()
        emit(AlbumsState.AVAILABLE, own("a1"), other("x1"))
        assertEquals(SectionState.DATA, albums.last())

        viewModel.setArtist(ArtistID3(id = "r2", name = "Artist r2"))
        viewModel.fetchCategorizedAlbums(Owner())

        assertEquals(SectionState.LOADING, albums.last())
        assertEquals(SectionState.LOADING, appearsOn.last())
        assertEquals("a REMOVED left by another artist would close this one", null, removed.last())
    }
}
