package com.gesaracino.cithara.repository

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumWithSongsID3
import com.gesaracino.cithara.subsonic.models.ArtistWithAlbumsID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Error
import com.gesaracino.cithara.subsonic.models.PlaylistWithSongs
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import retrofit2.Response
import java.io.IOException

/**
 * What the server's answer to an asset link lookup means: found, gone, or could not be checked.
 * Pure JVM.
 */
class AssetLookupTest {
    private fun ok(fill: ApiResponse.() -> Unit = {}) = Response.success(ApiResponse().apply {
        subsonicResponse.status = ResponseStatus.OK
        fill()
    })

    private fun failed(code: Int?) = Response.success(ApiResponse().apply {
        subsonicResponse.status = ResponseStatus.FAILED
        subsonicResponse.error = code?.let { c -> Error().apply { this.code = c } }
    })

    private fun songs(n: Int) = List(n) { Child("s$it") }

    private fun album(songCount: Int) = AlbumWithSongsID3(songs = if (songCount == 0) null else songs(songCount))

    @Test
    fun aSongInAnOkAnswerIsFound() {
        val song = Child("s1")
        val lookup = AssetLookup.classify(ok { subsonicResponse.song = song }, null) { it.song }
        assertEquals(AssetLookup.Status.FOUND, lookup.status)
        assertSame(song, lookup.value)
    }

    @Test
    fun error70IsNotFoundForEveryKind() {
        assertEquals(AssetLookup.Status.NOT_FOUND, AssetLookup.classify(failed(70), null) { it.song }.status)
        assertEquals(AssetLookup.Status.NOT_FOUND, AssetLookup.classify(failed(70), null) { it.artist }.status)
        assertEquals(AssetLookup.Status.NOT_FOUND, AssetLookup.classify(failed(70), null) { it.playlist }.status)
        assertEquals(AssetLookup.Status.NOT_FOUND, AssetLookup.classify(failed(70), null) { AssetLookup.albumWithSongs(it) }.status)
    }

    @Test
    fun anOkAnswerWithNothingInItIsNotFound() {
        assertEquals(AssetLookup.Status.NOT_FOUND, AssetLookup.classify(ok(), null) { it.artist }.status)
        assertEquals(AssetLookup.Status.NOT_FOUND, AssetLookup.classify(ok(), null) { it.playlist }.status)
    }

    @Test
    fun anArtistAndAPlaylistAreFound() {
        val artist = ArtistWithAlbumsID3()
        assertSame(artist, AssetLookup.classify(ok { subsonicResponse.artist = artist }, null) { it.artist }.value)
        val playlist = PlaylistWithSongs()
        assertSame(playlist, AssetLookup.classify(ok { subsonicResponse.playlist = playlist }, null) { it.playlist }.value)
    }

    @Test
    fun aTransportFailureCouldNotBeChecked() {
        val lookup = AssetLookup.classify<Child>(null, IOException("timeout")) { it.song }
        assertEquals(AssetLookup.Status.UNREACHABLE, lookup.status)
        assertNull(lookup.value)
    }

    @Test
    fun theFailureWinsOverAResponse() {
        val withSong = ok { subsonicResponse.song = Child("s1") }
        assertEquals(AssetLookup.Status.UNREACHABLE, AssetLookup.classify(withSong, IOException("offline")) { it.song }.status)
    }

    @Test
    fun anHttpErrorAndAnEmptyBodyCouldNotBeChecked() {
        val body = "".toResponseBody("application/json".toMediaType())
        assertEquals(AssetLookup.Status.UNREACHABLE, AssetLookup.classify(Response.error<ApiResponse>(502, body), null) { it.song }.status)
        assertEquals(AssetLookup.Status.UNREACHABLE, AssetLookup.classify(Response.success<ApiResponse>(null), null) { it.song }.status)
        assertEquals(AssetLookup.Status.UNREACHABLE, AssetLookup.classify<Child>(null, null) { it.song }.status)
    }

    @Test
    fun anotherSubsonicErrorCouldNotBeChecked() {
        // wrong credentials (40), generic error (0) and an error without a code say nothing about the item
        assertEquals(AssetLookup.Status.UNREACHABLE, AssetLookup.classify(failed(40), null) { it.song }.status)
        assertEquals(AssetLookup.Status.UNREACHABLE, AssetLookup.classify(failed(0), null) { it.song }.status)
        assertEquals(AssetLookup.Status.UNREACHABLE, AssetLookup.classify(failed(null), null) { it.song }.status)
    }

    @Test
    fun anAlbumWithSongsIsFound() {
        val album = album(3)
        val lookup = AssetLookup.classify(ok { subsonicResponse.album = album }, null) { AssetLookup.albumWithSongs(it) }
        assertEquals(AssetLookup.Status.FOUND, lookup.status)
        assertSame(album, lookup.value)
    }

    @Test
    fun anAlbumWithNoSongsIsGoneLikeNavidromeAnswersForARemovedAlbum() {
        val noSongs = ok { subsonicResponse.album = album(0).apply { songCount = 12 } }
        assertEquals(AssetLookup.Status.NOT_FOUND, AssetLookup.classify(noSongs, null) { AssetLookup.albumWithSongs(it) }.status)
        val emptyList = ok { subsonicResponse.album = AlbumWithSongsID3(songs = emptyList()) }
        assertEquals(AssetLookup.Status.NOT_FOUND, AssetLookup.classify(emptyList, null) { AssetLookup.albumWithSongs(it) }.status)
    }
}
