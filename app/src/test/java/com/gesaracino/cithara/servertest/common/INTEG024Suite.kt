@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 (RecordedRequest) is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.common

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.RemoteResult
import com.gesaracino.cithara.library.remote.SubsonicLibraryApi
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.OpenFinding
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.servertest.support.SkipCategory
import com.gesaracino.cithara.servertest.support.SkipLedger
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.api.playlist.PlaylistClient
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.PlaylistWithSongs
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.subsonic.protocol.WriteTransport
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import kotlinx.coroutines.runBlocking
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID

/**
 * INTEG-024: the real API client against each live server for playlists (inventory area PLS: TC-PLS-01-I,
 * TC-PLS-02-I, TC-PLS-04-I to TC-PLS-09-I, TC-PLS-11-I and TC-PLS-12-I, findings F-07, F-11 and F-18, requirements
 * SUB-PLAYLIST-001, SUB-PLAYLIST-002, OS-REQ-001 and OS-PLAYLIST-001). Every request goes through [LiveRoute], so a
 * `-PserverRecord=true` run records it; without the switch it only forwards. Every case names the scenario of what it
 * sends, and setup requests are named `setup` or `lookup` so that the case's own exchange is the one recorded under
 * its name.
 *
 * What is run, by group (the group titles are the comments in the body):
 * - **Reading** (PLS-01, PLS-02): `getPlaylists` (the fields the catalogue stores) and `getPlaylist` (every entry, in
 *   server order, a repeated song kept), the answer for a playlist that does not exist, the dataset's `pl-road-trip`
 *   and `pl-twice-told` built through the API (the dataset delivers its API playlists through the tests: no server has
 *   them at the start), and `readonly` of the account's own playlist (F-18).
 * - **Create** (PLS-04, PLS-12, SUB-PLAYLIST-001): `createPlaylist` with a name and songs, with reserved and
 *   non-Latin characters in the name, without songs, with the name of a playlist that already exists (F-18), and with
 *   `playlistId` (replace: the songs change, the id and the name stay).
 * - **Update** (PLS-05 to PLS-08, SUB-PLAYLIST-002): `updatePlaylist` to add songs, to remove by index (index 0 is
 *   F-11 on Ampache; a middle and the last index; the index, not the song, picks the entry; the repeated song), to
 *   rename, to set `public` (what each server makes of it is recorded; a public playlist stays public when every
 *   write repeats the flag, as the app does; a replace keeps a private playlist private: F-18 on Ampache), "Edit
 *   songs" (rename, then replace) and "Undo" (read the server list, put the song back, replace); and the GET form of
 *   every write.
 * - **Delete** (PLS-09): `deletePlaylist`, the list and `getPlaylist` after it, and a second delete.
 * - **Other users' playlists** (OS-PLAYLIST-001, F-18): the admin account creates a public playlist and the user
 *   account reads it (`owner`, `readonly` are recorded) and tries to change it; and the dataset's smart playlist.
 * - **600 songs directly** (F-07, OS-REQ-001, PLS-12): the whole list as a form POST (nothing in the URL, every id in
 *   order), as a GET (the server's own limit is what is measured), and a replace and an add of 600 as form POSTs.
 *   [INTEG024ProxySuite] does the same through the test proxy of DOCKER-012 (nginx with default limits).
 *
 * What a server is expected to do comes from `ServerExpectations` (the operations and extensions it declares, `formPost`
 * for the transport the app chooses) and from `tools/api-compat/dataset/spec.yaml` (the names and entries of the
 * dataset's playlists); the cases that depend on a server's own behaviour (where `public` is ignored, where a name is
 * reused, which servers show another user's playlist) detect it from the live answers, or name the finding, and say so.
 *
 * The clients are driven directly (`PlaylistClient` with a fixed `WriteTransport`, as `PlaylistRepositoryWriteTransportTest`
 * does), because `PlaylistRepository` reads the active server from the preferences, which the route does not touch.
 * The transport is the one the app chooses on the server: a form POST where `formPost` is declared, which is all five.
 *
 * Open findings (each as a pair of cases where only some servers are affected: the plain case is skipped there as
 * `open finding`, the twin runs only there and carries `@OpenFinding`): F-11 (Ampache drops `songIndexToRemove=0`) and
 * F-18 (Ampache reuses and refills a playlist that has the new name, Cithara still creating without checking the name;
 * Ampache makes a playlist public on a replace; Ampache sends `readonly: true` for the owner's own playlists, an
 * observation of this suite that is not in the findings document). The `public` flag that Nextcloud Music ignores
 * (F-18) is recorded, not annotated, as the task says.
 * F-07 is fixed by PLAYLIST-001 and PLAYLIST-002 for every server that declares `formPost`, so its cases carry no
 * annotation: what the GET does at the proxy is the limit that justifies the POST, not a defect.
 *
 * Every playlist a case creates is named `it-i024-<random> ...`, is deleted in `@After` (also when the case fails or is
 * skipped; a second sweep removes anything of that name that the case's own bookkeeping missed), and no case touches a
 * playlist it did not create. No case asserts on the number of playlists of an account.
 *
 * Nothing prints a credential, a request line or an address; `RequestAssertions` messages name parameters only.
 */
@RunWith(AndroidJUnit4::class)
class INTEG024Suite {

    private val sut = ServerUnderTest.current()

    @get:Rule
    val live = LiveRoute(sut)

    private val p = PlaylistKit(sut, live)

    @After
    fun removeWhatTheCaseCreated() {
        p.cleanUp()
    }

    // ==== Reading (PLS-01, PLS-02) =========================================================================

