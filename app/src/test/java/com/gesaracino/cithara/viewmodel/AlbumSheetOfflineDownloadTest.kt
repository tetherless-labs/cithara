package com.gesaracino.cithara.viewmodel

import android.app.Application
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import com.gesaracino.cithara.R
import com.gesaracino.cithara.repository.AlbumRepository
import com.gesaracino.cithara.repository.ArtistRepository
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.ui.itemmenu.DownloadAllNotice
import com.gesaracino.cithara.util.ArtistDownload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.whenever
import java.util.function.Consumer

/**
 * R2-3: opening the album options sheet sends no `getAlbum` while the app is offline, and "Download"
 * on an album or an artist does not wait for the server: it queues what is saved at once.
 */
class AlbumSheetOfflineDownloadTest {
    @get:Rule
    val instantTaskExecutorRule = InstantTaskExecutorRule()

    private val application = mock(Application::class.java)
    private val saved = listOf(Child("t1"), Child("t2"))

    private fun viewModel(albums: AlbumRepository, offline: Boolean) =
        AlbumBottomSheetViewModel(application, mock(ArtistRepository::class.java), albums, { offline }).also {
            it.album = AlbumID3(id = "al1", name = "Album")
        }

    @Test
    fun offlineOpeningTheSheetSendsNoAlbumRequestAndPostsTheSavedTracks() {
        val albums = mock(AlbumRepository::class.java)
        whenever(albums.getAlbumTracks(eq("al1"), eq(true))).thenCallRealMethod()
        whenever(albums.getSavedAlbumTracks(eq("al1"), any(), any())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            (it.arguments[1] as Consumer<List<Child>>).accept(saved)
        }

        val tracks = viewModel(albums, offline = true).albumTracks

        assertEquals(saved, tracks.value)
        // The request is `getAlbumTracks(id)` (and the callback form behind it): neither was called.
        verify(albums, never()).getAlbumTracks(eq("al1"))
        verify(albums, never()).getAlbumTracks(eq("al1"), any<Consumer<List<Child>>>())
        verify(albums, never()).getAlbumTracks(eq("al1"), any<Consumer<List<Child>>>(), any())
    }

    @Test
    fun offlineWithNothingSavedPostsAnEmptyListInsteadOfWaiting() {
        val albums = mock(AlbumRepository::class.java)
        whenever(albums.getAlbumTracks(eq("al1"), eq(true))).thenCallRealMethod()
        whenever(albums.getSavedAlbumTracks(eq("al1"), any(), any())).thenAnswer { (it.arguments[2] as Runnable).run() }

        val tracks = viewModel(albums, offline = true).albumTracks

        assertNotNull("posted, so Download can say nothing is saved", tracks.value)
        assertTrue(tracks.value!!.isEmpty())
    }

    @Test
    fun onlineTheSheetAsksTheServerAsBefore() {
        val albums = mock(AlbumRepository::class.java)
        whenever(albums.getAlbumTracks(eq("al1"), eq(false))).thenCallRealMethod()

        viewModel(albums, offline = false).albumTracks

        // The request (which falls back to the saved tracks by itself), not the saved-only read.
        verify(albums).getAlbumTracks(eq("al1"))
        verify(albums, never()).getSavedAlbumTracks(any(), any(), any())
    }

    @Test
    fun anArtistDownloadOfflineQueuesTheSavedSongsWithNoRequest() {
        val artists = mock(ArtistRepository::class.java)
        whenever(artists.getSavedArtistSongs(eq("ar1"), isNull(), eq(0), any(), any())).thenAnswer {
            @Suppress("UNCHECKED_CAST")
            (it.arguments[3] as Consumer<List<Child>>).accept(saved)
        }
        var songs: List<Child>? = null

        ArtistDownload.loadSongs(offline = true, artistId = "ar1", repository = artists, onSongs = { songs = it }, onNone = { error("saved songs expected") })

        assertEquals(saved, songs)
        verify(artists, never()).getArtistAllSongs(any(), any())
    }

    @Test
    fun anArtistDownloadOfflineWithNothingSavedSaysSo() {
        val artists = mock(ArtistRepository::class.java)
        whenever(artists.getSavedArtistSongs(eq("ar1"), isNull(), eq(0), any(), any())).thenAnswer { (it.arguments[4] as Runnable).run() }
        var none = false

        ArtistDownload.loadSongs(offline = true, artistId = "ar1", repository = artists, onSongs = { error("none saved") }, onNone = { none = true })

        assertTrue(none)
        assertEquals(R.string.section_offline_nothing_saved, ArtistDownload.noSongsText(offline = true))
        assertEquals(R.string.artist_download_load_failed, ArtistDownload.noSongsText(offline = false))
    }

    @Test
    fun anArtistDownloadOnlineAsksTheServerAndReportsAFailureAsNone() {
        val artists = mock(ArtistRepository::class.java)
        val callback = argumentCaptor<ArtistRepository.ArtistSongsCallback>()
        var got: List<Child>? = null
        var none = false

        ArtistDownload.loadSongs(offline = false, artistId = "ar1", repository = artists, onSongs = { got = it }, onNone = { none = true })

        verify(artists).getArtistAllSongs(eq("ar1"), callback.capture())
        verify(artists, never()).getSavedArtistSongs(any(), any(), any(), any(), any())
        callback.firstValue.onSongsCollected(saved)
        assertEquals(saved, got)
        callback.firstValue.onFailed(emptyList())
        assertTrue(none)
    }

    @Test
    fun aDownloadTapWithNothingToQueueSaysWhyInsteadOfDoingNothing() {
        assertEquals(R.string.artist_bottom_sheet_loading_tracks, DownloadAllNotice.noSongs(loading = true, offline = true))
        assertEquals(R.string.section_offline_nothing_saved, DownloadAllNotice.noSongs(loading = false, offline = true))
        assertEquals(R.string.album_tracks_load_failed, DownloadAllNotice.noSongs(loading = false, offline = false))
    }
}
