@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.ampache

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.repository.PlaylistServerRules
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.servertest.support.SkipCategory
import com.gesaracino.cithara.servertest.support.SkipLedger
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.api.playlist.PlaylistClient
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.subsonic.protocol.WriteTransport
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call
import java.util.UUID

/**
 * PLAYLIST-005 (F-11, F-18), the two measurements the task needs that LIB-004 did not make, on Ampache 8.4.0. The class
 * runs on every server; every case applies to Ampache only and is skipped elsewhere as `not applicable`.
 *
 * - **How the server compares the name of a create** with the caller's existing public playlist (the lookup is
 *   `WHERE name = ? AND user = ? AND type = ?` on a `utf8mb4_unicode_ci` table): a create whose name differs only by
 *   case, or only by an accent, is answered with the existing playlist's id when the comparison ignores them. The case
 *   prints what happened (`PLAYLIST-005 measure: ...`) and asserts it, so [PlaylistServerRules.sameName] stays in step
 *   with the server.
 * - **Removing the first song by a replace**: the entries read back, the first one dropped, the rest sent with
 *   `playlistId`; and the replace with an empty list, which is how the last song of a playlist goes.
 *
 * Playlists are named `it-p005-<random> ...` and deleted in `@After` (a sweep for the prefix follows). Nothing prints a
 * credential, a request line or an address.
 */
@RunWith(AndroidJUnit4::class)
class PLAYLIST005Suite {

    private val sut = ServerUnderTest.current()

    @get:Rule
    val live = LiveRoute(sut)

    private val tag = "it-p005-" + UUID.randomUUID().toString().substring(0, 8)

    private fun ampacheOnly() {
        if (sut.name != "ampache") {
            SkipLedger.skip(SkipCategory.NOT_APPLICABLE, "these cases are about Ampache's own behaviour; ${sut.expectations.displayName} is not Ampache")
        }
    }

    private fun measure(text: String) = println("PLAYLIST-005 measure: ${sut.name} $text")

    private fun envelopeOf(call: Call<ApiResponse>): SubsonicResponse {
        val response = call.execute()
        assertTrue("the server answered HTTP ${response.code()}", response.isSuccessful)
        return response.body()!!.subsonicResponse
    }

    private fun ok(call: Call<ApiResponse>): SubsonicResponse {
        val answer = envelopeOf(call)
        assertEquals("status (error code ${answer.error?.code})", ResponseStatus.OK, answer.status)
        return answer
    }

    private var userClient: Subsonic? = null
    private val created = ArrayList<String>()

    private val client: Subsonic
        get() = userClient ?: live.client(sut.assumeAccount(AccountRole.USER)).also { userClient = it }

    /** The transport the app uses on this server: a form POST where `formPost` is declared, else the GET. */
    private val appTransport: WriteTransport
        get() = if (sut.expectations.declaresExtension("formPost")) WriteTransport.formPost() else WriteTransport.get()

    private fun playlistClient() = PlaylistClient(client, appTransport)

    private fun scenario(operation: String, name: String, expected: String) {
        live.scenario(operation, "quirk-$name", expected = expected)
    }

    private fun listed(scenarioName: String): List<Playlist> {
        scenario("getPlaylists", scenarioName, "the account's playlists, read to find the case's own")
        return ok(playlistClient().getPlaylists()).playlists?.playlists.orEmpty()
    }

    private fun entryIds(id: String): List<String> {
        scenario("getPlaylist", "p005-entries", "the entries of the case's playlist, read back")
        return ok(playlistClient().getPlaylist(id)).playlist?.entries.orEmpty().map { it.id }
    }

    /** The id a create answered: the playlist of the answer, or, on an empty ok, the one of that name in the list. */
    private fun idOf(answer: SubsonicResponse, name: String): String =
        answer.playlist?.id?.takeIf { it.isNotBlank() } ?: listed("p005-lookup").first { it.name == name }.id

    private fun create(name: String, songs: List<String>): String {
        scenario("createPlaylist", "p005-setup", "a playlist of the case, created with songs")
        val id = idOf(ok(playlistClient().createPlaylist(null, name, ArrayList(songs))), name)
        created += id
        return id
    }