    /**
     * TC-PLS-01-I: `getPlaylists` lists the playlists of the account with the fields the catalogue stores (id, name,
     * songCount, and where the server sends them duration, created, changed, owner, public). The request carries no
     * `username` (Cithara's list is the account's own).
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001")
    fun theCatalogueListsOwnPlaylistsWithTheFieldsTheAppStores() {
        val ids = p.songs(3)
        val name = p.name("catalogue")
        val id = p.create(name, ids)
        p.drain()

        p.scenario("getPlaylists", "ok", "the account's playlists with id, name, songCount and the optional fields")
        val all = p.listed()

        RequestAssertions.of(live.takeRequests().single()).method("GET").operation("getPlaylists").lacksParameters("username")
        val mine = all.single { it.id == id }
        assertEquals("name of the new playlist", name, mine.name)
        assertEquals("songCount of the new playlist", 3, mine.songCount)
        assertFalse("a playlist without an id", all.any { (it.id as String?).isNullOrBlank() })
        p.measure("getPlaylists fields: duration=${mine.duration} created=${mine.created != null} changed=${mine.changed != null} owner=${mine.owner != null} public=${mine.isUniversal} readonly=${mine.readonly} coverArt=${mine.coverArtId != null}")
    }

    /**
     * TC-PLS-02-I: `getPlaylist` returns every entry, in the order the playlist was written, a song that was added
     * twice appears twice (`ind-playlist-duplicates`), and each entry carries the id and the title the page shows.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001")
    fun aPlaylistPageReadsEveryEntryInOrderAndKeepsARepeatedSong() {
        val s = p.songs(4)
        val written = listOf(s[0], s[1], s[0], s[2], s[3])
        val id = p.create(p.name("page"), written)
        p.drain()

        p.scenario("getPlaylist", "with-repeated-song", "getPlaylist: five entries in the order written, the first song twice")
        val page = p.read(id)

        RequestAssertions.of(live.takeRequests().single()).method("GET").operation("getPlaylist").parameter("id", id)
        assertEquals("entries in order", written, page.entries.orEmpty().map { it.id })
        assertTrue("an entry without a title", page.entries.orEmpty().all { !it.title.isNullOrBlank() })
    }

    /**
     * TC-PLS-02-I: the id of a playlist that no longer exists (made well-formed by creating and deleting a playlist) is
     * answered with a failed envelope inside HTTP 200; Cithara closes the page and drops the cache only for error 70.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "SUB-ERR-001")
    fun aPlaylistThatDoesNotExistIsAnEnvelopeWithError70() {
        val id = p.create(p.name("missing"), p.songs(1))
        p.delete(id)
        p.drain()

        p.scenario("getPlaylist", "missing", "getPlaylist of a deleted playlist: failed, error 70")
        val answer = p.envelope(p.reader.getPlaylist(id))

        assertEquals("status", ResponseStatus.FAILED, answer.status)
        assertNotNull("a failed answer without an error", answer.error)
        p.measure("getPlaylist of a deleted playlist: error ${answer.error!!.code}")
        assertEquals("error code of a missing playlist", 70, answer.error!!.code)
    }

    /**
     * TC-PLS-02-I: the dataset's `pl-road-trip` ("a few formats and scripts in one list": FLAC, MP3, OGG and the
     * Cyrillic and Japanese albums), built through the API as the dataset says (`delivery: [api]`) under a case name:
     * the five entries come back in order, each with the title the song has.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001")
    fun theRoadTripPlaylistKeepsSongsOfSeveralFormatsAndScripts() {
        val wanted = listOf(
            "Harbour Lights" to "Foghorn Overture", "Summer Tape" to "Ferry to Nowhere", "Format Sampler" to "Sine in MP3",
            "Тихие Огни" to "Первый снег", "夜明けの地図" to "夜明けの地図",
        )
        val ids = wanted.map { (album, title) -> p.song(album, title) }
        val id = p.create(p.name("Road Trip Mix"), ids)
        p.drain()

        p.scenario("getPlaylist", "road-trip", "the dataset's Road Trip Mix: five songs of several formats and scripts, in order")
        val page = p.read(id)

        assertEquals("entries in order", ids, page.entries.orEmpty().map { it.id })
        assertEquals("titles of the entries", wanted.map { it.second }, page.entries.orEmpty().map { it.title })
        assertEquals("songCount in the list", 5, p.listed().single { it.id == id }.songCount)
    }

    /**
     * TC-PLS-02-I: the dataset's `pl-twice-told` (four entries, `t-harbour-1-02` at positions 0 and 2, three distinct
     * songs), built through the API: the repeated entry survives (`ind-playlist-duplicates`; Ampache keeps it while
     * its `unique_playlist` preference is off, the default) and the count is four.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001")
    fun theTwiceToldPlaylistKeepsItsRepeatedEntry() {
        val repeated = p.song("Harbour Lights", "Salt on the Rail")
        val ids = listOf(repeated, p.song("Summer Tape", "Beach Radio"), repeated, p.song("Orchard Suite", "Thaw"))
        val id = p.create(p.name("Twice Told"), ids)
        p.drain()

        p.scenario("getPlaylist", "twice-told", "the dataset's Twice Told: four entries, the first song again at position 2")
        val page = p.read(id)

        assertEquals("entries in order", ids, page.entries.orEmpty().map { it.id })
        assertEquals("distinct songs", 3, page.entries.orEmpty().map { it.id }.toSet().size)
        assertEquals("songCount in the list", 4, p.listed().single { it.id == id }.songCount)
    }

    /**
     * OS-PLAYLIST-001, F-18: `readonly` says whether the current user may change the playlist. For a playlist the
     * account created and has just written to it is not true (absent, or false). Ampache reports true for every
     * playlist of its owner (measured: own, public or private), which Cithara reads since ARCH-005 and PLAYLIST-004
     * will use to hide the write actions: the twin case covers it.
     */
    @Test
    @SpecRequirement("OS-PLAYLIST-001")
    fun aPlaylistTheAccountOwnsIsNotReportedReadOnly() {
        if (REPORTS_OWN_AS_READONLY.contains(sut.name)) {
            SkipLedger.skip(SkipCategory.OPEN_FINDING, "${sut.expectations.displayName} reports the owner's playlists as readonly: F-18, the twin case covers it")
        }
        ownPlaylistReadonly()
    }

    /** F-18 on the servers whose `readonly` is true for the owner's own playlist (Ampache, measured on 8.4.0). */
    @Test
    @OpenFinding("F-18")
    @SpecRequirement("OS-PLAYLIST-001")
    fun aPlaylistTheAccountOwnsIsNotReportedReadOnlyOnAServerThatReportsItReadOnly() {
        if (!REPORTS_OWN_AS_READONLY.contains(sut.name)) {
            SkipLedger.skip(SkipCategory.NOT_APPLICABLE, "${sut.expectations.displayName} does not report the owner's playlists as readonly: the plain case covers it")
        }
        ownPlaylistReadonly()
    }

    private fun ownPlaylistReadonly() {
        val id = p.create(p.name("own-readonly"), p.songs(2))
        p.scenario("updatePlaylist", "own-write", "the owner writes to its own playlist: accepted")
        p.ok(p.writer().updatePlaylist(id, null, null, ArrayList(p.songs(3).takeLast(1)), null))
        p.scenario("getPlaylists", "own-readonly", "the owner's list: its own playlist and its readonly flag")
        val mine = p.listed().single { it.id == id }
        p.measure("own playlist: readonly=${mine.readonly}")
        assertTrue("the owner's own, writable playlist is reported readonly", mine.readonly != true)
    }

    // ==== Create (PLS-04, PLS-12) ===========================================================================

    /**
     * TC-PLS-04-I: `createPlaylist` with a name and every song id in one request (a form POST where `formPost` is
     * declared): the answer is ok, the playlist exists with the songs in order, and nothing else is sent (no
     * `playlistId`, no `public`).
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "OS-REQ-001")
    fun createByNameMakesAPlaylistWithTheSongsInOrder() {
        val s = p.songs(5)
        val name = p.name("create")
        p.drain()

        p.scenario("createPlaylist", "by-name", "createPlaylist name and songId values: ok, the playlist in the answer is ignored by the app")
        val answer = p.ok(p.writer().createPlaylist(null, name, ArrayList(s)))
        val request = live.takeRequests().single()
        val id = p.adopt(answer, name)

        p.assertTransport(request)
        RequestAssertions.of(request).operation("createPlaylist").parameter("name", name).parameterValues("songId", *s.toTypedArray())
            .lacksParameters("playlistId", "public")
        assertEquals("songs of the new playlist", s, p.entryIds(id))
        assertEquals("name of the new playlist", name, p.listed().single { it.id == id }.name)
    }

    /**
     * TC-PLS-04-I: a name with reserved characters, quotes and an accent (the dataset's `pl-special-name`) travels
     * encoded and is stored and read back exactly.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "SUB-REQ-006")
    fun aNameWithReservedAndNonLatinCharactersIsStoredExactly() {
        val special = p.name("Mix & Match #1 + 100% \"Live\" é")
        val s = p.songs(2)
        p.drain()

        p.scenario("createPlaylist", "special-name", "createPlaylist with reserved characters, quotes and an accent in the name")
        val answer = p.ok(p.writer().createPlaylist(null, special, ArrayList(s)))
        val request = live.takeRequests().single()
        val id = p.adopt(answer, special)

        RequestAssertions.of(request).operation("createPlaylist").encodedValue("name", special)
        assertEquals("name read back from the list", special, p.listed().single { it.id == id }.name)
        assertEquals("name read back from the page", special, p.read(id).name)
    }

    /** TC-PLS-04-I (the dataset's `pl-empty`): a playlist can be created without songs and is then empty. */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001")
    fun createWithoutSongsMakesAnEmptyPlaylist() {
        val name = p.name("empty")
        p.drain()

        p.scenario("createPlaylist", "no-songs", "createPlaylist with a name and no songId: an empty playlist")
        val answer = p.ok(p.writer().createPlaylist(null, name, ArrayList()))
        val request = live.takeRequests().single()
        val id = p.adopt(answer, name)

        RequestAssertions.of(request).operation("createPlaylist").parameter("name", name).lacksParameters("songId", "playlistId")
        assertTrue("a new empty playlist has entries", p.entryIds(id).isEmpty())
        assertEquals("songCount of an empty playlist", 0, p.listed().single { it.id == id }.songCount)
    }

