package com.gesaracino.cithara.service

import android.app.PendingIntent
import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.repository.AutomotiveRepository
import com.gesaracino.cithara.ui.activity.MainActivity
import com.gesaracino.cithara.util.ConstantsAA
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.Mockito.never
import org.mockito.Mockito.verify
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf

/** What the car shows when the server can't be reached or nobody is signed in. */
@RunWith(AndroidJUnit4::class)
class MediaLibrarySessionCallbackFallbackTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repository = mock<AutomotiveRepository>()
    private val openApp = mock<PendingIntent>()

    private val session = mock<MediaSession>()

    private var signedIn = true
    private var connected = true
    private var unreachable = false
    private var rechecks = 0
    private var serverName: String? = "Home server"

    private val callback by lazy {
        MediaLibrarySessionCallback(
            context,
            mock(),
            repository,
            CarBrowseInputs(
                isSignedIn = { signedIn },
                isDeviceConnected = { connected },
                serverName = { serverName },
                openAppIntent = { openApp },
                executor = MoreExecutors.directExecutor(),
                isServerUnreachable = { unreachable },
                recheckServer = { rechecks++ },
            )
        )
    }

    private fun song(id: String) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setIsBrowsable(false).setIsPlayable(true).build())
        .build()

    private fun albumsReturn(future: ListenableFuture<LibraryResult<ImmutableList<MediaItem>>>) {
        whenever(repository.getAlbums(anyString(), anyString(), anyInt())).thenReturn(future)
    }

    private fun browse(id: String): LibraryResult<ImmutableList<MediaItem>> =
        callback.onGetChildren(mock(), mock(), id, 0, Int.MAX_VALUE, null).get()

    private fun search(query: String): LibraryResult<ImmutableList<MediaItem>> =
        callback.onGetSearchResult(mock(), mock(), query, 0, Int.MAX_VALUE, null).get()

    /** The row is the Downloads section; [message] is the heading the car shows above it. */
    private fun assertMessageRow(result: LibraryResult<ImmutableList<MediaItem>>, message: String) {
        assertEquals(LibraryResult.RESULT_SUCCESS, result.resultCode)
        val rows = result.value!!
        assertEquals(1, rows.size)
        val row = rows[0]
        assertEquals(ConstantsAA.DOWNLOADED_ID, row.mediaId)
        assertEquals(context.getString(R.string.download_title_section), row.mediaMetadata.title.toString())
        assertEquals(message, row.mediaMetadata.extras!!.getString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE))
        val subtitle = context.getString(R.string.aa_downloads_still_work)
        assertEquals(subtitle, row.mediaMetadata.subtitle.toString())
        assertEquals(subtitle, row.mediaMetadata.artist.toString())
        assertEquals(true, row.mediaMetadata.isBrowsable)
        assertEquals(false, row.mediaMetadata.isPlayable)
        assertEquals(
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            row.mediaMetadata.extras!!.getInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE)
        )
        assertEquals(
            MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            row.mediaMetadata.extras!!.getInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM)
        )
        assertTrue(row.mediaMetadata.artworkUri.toString().endsWith("/${R.drawable.ic_aa_downloaded}"))
    }

    private fun assertSignInScreen(result: LibraryResult<ImmutableList<MediaItem>>) {
        assertEquals(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, result.resultCode)
        val error = result.sessionError!!
        assertEquals(context.getString(R.string.aa_sign_in_message), error.message)
        assertEquals(
            context.getString(R.string.aa_open_app_action),
            error.extras.getString(MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_LABEL_COMPAT)
        )
        @Suppress("DEPRECATION")
        val intent = error.extras.getParcelable<PendingIntent>(MediaConstants.EXTRAS_KEY_ERROR_RESOLUTION_ACTION_INTENT_COMPAT)
        assertSame(openApp, intent)
    }

    @Test
    fun aFailedRequestShowsTheMessageRowWithTheServerName() {
        albumsReturn(Futures.immediateFailedFuture(java.io.IOException("timeout")))

        assertMessageRow(browse(ConstantsAA.ALBUMS_ID), context.getString(R.string.offline_sheet_server_title, "Home server"))
    }

    @Test
    fun aFailedRequestWithoutAServerNameShowsTheNoNameTitle() {
        serverName = null
        albumsReturn(Futures.immediateFailedFuture(java.io.IOException("timeout")))

        assertMessageRow(browse(ConstantsAA.ALBUMS_ID), context.getString(R.string.offline_sheet_server_title_no_server))
    }

    @Test
    fun anErrorAnswerShowsTheMessageRow() {
        albumsReturn(Futures.immediateFuture(LibraryResult.ofError(SessionError(SessionError.ERROR_IO, "HTTP 500"))))

        assertMessageRow(browse(ConstantsAA.ALBUMS_ID), context.getString(R.string.offline_sheet_server_title, "Home server"))
    }

    @Test
    fun anEmptyAnswerIsAnEmptyList() {
        albumsReturn(Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(), null)))

        val result = browse(ConstantsAA.ALBUMS_ID)

        assertEquals(LibraryResult.RESULT_SUCCESS, result.resultCode)
        assertTrue(result.value!!.isEmpty())
    }

    @Test
    fun anAnswerWithItemsIsUnchanged() {
        val answer = LibraryResult.ofItemList(ImmutableList.of(song("al1"), song("al2")), null)
        albumsReturn(Futures.immediateFuture(answer))

        assertSame(answer, browse(ConstantsAA.ALBUMS_ID))
    }

    @Test
    fun noNetworkShowsTheMessageRowWithoutCallingTheServerForWhatIsNotSaved() {
        connected = false

        assertMessageRow(browse(ConstantsAA.GENRES_ID), context.getString(R.string.offline_sheet_network_title))
        verify(repository, never()).getGenres(anyString())
    }

    @Test
    fun anUnreachableServerShowsTheMessageRowAtOnceForWhatIsNotSaved() {
        unreachable = true

        assertMessageRow(browse(ConstantsAA.GENRES_ID), context.getString(R.string.offline_sheet_server_title, "Home server"))
        verify(repository, never()).getGenres(anyString())
        assertEquals("the unreachable mark is checked once", 1, rechecks)
    }

    @Test
    fun noNetworkAsksTheRepositoryForTheSavedAlbums() {
        connected = false
        val saved = LibraryResult.ofItemList(ImmutableList.of(song("al1"), song("al2")), null)
        albumsReturn(Futures.immediateFuture(saved))

        assertEquals(listOf("al1", "al2"), browse(ConstantsAA.ALBUMS_ID).value!!.map { it.mediaId })
    }

    @Test
    fun anUnreachableServerAsksTheRepositoryForTheSavedPlaylists() {
        unreachable = true
        whenever(repository.getPlaylists(anyString()))
            .thenReturn(Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(song("pl1")), null)))

        assertEquals(listOf("pl1"), browse(ConstantsAA.PLAYLIST_ID).value!!.map { it.mediaId })
    }

    @Test
    fun nothingSavedOfferedOfflineShowsTheMessageRowThatOpensDownloads() {
        connected = false
        albumsReturn(Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(), null)))

        assertMessageRow(browse(ConstantsAA.ALBUMS_ID), context.getString(R.string.offline_sheet_network_title))

        connected = true
        unreachable = true
        assertMessageRow(browse(ConstantsAA.ALBUMS_ID), context.getString(R.string.offline_sheet_server_title, "Home server"))
    }

    @Test
    fun onlineAnEmptyListStaysAnEmptyList() {
        // only offline does an empty list mean "nothing saved"
        albumsReturn(Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(), null)))

        assertTrue(browse(ConstantsAA.ALBUMS_ID).value!!.isEmpty())
    }

    private fun songRow(id: String) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setExtras(android.os.Bundle().apply { putString("id", id); putString("type", "music") })
                .build()
        )
        .build()

    private fun statusOf(item: MediaItem): Long? =
        item.mediaMetadata.extras!!.takeIf { it.containsKey(MediaConstants.EXTRAS_KEY_DOWNLOAD_STATUS) }
            ?.getLong(MediaConstants.EXTRAS_KEY_DOWNLOAD_STATUS)

    @Test
    fun songRowsCarryTheDownloadStatus() {
        whenever(repository.getPlaylistSongs("pl1")).thenReturn(
            Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(songRow("s1"), songRow("s2")), null))
        )
        whenever(repository.downloadedIds(listOf("s1", "s2"))).thenReturn(setOf("s1"))

        val rows = browse(ConstantsAA.PLAYLIST_ID + "pl1").value!!

        assertEquals(MediaConstants.EXTRAS_VALUE_STATUS_DOWNLOADED, statusOf(rows[0]))
        assertEquals(MediaConstants.EXTRAS_VALUE_STATUS_NOT_DOWNLOADED, statusOf(rows[1]))
    }

    @Test
    fun theRowsThatAreNotSongsAreLeftWithoutAStatus() {
        albumsReturn(Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(song("al1")), null)))

        val rows = browse(ConstantsAA.ALBUMS_ID).value!!

        assertEquals(null, rows[0].mediaMetadata.extras?.takeIf { it.containsKey(MediaConstants.EXTRAS_KEY_DOWNLOAD_STATUS) })
        verify(repository, never()).downloadedIds(org.mockito.kotlin.any())
    }

    @Test
    fun offlineSearchAnswersWithTheDownloadedMatchesWithoutCallingTheServer() {
        connected = false
        whenever(repository.searchSaved("Afterglow")).thenReturn(
            Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(songRow("d1")), null))
        )
        whenever(repository.downloadedIds(listOf("d1"))).thenReturn(setOf("d1"))

        val rows = search("Afterglow").value!!

        assertEquals(listOf("d1"), rows.map { it.mediaId })
        assertEquals(MediaConstants.EXTRAS_VALUE_STATUS_DOWNLOADED, statusOf(rows[0]))
        verify(repository, never()).search(anyString(), anyString(), anyString())
    }

    @Test
    fun searchWithAnUnreachableServerAnswersFromDownloadsToo() {
        unreachable = true
        whenever(repository.searchSaved("Afterglow")).thenReturn(
            Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(songRow("d1")), null))
        )

        assertEquals(listOf("d1"), search("Afterglow").value!!.map { it.mediaId })
        verify(repository, never()).search(anyString(), anyString(), anyString())
    }

    @Test
    fun offlineSearchWithNoDownloadedMatchShowsTheMessageRow() {
        connected = false
        whenever(repository.searchSaved("zzz"))
            .thenReturn(Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(), null)))

        assertMessageRow(search("zzz"), context.getString(R.string.offline_sheet_network_title))
    }

    @Test
    fun aFailedOfflineSearchShowsTheMessageRow() {
        unreachable = true
        whenever(repository.searchSaved("zzz")).thenReturn(Futures.immediateFailedFuture(java.io.IOException("db")))

        assertMessageRow(search("zzz"), context.getString(R.string.offline_sheet_server_title, "Home server"))
    }

    // ---- voice offline: the downloaded songs, and what the driver is told otherwise ----

    private fun voiceRequest(query: String) = MediaItem.Builder()
        .setMediaId("")
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery(query).build())
        .build()

    private fun sentErrors(): List<SessionError> {
        val captor = org.mockito.ArgumentCaptor.forClass(SessionError::class.java)
        verify(session, org.mockito.Mockito.atLeast(0)).sendError(captor.capture())
        return captor.allValues
    }

    @Test
    fun voiceOfflinePlaysADownloadedSongWithoutCallingTheServer() {
        unreachable = true
        whenever(repository.searchSaved("Afterglow")).thenReturn(
            Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(songRow("d1")), null))
        )

        val queue = callback.onAddMediaItems(session, mock(), listOf(voiceRequest("Afterglow"))).get()

        assertEquals(listOf("d1"), queue.map { it.mediaId })
        verify(repository, never()).search(anyString(), anyString(), anyString())
        assertTrue(sentErrors().isEmpty())
    }

    @Test
    fun voiceOfflineWithNoDownloadedMatchTellsTheDriverWhyNothingPlays() {
        connected = false
        whenever(repository.searchSaved("Afterglow"))
            .thenReturn(Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(), null)))

        org.junit.Assert.assertThrows(java.util.concurrent.ExecutionException::class.java) {
            callback.onAddMediaItems(session, mock(), listOf(voiceRequest("Afterglow"))).get()
        }

        val error = sentErrors().single()
        assertEquals(SessionError.ERROR_IO, error.code)
        assertEquals(context.getString(R.string.offline_sheet_network_title), error.message)
    }

    @Test
    fun voiceWithAnUnreachableServerNamesTheServerWhenNothingIsDownloaded() {
        unreachable = true
        whenever(repository.searchSaved("Afterglow"))
            .thenReturn(Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(), null)))

        org.junit.Assert.assertThrows(java.util.concurrent.ExecutionException::class.java) {
            callback.onAddMediaItems(session, mock(), listOf(voiceRequest("Afterglow"))).get()
        }

        assertEquals(
            context.getString(R.string.offline_sheet_server_title, "Home server"),
            sentErrors().single().message
        )
    }

    @Test
    fun noNetworkStillBrowsesDownloads() {
        connected = false
        val downloads = LibraryResult.ofItemList(ImmutableList.of(song("d1")), null)
        whenever(repository.downloadedSongs).thenReturn(Futures.immediateFuture(downloads))

        assertEquals(listOf("d1"), browse(ConstantsAA.DOWNLOADED_ID).value!!.map { it.mediaId })
    }

    @Test
    fun aFailureOfDownloadsIsNotReplacedByAnOtherRowToDownloads() {
        whenever(repository.downloadedSongs).thenReturn(Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_IO)))

        assertEquals(SessionError.ERROR_IO, browse(ConstantsAA.DOWNLOADED_ID).resultCode)
    }

    @Test
    fun anAuthenticationFailureShowsTheSignInScreen() {
        albumsReturn(
            Futures.immediateFuture(
                LibraryResult.ofError(SessionError(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, "Wrong username or password"))
            )
        )

        assertSignInScreen(browse(ConstantsAA.ALBUMS_ID))
    }

    @Test
    fun signedOutShowsTheSignInScreenForEveryRequest() {
        signedIn = false

        for (id in listOf(ConstantsAA.ROOT_ID, ConstantsAA.HOME_ID, ConstantsAA.ALBUMS_ID, ConstantsAA.DOWNLOADED_ID)) {
            assertSignInScreen(browse(id))
        }
        verify(repository, never()).getAlbums(anyString(), anyString(), anyInt())
        verify(repository, never()).downloadedSongs
    }

    @Test
    fun signedOutShowsTheSignInScreenForSearch() {
        signedIn = false

        assertSignInScreen(search("adele"))
        verify(repository, never()).search(anyString(), anyString(), anyString())
    }

    @Test
    fun aFailedSearchShowsTheMessageRow() {
        whenever(repository.search(anyString(), anyString(), anyString()))
            .thenReturn(Futures.immediateFailedFuture(java.io.IOException("timeout")))

        assertMessageRow(search("adele"), context.getString(R.string.offline_sheet_server_title, "Home server"))
    }

    @Test
    fun searchWithNoNetworkShowsTheMessageRowWithoutCallingTheServer() {
        connected = false

        assertMessageRow(search("adele"), context.getString(R.string.offline_sheet_network_title))
        verify(repository, never()).search(anyString(), anyString(), anyString())
    }

    @Test
    fun theSignInButtonOpensTheApp() {
        val pendingIntent = CarBrowseInputs.openAppPendingIntent(context)
        val shadow = shadowOf(pendingIntent)

        assertTrue(shadow.isActivityIntent)
        assertEquals(MainActivity::class.java.name, shadow.savedIntent.component!!.className)
        assertEquals(android.content.Intent.ACTION_MAIN, shadow.savedIntent.action)
        assertTrue(shadow.savedIntent.categories.contains(android.content.Intent.CATEGORY_LAUNCHER))
        assertTrue(shadow.flags and PendingIntent.FLAG_IMMUTABLE != 0)
    }
}
