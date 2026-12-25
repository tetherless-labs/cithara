@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.SavedListTest
import com.gesaracino.cithara.library.album.AlbumCatalogueSynchronizer
import com.gesaracino.cithara.library.artist.ArtistIndexSynchronizer
import com.gesaracino.cithara.library.errorAnswer
import com.gesaracino.cithara.library.genre.GenreIndexSynchronizer
import com.gesaracino.cithara.library.genre.GenreStore
import com.gesaracino.cithara.library.okAnswer
import com.gesaracino.cithara.library.playlist.PlaylistCatalogueStore
import com.gesaracino.cithara.library.playlist.PlaylistCatalogueSynchronizer
import com.gesaracino.cithara.library.playlist.PlaylistRevision
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.starred.StarredSynchronizer
import com.gesaracino.cithara.library.sync.LibrarySyncRunner.RunResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The background run with its production synchronizers, client and database: an answer that asks for a sign-in stops it
 * at the list that got it, and the server is not asked for the later ones. Every other failure is its list's own.
 */
@RunWith(AndroidJUnit4::class)
class LibrarySyncSignInTest : SavedListTest() {
    private val outcomes = mutableListOf<SyncOutcome>()

    private fun runner(): LibrarySyncRunner {
        val starred = StarredSynchronizer(db.libraryAlbumDao(), db.libraryArtistDao(), db.librarySongDao(), db.favoriteDao(),
            db.serverDao(), store, SyncPolicy(), coordinator, provider, tx, clock = { clock })
        val albums = AlbumCatalogueSynchronizer(db.libraryAlbumDao(), db.serverDao(), store, SyncPolicy(), coordinator,
            provider, tx, folderIdFor = { null }, clock = { clock })
        val artists = ArtistIndexSynchronizer(db.libraryArtistDao(), db.serverDao(), store, SyncPolicy(), coordinator,
            provider, tx, changes, folderIdFor = { null }, clock = { clock })
        val playlists = PlaylistCatalogueSynchronizer(PlaylistCatalogueStore(db), store, SyncPolicy(), coordinator,
            provider, tx, changes, PlaylistRevision(), { false }, { SERVER }, { clock })
        val genres = GenreIndexSynchronizer(GenreStore(db.libraryGenreDao(), MutableStateFlow<String?>(SERVER)),
            store, SyncPolicy(), coordinator, provider, tx, changes, { false }, { SERVER }, { clock })
        suspend fun recorded(outcome: SyncOutcome) = outcome.also { outcomes += it }
        return LibrarySyncRunner(activeServerId = { SERVER }, serverExists = { true },
            flushOutbox = { SyncOutcome.Success },
            syncStarred = { recorded(starred.sync(it, false)) },
            syncAlbumCatalogue = { recorded(albums.sync(it, null, false)) },
            syncArtistIndex = { recorded(artists.sync(it, false)) },
            syncPlaylistCatalogue = { recorded(playlists.sync(it, false)) },
            syncGenreIndex = { recorded(genres.sync(it, false)) })
    }

    /** One run in which [first] answers the first list and every other list is empty. */
    private fun run(first: MockResponse): Pair<RunResult, List<String>> {
        server.on("getStarred2") { first }
        server.on("getScanStatus") { okAnswer(""","scanStatus":{"scanning":false,"count":1}""") }
        server.on("getAlbumList2") { okAnswer(""","albumList2":{}""") }
        server.on("getArtists") { okAnswer(""","artists":{}""") }
        server.on("getPlaylists") { okAnswer(""","playlists":{}""") }
        server.on("getGenres") { okAnswer(""","genres":{}""") }
        server.forget()
        outcomes.clear()
        // Past every freshness window and cool-down of the run before.
        clock += 100_000_000L
        val result = runBlocking { runner().run(SERVER) }
        return result to server.operations
    }

    private fun page(status: Int, code: Int? = null): MockResponse {
        val body = if (code == null) "error page"
        else """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"No"}}}"""
        return MockResponse.Builder().code(status)
            .addHeader("Content-Type", if (code == null) "text/plain" else "application/json").body(body).build()
    }

    private fun assertStops(label: String, answer: MockResponse, stored: String) {
        val (result, operations) = run(answer)
        assertEquals("$label: result", RunResult.STOPPED_AUTH, result)
        assertEquals("$label: nothing after the first list", listOf("getStarred2"), operations)
        assertEquals("$label: stored code", stored, (outcomes.single() as SyncOutcome.Failed).error.code)
    }

    private fun assertGoesOn(label: String, answer: MockResponse, stored: String, expected: RunResult = RunResult.SUCCESS) {
        val (result, operations) = run(answer)
        assertEquals("$label: result", expected, result)
        for (later in listOf("getAlbumList2", "getArtists", "getPlaylists", "getGenres")) {
            assertEquals("$label: $later asked", true, later in operations)
        }
        assertEquals("$label: stored code", stored, (outcomes.first() as SyncOutcome.Failed).error.code)
    }

    @Test
    fun http401StopsTheRunLikeError40() {
        assertStops("401", page(401), "HTTP_401")
        assertStops("401 with error 0", page(401, 0), "HTTP_401")
        assertStops("401 with error 40", page(401, 40), "AUTH")
        for (code in listOf(40, 41, 42, 44)) assertStops("error $code", errorAnswer(code), "AUTH")
    }

    @Test
    fun aSignInCodeInTheBodyOfA403StopsTheRun() {
        for (code in listOf(40, 41, 44)) assertStops("403 with error $code", page(403, code), "AUTH")
    }

    @Test
    fun otherFailuresAreTheirListsOwn() {
        assertGoesOn("500", page(500), "HTTP_500", RunResult.RETRY)
        assertGoesOn("500 with error 40", page(500, 40), "HTTP_500", RunResult.RETRY)
        assertGoesOn("403", page(403), "HTTP_403")
        assertGoesOn("403 with error 0", page(403, 0), "HTTP_403")
        assertGoesOn("403 with error 50", page(403, 50), "SUBSONIC_50")
        assertGoesOn("401 with error 50", page(401, 50), "SUBSONIC_50")
        assertGoesOn("error 43", errorAnswer(43), "SUBSONIC_43")
        assertGoesOn("403 with error 43", page(403, 43), "SUBSONIC_43")
    }

    @Test
    fun the401CodeIsReadBackFromTheDatabase() {
        run(page(401))
        assertEquals("HTTP_401", state(SyncResource.STARRED, SyncScopes.ALL)!!.lastError)
        assertEquals(true, RemoteError.Http(401).signInRequired)
    }
}