    /**
     * TC-PLS-04-I, F-18: creating a playlist with the name of one the account already has makes a second playlist and
     * leaves the first one as it was. Where the server reuses and refills the first one (Ampache, for a public playlist
     * of that name) the twin case below runs instead.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001")
    fun createWithAnExistingNameLeavesTheExistingPlaylistAlone() {
        if (REUSES_NAME.contains(sut.name)) {
            SkipLedger.skip(SkipCategory.OPEN_FINDING, "${sut.expectations.displayName} reuses a playlist of the same name: F-18, the twin case covers it")
        }
        sameNameTwice()
    }

    /** F-18 on the servers that reuse the name: Cithara's "New playlist" overwrites the existing playlist's songs. */
    @Test
    @OpenFinding("F-18")
    @SpecRequirement("SUB-PLAYLIST-001", "OS-PLAYLIST-001")
    fun createWithAnExistingNameLeavesTheExistingPlaylistAloneOnAServerThatReusesTheName() {
        if (!REUSES_NAME.contains(sut.name)) {
            SkipLedger.skip(SkipCategory.NOT_APPLICABLE, "F-18 does not list ${sut.expectations.displayName} for reused names: the plain case covers it")
        }
        sameNameTwice()
    }

    private fun sameNameTwice() {
        val s = p.songs(4)
        val name = p.name("same-name")
        val first = p.create(name, listOf(s[0], s[1]))
        p.drain()

        p.scenario("createPlaylist", "existing-name", "createPlaylist with the name of an existing playlist of the account")
        val answer = p.ok(p.writer().createPlaylist(null, name, ArrayList(listOf(s[2], s[3]))))
        val second = p.adopt(answer, name)

        p.measure("same name twice: second id ${if (second == first) "is" else "is not"} the first; first playlist now has ${p.entryIds(first).size} entries")
        assertTrue("the second playlist has the id of the first (reused)", second != first)
        assertEquals("the first playlist is untouched", listOf(s[0], s[1]), p.entryIds(first))
        assertEquals("the second playlist has its own songs", listOf(s[2], s[3]), p.entryIds(second))
    }

