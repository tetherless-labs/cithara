package com.gesaracino.cithara.core.search

import com.gesaracino.cithara.database.dao.DownloadDao
import com.gesaracino.cithara.database.library.dao.LibraryAlbumDao
import com.gesaracino.cithara.database.library.dao.LibraryArtistDao
import com.gesaracino.cithara.database.library.entity.LibraryArtistEntity
import com.gesaracino.cithara.model.Download
import com.gesaracino.cithara.repository.PlaylistRepository
import com.gesaracino.cithara.repository.SearchingRepository
import com.gesaracino.cithara.subsonic.models.Playlist
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * What the suggestion list shows offline (OUX-3.01, P3-A-06): the real mapping of
 * `SearchSuggestionSource.offline`, from the saved artists and albums, the downloaded songs and the
 * saved playlists, with no request to the server.
 */
class SearchSuggestionSourceOfflineTest {
    private val searching = mock<SearchingRepository>()
    private val playlists = mock<PlaylistRepository>()
    private val artistDao = mock<LibraryArtistDao>()
    private val albumDao = mock<LibraryAlbumDao>()
    private val downloadDao = mock<DownloadDao>()

    private fun source(server: String? = "srv") = SearchSuggestionSource(
        searching, playlists, { server }, { artistDao }, { albumDao }, { downloadDao },
    )

    private fun download(id: String, title: String, artist: String) =
        Download(id, serverId = "srv", downloadState = 1).also {
            it.title = title
            it.artist = artist
        }

    @Test
    fun theDownloadedSongsAppearAsSongSuggestionsWithNoRequest() = runTest {
        whenever(downloadDao.searchCompletedSync(any(), any(), any()))
            .thenReturn(listOf(download("s1", "Foo Song", "Singer")))
        whenever(playlists.cachedPlaylistsSync()).thenReturn(emptyList())
        stubEmptyAlbumsAndArtists()

        val rows = source().offline("foo")

        assertEquals(listOf(SuggestionType.SONG), rows.map { it.type })
        assertEquals("Foo Song", rows.single().title)
        assertEquals("Singer", rows.single().detail)
        assertEquals("s1", rows.single().id)
        verify(searching, never()).typedSuggestionsCall(any())
    }

    @Test
    fun savedArtistsAndMatchingPlaylistsAreListedWithTheSongs() = runTest {
        whenever(downloadDao.searchCompletedSync(any(), any(), any()))
            .thenReturn(listOf(download("s1", "Foo Song", "Singer")))
        whenever(playlists.cachedPlaylistsSync()).thenReturn(listOf(Playlist("p1", "Foo mix", 0, null)))
        stubEmptyAlbums()
        stubArtists(listOf(LibraryArtistEntity("srv", "a1", "Foo Fighters", null, 3, null, 0L)))

        val rows = source().offline("foo")

        assertEquals(
            listOf(SuggestionType.ARTIST, SuggestionType.SONG, SuggestionType.PLAYLIST),
            rows.map { it.type },
        )
    }

    @Test
    fun withNoActiveServerNothingIsRead() = runTest {
        whenever(playlists.cachedPlaylistsSync()).thenReturn(emptyList())

        val rows = source(server = null).offline("foo")

        assertEquals(emptyList<SearchSuggestion>(), rows)
        verify(downloadDao, never()).searchCompletedSync(any(), any(), any())
    }

    private fun stubEmptyAlbumsAndArtists() {
        stubEmptyAlbums()
        stubArtists(emptyList())
    }

    private fun stubEmptyAlbums() {
        albumDao.stub { onBlocking { searchByName(any(), any(), any()) } doReturn emptyList() }
    }

    private fun stubArtists(rows: List<LibraryArtistEntity>) {
        artistDao.stub { onBlocking { searchByName(any(), any(), any()) } doReturn rows }
    }
}