    @After
    fun removeWhatTheCaseCreated() {
        val own = userClient ?: return
        val playlists = PlaylistClient(own, WriteTransport.get())
        scenario("deletePlaylist", "p005-cleanup", "the end of the case: the playlists it made are removed")
        created.toList().forEach { id -> runCatching { playlists.deletePlaylist(id).execute() } }
        created.clear()
        scenario("getPlaylists", "p005-cleanup", "the end of the case: a sweep for the case's own playlists")
        runCatching {
            playlists.getPlaylists().execute().body()?.subsonicResponse?.playlists?.playlists.orEmpty()
                .filter { it.name?.startsWith(tag) == true }
                .forEach { runCatching { playlists.deletePlaylist(it.id).execute() } }
        }
        scenario("getPlaylists", "p005-cleanup-check", "the end of the case: none of the case's playlists is left")
        val left = runCatching {
            playlists.getPlaylists().execute().body()?.subsonicResponse?.playlists?.playlists.orEmpty().count { it.name?.startsWith(tag) == true }
        }.getOrDefault(0)
        assertEquals("playlists of the case left on the server after the clean-up", 0, left)
    }

    /** [count] distinct song ids of the dataset's album "Harbour Lights" (six songs). */
    private fun songs(count: Int): List<String> {
        scenario("getAlbumList2", "p005-song-lookup", "the album catalogue, to find a dataset album by name")
        val albums = ok(client.albumSongListClient.getAlbumList2("alphabeticalByName", 500, 0, null, null)).albumList2?.albums.orEmpty()
            .filter { it.name == "Harbour Lights" }
        if (albums.isEmpty()) SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset album 'Harbour Lights' is not on Ampache: load the dataset")
        scenario("getAlbum", "p005-song-lookup", "the songs of the dataset album")
        val ids = albums.flatMap { ok(client.browsingClient.getAlbum(it.id!!)).album?.songs.orEmpty() }.map { it.id }
        assertTrue("the album 'Harbour Lights' has ${ids.size} songs, the case needs $count", ids.size >= count)
        return ids.take(count)
    }

    /**
     * F-18: the lookup of a create's name ignores case and accents. A create with no songs is used so that a reused
     * playlist keeps its songs and the reuse shows only in the id.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "OS-PLAYLIST-001")
    fun theNameOfACreateIsComparedIgnoringCaseAndAccents() {
        ampacheOnly()
        val s = songs(2)
        val name = "$tag Café Mix"
        val first = create(name, s)
        live.takeRequests()

        val upper = "$tag CAFÉ MIX"
        scenario("createPlaylist", "same-name-other-case", "createPlaylist with the name of an existing public playlist, upper case, no songs")
        val byCase = idOf(ok(playlistClient().createPlaylist(null, upper, ArrayList())), upper)
        if (byCase != first) created += byCase

        val plain = "$tag Cafe Mix"
        scenario("createPlaylist", "same-name-other-accent", "createPlaylist with the name of an existing public playlist without its accent, no songs")
        val byAccent = idOf(ok(playlistClient().createPlaylist(null, plain, ArrayList())), plain)
        if (byAccent != first && byAccent != byCase) created += byAccent

        measure("same name by case: reused ${byCase == first}; by accent: reused ${byAccent == first}")
        assertEquals("a name that differs by case is the same name to the server", first, byCase)
        assertEquals("a name that differs by an accent is the same name to the server", first, byAccent)
        assertTrue("sameName agrees on case", PlaylistServerRules.sameName(name, upper))
        assertTrue("sameName agrees on accents", PlaylistServerRules.sameName(name, plain))
        assertEquals("the songs of the reused playlist are untouched by creates without songs", s, entryIds(first))
    }

    /**
     * F-11, F-18: the first song goes by a replace. The entries are read, the first dropped, the rest sent with
     * `playlistId` (the playlist keeps its id and its other songs, in order); a replace with no songs empties it.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-002")
    fun theFirstSongIsRemovedByReplacingTheListAndAnEmptyReplaceClearsIt() {
        ampacheOnly()
        val s = songs(3)
        val name = "$tag first-song"
        val id = create(name, s)

        val before = entryIds(id)
        assertEquals(s, before)
        scenario("createPlaylist", "replace-without-first", "createPlaylist with playlistId and the songs but the first")
        ok(playlistClient().createPlaylist(id, null, ArrayList(before.drop(1))))
        assertEquals("the first song is gone, the others stay in order", s.drop(1), entryIds(id))

        scenario("createPlaylist", "replace-with-nothing", "createPlaylist with playlistId and no songs")
        ok(playlistClient().createPlaylist(id, null, ArrayList()))
        assertEquals("a replace with no songs clears the playlist", emptyList<String>(), entryIds(id))
        assertEquals("the playlist keeps its id and name", 1, listed("p005-replace-count").count { it.id == id && it.name == name })
        measure("replace without the first song: ok; replace with no songs: playlist emptied")
    }
}