    /**
     * TC-PLS-06-I, TC-PLS-07-I, SUB-PLAYLIST-001: `createPlaylist` with `playlistId` and no `name` replaces the songs
     * (the new order, a song dropped, a new one added); the playlist keeps its id and its name.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001")
    fun createWithAPlaylistIdReplacesTheSongsAndKeepsTheIdAndTheName() {
        val s = p.songs(4)
        val name = p.name("replace")
        val id = p.create(name, listOf(s[0], s[1], s[2]))
        p.drain()
        val replacement = listOf(s[2], s[0], s[3])

        p.scenario("createPlaylist", "replace", "createPlaylist with playlistId and songId values and no name: the songs are replaced")
        p.ok(p.writer().createPlaylist(id, null, ArrayList(replacement)))
        val request = live.takeRequests().single()

        p.assertTransport(request)
        RequestAssertions.of(request).operation("createPlaylist").parameter("playlistId", id)
            .parameterValues("songId", *replacement.toTypedArray()).lacksParameters("name")
        assertEquals("songs after the replace", replacement, p.entryIds(id))
        val listed = p.listed().filter { it.id == id }
        assertEquals("the playlist keeps its id (one entry in the list)", 1, listed.size)
        assertEquals("the playlist keeps its name", name, listed.single().name)
        p.measure("replace: public=${listed.single().isUniversal}")
    }

    // ==== Update (PLS-05 to PLS-08) =========================================================================

    /** TC-PLS-05-I: `updatePlaylist` with `songIdToAdd` appends the songs, in the order sent, after the existing ones. */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "OS-REQ-001")
    fun songsAreAddedAtTheEndInTheOrderSent() {
        val s = p.songs(5)
        val id = p.create(p.name("add"), listOf(s[0], s[1], s[2]))
        p.drain()

        p.scenario("updatePlaylist", "add-songs", "updatePlaylist with playlistId and songIdToAdd values: appended at the end")
        p.ok(p.writer().updatePlaylist(id, null, null, ArrayList(listOf(s[4], s[3])), null))
        val request = live.takeRequests().single()

        p.assertTransport(request)
        RequestAssertions.of(request).operation("updatePlaylist").parameter("playlistId", id)
            .parameterValues("songIdToAdd", s[4], s[3]).lacksParameters("name", "public", "songIndexToRemove")
        assertEquals("songs after the add", listOf(s[0], s[1], s[2], s[4], s[3]), p.entryIds(id))
    }

    /**
     * TC-PLS-06-I, SUB-PLAYLIST-002: removing the first song, `songIndexToRemove=0` (zero-based, as the app sends the
     * position on screen). Ampache drops a parameter whose value is `0` (F-11), see the twin case.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-002")
    fun theFirstSongIsRemovedByIndexZero() {
        if (DROPS_INDEX_ZERO.contains(sut.name)) {
            SkipLedger.skip(SkipCategory.OPEN_FINDING, "${sut.expectations.displayName} drops songIndexToRemove=0: F-11, the twin case covers it")
        }
        removeFirstSong()
    }

    /** F-11 on Ampache: the answer is ok and the first song stays. The case fails there until the app works around it (PLAYLIST-005). */
    @Test
    @OpenFinding("F-11")
    @SpecRequirement("SUB-PLAYLIST-002")
    fun theFirstSongIsRemovedByIndexZeroOnAServerThatDropsZero() {
        if (!DROPS_INDEX_ZERO.contains(sut.name)) {
            SkipLedger.skip(SkipCategory.NOT_APPLICABLE, "F-11 does not list ${sut.expectations.displayName}: the plain case covers it")
        }
        removeFirstSong()
    }

    private fun removeFirstSong() {
        val s = p.songs(4)
        val id = p.create(p.name("remove-first"), listOf(s[0], s[1], s[2], s[3]))
        p.drain()

        p.scenario("updatePlaylist", "remove-index-0", "updatePlaylist with songIndexToRemove=0: the first song goes")
        val answer = p.ok(p.writer().updatePlaylist(id, null, null, null, arrayListOf(0)))
        val request = live.takeRequests().single()

        p.assertTransport(request)
        RequestAssertions.of(request).operation("updatePlaylist").parameter("playlistId", id).parameterValues("songIndexToRemove", "0")
        p.measure("remove index 0: answer ${answer.status}, ${p.entryIds(id).size} entries left of 4")
        assertEquals("songs after removing index 0", listOf(s[1], s[2], s[3]), p.entryIds(id))
    }

    /**
     * TC-PLS-06-I, SUB-PLAYLIST-002: the index is zero-based over the list as shown: a song in the middle, then the
     * last one, leave the others in order.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-002")
    fun aSongInTheMiddleAndTheLastSongAreRemovedByTheirIndex() {
        val s = p.songs(5)
        val id = p.create(p.name("remove-middle"), s)
        p.drain()

        p.scenario("updatePlaylist", "remove-index-middle", "updatePlaylist with songIndexToRemove=2 of five entries")
        p.ok(p.writer().updatePlaylist(id, null, null, null, arrayListOf(2)))
        RequestAssertions.of(p.taken("updatePlaylist").single()).operation("updatePlaylist").parameterValues("songIndexToRemove", "2")
        assertEquals("after removing index 2", listOf(s[0], s[1], s[3], s[4]), p.entryIds(id))

        p.scenario("updatePlaylist", "remove-index-last", "updatePlaylist with songIndexToRemove=3, the last of four entries")
        p.ok(p.writer().updatePlaylist(id, null, null, null, arrayListOf(3)))
        RequestAssertions.of(p.taken("updatePlaylist").single()).operation("updatePlaylist").parameterValues("songIndexToRemove", "3")
        assertEquals("after removing the last index", listOf(s[0], s[1], s[3]), p.entryIds(id))
    }

    /**
     * TC-PLS-06-I: in a playlist that holds a song twice, the index picks the entry, not the song: removing index 2
     * (the second occurrence) keeps the first.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-002")
    fun theIndexNotTheSongPicksTheEntryThatGoes() {
        val s = p.songs(3)
        val id = p.create(p.name("remove-repeated"), listOf(s[0], s[1], s[0], s[2]))
        p.drain()

        p.scenario("updatePlaylist", "remove-second-occurrence", "updatePlaylist with songIndexToRemove=2: the second of two equal entries")
        p.ok(p.writer().updatePlaylist(id, null, null, null, arrayListOf(2)))
        RequestAssertions.of(live.takeRequests().single()).operation("updatePlaylist").parameterValues("songIndexToRemove", "2")

        assertEquals("the first occurrence stays", listOf(s[0], s[1], s[2]), p.entryIds(id))
    }

    /**
     * TC-PLS-08-I: rename sends the new name only (the contents are not resent); the name, with reserved characters,
     * is read back from the list and the page, and the songs are unchanged.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "SUB-REQ-006")
    fun renameChangesOnlyTheNameAndKeepsTheSongs() {
        val s = p.songs(3)
        val id = p.create(p.name("before-rename"), s)
        p.drain()
        val renamed = p.name("after Mix & Match #1 + 100% \"Live\" é")

        p.scenario("updatePlaylist", "rename", "updatePlaylist with playlistId and name only")
        p.ok(p.writer().updatePlaylist(id, renamed, null, null, null))
        val request = live.takeRequests().single()

        p.assertTransport(request)
        RequestAssertions.of(request).operation("updatePlaylist").parameter("playlistId", id).encodedValue("name", renamed)
            .lacksParameters("songIdToAdd", "songIndexToRemove")
        assertEquals("name in the list", renamed, p.listed().single { it.id == id }.name)
        val page = p.read(id)
        assertEquals("name on the page", renamed, page.name)
        assertEquals("songs after a rename", s, page.entries.orEmpty().map { it.id })
    }

    /**
     * TC-PLS-05-I, F-18: `public=true`, which the chooser sends when its switch is on, is accepted with status ok.
     * What each server makes of it is recorded: Navidrome, Gonic and LMS keep the flag; Nextcloud Music ignores it and
     * reports false; Ampache honours it but makes the playlist private on every update that does not send it.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "OS-PLAYLIST-001")
    fun thePublicFlagIsAcceptedAndWhatTheServerMakesOfItIsRecorded() {
        val id = p.create(p.name("public"), p.songs(2))
        p.drain()

        p.scenario("updatePlaylist", "public-true", "updatePlaylist with public=true")
        p.ok(p.writer().updatePlaylist(id, null, true, null, null))
        val request = live.takeRequests().single()

        p.assertTransport(request)
        RequestAssertions.of(request).operation("updatePlaylist").parameter("playlistId", id).parameter("public", "true")
        val listed = p.listed().single { it.id == id }
        p.measure("public=true was sent; the list reports public=${listed.isUniversal}")
        if (IGNORES_PUBLIC.contains(sut.name)) {
            assertTrue("a server that ignores public reports it public", listed.isUniversal != true)
        } else {
            assertEquals("public after public=true", true, listed.isUniversal)
        }
    }

    /**
     * TC-PLS-05-I, F-18: what the app does to keep a public playlist public. It sends `public=true` with every write
     * on a playlist its cache says is public (`PlaylistRepository.visibilityToSend`), because Ampache makes a playlist
     * private on every update that does not send the flag. With the flag on each write (add, remove, rename) the
     * playlist stays public everywhere the server honours the flag. What the same writes do without the flag is
     * recorded. Skipped where the server ignores `public`.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "OS-PLAYLIST-001")
    fun aPublicPlaylistStaysPublicWhenEveryWriteSendsThePublicFlag() {
        if (IGNORES_PUBLIC.contains(sut.name)) {
            SkipLedger.skip(SkipCategory.NOT_APPLICABLE, "${sut.expectations.displayName} ignores public on update and reports false")
        }
        val s = p.songs(4)
        val id = p.create(p.name("stays-public"), listOf(s[0], s[1]))
        p.scenario("updatePlaylist", "make-public", "updatePlaylist with public=true")
        p.ok(p.writer().updatePlaylist(id, null, true, null, null))
        assertEquals("public after public=true", true, p.listed().single { it.id == id }.isUniversal)

        p.scenario("updatePlaylist", "public-add", "an add that repeats public=true, as the app does for a public playlist")
        p.ok(p.writer().updatePlaylist(id, null, true, ArrayList(listOf(s[2])), null))
        p.scenario("updatePlaylist", "public-remove", "a removal that repeats public=true")
        p.ok(p.writer().updatePlaylist(id, null, true, null, arrayListOf(1)))
        p.scenario("updatePlaylist", "public-rename", "a rename that repeats public=true")
        p.ok(p.writer().updatePlaylist(id, p.name("stays-public renamed"), true, null, null))

        assertEquals("public after three writes that send it", true, p.listed().single { it.id == id }.isUniversal)
        assertEquals("songs after the writes", listOf(s[0], s[2]), p.entryIds(id))
        p.scenario("updatePlaylist", "no-public-add", "an add that does not send public: what the server does with the flag")
        p.ok(p.writer().updatePlaylist(id, null, null, ArrayList(listOf(s[3])), null))
        p.measure("an update without public leaves public=${p.listed().single { it.id == id }.isUniversal}")
    }

    /**
     * F-18: a replace (`createPlaylist` with `playlistId`, which "Edit songs" and Undo send, never with `public`) of a
     * private playlist leaves it private. Ampache forces the playlist public on a replace (`H/Playlist:279-305`), so a
     * private playlist that is edited is published: the twin case covers it. Where the server ignores `public`
     * (Nextcloud Music) every playlist reports private, so the case passes trivially there.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "OS-PLAYLIST-001")
    fun aReplaceKeepsAPrivatePlaylistPrivate() {
        if (REPLACE_MAKES_PUBLIC.contains(sut.name)) {
            SkipLedger.skip(SkipCategory.OPEN_FINDING, "${sut.expectations.displayName} makes a playlist public on a replace: F-18, the twin case covers it")
        }
        replaceOfAPrivatePlaylist()
    }

    /** F-18 on Ampache: Edit songs and Undo publish a private playlist. */
    @Test
    @OpenFinding("F-18")
    @SpecRequirement("SUB-PLAYLIST-001", "OS-PLAYLIST-001")
    fun aReplaceKeepsAPrivatePlaylistPrivateOnAServerThatMakesItPublic() {
        if (!REPLACE_MAKES_PUBLIC.contains(sut.name)) {
            SkipLedger.skip(SkipCategory.NOT_APPLICABLE, "F-18 does not list ${sut.expectations.displayName} for a replace that publishes: the plain case covers it")
        }
        replaceOfAPrivatePlaylist()
    }

    private fun replaceOfAPrivatePlaylist() {
        val s = p.songs(3)
        val id = p.create(p.name("private-replace"), listOf(s[0], s[1]))
        // A rename without the flag is what makes an Ampache playlist private; elsewhere it changes nothing about visibility.
        p.scenario("updatePlaylist", "make-private", "a rename that sends no public: the playlist is private")
        p.ok(p.writer().updatePlaylist(id, p.name("private-replace renamed"), null, null, null))
        if (p.listed().single { it.id == id }.isUniversal == true) {
            SkipLedger.skip(SkipCategory.NOT_APPLICABLE, "${sut.expectations.displayName} keeps the playlist public on a rename: no private playlist to replace")
        }

        p.scenario("createPlaylist", "replace-private", "a replace of a private playlist: the visibility must not change")
        p.ok(p.writer().createPlaylist(id, null, ArrayList(listOf(s[2], s[0]))))
        val after = p.listed().single { it.id == id }
        p.measure("replace of a private playlist: public=${after.isUniversal}")
        assertTrue("a replace made the private playlist public", after.isUniversal != true)
    }

    /**
     * TC-PLS-07-I: "Edit songs" saves with `updatePlaylist` (the name the app holds) and then `createPlaylist` with the
     * full edited list and no name: the playlist keeps its id, has the new name and the new order.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "SUB-PLAYLIST-002")
    fun editSongsRenamesThenReplacesTheContents() {
        val s = p.songs(5)
        val id = p.create(p.name("edit"), listOf(s[0], s[1], s[2], s[3]))
        p.drain()
        val newName = p.name("edited")
        val edited = listOf(s[3], s[1], s[4], s[0])

        p.scenario("updatePlaylist", "edit-rename", "Edit songs, step 1: updatePlaylist with the name")
        p.ok(p.writer().updatePlaylist(id, newName, null, null, null))
        p.scenario("createPlaylist", "edit-replace", "Edit songs, step 2: createPlaylist with playlistId and the whole edited list, no name")
        p.ok(p.writer().createPlaylist(id, null, ArrayList(edited)))
        val requests = live.takeRequests()

        assertEquals("two requests", 2, requests.size)
        RequestAssertions.of(requests[0]).operation("updatePlaylist")
        RequestAssertions.of(requests[1]).operation("createPlaylist").parameter("playlistId", id).lacksParameters("name")
        val page = p.read(id)
        assertEquals("songs after Edit songs", edited, page.entries.orEmpty().map { it.id })
        assertEquals("name after Edit songs", newName, page.name)
    }

    /**
     * TC-PLS-06-I: "Undo" after removing a song reads the server's list (never the cache), puts the song back at its
     * old position and replaces the playlist with `createPlaylist(playlistId)` and no name: the original order returns.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "SUB-PLAYLIST-002")
    fun undoPutsTheRemovedSongBackAtItsOldPosition() {
        val s = p.songs(5)
        val id = p.create(p.name("undo"), s)
        p.scenario("updatePlaylist", "remove-for-undo", "the removal that Undo reverts: songIndexToRemove=1")
        p.ok(p.writer().updatePlaylist(id, null, null, null, arrayListOf(1)))
        assertEquals("after the removal", listOf(s[0], s[2], s[3], s[4]), p.entryIds(id))
        p.drain()

        p.scenario("getPlaylist", "undo-read", "Undo reads the server's list first")
        val current = p.read(id).entries.orEmpty().map { it.id }.toMutableList()
        current.add(1, s[1])
        p.scenario("createPlaylist", "undo-replace", "Undo writes the list with the song back, playlistId and no name")
        p.ok(p.writer().createPlaylist(id, null, ArrayList(current)))
        val requests = live.takeRequests()

        RequestAssertions.of(requests.last()).operation("createPlaylist").parameter("playlistId", id).lacksParameters("name")
        assertEquals("order after Undo", s, p.entryIds(id))
    }

    /**
     * OS-REQ-001: the GET form of every write (what the app sends to a server that does not declare `formPost`)
     * is accepted by the server: create, add, remove, rename and replace, with the parameters in the query.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "SUB-PLAYLIST-002", "OS-REQ-001")
    fun theGetFormOfEveryWriteIsAcceptedToo() {
        val s = p.songs(5)
        val get = p.writer(transport = WriteTransport.get())
        val name = p.name("get-form")
        p.drain()

        p.scenario("createPlaylist", "get-by-name", "createPlaylist as a GET with name and songId values")
        val answer = p.ok(get.createPlaylist(null, name, ArrayList(listOf(s[0], s[1], s[2]))))
        val id = p.adopt(answer, name)
        p.scenario("updatePlaylist", "get-add", "updatePlaylist as a GET with songIdToAdd")
        p.ok(get.updatePlaylist(id, null, null, ArrayList(listOf(s[3])), null))
        p.scenario("updatePlaylist", "get-remove", "updatePlaylist as a GET with songIndexToRemove")
        p.ok(get.updatePlaylist(id, null, null, null, arrayListOf(1)))
        val renamed = p.name("get-form renamed & #1")
        p.scenario("updatePlaylist", "get-rename", "updatePlaylist as a GET with the name")
        p.ok(get.updatePlaylist(id, renamed, null, null, null))
        p.scenario("createPlaylist", "get-replace", "createPlaylist as a GET with playlistId and songId values")
        p.ok(get.createPlaylist(id, null, ArrayList(listOf(s[4], s[0]))))
        val requests = live.takeRequests()

        assertEquals("five writes", 5, requests.size)
        requests.forEach { RequestAssertions.of(it).method("GET") }
        RequestAssertions.of(requests[0]).operation("createPlaylist").parameterValues("songId", s[0], s[1], s[2])
        RequestAssertions.of(requests[1]).operation("updatePlaylist").parameterValues("songIdToAdd", s[3])
        RequestAssertions.of(requests[2]).operation("updatePlaylist").parameterValues("songIndexToRemove", "1")
        RequestAssertions.of(requests[3]).operation("updatePlaylist").encodedValue("name", renamed)
        RequestAssertions.of(requests[4]).operation("createPlaylist").parameterValues("songId", s[4], s[0])
        assertEquals("songs after the five writes", listOf(s[4], s[0]), p.entryIds(id))
        assertEquals("name after the five writes", renamed, p.listed().single { it.id == id }.name)
    }

    // ==== Delete (PLS-09) ===================================================================================

    /**
     * TC-PLS-09-I: `deletePlaylist` is accepted (HTTP 2xx and status ok), the playlist is no longer in the list, and
     * `getPlaylist` of its id is a failed answer. A second delete of the same id is a failed answer too (the code is
     * recorded).
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001")
    fun aDeletedPlaylistIsGoneAndASecondDeleteFails() {
        val id = p.create(p.name("delete"), p.songs(2))
        p.drain()

        p.scenario("deletePlaylist", "ok", "deletePlaylist of a playlist the account owns")
        p.delete(id)
        RequestAssertions.of(live.takeRequests().single()).method("GET").operation("deletePlaylist").parameter("id", id)

        assertFalse("the deleted playlist is still listed", p.listed().any { it.id == id })
        p.scenario("getPlaylist", "after-delete", "getPlaylist of a playlist that was just deleted")
        assertEquals("getPlaylist of a deleted playlist", ResponseStatus.FAILED, p.envelope(p.reader.getPlaylist(id)).status)
        p.scenario("deletePlaylist", "missing", "deletePlaylist of a playlist that is already gone")
        val second = p.envelope(p.reader.deletePlaylist(id))
        p.measure("second delete: status ${second.status}, error ${second.error?.code}")
        assertEquals("a second delete of the same id", ResponseStatus.FAILED, second.status)
    }

    // ==== Other users' playlists (OS-PLAYLIST-001, F-18) ====================================================

    /**
     * OS-PLAYLIST-001, F-18: a public playlist of the admin account that the user account can read is shown with its
     * `owner` and `readonly` (recorded), and the user's writes on it (add a song, rename, delete) change nothing: the
     * server refuses, or (Gonic) answers ok and does nothing. Cithara offers the write actions on such a playlist
     * today (PLAYLIST-004); what it must do is decided by what the server says here. Only playlists this case created
     * (as admin) are written to. Skipped where the user does not see the admin's public playlist.
     */
    @Test
    @SpecRequirement("OS-PLAYLIST-001")
    fun anotherUsersPublicPlaylistIsNotChangedByTheUser() {
        val admin = sut.assumeAccount(AccountRole.ADMIN)
        val adminClient = live.client(admin)
        val s = p.songs(3)
        val id = p.create(p.name("shared"), listOf(s[0], s[1]), client = adminClient)
        p.scenario("updatePlaylist", "make-public", "the admin makes its playlist public")
        p.ok(p.writer(adminClient).updatePlaylist(id, null, true, null, null))
        p.scenario("getPlaylists", "other-user-view", "the user account lists the playlists, including the admin's public one")
        val seen = p.listed().firstOrNull { it.id == id }
        if (seen == null) {
            SkipLedger.skip(SkipCategory.NOT_APPLICABLE, "${sut.expectations.displayName} does not show another account's playlist to the user (private lists or public ignored)")
        }
        p.measure("other user's playlist: owner=${seen.owner == admin.user} readonly=${seen.readonly} public=${seen.isUniversal}")
        assertTrue("owner of the admin's playlist is not the admin", seen.owner == null || seen.owner == admin.user)

        p.scenario("updatePlaylist", "other-user-add", "the user adds a song to the admin's playlist")
        val add = p.envelope(p.writer().updatePlaylist(id, null, null, ArrayList(listOf(s[2])), null))
        p.scenario("updatePlaylist", "other-user-rename", "the user renames the admin's playlist")
        val rename = p.envelope(p.writer().updatePlaylist(id, p.name("taken over"), null, null, null))
        p.scenario("deletePlaylist", "other-user-delete", "the user deletes the admin's playlist")
        val delete = p.envelope(p.writer().deletePlaylist(id))
        p.measure("user's add: ${add.status}/${add.error?.code}, rename: ${rename.status}/${rename.error?.code}, delete: ${delete.status}/${delete.error?.code}")

        p.scenario("getPlaylist", "after-other-user", "the admin reads its playlist after the user's attempts")
        val after = p.read(id, client = adminClient)
        assertEquals("contents after the user's writes", listOf(s[0], s[1]), after.entries.orEmpty().map { it.id })
        assertTrue("the user's rename took effect", after.name?.endsWith("taken over") != true)
        assertTrue("the playlist was deleted by the user", p.listed(client = adminClient).any { it.id == id })
    }

    /**
     * OS-PLAYLIST-001, F-18 (NV-02): the dataset's smart playlist "Recent Releases" (a Navidrome `.nsp` file, 14 songs by
     * its rule: `expected.yaml` `nav-smart-playlist`) is listed with `readonly: true`, which Cithara reads since
     * ARCH-005, and `getPlaylist` returns the result of the rule. The file belongs to the admin account that owns the
     * library import, so the user's list and then the admin's are searched. Read only: the playlist is never written to.
     * Skipped on servers that do not have it (the rule file has no effect there).
     */
    @Test
    @SpecRequirement("OS-PLAYLIST-001")
    fun theSmartPlaylistOfTheDatasetIsListedReadOnly() {
        val clients = listOfNotNull(p.subsonic, sut.account(AccountRole.ADMIN)?.let { live.client(it) })
        p.scenario("getPlaylists", "smart", "the list holds the smart playlist with readonly true")
        val found = clients.firstNotNullOfOrNull { client -> p.listed(client = client).firstOrNull { it.name == SMART_PLAYLIST }?.let { client to it } }
        if (found == null) {
            SkipLedger.skip(SkipCategory.NOT_APPLICABLE, "${sut.expectations.displayName} has no smart playlist from the dataset's .nsp file")
        }
        val (client, smart) = found
        p.measure("smart playlist: readonly=${smart.readonly} songCount=${smart.songCount} owner=${smart.owner != null}")
        assertEquals("readonly of the smart playlist", true, smart.readonly)
        p.scenario("getPlaylist", "smart", "the smart playlist's songs are the result of its rule")
        assertEquals("songs of the smart playlist (its rule: the 2010s)", SMART_PLAYLIST_SONGS, p.read(smart.id, client).entries.orEmpty().size)
    }

    // ==== 600 songs directly (F-07, OS-REQ-001, PLS-12) =====================================================

    /**
     * F-07, OS-REQ-001, TC-PLS-12-I: the 600 songs of the dataset's `gf-shorts` folder in one `createPlaylist` as a form
     * POST, straight to the server: the credentials and the parameters are in the body, not in the URL, every song id
     * is in order, and the playlist has the 600 entries in order.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "OS-REQ-001")
    fun sixHundredSongsAreCreatedByFormPostAndReadBackInOrder() {
        sut.assumeExtensionDeclared("formPost")
        sixHundredByPost(p, live, "direct")
    }

    /**
     * F-07, TC-PLS-12-I: the same list as a GET straight to the server. The request line is long (the length is
     * recorded). What each server does with it is its own limit: the playlist is created with all 600 songs in
     * order, or the request is refused (HTTP 4xx or a failed answer) and no playlist is left behind; never a partial
     * list. This is the limit that the form POST avoids; the app does not send the GET to a server that declares `formPost`.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "OS-REQ-001")
    fun sixHundredSongsAsAGetAreCompleteOrRefusedNeverPartial() {
        sixHundredByGet(p, live, "direct", proxied = false)
    }

    /**
     * F-07, TC-PLS-07-I (Edit songs, Undo): replacing a 600-song playlist as a form POST with the list reversed keeps
     * every entry, in the new order, and the playlist's id.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "OS-REQ-001")
    fun aSixHundredSongReplaceAsAFormPostKeepsTheNewOrder() {
        sut.assumeExtensionDeclared("formPost")
        sixHundredReplace(p, live, "direct")
    }

    /**
     * F-07, TC-PLS-05-I and TC-PLS-12-I ("Save as playlist" into an existing playlist): 600 songs added with one
     * `updatePlaylist` as a form POST to an empty playlist come out in the order sent.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "OS-REQ-001")
    fun sixHundredSongsAreAddedByOneFormPostUpdate() {
        sut.assumeExtensionDeclared("formPost")
        sixHundredAdd(p, live, "direct")
    }

    companion object {
        /** The dataset's Navidrome smart playlist (`pl-smart-recent`) and the songs its rule picks (`expected.yaml` `playlist_entries`). */
        internal const val SMART_PLAYLIST = "Recent Releases"
        internal const val SMART_PLAYLIST_SONGS = 14

        /** F-18 (new observation, see the report): Ampache 8.4.0 sends `readonly: true` for the playlists of their owner. */
        internal val REPORTS_OWN_AS_READONLY = setOf("ampache")

        /**
         * F-18, `API_INTEROPERABILITY_FINDINGS.md`: `createPlaylist` with the name of a public playlist of the caller
         * reuses and refills it (Ampache `Playlist.php:142-157`). The findings list this server only.
         */
        internal val REUSES_NAME = setOf("ampache")

        /** F-11: `songIndexToRemove=0` is dropped (Ampache `App:451`). */
        internal val DROPS_INDEX_ZERO = setOf("ampache")

        /** F-18: a replace by `playlistId` forces the playlist public (Ampache `H/Playlist:279-305`, measured on 8.4.0). */
        internal val REPLACE_MAKES_PUBLIC = setOf("ampache")

        /** The servers whose `public` is ignored on update and always reported false (evidence, Nextcloud Music section 8). */
        internal val IGNORES_PUBLIC = setOf("nextcloud")

        // ---- the 600-song cases, shared with the proxy class ----

        internal fun sixHundredByPost(kit: PlaylistKit, live: LiveRoute, label: String) {
            val ids = kit.shortCuts()
            val name = kit.name("six-hundred-post-$label")
            kit.drain()

            kit.scenario("createPlaylist", "six-hundred-post", "createPlaylist as a form POST with 600 songId values")
            val answer = kit.ok(kit.writer(transport = WriteTransport.formPost()).createPlaylist(null, name, ArrayList(ids)))
            val request = live.takeRequests().single()
            val id = kit.adopt(answer, name)

            kit.assertTransport(request, post = true)
            RequestAssertions.of(request).method("POST").operation("createPlaylist").parameter("name", name).parameterValues("songId", *ids.toTypedArray())
            assertEquals("the 600 songs in order", ids, kit.entryIds(id))
        }

        internal fun sixHundredByGet(kit: PlaylistKit, live: LiveRoute, label: String, proxied: Boolean) {
            val ids = kit.shortCuts()
            val name = kit.name("six-hundred-get-$label")
            kit.drain()

            kit.scenario("createPlaylist", "six-hundred-get", "createPlaylist as a GET with 600 songId values: the whole list or a refusal")
            val response = kit.writer(transport = WriteTransport.get()).createPlaylist(null, name, ArrayList(ids)).execute()
            val request = live.takeRequests().single()
            RequestAssertions.of(request).method("GET").operation("createPlaylist").parameterValues("songId", *ids.toTypedArray())
            val length = request.requestLine.length
            val accepted = response.isSuccessful && response.body()?.subsonicResponse?.status == ResponseStatus.OK
            kit.measure("600 songs as a GET ($label): request line $length bytes, HTTP ${response.code()}, ${if (accepted) "accepted" else "refused"}")

            if (accepted) {
                val id = kit.adopt(response.body()!!.subsonicResponse, name)
                assertEquals("an accepted GET holds the 600 songs in order", ids, kit.entryIds(id))
            } else {
                assertTrue("a refused GET answered neither an HTTP 4xx nor a failed envelope", response.code() in 400..599 || response.isSuccessful)
                kit.scenario("getPlaylists", "after-refused-get", "the list after a refused long GET: no partial playlist")
                assertFalse("a refused GET left a playlist behind", kit.listed().any { it.name == name })
            }
            if (proxied) {
                // nginx's default `large_client_header_buffers 4 8k`: a request line above 8 KB is answered 414 by the proxy.
                if (length > NGINX_REQUEST_LINE_LIMIT) {
                    assertEquals("the proxy's answer to a request line of $length bytes", 414, response.code())
                } else if (length < NGINX_REQUEST_LINE_LIMIT - 512) {
                    assertTrue("the proxy refused a request line of $length bytes", accepted)
                }
            }
        }

        internal fun sixHundredReplace(kit: PlaylistKit, live: LiveRoute, label: String) {
            val ids = kit.shortCuts()
            val id = kit.create(kit.name("six-hundred-replace-$label"), ids.take(3), transport = WriteTransport.formPost())
            val reversed = ids.reversed()
            kit.drain()

            kit.scenario("createPlaylist", "six-hundred-replace", "createPlaylist with playlistId and 600 songId values as a form POST: the contents are replaced")
            kit.ok(kit.writer(transport = WriteTransport.formPost()).createPlaylist(id, null, ArrayList(reversed)))
            val request = live.takeRequests().single()

            kit.assertTransport(request, post = true)
            RequestAssertions.of(request).operation("createPlaylist").parameter("playlistId", id).parameterValues("songId", *reversed.toTypedArray())
            assertEquals("the 600 songs in the new order", reversed, kit.entryIds(id))
        }

        internal fun sixHundredAdd(kit: PlaylistKit, live: LiveRoute, label: String) {
            val ids = kit.shortCuts()
            val id = kit.create(kit.name("six-hundred-add-$label"), emptyList(), transport = WriteTransport.formPost())
            kit.drain()

            kit.scenario("updatePlaylist", "six-hundred-add", "updatePlaylist with playlistId and 600 songIdToAdd values as a form POST")
            kit.ok(kit.writer(transport = WriteTransport.formPost()).updatePlaylist(id, null, null, ArrayList(ids), null))
            val request = live.takeRequests().single()

            kit.assertTransport(request, post = true)
            RequestAssertions.of(request).operation("updatePlaylist").parameter("playlistId", id).parameterValues("songIdToAdd", *ids.toTypedArray())
            assertEquals("the 600 songs in the order sent", ids, kit.entryIds(id))
        }

        /** nginx's `large_client_header_buffers 4 8k`, DOCKER-012: the request line must fit in one 8 KB buffer. */
        internal const val NGINX_REQUEST_LINE_LIMIT = 8192
    }
}

