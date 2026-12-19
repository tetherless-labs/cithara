package com.gesaracino.cithara.service

import android.app.PendingIntent
import android.content.Context
import android.os.Bundle
import android.provider.MediaStore
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.repository.AutomotiveRepository
import com.gesaracino.cithara.util.ConstantsAA
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.ArgumentMatchers.anyBoolean
import org.mockito.ArgumentMatchers.anyInt
import org.mockito.ArgumentMatchers.anyString
import org.mockito.ArgumentMatchers.eq
import org.mockito.Mockito.never
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor

/** "Hey Google, play ... on Cithara": playlists and genres by name, and what the driver is told when nothing plays. */
@RunWith(AndroidJUnit4::class)
class MediaLibrarySessionCallbackVoiceFocusTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val repository = mock<AutomotiveRepository>()
    private val session = mock<MediaSession>()
    private val openApp = mock<PendingIntent>()

    private var signedIn = true
    private var connected = true
    private var serverName: String? = "Home server"
    private val posted = mutableListOf<Runnable>()

    /** Collects what is posted to the main thread, so a test can say when it runs. */
    private val mainExecutor = Executor { posted.add(it) }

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
                mainExecutor = mainExecutor,
            )
        )
    }

    @After
    fun dropTheHandler() {
        MediaServiceExtensionRegistry.handler = null
    }

    private fun song(id: String) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(id).setIsBrowsable(false).setIsPlayable(true).build())
        .build()

    private fun listItem(id: String, title: String) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setIsBrowsable(true).setIsPlayable(false).build())
        .build()

    private fun playlist(id: String, name: String) = listItem(ConstantsAA.PLAYLIST_ID + id, name)
    private fun genre(name: String) = listItem(ConstantsAA.GENRES_ID + name, name)

    private fun items(vararg items: MediaItem): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
        Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(items), null))

    private fun failed(): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
        Futures.immediateFailedFuture(java.io.IOException("timeout"))

    private fun errorAnswer(code: Int): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
        Futures.immediateFuture(LibraryResult.ofError(SessionError(code, "error")))

    private fun voiceRequest(
        query: String,
        focus: String? = null,
        playlist: String? = null,
        genre: String? = null,
        title: String? = null,
        artist: String? = null,
        album: String? = null
    ): MediaItem {
        val extras = Bundle().apply {
            focus?.let { putString(MediaStore.EXTRA_MEDIA_FOCUS, it) }
            playlist?.let { putString(MediaStore.EXTRA_MEDIA_PLAYLIST, it) }
            genre?.let { putString(MediaStore.EXTRA_MEDIA_GENRE, it) }
            title?.let { putString(MediaStore.EXTRA_MEDIA_TITLE, it) }
            artist?.let { putString(MediaStore.EXTRA_MEDIA_ARTIST, it) }
            album?.let { putString(MediaStore.EXTRA_MEDIA_ALBUM, it) }
        }
        return MediaItem.Builder()
            .setMediaId("")
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setSearchQuery(query).setExtras(extras).build())
            .build()
    }

    private val playlistFocus = MediaStore.Audio.Playlists.ENTRY_CONTENT_TYPE
    private val genreFocus = MediaStore.Audio.Genres.ENTRY_CONTENT_TYPE

    private fun play(request: MediaItem): List<MediaItem> =
        callback.onAddMediaItems(session, mock(), listOf(request)).get()

    private fun playFails(request: MediaItem) {
        assertThrows(ExecutionException::class.java) {
            callback.onSetMediaItems(session, mock(), listOf(request), C.INDEX_UNSET, C.TIME_UNSET).get()
        }
    }

    private fun searchReturns(vararg matches: MediaItem) {
        whenever(repository.search(anyString(), anyString(), anyString())).thenReturn(items(*matches))
    }

    private fun playlistsReturn(vararg playlists: MediaItem) {
        whenever(repository.getPlaylists(anyString())).thenReturn(items(*playlists))
    }

    private fun genresReturn(vararg genres: MediaItem) {
        whenever(repository.getGenres(anyString())).thenReturn(items(*genres))
    }

    /** The errors the session was sent, once the main thread has run. */
    private fun sentErrors(): List<SessionError> {
        posted.toList().also { posted.clear() }.forEach { it.run() }
        val captor = ArgumentCaptor.forClass(SessionError::class.java)
        verify(session, org.mockito.Mockito.atLeast(0)).sendError(captor.capture())
        return captor.allValues
    }

    private fun assertNothingFoundFor(query: String) {
        val errors = sentErrors()
        assertEquals(1, errors.size)
        assertEquals(SessionError.ERROR_NOT_SUPPORTED, errors[0].code)
        assertEquals(context.getString(R.string.search_suggestion_no_results, query), errors[0].message)
        assertTrue(errors[0].message.contains(query))
    }

    // ── playlists ──

    @Test
    fun playlistFocusPlaysThePlaylistWithThatName() {
        playlistsReturn(playlist("p1", "Workout"), playlist("p2", "Road Trip"))
        val songs = listOf(song("s1"), song("s2"))
        whenever(repository.getPlaylistSongs("p2")).thenReturn(items(*songs.toTypedArray()))

        val queue = play(voiceRequest("road trip", playlistFocus, playlist = "Road Trip"))

        assertEquals(songs, queue)
        verify(repository, never()).search(anyString(), anyString(), anyString())
        assertTrue(sentErrors().isEmpty())
    }

    @Test
    fun playlistFocusFallsBackToTheQueryWhenThereIsNoName() {
        playlistsReturn(playlist("p1", "Workout"))
        whenever(repository.getPlaylistSongs("p1")).thenReturn(items(song("s1")))

        assertEquals(listOf(song("s1")), play(voiceRequest("workout", playlistFocus)))
    }

    @Test
    fun playlistFocusAcceptsANameThatOnlyContainsTheQuery() {
        playlistsReturn(playlist("p1", "Workout"), playlist("p2", "Música de carretera"))
        whenever(repository.getPlaylistSongs("p2")).thenReturn(items(song("s1")))

        assertEquals(listOf(song("s1")), play(voiceRequest("musica", playlistFocus, playlist = "musica")))
    }

    @Test
    fun playlistFocusWithoutAMatchFindsNothing() {
        playlistsReturn(playlist("p1", "Workout"))

        playFails(voiceRequest("chill", playlistFocus, playlist = "chill"))

        assertNothingFoundFor("chill")
        verify(repository, never()).getPlaylistSongs(anyString())
        verify(repository, never()).search(anyString(), anyString(), anyString())
    }

    @Test
    fun anEmptyPlaylistFindsNothing() {
        playlistsReturn(playlist("p1", "Workout"))
        whenever(repository.getPlaylistSongs("p1")).thenReturn(items())

        playFails(voiceRequest("workout", playlistFocus, playlist = "workout"))

        assertNothingFoundFor("workout")
    }

    @Test
    fun playlistFocusWhenTheListCannotBeHadIsAServerFailure() {
        whenever(repository.getPlaylists(anyString())).thenReturn(failed())

        playFails(voiceRequest("workout", playlistFocus, playlist = "workout"))

        val errors = sentErrors()
        assertEquals(1, errors.size)
        assertEquals(SessionError.ERROR_IO, errors[0].code)
        assertEquals(context.getString(R.string.offline_sheet_server_title, "Home server"), errors[0].message)
    }

    @Test
    fun exactPlaylistNameWithoutFocusPlaysItWhenNoArtistOrAlbumMatches() {
        searchReturns(song("s9"))
        playlistsReturn(playlist("p1", "Road trip"))
        genresReturn(genre("Rock"))
        whenever(repository.getPlaylistSongs("p1")).thenReturn(items(song("s1")))

        assertEquals(listOf(song("s1")), play(voiceRequest("road trip")))
    }

    @Test
    fun exactArtistWithoutFocusDoesNotAskForThePlaylistsAndGenres() {
        val artist = listItem(ConstantsAA.ARTIST_ID + "ar1", "Adele")
        searchReturns(artist)
        whenever(repository.getInstantMix("ar1")).thenReturn(items(song("m1")))

        assertEquals(listOf(song("m1")), play(voiceRequest("adele")))

        verify(repository, never()).getPlaylists(anyString())
        verify(repository, never()).getGenres(anyString())
    }

    @Test
    fun aFailureOfTheListsDoesNotFailTheQuery() {
        val s1 = song("s1")
        searchReturns(s1)
        whenever(repository.getPlaylists(anyString())).thenReturn(failed())
        whenever(repository.getGenres(anyString())).thenReturn(errorAnswer(SessionError.ERROR_IO))

        assertEquals(listOf(s1), play(voiceRequest("s1")))
        assertTrue(sentErrors().isEmpty())
    }

    @Test
    fun aListThatCannotBeHadLeavesTheOtherOneInUse() {
        searchReturns()
        whenever(repository.getPlaylists(anyString())).thenReturn(failed())
        genresReturn(genre("Jazz"))
        whenever(repository.getSongsByGenre(eq("Jazz"), anyInt(), anyBoolean())).thenReturn(items(song("s1")))

        assertEquals(listOf(song("s1")), play(voiceRequest("jazz")))
    }

    // ── genres ──

    @Test
    fun genreFocusPlaysSongsOfTheGenreShuffled() {
        genresReturn(genre("Rock"), genre("Jazz"))
        whenever(repository.getSongsByGenre("Jazz", ConstantsAA.MAX_SHUFFLE_ITEMS, true))
            .thenReturn(items(song("s1"), song("s2")))

        val queue = play(voiceRequest("jazz", genreFocus, genre = "Jazz"))

        assertEquals(listOf(song("s1"), song("s2")), queue)
        verify(repository, never()).search(anyString(), anyString(), anyString())
    }

    @Test
    fun genreFocusAcceptsADifferentCaseAndAccents() {
        genresReturn(genre("Électro"))
        whenever(repository.getSongsByGenre("Électro", ConstantsAA.MAX_SHUFFLE_ITEMS, true)).thenReturn(items(song("s1")))

        assertEquals(listOf(song("s1")), play(voiceRequest("electro", genreFocus, genre = "ELECTRO")))
    }

    @Test
    fun genreFocusWithoutAMatchFindsNothing() {
        genresReturn(genre("Rock"))

        playFails(voiceRequest("polka", genreFocus, genre = "polka"))

        assertNothingFoundFor("polka")
        verify(repository, never()).getSongsByGenre(anyString(), anyInt(), anyBoolean())
    }

    @Test
    fun exactGenreNameWithoutFocusPlaysItWhenNothingElseMatchesExactly() {
        searchReturns()
        playlistsReturn(playlist("p1", "Workout"))
        genresReturn(genre("Jazz"))
        whenever(repository.getSongsByGenre("Jazz", ConstantsAA.MAX_SHUFFLE_ITEMS, true)).thenReturn(items(song("s1")))

        assertEquals(listOf(song("s1")), play(voiceRequest("jazz")))
    }

    @Test
    fun artistFocusKeepsTheSearchOrder() {
        val artist = listItem(ConstantsAA.ARTIST_ID + "ar1", "Jazz")
        searchReturns(artist)
        whenever(repository.getInstantMix("ar1")).thenReturn(items(song("m1")))

        val queue = play(voiceRequest("jazz", MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE))

        assertEquals(listOf(song("m1")), queue)
        verify(repository, never()).getGenres(anyString())
    }

    // ── structured fields: title, artist and album before the whole phrase ──

    private val songFocus = MediaStore.Audio.Media.ENTRY_CONTENT_TYPE
    private val albumFocus = MediaStore.Audio.Albums.ENTRY_CONTENT_TYPE
    private val artistFocus = MediaStore.Audio.Artists.ENTRY_CONTENT_TYPE

    private fun songBy(id: String, title: String, artist: String) = MediaItem.Builder()
        .setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setArtist(artist).setIsBrowsable(false).setIsPlayable(true).build()
        )
        .build()

    private fun albumBy(id: String, name: String, artist: String) = MediaItem.Builder()
        .setMediaId(ConstantsAA.ALBUM_ID + id)
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle(name).setArtist(artist).setIsBrowsable(true).setIsPlayable(false).build()
        )
        .build()

    private fun searchReturnsFor(query: String, vararg matches: MediaItem) {
        whenever(repository.search(eq(query), anyString(), anyString())).thenReturn(items(*matches))
    }

    private fun verifySearches(vararg queries: String) {
        queries.forEach { verify(repository, times(1)).search(eq(it), anyString(), anyString()) }
        verify(repository, times(queries.size)).search(anyString(), anyString(), anyString())
    }

    @Test
    fun aSongByAnArtistPlaysThatArtistsSongWithOneSearch() {
        val beatles = songBy("s2", "Yesterday", "The Beatles")
        searchReturnsFor(
            "Yesterday",
            songBy("s1", "Yesterday", "Boyz II Men"), beatles, songBy("s3", "Yesterday Once More", "The Carpenters")
        )

        val queue = play(voiceRequest("Yesterday by The Beatles", songFocus, title = "Yesterday", artist = "The Beatles"))

        assertEquals(listOf(beatles), queue)
        verifySearches("Yesterday")
        verify(repository, never()).getPlaylists(anyString())
        assertTrue(sentErrors().isEmpty())
    }

    @Test
    fun aSongWithoutAnArtistPlaysTheExactTitleFirstOfThoseWithThatTitle() {
        val a = songBy("s1", "Yesterday", "Boyz II Men")
        val b = songBy("s2", "Yesterday", "The Beatles")
        searchReturnsFor("Yesterday", songBy("s0", "Yesterday Once More", "The Carpenters"), a, b)

        val queue = callback.onSetMediaItems(
            session, mock(), listOf(voiceRequest("yesterday", songFocus, title = "Yesterday")), C.INDEX_UNSET, C.TIME_UNSET
        ).get()

        assertEquals(listOf(a, b), queue.mediaItems)
        assertEquals(0, queue.startIndex)
        verifySearches("Yesterday")
    }

    @Test
    fun theFieldsAreUsedWithoutAFocusToo() {
        val beatles = songBy("s1", "Yesterday", "The Beatles")
        searchReturnsFor("Yesterday", beatles)

        assertEquals(listOf(beatles), play(voiceRequest("yesterday beatles", title = "Yesterday", artist = "The Beatles")))
        verifySearches("Yesterday")
    }

    @Test
    fun anAlbumByAnArtistPlaysThatArtistsAlbum() {
        searchReturnsFor("Greatest Hits", albumBy("al1", "Greatest Hits", "Queen"), albumBy("al2", "Greatest Hits", "ABBA"))
        whenever(repository.getAlbumTracks("al2")).thenReturn(items(song("t1"), song("t2")))

        val queue = play(voiceRequest("greatest hits by abba", albumFocus, album = "Greatest Hits", artist = "ABBA"))

        assertEquals(listOf(song("t1"), song("t2")), queue)
        verify(repository, never()).getAlbumTracks("al1")
        verifySearches("Greatest Hits")
    }

    @Test
    fun anArtistPlaysTheMixOfTheExactArtist() {
        searchReturnsFor("The Beatles", listItem(ConstantsAA.ARTIST_ID + "ar2", "Beatles Tribute"), listItem(ConstantsAA.ARTIST_ID + "ar1", "The Beatles"))
        whenever(repository.getInstantMix("ar1")).thenReturn(items(song("m1")))

        val queue = play(voiceRequest("the beatles", artistFocus, artist = "The Beatles"))

        assertEquals(listOf(song("m1")), queue)
        verifySearches("The Beatles")
    }

    @Test
    fun aMissFallsBackToTheWholePhrase() {
        searchReturnsFor("Yesterday", songBy("s1", "Yesterday Once More", "The Carpenters"))
        val phraseSong = songBy("s9", "Yesterday (Remastered)", "The Beatles")
        searchReturnsFor("Yesterday by The Beatles", phraseSong)
        playlistsReturn()
        genresReturn()

        val queue = play(voiceRequest("Yesterday by The Beatles", songFocus, title = "Yesterday", artist = "The Beatles"))

        assertEquals(listOf(phraseSong), queue)
        verifySearches("Yesterday", "Yesterday by The Beatles")
        assertTrue(sentErrors().isEmpty())
    }

    @Test
    fun aMissOnTheArtistFallsBackToTheWholePhrase() {
        searchReturnsFor("Beatles", listItem(ConstantsAA.ARTIST_ID + "ar2", "Beatles Tribute"))
        searchReturnsFor("play the beatles", song("s1"))
        playlistsReturn()
        genresReturn()

        assertEquals(listOf(song("s1")), play(voiceRequest("play the beatles", artistFocus, artist = "Beatles")))
        verifySearches("Beatles", "play the beatles")
    }

    @Test
    fun whenThePhraseIsTheNameTheSearchIsNotRepeated() {
        searchReturnsFor("Yesterday", songBy("s1", "Yesterday Once More", "The Carpenters"))
        playlistsReturn()
        genresReturn()

        // nothing exact, so the whole phrase decides, from the same answer: the longer title plays
        val queue = play(voiceRequest("yesterday", songFocus, title = "Yesterday"))

        assertEquals(listOf(songBy("s1", "Yesterday Once More", "The Carpenters")), queue)
        verifySearches("Yesterday")
    }

    @Test
    fun missingBothWaysFindsNothingForTheSpokenPhrase() {
        searchReturnsFor("Yesterday", listItem(ConstantsAA.ARTIST_ID + "ar1", "Adele"))
        searchReturnsFor("Yesterday by The Beatles")
        playlistsReturn()
        genresReturn()

        playFails(voiceRequest("Yesterday by The Beatles", songFocus, title = "Yesterday", artist = "The Beatles"))

        assertNothingFoundFor("Yesterday by The Beatles")
        verifySearches("Yesterday", "Yesterday by The Beatles")
    }

    @Test
    fun aServerFailureOfTheStructuredSearchIsTheAnswer() {
        whenever(repository.search(anyString(), anyString(), anyString())).thenReturn(failed())

        playFails(voiceRequest("Yesterday by The Beatles", songFocus, title = "Yesterday", artist = "The Beatles"))

        assertEquals(SessionError.ERROR_IO, sentErrors().single().code)
        verifySearches("Yesterday")
    }

    @Test
    fun theStructuredPathAlsoAnswersAtOnceWhenSignedOutOrOffline() {
        signedIn = false
        playFails(voiceRequest("yesterday", songFocus, title = "Yesterday"))
        verifyNoServerCall()

        signedIn = true
        connected = false
        playFails(voiceRequest("yesterday", songFocus, title = "Yesterday"))
        verifyNoServerCall()
    }

    @Test
    fun playlistFocusIgnoresTheStructuredFields() {
        playlistsReturn(playlist("p1", "Workout"))
        whenever(repository.getPlaylistSongs("p1")).thenReturn(items(song("s1")))

        assertEquals(
            listOf(song("s1")),
            play(voiceRequest("workout", playlistFocus, playlist = "Workout", title = "Yesterday", artist = "The Beatles"))
        )
        verify(repository, never()).search(anyString(), anyString(), anyString())
    }

    @Test
    fun withoutAPhraseTheNameStandsInForIt() {
        searchReturnsFor("Yesterday")
        playlistsReturn()
        genresReturn()

        playFails(voiceRequest("", songFocus, title = "Yesterday"))

        assertNothingFoundFor("Yesterday")
        verifySearches("Yesterday")
    }

    // ── the app name left in the phrase ──

    @Test
    fun aMisheardAppNameAtTheEndIsRetriedWithoutIt() {
        searchReturnsFor("bossa nova citara")
        searchReturnsFor("bossa nova")
        playlistsReturn()
        genresReturn(genre("Bossa Nova"))
        whenever(repository.getSongsByGenre("Bossa Nova", ConstantsAA.MAX_SHUFFLE_ITEMS, true))
            .thenReturn(items(song("s1"), song("s2")))

        val queue = play(voiceRequest("bossa nova citara"))

        assertEquals(listOf(song("s1"), song("s2")), queue)
        verifySearches("bossa nova citara", "bossa nova")
        assertTrue(sentErrors().isEmpty())
    }

    @Test
    fun theRetryAlsoFollowsAStructuredMiss() {
        searchReturnsFor("Bossa Nova", listItem(ConstantsAA.ARTIST_ID + "ar1", "Adele"))
        searchReturnsFor("bossa nova citara")
        searchReturnsFor("bossa nova")
        playlistsReturn()
        genresReturn(genre("Bossa Nova"))
        whenever(repository.getSongsByGenre("Bossa Nova", ConstantsAA.MAX_SHUFFLE_ITEMS, true)).thenReturn(items(song("s1")))

        assertEquals(listOf(song("s1")), play(voiceRequest("bossa nova citara", songFocus, title = "Bossa Nova")))
    }

    @Test
    fun missingWithAndWithoutTheAppNameFindsNothingForTheOriginalPhrase() {
        searchReturns()
        playlistsReturn()
        genresReturn()

        playFails(voiceRequest("zqxvjk su Cithara"))

        assertNothingFoundFor("zqxvjk su Cithara")
        verifySearches("zqxvjk su Cithara", "zqxvjk")
    }

    @Test
    fun aPhraseWithoutTheAppNameIsNotRetried() {
        searchReturns()
        playlistsReturn()
        genresReturn()

        playFails(voiceRequest("zqxvjk"))

        verifySearches("zqxvjk")
    }

    @Test
    fun aServerFailureIsNotRetried() {
        whenever(repository.search(anyString(), anyString(), anyString())).thenReturn(failed())

        playFails(voiceRequest("bossa nova citara"))

        assertEquals(SessionError.ERROR_IO, sentErrors().single().code)
        verifySearches("bossa nova citara")
    }

    @Test
    fun aMatchIsNotRetried() {
        searchReturns(song("s1"))
        playlistsReturn()
        genresReturn()

        assertEquals(listOf(song("s1")), play(voiceRequest("s1 citara")))
        verifySearches("s1 citara")
    }

    @Test
    fun theGenreFocusIsNotRetried() {
        genresReturn(genre("Rock"))

        playFails(voiceRequest("bossa nova citara", genreFocus, genre = "bossa nova citara"))

        assertNothingFoundFor("bossa nova citara")
        verify(repository, never()).search(anyString(), anyString(), anyString())
    }

    // ── nothing plays ──

    @Test
    fun nothingFoundFailsTheFutureAndTellsTheDriver() {
        searchReturns()
        playlistsReturn()
        genresReturn()

        playFails(voiceRequest("zqxvjk"))

        assertNothingFoundFor("zqxvjk")
    }

    @Test
    fun nothingFoundIsAlsoReportedByTheAddPath() {
        searchReturns()
        playlistsReturn()
        genresReturn()

        assertThrows(ExecutionException::class.java) {
            callback.onAddMediaItems(session, mock(), listOf(voiceRequest("zqxvjk"))).get()
        }

        assertNothingFoundFor("zqxvjk")
    }

    @Test
    fun theErrorIsSentOnTheMainThreadOnly() {
        searchReturns()
        playlistsReturn()
        genresReturn()

        playFails(voiceRequest("zqxvjk"))

        verify(session, never()).sendError(org.mockito.kotlin.any<SessionError>())
        assertEquals(1, posted.size)
        assertNothingFoundFor("zqxvjk")
        verify(session, times(1)).sendError(org.mockito.kotlin.any<SessionError>())
    }

    @Test
    fun signedOutTellsTheDriverToSignInWithoutCallingTheServer() {
        signedIn = false

        playFails(voiceRequest("adele"))

        val errors = sentErrors()
        assertEquals(1, errors.size)
        assertEquals(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, errors[0].code)
        assertEquals(context.getString(R.string.aa_sign_in_message), errors[0].message)
        verifyNoServerCall()
    }

    @Test
    fun signedOutAlsoForPlaylistFocusAndAnEmptyQuery() {
        signedIn = false

        playFails(voiceRequest("workout", playlistFocus, playlist = "workout"))
        playFails(voiceRequest(""))

        assertEquals(2, sentErrors().size)
        verifyNoServerCall()
    }

    @Test
    fun noNetworkTellsTheDriverWithoutCallingTheServer() {
        connected = false

        playFails(voiceRequest("adele"))

        val errors = sentErrors()
        assertEquals(1, errors.size)
        assertEquals(SessionError.ERROR_IO, errors[0].code)
        assertEquals(context.getString(R.string.offline_sheet_network_title), errors[0].message)
        verifyNoServerCall()
    }

    @Test
    fun noNetworkIsReportedByTheAddPathToo() {
        connected = false

        assertThrows(ExecutionException::class.java) {
            callback.onAddMediaItems(session, mock(), listOf(voiceRequest("adele"))).get()
        }

        assertEquals(context.getString(R.string.offline_sheet_network_title), sentErrors().single().message)
    }

    @Test
    fun aFailedSearchNamesTheServer() {
        whenever(repository.search(anyString(), anyString(), anyString())).thenReturn(failed())

        playFails(voiceRequest("adele"))

        val errors = sentErrors()
        assertEquals(SessionError.ERROR_IO, errors.single().code)
        assertEquals(context.getString(R.string.offline_sheet_server_title, "Home server"), errors.single().message)
    }

    @Test
    fun aFailedSearchWithoutAServerNameSaysTheServerIsNotAnswering() {
        serverName = null
        whenever(repository.search(anyString(), anyString(), anyString())).thenReturn(errorAnswer(SessionError.ERROR_IO))

        playFails(voiceRequest("adele"))

        assertEquals(context.getString(R.string.offline_sheet_server_title_no_server), sentErrors().single().message)
    }

    @Test
    fun theNetworkGoingAwayDuringTheSearchIsNoConnection() {
        whenever(repository.search(anyString(), anyString(), anyString())).thenAnswer {
            connected = false
            failed()
        }

        playFails(voiceRequest("adele"))

        assertEquals(context.getString(R.string.offline_sheet_network_title), sentErrors().single().message)
    }

    @Test
    fun anAuthenticationFailureOfTheSearchTellsTheDriverToSignIn() {
        whenever(repository.search(anyString(), anyString(), anyString()))
            .thenReturn(errorAnswer(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED))

        playFails(voiceRequest("adele"))

        val error = sentErrors().single()
        assertEquals(SessionError.ERROR_SESSION_AUTHENTICATION_EXPIRED, error.code)
        assertEquals(context.getString(R.string.aa_sign_in_message), error.message)
    }

    @Test
    fun aFailedMixIsAServerFailureAndLeavesNoMixExtender() {
        searchReturns(listItem(ConstantsAA.ARTIST_ID + "ar1", "Adele"))
        whenever(repository.getInstantMix("ar1")).thenReturn(failed())

        playFails(voiceRequest("adele"))

        assertEquals(SessionError.ERROR_IO, sentErrors().single().code)
        assertSame(null, MediaServiceExtensionRegistry.handler)
    }

    @Test
    fun anEmptyQueryThatFindsNothingStaysSilent() {
        whenever(repository.getRandomSongs(anyInt())).thenReturn(items())

        playFails(voiceRequest(""))

        assertTrue(sentErrors().isEmpty())
    }

    @Test
    fun anEmptyQueryStillPlaysRandomSongs() {
        whenever(repository.getRandomSongs(ConstantsAA.MAX_SHUFFLE_ITEMS)).thenReturn(items(song("s1")))

        assertEquals(listOf(song("s1")), play(voiceRequest("")))
        verify(repository, never()).search(anyString(), anyString(), anyString())
    }

    private fun verifyNoServerCall() {
        verify(repository, never()).search(anyString(), anyString(), anyString())
        verify(repository, never()).getPlaylists(anyString())
        verify(repository, never()).getGenres(anyString())
        verify(repository, never()).getRandomSongs(anyInt())
    }
}