/**
 * INTEG-024, the 600-song cases through the test proxy of DOCKER-012 (`tools/api-compat/proxy`: nginx with its default
 * limits, HTTP port = the server's port + 10, 4611 for Navidrome to 4615 for Nextcloud Music). A request line above 8 KB
 * is answered 414 by the proxy, so the GET of 600 ids is refused there (F-07) and the form POST of the same list goes
 * through. A separate class because it needs a second route (to the proxy, not to the server) with its own mock server.
 * Skipped as `needs configuration` when the proxy does not answer.
 *
 * The expected 414 is the limit of the proxy, not a defect of Cithara: the app sends a form POST to every server
 * that declares `formPost` (PLAYLIST-001, PLAYLIST-002), so these cases carry no `@OpenFinding`.
 */
@RunWith(AndroidJUnit4::class)
class INTEG024ProxySuite {

    private val sut = ServerUnderTest.current()

    @get:Rule
    val live = LiveRoute(sut, liveBaseUrl = proxyUrlOf(sut))

    private val p = PlaylistKit(sut, live)

    @After
    fun removeWhatTheCaseCreated() {
        p.cleanUp()
    }

    private fun proxyUp() {
        val port = sut.expectations.port + PROXY_OFFSET
        val reachable = try {
            Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 2000) }
            true
        } catch (_: java.io.IOException) {
            false
        }
        if (!reachable) SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "the HTTP proxy of ${sut.expectations.displayName} (port $port) does not answer: start it with tools/api-compat/up.sh proxy")
    }

    /** F-07, OS-REQ-001: the 600-id list as a form POST through the proxy is accepted and read back in order. */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "OS-REQ-001")
    fun sixHundredSongsAreCreatedByFormPostThroughTheProxy() {
        proxyUp()
        sut.assumeExtensionDeclared("formPost")
        INTEG024Suite.sixHundredByPost(p, live, "proxy")
    }

    /**
     * F-07: the 600-id list as a GET through the proxy: a request line above nginx's 8 KB buffer is answered 414 and
     * nothing is created. Where the ids are short enough to fit (the line is measured and recorded) the proxy lets it
     * through and the playlist is complete.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "OS-REQ-001")
    fun sixHundredSongsAsAGetThroughTheProxyAreRefusedAboveTheRequestLineLimit() {
        proxyUp()
        INTEG024Suite.sixHundredByGet(p, live, "proxy", proxied = true)
    }

    /** F-07, Edit songs and Undo: replacing a 600-song playlist as a form POST through the proxy keeps the new order. */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "OS-REQ-001")
    fun aSixHundredSongReplaceAsAFormPostThroughTheProxyKeepsTheNewOrder() {
        proxyUp()
        sut.assumeExtensionDeclared("formPost")
        INTEG024Suite.sixHundredReplace(p, live, "proxy")
    }

    /** F-07, Save as playlist into an existing playlist: 600 songs added by one form POST `updatePlaylist` through the proxy. */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "OS-REQ-001")
    fun sixHundredSongsAreAddedByOneFormPostUpdateThroughTheProxy() {
        proxyUp()
        sut.assumeExtensionDeclared("formPost")
        INTEG024Suite.sixHundredAdd(p, live, "proxy")
    }

    private companion object {
        const val PROXY_OFFSET = 10

        /** The address of the server with the proxy's HTTP port (the live path, such as Nextcloud Music's, is kept). */
        fun proxyUrlOf(sut: ServerUnderTest): String =
            sut.baseUrl.toHttpUrl().newBuilder().port(sut.expectations.port + PROXY_OFFSET).build().toString().trimEnd('/')
    }
}

/**
 * What both classes of INTEG-024 share: the clients of the account, the dataset songs, the playlists a case created
 * and their clean-up. One per case (a field of the class), built after the [LiveRoute] rule it uses.
 */
internal class PlaylistKit(private val sut: ServerUnderTest, private val live: LiveRoute) {

    private val expectations get() = sut.expectations

    /** `it-i024-<random>`: the prefix of every playlist name of this case. */
    private val tag = "it-i024-" + UUID.randomUUID().toString().substring(0, 8)

    private val created = ArrayList<Pair<Subsonic, String>>()
    private val clients = LinkedHashSet<Subsonic>()

    private val account: ServerUnderTest.Account get() = sut.assumeAccount(AccountRole.USER)

    val subsonic: Subsonic by lazy { live.client(account).also { clients += it } }

    /** What the app does on this server: a form POST where `formPost` is declared, else the GET. */
    private val declared = WriteTransport { expectations.declaresExtension("formPost") }

    private val readers = HashMap<Subsonic, PlaylistClient>()

    /** Reads; the transport does not matter for them. */
    val reader: PlaylistClient get() = readerOf(subsonic)

    private fun readerOf(client: Subsonic): PlaylistClient = readers.getOrPut(client) { PlaylistClient(client, declared) }

    /** The playlist client for writes with the transport the app picks on this server, or [transport]. */
    fun writer(client: Subsonic = subsonic, transport: WriteTransport = declared): PlaylistClient {
        clients += client
        return if (transport === declared) readerOf(client) else PlaylistClient(client, transport)
    }

    fun name(label: String): String = "$tag $label"

    fun scenario(operation: String, name: String, expected: String) {
        live.scenario(operation, name, expected = expected)
    }

    fun measure(text: String) = println("INTEG-024 measure: ${sut.name} $text")

    /** Drops the requests of the setup, so that `takeRequests` gives the case's own. */
    fun drain() {
        live.takeRequests()
    }

    /** The requests since the last take that are calls of [operation] (the reads in between are dropped). */
    fun taken(operation: String): List<RecordedRequest> =
        live.takeRequests().filter { it.requestUrl!!.pathSegments.last() == operation }

    // ---- answers ----

    /** The answer of a call that must reach the server: HTTP 2xx and an envelope. */
    fun envelope(call: Call<ApiResponse>): SubsonicResponse {
        val response = call.execute()
        assertTrue("the server answered HTTP ${response.code()}", response.isSuccessful)
        return response.body()!!.subsonicResponse
    }

    /** An envelope whose status is ok. */
    fun ok(call: Call<ApiResponse>): SubsonicResponse {
        val answer = envelope(call)
        assertEquals("status (error code ${answer.error?.code})", ResponseStatus.OK, answer.status)
        return answer
    }

    /** What a form POST must look like: POST, form body, and no query (no credential in the URL). */
    fun assertTransport(request: RecordedRequest, post: Boolean = expectations.declaresExtension("formPost")) {
        RequestAssertions.of(request).method(if (post) "POST" else "GET")
        if (post) {
            assertTrue("the body is not a form", request.headers["Content-Type"]?.startsWith("application/x-www-form-urlencoded") == true)
            assertNull("a form POST left a query in the URL", request.requestUrl!!.encodedQuery)
        }
    }

    // ---- playlists ----

    /** The id of the playlist a create answered, or (a server that answers no playlist) found by [name]; it is deleted at the end of the case. */
    fun adopt(answer: SubsonicResponse, name: String, client: Subsonic = subsonic): String {
        val answered: String? = answer.playlist?.let { it.id }
        val id = answered?.takeIf { it.isNotBlank() }
            ?: listed(client = client, scenarioName = "lookup").firstOrNull { it.name == name }?.id
            ?: throw AssertionError("the created playlist is neither in the answer nor in the list")
        created += client to id
        return id
    }

    /** Creates a playlist named [name] with [ids] and returns its id; it is deleted at the end of the case. */
    fun create(
        name: String,
        ids: List<String>,
        client: Subsonic = subsonic,
        transport: WriteTransport = declared,
        scenarioName: String = "setup",
    ): String {
        scenario("createPlaylist", scenarioName, "a setup write: a playlist of the case")
        val answer = ok(writer(client, transport).createPlaylist(null, name, ArrayList(ids)))
        return adopt(answer, name, client)
    }

    fun listed(client: Subsonic = subsonic, scenarioName: String? = null): List<Playlist> {
        scenarioName?.let { scenario("getPlaylists", it, "a read that finds a playlist of the case") }
        return ok(readerOf(client).getPlaylists()).playlists?.playlists.orEmpty()
    }

    fun read(id: String, client: Subsonic = subsonic): PlaylistWithSongs =
        ok(readerOf(client).getPlaylist(id)).playlist ?: throw AssertionError("getPlaylist answered ok without a playlist")

    fun entryIds(id: String): List<String> {
        scenario("getPlaylist", "read-back", "a read that checks what a write did")
        return read(id).entries.orEmpty().map { it.id }
    }

    fun delete(id: String, client: Subsonic = subsonic) {
        scenario("deletePlaylist", "setup", "a delete of a playlist of the case")
        ok(writer(client).deletePlaylist(id))
        created.removeAll { it.second == id }
    }

    /** Deletes every playlist the case made, then any playlist with the case's name prefix that the bookkeeping missed. Never throws. */
    fun cleanUp() {
        scenario("deletePlaylist", "cleanup", "the end of the case: the playlists it made are removed")
        created.toList().forEach { (client, id) -> runCatching { readerOf(client).deletePlaylist(id).execute() } }
        created.clear()
        scenario("getPlaylists", "cleanup", "the end of the case: a sweep for the case's own playlists")
        clients.toList().forEach { client ->
            runCatching {
                readerOf(client).getPlaylists().execute().body()?.subsonicResponse?.playlists?.playlists.orEmpty()
                    .filter { it.name?.startsWith(tag) == true }
                    .forEach { runCatching { readerOf(client).deletePlaylist(it.id).execute() } }
            }
        }
    }

    // ---- songs ----

    private val source by lazy { LibraryRemoteDataSource(SubsonicLibraryApi(subsonic)) }

    private fun <T> remote(block: suspend (LibraryRemoteDataSource) -> RemoteResult<T>): T =
        when (val result = runBlocking { block(source) }) {
            is RemoteResult.Success -> result.value
            is RemoteResult.Failure -> throw AssertionError("the library request failed: ${result.error.code}")
        }

    /** The album catalogue in one page of 500 (the dataset has about 20 albums), read once. */
    private val catalogue by lazy {
        scenario("getAlbumList2", "lookup", "a read that finds a dataset album by its name")
        remote { it.getAlbumListPage("alphabeticalByName", 500, 0, null) }
    }

    private val albumSongs = HashMap<String, List<Child>>()

    /** The songs of every album called [title] (a server may split a dataset album), in the order the server gives them; read once. */
    private fun songsOfAlbum(title: String): List<Child> = albumSongs.getOrPut(title) {
        val albums = catalogue.filter { it.name == title }
        assertTrue("the catalogue has no album '$title'", albums.isNotEmpty())
        scenario("getAlbum", "lookup", "a read that finds the songs of a dataset album")
        albums.flatMap { album -> remote { it.getAlbum(album.id!!) }.songs.orEmpty() }
    }

    /** The id of the song [title] of the album [album] of the dataset. */
    fun song(album: String, title: String): String {
        val found = songsOfAlbum(album).filter { it.title == title }
        assertTrue("the album '$album' has no song '$title'", found.isNotEmpty())
        return found.first().id
    }

    private val harbour: List<String> by lazy { songsOfAlbum("Harbour Lights").map { it.id } }

    private val shorts: List<String> by lazy { songsOfAlbum("Short Cuts").map { it.id } }

    /** [count] distinct song ids of the dataset's album "Harbour Lights" (six songs). */
    fun songs(count: Int): List<String> {
        assertTrue("the album 'Harbour Lights' has fewer than $count songs", harbour.size >= count)
        return harbour.take(count)
    }

    /** The 600 song ids of the dataset's album "Short Cuts" (folder `gf-shorts`), in the server's order. */
    fun shortCuts(): List<String> {
        assertEquals("songs of the album 'Short Cuts'", 600, shorts.size)
        return shorts
    }
}
