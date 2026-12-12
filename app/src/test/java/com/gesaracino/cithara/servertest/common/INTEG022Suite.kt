@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 (RecordedRequest) is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.common

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.core.search.SearchFilter
import com.gesaracino.cithara.core.search.SearchResults
import com.gesaracino.cithara.core.search.SearchResultsLayout
import com.gesaracino.cithara.core.search.SearchSuggestionMapper
import com.gesaracino.cithara.core.search.SongPaging
import com.gesaracino.cithara.core.search.SuggestionType
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.RemoteResult
import com.gesaracino.cithara.library.remote.SubsonicLibraryApi
import com.gesaracino.cithara.repository.SearchingRepository
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.OpenFinding
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.servertest.support.SkipCategory
import com.gesaracino.cithara.servertest.support.SkipLedger
import com.gesaracino.cithara.subsonic.RetrofitClient
import com.gesaracino.cithara.subsonic.api.searching.SearchingService
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SearchResult3
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import kotlinx.coroutines.runBlocking
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call
import java.text.Normalizer
import java.util.Locale

/**
 * INTEG-022: the real API client against each live server for search (inventory area SRCH: TC-SRCH-02-I, TC-SRCH-03-I,
 * TC-SRCH-05-I and TC-SRCH-06-I; requirement SUB-SEARCH-001). Every request goes through [LiveRoute], so a
 * `-PserverRecord=true` run records it; without the switch it only forwards. Every case names the scenario of what it
 * sends.
 *
 * What is run, by group (the group titles are the comments in the body):
 * - **The requests Cithara sends** (SRCH-02, SRCH-03, SRCH-05): the typed suggestions (`search3` with 5 of each type),
 *   the results page (100 songs, 50 albums, 50 artists), the top result (the artist or album named like the query), the
 *   fields a result row and the queue read, an answer with no match, the active library as `musicFolderId`, and the
 *   top result's Play (the album's tracks in order, the artist's albums and songs).
 * - **An empty query** (FU-34): `query=` and a missing `query`, which the client passes through; what each server answers
 *   is measured (a line `INTEG-022 measure:` in the test output) and asserted.
 * - **Play all** (SRCH-06): the page request (`songCount=1000`, `songOffset`, zero album and artist counts), the paging of
 *   `SongPaging` with the production page size and with smaller pages over the 600 one-second tracks of the dataset
 *   (title `Tick 001` to `Tick 600`): the offsets, the last short page, the empty page after an exact multiple.
 * - **Unicode and reserved characters** (SRCH-02, SRCH-03): the titles of the dataset with `&`, `+`, `#`, `%`, quotes,
 *   accents, Cyrillic and Japanese, typed in full: the request is encoded correctly and the item is found; how a
 *   server folds accents and case, and what it does with `%`, differs and is recorded per server.
 * - **Matching** (F-27): the things the specification does not define and the servers do differently: songs found by
 *   the name of their artist, a later word of a name, every word of the query having to match.
 *
 * The repositories and view models read the active server from the preferences (`App.getSubsonicClientInstance(false)`)
 * and `SearchingRepository` opens the Room database, which the route does not touch. The cases therefore drive the
 * production `SearchingClient` (and, for a parameter it reads from the preferences, the production `SearchingService`)
 * with the arguments `SearchingRepository` sends (its constants are used), and the production pure code that the
 * search screen runs on the answer: `SearchSuggestionMapper`, `SearchResults`, `SearchResultsLayout` and `SongPaging`.
 * `SearchSuggestionSource.allSongs` is not built (it needs the repository): the page function it gives `SongPaging` is
 * repeated here, line by line. The playlists that a search shows are matched locally and are not a server matter.
 *
 * What a server is expected to do comes from the dataset files (`tools/api-compat/dataset/spec.yaml`: the names
 * searched for; `expected.yaml`, entries `*-search`, `*-paging`: the documented matching and caps) and from what the live
 * servers answered on 2026-11-25. The matching behaviours that differ between servers are in the private object
 * [Matching] (the servers that fold accents, fold the case of non-ASCII letters, treat `%` as a wildcard); a case
 * compares the server with it and says in its message which entry to change when a server's behaviour changes.
 *
 * Open findings: F-27 (search matching, "no client change" says the finding: the cases record what Cithara depends on).
 * For each behaviour that the finding lists a server for, a pair of cases checks the same thing: the plain case runs
 * where the server conforms and is skipped as `open finding` where the finding lists the server; the case with
 * `@OpenFinding` runs only where the server is affected (an expected failure today, "finding fixed" the day the server
 * changes) and is skipped as `not applicable` elsewhere.
 *
 * Writes: none. Every case only reads, so nothing needs cleaning up and no case asserts on state another suite can
 * change (counts of the dataset's own searchable items only; the dataset is not written by any suite). There is no
 * exclusive case: nothing here locks a server or needs a pristine state.
 *
 * Nothing prints a credential, a request line or an address; `RequestAssertions` messages name parameters only. The
 * measure lines contain dataset names (invented) and counts.
 */
@RunWith(AndroidJUnit4::class)
class INTEG022Suite {

    private val sut = ServerUnderTest.current()

    @get:Rule
    val live = LiveRoute(sut)

    // ---- helpers ---------------------------------------------------------------------------------------------

    private val account: ServerUnderTest.Account get() = sut.assumeAccount(AccountRole.USER)

    private val subsonic by lazy { live.client(account) }

    /** The production client behind `SearchingRepository`. */
    private val searching by lazy { subsonic.searchingClient }

    /** The production Retrofit service of the client, for the arguments the preferences would fill (the active library). */
    private val service: SearchingService by lazy { RetrofitClient(subsonic).retrofit.create(SearchingService::class.java) }

    private val library by lazy { LibraryRemoteDataSource(SubsonicLibraryApi(subsonic)) }

    private var scenarioNumber = 0

    private fun scenario(operation: String, name: String, expected: String) {
        live.scenario(operation, name, expected = expected)
    }

    private fun measure(text: String) = println("INTEG-022 measure: ${sut.name} $text")

    private fun notApplicable(reason: String): Nothing = SkipLedger.skip(SkipCategory.NOT_APPLICABLE, reason)

    /** The answer of a call that must reach the server: HTTP 200 and an envelope. */
    private fun envelopeOf(call: Call<ApiResponse>): SubsonicResponse {
        val response = call.execute()
        assertTrue("the server answered HTTP ${response.code()}", response.isSuccessful)
        return response.body()!!.subsonicResponse
    }

    private fun ok(call: Call<ApiResponse>): SubsonicResponse {
        val envelope = envelopeOf(call)
        assertEquals("status (error code ${envelope.error?.code})", ResponseStatus.OK, envelope.status)
        return envelope
    }

    /** The value of a library request, or the case fails with the classified error code (never a request). */
    private fun <T> remote(block: suspend (LibraryRemoteDataSource) -> RemoteResult<T>): T =
        when (val result = runBlocking { block(library) }) {
            is RemoteResult.Success -> result.value
            is RemoteResult.Failure -> throw AssertionError("the library request failed: ${result.error.code}")
        }

    /** One `search3` exchange: the answer's envelope and the request that carried it. */
    private class Searched(val envelope: SubsonicResponse, val request: RecordedRequest) {
        val result: SearchResult3? get() = envelope.searchResult3
        val artists: List<ArtistID3> get() = result?.artists.orEmpty().filterNotNull()
        val albums: List<AlbumID3> get() = result?.albums.orEmpty().filterNotNull()
        val songs: List<Child> get() = result?.songs.orEmpty().filterNotNull()

        val artistNames: Set<String> get() = artists.mapNotNull { it.name }.toSet()
        val albumNames: Set<String> get() = albums.mapNotNull { it.name }.toSet()
        val songTitles: Set<String> get() = songs.mapNotNull { it.title }.toSet()

        fun summary(): String = "artists ${artists.size}, albums ${albums.size}, songs ${songs.size}"
    }

    /**
     * `search3` as `SearchingRepository` sends it (the production client), under a scenario of its own, with the
     * request taken from the route. The answer must be an ok envelope.
     */
    private fun search(
        query: String,
        songCount: Int = SearchingRepository.RESULT_SONGS,
        songOffset: Int = 0,
        albumCount: Int = SearchingRepository.RESULT_ALBUMS,
        albumOffset: Int = 0,
        artistCount: Int = SearchingRepository.RESULT_ARTISTS,
        artistOffset: Int = 0,
        name: String,
        expected: String,
    ): Searched {
        scenario("search3", "$name-${++scenarioNumber}", expected)
        live.takeRequests()
        val envelope = ok(searching.search3(query, songCount, songOffset, albumCount, albumOffset, artistCount, artistOffset))
        return Searched(envelope, live.takeRequests().single())
    }

    /** The wire shape of a `search3` request: the operation, `GET` and all seven arguments (the library is checked apart). */
    private fun assertSearchRequest(
        searched: Searched,
        query: String,
        songCount: Int,
        songOffset: Int,
        albumCount: Int,
        albumOffset: Int,
        artistCount: Int,
        artistOffset: Int,
    ) {
        RequestAssertions.of(searched.request).method("GET").operation("search3")
            .encodedValue("query", query)
            .parameter("songCount", songCount.toString()).parameter("songOffset", songOffset.toString())
            .parameter("albumCount", albumCount.toString()).parameter("albumOffset", albumOffset.toString())
            .parameter("artistCount", artistCount.toString()).parameter("artistOffset", artistOffset.toString())
            .lacksParameters("musicFolderId")
    }

    private fun normalise(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)

    private fun tick(number: Int): String = "Tick %03d".format(number)

    private val allTicks: List<String> get() = (1..SHORT_TRACKS).map(::tick)

    /** The Play all collection of `SearchSuggestionSource.allSongs`, with a page size: the same page function. */
    private fun playAll(query: String, pageSize: Int, name: String): List<Child> {
        scenario("search3", "$name-${++scenarioNumber}", "songs only (album and artist counts 0), songOffset advancing by the songs received")
        return runBlocking {
            SongPaging.fetchAll(pageSize) { offset, limit ->
                val response = searching.search3(query, limit, offset, 0, 0, 0, 0).execute()
                val body = if (response.isSuccessful) response.body() else null
                val envelope = body?.subsonicResponse
                if (envelope == null || envelope.status == ResponseStatus.FAILED) null
                else envelope.searchResult3?.songs.orEmpty().filterNotNull()
            }
        }
    }

    /**
     * What each server does that the specification leaves open, observed on the live servers on 2026-11-25 and
     * consistent with `expected.yaml` (`*-search`). A case compares the server with these sets; when a server's
     * version changes its behaviour, change the set, not the case.
     */
    private object Matching {
        /** The query `Cafe` finds `Café Nocturne` and `Renee` finds `Renée Caillaux`. LMS and Nextcloud Music do not fold accents. */
        val foldsAccents = setOf("navidrome", "gonic", "ampache")

        /** The lower-case `ночной` finds `Ночной поезд` and `été` finds `Été à Montréal`. Gonic and LMS fold the case of ASCII letters only. */
        val foldsNonAsciiCase = setOf("navidrome", "ampache", "nextcloud")

        /** A `%` in the query is read literally: `100%` finds only `100% Sure`. The others read it as a wildcard or drop it and find `Tick 100` too. */
        val percentIsLiteral = setOf("lms", "ampache")
    }

    /** Servers the finding document lists as affected for [behaviour] of F-27, confirmed on the live servers on 2026-11-25. */
    private fun affectedBy(behaviour: String): Boolean = sut.name in when (behaviour) {
        // songs match on the title only: LMS, Gonic (and Ampache, which also takes the first word as a prefix)
        "songs-by-artist" -> setOf("lms", "gonic", "ampache")
        // Ampache matches the start of a name only: a later word finds nothing
        "later-word" -> setOf("ampache")
        // Ampache joins the words with OR
        "every-word" -> setOf("ampache")
        // Gonic keeps the transliterated form of a song title: the title as tagged (accents, Cyrillic) is not found
        "exact-unicode-title" -> setOf("gonic")
        else -> emptySet()
    }

    /** The plain case of a behaviour F-27 lists for some servers: skipped there, the twin runs instead. */
    private fun skipWhereOpen(behaviour: String, twin: String) {
        if (affectedBy(behaviour)) {
            SkipLedger.skip(SkipCategory.OPEN_FINDING, "${sut.expectations.displayName} is listed by F-27 ($behaviour): $twin covers it")
        }
    }

    /** The case with `@OpenFinding`: it runs only where F-27 lists the server for the behaviour. */
    private fun runOnlyWhereOpen(behaviour: String) {
        if (!affectedBy(behaviour)) notApplicable("F-27 does not list ${sut.expectations.displayName} for $behaviour: the plain case covers it")
    }

    // ==== The requests Cithara sends (TC-SRCH-02-I, TC-SRCH-03-I, TC-SRCH-05-I) =============================

    /**
     * TC-SRCH-02-I: the typed suggestions ask for 5 artists, 5 albums and 5 songs from offset 0, without a library when
     * none is selected. `Tick` matches 600 songs, so a server that honours `songCount` returns exactly 5; `Quartz` finds
     * the artist, and the rows the mapper builds are the artist first, none without an id or a name, at most 12.
     */
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun typedSuggestionsAskForFiveOfEachType() {
        val many = search("Tick", 5, 0, 5, 0, 5, 0, "typed-suggestions", "search3 with 5 songs, 5 albums and 5 artists from offset 0")
        assertSearchRequest(many, "Tick", 5, 0, 5, 0, 5, 0)
        assertEquals("songs: 600 match, 5 asked", 5, many.songs.size)
        assertTrue("albums above the count of 5: ${many.albums.size}", many.albums.size <= 5)
        assertTrue("artists above the count of 5: ${many.artists.size}", many.artists.size <= 5)

        val artist = search("Quartz", 5, 0, 5, 0, 5, 0, "typed-suggestions", "search3 with 5 songs, 5 albums and 5 artists from offset 0")
        assertSearchRequest(artist, "Quartz", 5, 0, 5, 0, 5, 0)
        assertTrue("the artist 'The Quartz Ensemble' is not suggested: ${artist.artistNames}", "The Quartz Ensemble" in artist.artistNames)
        val rows = SearchSuggestionMapper.map(artist.result, emptyList(), "Quartz")
        assertTrue("no suggestion row", rows.isNotEmpty())
        assertTrue("more rows than the cap of ${SearchSuggestionMapper.MAX_TOTAL}: ${rows.size}", rows.size <= SearchSuggestionMapper.MAX_TOTAL)
        assertEquals("the first row is the artist", SuggestionType.ARTIST, rows.first().type)
        for (row in rows) {
            assertFalse("a row has no id", row.id.isBlank())
            assertFalse("a row has no title", row.title.isBlank())
        }
        measure("typed suggestions for 'Quartz': ${artist.summary()}, ${rows.size} row(s)")
    }

    /**
     * TC-SRCH-03-I: the results page asks for 100 songs, 50 albums and 50 artists from offset 0. `Tick` has 600 songs, so
     * exactly 100 come back (the cap is honoured on every server) and the artist `Tick Tock Quartet`; Play all cannot
     * name a number (the page is at its cap), the chips offer All, Songs and Artists, and the top result is the artist.
     */
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun theResultsPageAsksForOneHundredSongsAndFiftyAlbumsAndArtists() {
        val searched = search("Tick", name = "results-page", expected = "search3 with 100 songs, 50 albums and 50 artists from offset 0")
        assertSearchRequest(searched, "Tick", 100, 0, 50, 0, 50, 0)
        assertEquals("songs: 600 match, 100 asked", SearchingRepository.RESULT_SONGS, searched.songs.size)
        assertTrue("albums above the count of 50", searched.albums.size <= SearchingRepository.RESULT_ALBUMS)
        assertTrue("the artist 'Tick Tock Quartet' is not in the answer: ${searched.artistNames}", "Tick Tock Quartet" in searched.artistNames)

        val results = SearchResults.of("Tick", searched.result, emptyList())
        assertNull("Play all names a number although the page is at its cap", SearchResultsLayout.playAllCount(results, SearchingRepository.RESULT_SONGS))
        val filters = SearchResultsLayout.filters(results)
        assertTrue("the chips are $filters", filters.containsAll(listOf(SearchFilter.ALL, SearchFilter.SONGS, SearchFilter.ARTISTS)))
        assertEquals("the top result", "Tick Tock Quartet", SearchResultsLayout.topResult(results)?.title)
        assertEquals("the 'All' chip lists ${SearchResultsLayout.ALL_SONGS} songs", SearchResultsLayout.ALL_SONGS, SearchResultsLayout.songs(results, SearchFilter.ALL).size)
        assertTrue("'See all' for songs", SearchResultsLayout.hasMore(results, SuggestionType.SONG))
        measure("results page for 'Tick': ${searched.summary()}")
    }

    /**
     * TC-SRCH-03-I: the top result is the artist, else the album, whose name equals the query ignoring case and accents,
     * whatever the order the server answers in (LMS answers in id order, Gonic in no order). The album `Harbour Lights`
     * wins over the song of the same name, `Renée Caillaux` is an artist, `Café Nocturne` and `Two Windows` are albums.
     */
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun theTopResultIsTheItemNamedLikeTheQuery() {
        val cases = listOf(
            Triple("Dust & Echoes", SuggestionType.ARTIST, "Dust & Echoes"),
            Triple("Lumen Fields", SuggestionType.ARTIST, "Lumen Fields"),
            Triple("Renée Caillaux", SuggestionType.ARTIST, "Renée Caillaux"),
            Triple("Harbour Lights", SuggestionType.ALBUM, "Harbour Lights"),
            Triple("Café Nocturne", SuggestionType.ALBUM, "Café Nocturne"),
            Triple("Two Windows", SuggestionType.ALBUM, "Two Windows"),
        )
        for ((query, type, title) in cases) {
            val searched = search(query, name = "top-result", expected = "the item named like the query is in the answer")
            val top = SearchResultsLayout.topResult(SearchResults.of(query, searched.result, emptyList()))
            assertNotNull("no top result for '$query' (${searched.summary()})", top)
            assertEquals("the type of the top result for '$query'", type, top!!.type)
            assertEquals("the top result for '$query'", title, top.title)
        }
    }

    /**
     * TC-SRCH-02-I, TC-SRCH-03-I: what a result row and the queue read from an answer: songs, albums and artists with an id
     * and a name or title, no entry twice, each song with a duration and its album and artist, each album with its song
     * count; and the ids are good ones: `getSong`, `getAlbum` and `getArtist` open what the row stands for.
     */
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun resultsCarryTheFieldsTheRowsAndTheQueueRead() {
        val searched = search("Harbour Lights", name = "result-fields", expected = "songs, albums and artists with ids and the fields of a row")
        assertTrue("the song 'Harbour Lights' is not in the answer: ${searched.songTitles}", "Harbour Lights" in searched.songTitles)
        assertTrue("the album 'Harbour Lights' is not in the answer: ${searched.albumNames}", "Harbour Lights" in searched.albumNames)

        assertEquals("a song id appears twice", searched.songs.size, searched.songs.map { it.id }.toSet().size)
        for (song in searched.songs) {
            assertFalse("a song has no id", song.id.isBlank())
            assertFalse("a song has no title", song.title.isNullOrBlank())
            assertTrue("a song has no duration", (song.duration ?: 0) > 0)
            assertFalse("song '${song.title}' has no artist", song.artist.isNullOrBlank())
            assertFalse("song '${song.title}' has no album", song.album.isNullOrBlank())
        }
        for (album in searched.albums) {
            assertFalse("an album has no id", album.id.isNullOrBlank())
            assertFalse("an album has no name", album.name.isNullOrBlank())
            assertTrue("album '${album.name}' has no song count", (album.songCount ?: 0) > 0)
        }
        val artists = search("Lumen Fields", name = "result-fields", expected = "songs, albums and artists with ids and the fields of a row")
        for (artist in artists.artists) {
            assertFalse("an artist has no id", artist.id.isNullOrBlank())
            assertFalse("an artist has no name", artist.name.isNullOrBlank())
        }

        // The ids of the rows open what they stand for (FEAT-SRCH-04 follows them).
        val song = searched.songs.first { it.title == "Harbour Lights" }
        scenario("getSong", "from-search", "the song of a search row")
        assertEquals("getSong of a search id", "Harbour Lights", ok(subsonic.browsingClient.getSong(song.id)).song?.title)
        val album = searched.albums.first { it.name == "Harbour Lights" }
        scenario("getAlbum", "from-search", "the album of a search row")
        assertEquals("getAlbum of a search id", "Harbour Lights", remote { it.getAlbum(album.id!!) }.name)
        val artist = artists.artists.first { it.name == "Lumen Fields" }
        scenario("getArtist", "from-search", "the artist of a search row")
        assertEquals("getArtist of a search id", "Lumen Fields", remote { it.getArtist(artist.id!!) }.name)
    }

    /**
     * TC-SRCH-03-I: a query that matches nothing is an ok answer with no entries (a missing or an empty `searchResult3`):
     * the results page shows "no results", the suggestions are empty, there is no top result and no chip.
     */
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun aQueryThatMatchesNothingIsAnEmptyResult() {
        val searched = search("zzqqxx", name = "no-match", expected = "an ok answer with no artist, album or song")

        assertTrue("the server found something: ${searched.summary()}", searched.artists.isEmpty() && searched.albums.isEmpty() && searched.songs.isEmpty())
        assertTrue("no suggestion row expected", SearchSuggestionMapper.map(searched.result, emptyList(), "zzqqxx").isEmpty())
        val results = SearchResults.of("zzqqxx", searched.result, emptyList())
        assertTrue("the results are not empty", results.isEmpty())
        assertNull("a top result", SearchResultsLayout.topResult(results))
        assertTrue("a chip is offered", SearchResultsLayout.filters(results).isEmpty())
        measure("no match: searchResult3 is ${if (searched.result == null) "absent" else "present (lists ${if (searched.result!!.songs == null) "omitted" else "empty"})"}")
    }

    /**
     * TC-SRCH-02-I, TC-SRCH-03-I: the active library goes as `musicFolderId`. `SearchingClient` reads it from the preferences,
     * so the case calls the production service with the id of the folder the server lists: the request carries it, and with
     * the only library selected the answer is the unfiltered one. Nextcloud Music ignores `musicFolderId` (the
     * evidence says so), and a folder id that does not exist is measured (not asserted: the servers differ).
     */
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun theActiveLibraryIsSentAsMusicFolderId() {
        scenario("getMusicFolders", "list", "musicFolder entries with id and name")
        val folders = ok(subsonic.browsingClient.getMusicFolders()).musicFolders?.musicFolders.orEmpty()
        assertTrue("the server lists no music folder", folders.isNotEmpty())
        val folderId = folders.first().id!!
        val unfiltered = search("Quartz", name = "all-libraries", expected = "the answer without musicFolderId")

        scenario("search3", "music-folder", "search3 with musicFolderId of the music folder the server lists")
        live.takeRequests()
        val filtered = ok(service.search3(subsonic.params, "Quartz", 100, 0, 50, 0, 50, 0, folderId))
        val sent = live.takeRequests().single()
        RequestAssertions.of(sent).method("GET").operation("search3").parameter("query", "Quartz").parameter("musicFolderId", folderId)

        val inFolder = Searched(filtered, sent)
        assertEquals("artists with the first folder selected", unfiltered.artistNames, inFolder.artistNames)
        assertEquals("albums with the first folder selected", unfiltered.albumNames, inFolder.albumNames)
        assertEquals("songs with the first folder selected", unfiltered.songTitles, inFolder.songTitles)
        measure("musicFolderId of a listed folder: same answer (${folders.size} folder(s) listed)")

        scenario("search3", "music-folder-unknown", "search3 with a musicFolderId that no folder has")
        live.takeRequests()
        val response = service.search3(subsonic.params, "Quartz", 100, 0, 50, 0, 50, 0, "987654321").execute()
        val envelope = if (response.isSuccessful) response.body()?.subsonicResponse else null
        live.takeRequests()
        measure(
            "musicFolderId that does not exist: HTTP ${response.code()}, status ${envelope?.status}, error ${envelope?.error?.code}, " +
                (envelope?.searchResult3?.let { Searched(envelope, sent).summary() } ?: "no searchResult3"),
        )
    }

    // ==== An empty query (FU-34) ===============================================================================

    /**
     * FU-34: `SearchingClient` passes an empty query through (`query=`; the search screen trims and does not send
     * one, but nothing below it stops one). Measured on every server: an ok answer that lists the library (up to the
     * counts) on all five. A query with no `query` argument at all and the quoted empty string `""` are measured too,
     * and a one-character query (the screen sends none: it waits for two). The empty query is asserted to answer ok with
     * songs, and the request to carry `query=` empty.
     */
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun anEmptyQueryIsPassedThroughAndAnswersWithTheLibrary() {
        val searched = search("", name = "empty-query", expected = "search3 with query= empty: the servers list the library (up to the counts) or nothing")
        RequestAssertions.of(searched.request).method("GET").operation("search3").parameterValues("query", "")
            .parameter("songCount", "100").parameter("albumCount", "50").parameter("artistCount", "50")
        assertEquals("songs of an empty query with a count of 100", 100, searched.songs.size)
        assertTrue("artists of an empty query", searched.artists.isNotEmpty())
        assertTrue("albums of an empty query", searched.albums.isNotEmpty())
        measure("empty query (query=): ${searched.summary()}")

        scenario("search3", "no-query-argument", "search3 without query: a server may answer error 10 or list the library")
        live.takeRequests()
        val missing = service.search3(subsonic.params, null, 100, 0, 50, 0, 50, 0, null).execute()
        val missingEnvelope = if (missing.isSuccessful) missing.body()?.subsonicResponse else null
        val missingRequest = live.takeRequests().single()
        RequestAssertions.of(missingRequest).method("GET").operation("search3").lacksParameters("query")
        measure(
            "no query argument: HTTP ${missing.code()}, status ${missingEnvelope?.status}, error ${missingEnvelope?.error?.code}, " +
                (missingEnvelope?.searchResult3?.let { Searched(missingEnvelope, missingRequest).summary() } ?: "no searchResult3"),
        )

        scenario("search3", "quoted-empty-query", "search3 with query=\"\" (two quote characters): the specification's empty query")
        live.takeRequests()
        val quoted = service.search3(subsonic.params, "\"\"", 100, 0, 50, 0, 50, 0, null).execute()
        val quotedEnvelope = if (quoted.isSuccessful) quoted.body()?.subsonicResponse else null
        val quotedRequest = live.takeRequests().single()
        measure(
            "query of two quote characters: HTTP ${quoted.code()}, status ${quotedEnvelope?.status}, " +
                (quotedEnvelope?.searchResult3?.let { Searched(quotedEnvelope, quotedRequest).summary() } ?: "no searchResult3"),
        )

        scenario("search3", "one-character-query", "search3 with a one-character query")
        live.takeRequests()
        val oneChar = ok(searching.search3("a", 100, 0, 50, 0, 50, 0))
        measure("one-character query 'a': ${Searched(oneChar, live.takeRequests().single()).summary()}")
    }

    // ==== Play all (TC-SRCH-06-I) ===============================================================================

    /**
     * TC-SRCH-06-I: Play all asks for songs only: `songCount=1000`, `songOffset=0`, album and artist counts 0. The 600
     * short tracks fit in the page on every server (LMS refuses a count above 1000, not 1000), so `SongPaging` makes one
     * request, sees a short page and stops; the songs are `Tick 001` to `Tick 600`, each once.
     */
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun playAllAsksForOneThousandSongsAtOffsetZeroAndStopsOnTheShortPage() {
        val songs = playAll("Tick", SongPaging.PAGE_SIZE, "play-all")
        val requests = live.takeRequests()

        assertEquals("requests for 600 songs in a page of 1000", 1, requests.size)
        RequestAssertions.of(requests.single()).method("GET").operation("search3").encodedValue("query", "Tick")
            .parameter("songCount", "1000").parameter("songOffset", "0")
            .parameter("albumCount", "0").parameter("albumOffset", "0")
            .parameter("artistCount", "0").parameter("artistOffset", "0")
        assertEquals("a song is queued twice", songs.size, songs.map { it.id }.toSet().size)
        assertEquals("songs of Play all for 'Tick'", SHORT_TRACKS, songs.size)
        assertEquals("the titles", allTicks.toSet(), songs.mapNotNull { it.title }.toSet())
        measure("Play all of 'Tick': ${songs.size} songs in 1 request")
    }

    /**
     * TC-SRCH-06-I: the offsets. With pages of 250 the client asks for `songOffset` 0, 250 and 500 with `songCount=250`;
     * the pages hold 250, 250 and 100 songs, the last one short, and together the 600 songs, none twice and none missed.
     * (Gonic keeps no order and LMS answers in id order: a page boundary must not repeat or skip a song.)
     */
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun playAllPagesByOffsetUntilAShortPage() {
        val songs = playAll("Tick", 250, "play-all-pages-of-250")
        val requests = live.takeRequests()

        assertEquals("one request per page", listOf(0, 250, 500), requests.map {
            RequestAssertions.of(it).method("GET").operation("search3").parameter("songCount", "250")
                .parameter("albumCount", "0").parameter("artistCount", "0")
            it.requestUrl!!.queryParameter("songOffset")!!.toInt()
        })
        assertEquals("a song is queued twice (a page boundary repeats one)", songs.size, songs.map { it.id }.toSet().size)
        assertEquals("the titles of the 3 pages", allTicks.toSet(), songs.mapNotNull { it.title }.toSet())
        measure("Play all of 'Tick' in pages of 250: ${songs.size} songs in ${requests.size} requests")
    }

    /**
     * TC-SRCH-06-I: after pages that are all full the client cannot tell it has the end, so it asks once more: with pages
     * of 300 (600 songs) it sends `songOffset` 0, 300 and 600, the third answer is an empty page (an ok answer, no `song`
     * entries) and the loop ends with the 600 songs. A page far beyond the end (`songOffset=5000`) is empty too.
     */
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun playAllEndsOnAnEmptyPageAfterFullPages() {
        val songs = playAll("Tick", 300, "play-all-pages-of-300")
        val requests = live.takeRequests()

        assertEquals("one request per page and one to find the end", listOf(0, 300, 600), requests.map { it.requestUrl!!.queryParameter("songOffset")!!.toInt() })
        assertEquals("a song is queued twice", songs.size, songs.map { it.id }.toSet().size)
        assertEquals("the titles", allTicks.toSet(), songs.mapNotNull { it.title }.toSet())

        val far = search("Tick", 300, 5000, 0, 0, 0, 0, "page-beyond-the-end", "an ok answer with no song for an offset beyond the last match")
        assertTrue("songs at offset 5000: ${far.songs.size}", far.songs.isEmpty())
        measure("Play all of 'Tick' in pages of 300: ${songs.size} songs in ${requests.size} requests; offset 5000: ${far.songs.size} songs")
    }

    /**
     * TC-SRCH-06-I: the zero counts for albums and artists read as "none". Servers that skip a type at 0 return none;
     * Ampache turns a count of 0 into 20 (the evidence says so), so it may return albums and artists: the client reads the
     * songs only, so the case asserts the songs, never more than 20 of a type, and none of a type where the server skips it.
     */
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun zeroAlbumAndArtistCountsAreReadAsNone() {
        val searched = search("Tick", 1000, 0, 0, 0, 0, 0, "zero-counts", "search3 with album and artist counts 0: no albums or artists, or at most the server's default")

        assertEquals("songs with a count of 1000", SHORT_TRACKS, searched.songs.size)
        assertTrue("albums at count 0: ${searched.albums.size}", searched.albums.size <= 20)
        assertTrue("artists at count 0: ${searched.artists.size}", searched.artists.size <= 20)
        if (sut.name != "ampache") {
            assertTrue("albums at count 0: ${searched.albums.size}", searched.albums.isEmpty())
            assertTrue("artists at count 0: ${searched.artists.size}", searched.artists.isEmpty())
        }
        measure("counts 0: ${searched.summary()}")
    }

    // ==== Unicode and reserved characters (TC-SRCH-02-I, TC-SRCH-03-I) =========================================

    /** A name searched for by its full text, and the list it must appear in. */
    private enum class Kind { SONG, ALBUM, ARTIST }

    private fun found(searched: Searched, kind: Kind, name: String): Boolean = when (kind) {
        Kind.SONG -> name in searched.songTitles
        Kind.ALBUM -> name in searched.albumNames
        Kind.ARTIST -> name in searched.artistNames
    }

    /** Searches each (kind, name) by its full text and returns the ones that are not in the right list; the wire is checked for each. */
    private fun missing(items: List<Pair<Kind, String>>, name: String): List<String> {
        val missing = ArrayList<String>()
        for ((kind, text) in items) {
            val searched = search(text, name = name, expected = "the $kind named exactly like the query is in the answer")
            assertSearchRequest(searched, text, 100, 0, 50, 0, 50, 0)
            if (!found(searched, kind, text)) missing += "$kind '$text' (${searched.summary()})"
        }
        return missing
    }

    /**
     * TC-SRCH-03-I: titles with reserved characters typed in full. The `query` argument is encoded (`&`, `+`, `#`, `%`,
     * `"`, `'`, `=`, parentheses and spaces never appear raw) and decodes to the title, and the server finds the song,
     * album or artist of that name: `Salt & Pepper`, `Two + Two = Five`, `Track #9 (Reprise)`, `100% Sure`,
     * `She Said "Maybe"`, `Rain's Own Answer`, the album `Sparks & Embers + Ashes #3 (100% Live)` and the artist `Dust & Echoes`.
     */
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun titlesWithReservedCharactersAreEncodedAndFoundByTheirFullTitle() {
        val missing = missing(
            listOf(
                Kind.SONG to "Salt & Pepper",
                Kind.SONG to "Two + Two = Five",
                Kind.SONG to "Track #9 (Reprise)",
                Kind.SONG to "100% Sure",
                Kind.SONG to "She Said \"Maybe\"",
                Kind.SONG to "Rain's Own Answer",
                Kind.ALBUM to "Sparks & Embers + Ashes #3 (100% Live)",
                Kind.ARTIST to "Dust & Echoes",
            ),
            "reserved-characters",
        )

        assertTrue("not found by the full title: $missing", missing.isEmpty())
    }

    /**
     * TC-SRCH-03-I: the song `100% Sure` is found by `100%` on every server, and what else comes with it depends on how the
     * server reads the `%`: LMS and Ampache read it literally and find only that song; Navidrome (the punctuation is
     * dropped), Gonic and Nextcloud Music (an unescaped SQL wildcard) also find `Tick 100` and the like. Recorded in
     * [Matching]; the answer is ok in all cases and the song is always there.
     */
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun aPercentSignInTheQueryIsReadLiterallyOnlyWhereTheServerDoesSo() {
        val searched = search("100%", name = "percent-sign", expected = "100% Sure, and where % is a wildcard or dropped also titles with 100 in them")
        assertSearchRequest(searched, "100%", 100, 0, 50, 0, 50, 0)

        assertTrue("'100% Sure' is not found: ${searched.songTitles.take(5)}", "100% Sure" in searched.songTitles)
        val literal = searched.songs.all { it.title.orEmpty().contains("100%") }
        measure("'100%' finds ${searched.songs.size} song(s); literal: $literal")
        assertEquals(
            "the server reads '%' ${if (literal) "literally" else "as a wildcard or drops it"}: change Matching.percentIsLiteral if its behaviour changed",
            sut.name in Matching.percentIsLiteral, literal,
        )
    }

    private val unicodeTitles = listOf(
        Kind.SONG to "Été à Montréal",
        Kind.SONG to "Señorita del Mañana",
        Kind.SONG to "Smørrebrød Blues",
        Kind.SONG to "Ångström Waltz",
        Kind.ALBUM to "Café Nocturne",
        Kind.ARTIST to "Renée Caillaux",
        Kind.SONG to "Первый снег",
        Kind.SONG to "Огни над рекой",
        Kind.ALBUM to "Тихие Огни",
        Kind.ARTIST to "Северный Ветер",
        Kind.SONG to "始発電車",
        Kind.SONG to "夜明けの地図",
        Kind.ALBUM to "夜明けの地図",
        Kind.ARTIST to "星屑ラジオ",
    )

    /**
     * TC-SRCH-03-I: names with accents, Cyrillic and Japanese typed exactly as they are tagged. The query is sent as
     * UTF-8 percent escapes and the server finds the item. Where F-27 lists the server (Gonic keeps a transliterated form
     * of a song title and the Cyrillic text of an album or artist is not matched), the twin case below runs instead.
     */
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun namesInOtherScriptsAreEncodedAndFoundByTheirFullTitle() {
        skipWhereOpen("exact-unicode-title", "namesInOtherScriptsAreEncodedAndFoundByTheirFullTitleOnAServerThatTransliterates")

        val missing = missing(unicodeTitles, "unicode-names")

        assertTrue("not found by the full name: $missing", missing.isEmpty())
    }

    /** F-27 twin of [namesInOtherScriptsAreEncodedAndFoundByTheirFullTitle]: Gonic does not find an accented title or Cyrillic text typed as tagged. */
    @OpenFinding("F-27")
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun namesInOtherScriptsAreEncodedAndFoundByTheirFullTitleOnAServerThatTransliterates() {
        runOnlyWhereOpen("exact-unicode-title")

        val missing = missing(unicodeTitles, "unicode-names")
        measure("names not found by their full text: ${missing.size} of ${unicodeTitles.size}: ${missing.map { it.substringBefore(" (") }}")

        assertTrue("not found by the full name: $missing", missing.isEmpty())
    }

    /**
     * TC-SRCH-03-I: how the server folds accents and case, recorded per server in [Matching] (the servers differ and
     * the specification does not say): `Cafe` and `Renee` find the accented names where the server folds accents; the
     * lower-case `ночной` and `été` find `Ночной поезд` and `Été à Montréal` where it folds the case of non-ASCII
     * letters. A user who types without accents finds nothing on the others: Cithara cannot change it.
     */
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun accentAndCaseFoldingFollowTheServer() {
        val cafe = search("Cafe", name = "fold-accents", expected = "Café Nocturne where the server folds accents, else nothing")
        val renee = search("Renee", name = "fold-accents", expected = "Renée Caillaux where the server folds accents, else nothing")
        val foldsAccents = "Café Nocturne" in cafe.albumNames && "Renée Caillaux" in renee.artistNames
        val partial = ("Café Nocturne" in cafe.albumNames) != ("Renée Caillaux" in renee.artistNames)
        assertFalse("accents are folded for an album but not for an artist (or the reverse): ${cafe.summary()} / ${renee.summary()}", partial)
        measure("folds accents: $foldsAccents")
        assertEquals(
            "the server ${if (foldsAccents) "folds" else "does not fold"} accents: change Matching.foldsAccents if its behaviour changed",
            sut.name in Matching.foldsAccents, foldsAccents,
        )

        val night = search("ночной", name = "fold-case", expected = "Ночной поезд where the server folds the case of non-ASCII letters, else nothing")
        val ete = search("été", name = "fold-case", expected = "Été à Montréal where the server folds the case of non-ASCII letters, else nothing")
        val foldsCase = "Ночной поезд" in night.songTitles && "Été à Montréal" in ete.songTitles
        val partialCase = ("Ночной поезд" in night.songTitles) != ("Été à Montréal" in ete.songTitles)
        assertFalse("the case of Cyrillic is folded but not that of Latin accents (or the reverse): ${night.summary()} / ${ete.summary()}", partialCase)
        measure("folds the case of non-ASCII letters: $foldsCase")
        assertEquals(
            "the server ${if (foldsCase) "folds" else "does not fold"} the case of non-ASCII letters: change Matching.foldsNonAsciiCase if its behaviour changed",
            sut.name in Matching.foldsNonAsciiCase, foldsCase,
        )
    }

    // ==== Matching (F-27) =======================================================================================

    /** The songs of the artist `Fenwick Lane` by the title, and the query that names the artist. */
    private val fenwickSongs = setOf("Beach Radio", "Neon Parking Lot")

    /**
     * TC-SRCH-03-I (F-27): the artist's name finds the artist's songs. Navidrome and Nextcloud Music match a song on its
     * artist and album names too; LMS, Gonic and Ampache match a song on the title only, so the results page shows an artist
     * and no song for the same query. Where F-27 lists the server, the twin below runs instead.
     */
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun theNameOfAnArtistFindsTheSongsOfTheArtist() {
        skipWhereOpen("songs-by-artist", "theNameOfAnArtistFindsTheSongsOfTheArtistOnAServerThatMatchesTitlesOnly")

        val searched = search("Fenwick Lane", name = "songs-by-artist", expected = "the artist and, where songs match on the artist's name too, their songs")

        assertTrue("the artist is not found: ${searched.artistNames}", "Fenwick Lane" in searched.artistNames)
        assertTrue("the songs of the artist are not found: ${searched.songTitles}", searched.songTitles.containsAll(fenwickSongs))
    }

    /** F-27 twin: LMS, Gonic and Ampache match songs on the title only. */
    @OpenFinding("F-27")
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun theNameOfAnArtistFindsTheSongsOfTheArtistOnAServerThatMatchesTitlesOnly() {
        runOnlyWhereOpen("songs-by-artist")

        val searched = search("Fenwick Lane", name = "songs-by-artist", expected = "the artist and, where songs match on the artist's name too, their songs")
        measure("'Fenwick Lane': ${searched.summary()}")

        assertTrue("the artist is not found: ${searched.artistNames}", "Fenwick Lane" in searched.artistNames)
        assertTrue("the songs of the artist are not found: ${searched.songTitles}", searched.songTitles.containsAll(fenwickSongs))
    }

    private val laterWords = listOf(Kind.ALBUM to "Nocturne" to "Café Nocturne", Kind.ARTIST to "Echoes" to "Dust & Echoes", Kind.SONG to "Reprise" to "Track #9 (Reprise)")

    private fun laterWordMisses(): List<String> = laterWords.mapNotNull { (query, title) ->
        val (kind, text) = query
        val searched = search(text, name = "later-word", expected = "the $kind '$title' where a later word of a name matches")
        if (found(searched, kind, title)) null else "'$text' does not find the $kind '$title' (${searched.summary()})"
    }

    /**
     * TC-SRCH-02-I (F-27): a later word of a name finds it: `Nocturne` the album `Café Nocturne`, `Echoes` the artist
     * `Dust & Echoes`, `Reprise` the song `Track #9 (Reprise)`. Ampache matches the start of a name only; the twin below
     * runs there.
     */
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun aLaterWordOfANameFindsIt() {
        skipWhereOpen("later-word", "aLaterWordOfANameFindsItOnAServerThatMatchesTheStartOfANameOnly")

        val misses = laterWordMisses()

        assertTrue("$misses", misses.isEmpty())
    }

    /** F-27 twin: Ampache matches a word at the start of a whole name only. */
    @OpenFinding("F-27")
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun aLaterWordOfANameFindsItOnAServerThatMatchesTheStartOfANameOnly() {
        runOnlyWhereOpen("later-word")

        val misses = laterWordMisses()
        measure("later words not found: ${misses.size} of ${laterWords.size}: $misses")

        assertTrue("$misses", misses.isEmpty())
    }

    /**
     * TC-SRCH-03-I (F-27): every word of the query must match. `Tick 001` finds the song `Tick 001` and nothing that lacks
     * `001` in its title, artist or album names. Ampache joins the words with OR and answers with the whole short-tracks
     * list (the artist, and 100 songs, `Tick 001` first because it comes first by id); the twin below runs there.
     */
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun everyWordOfTheQueryHasToMatch() {
        skipWhereOpen("every-word", "everyWordOfTheQueryHasToMatchOnAServerThatJoinsWordsWithOr")

        val misfits = wordsMisfits("Tick 001")

        assertTrue("items that do not contain every word: $misfits", misfits.isEmpty())
    }

    /** F-27 twin: Ampache joins the words of a query with OR. */
    @OpenFinding("F-27")
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun everyWordOfTheQueryHasToMatchOnAServerThatJoinsWordsWithOr() {
        runOnlyWhereOpen("every-word")

        val misfits = wordsMisfits("Tick 001")
        measure("'Tick 001': ${misfits.size} item(s) without every word, for example ${misfits.take(3)}")

        assertTrue("items that do not contain every word: $misfits", misfits.isEmpty())
    }

    /** The items of the answer to [query] that lack a word of it in every name they are matched on (title, artist, album, or the name itself). */
    private fun wordsMisfits(query: String): List<String> {
        val searched = search(query, name = "every-word", expected = "only the items that contain every word of the query")
        assertTrue("'$query' finds no song at all: ${searched.summary()}", searched.songs.isNotEmpty())
        val words = normalise(query).split(' ').filter { it.isNotBlank() }
        fun lacks(vararg names: String?): Boolean {
            val text = names.filterNotNull().joinToString(" ") { normalise(it) }
            return words.any { it !in text }
        }
        return buildList {
            searched.songs.filter { lacks(it.title, it.artist, it.album) }.forEach { add("song '${it.title}'") }
            searched.albums.filter { lacks(it.name, it.artist) }.forEach { add("album '${it.name}'") }
            searched.artists.filter { lacks(it.name) }.forEach { add("artist '${it.name}'") }
        }
    }

    // ==== Top result Play (TC-SRCH-05-I) ========================================================================

    /**
     * TC-SRCH-05-I: Play on a top result that is an album: the album found by search is opened with `getAlbum`, and its songs
     * are in track order (the order they play): `Two Windows` has `Open Shutters`, `Her Side of the Glass`, `His Side of
     * the Glass`, `Curtains Drawn`, one disc.
     */
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun playOnTheTopResultAlbumQueuesItsTracksInOrder() {
        val searched = search("Two Windows", name = "play-album", expected = "the album named like the query is the top result")
        val top = SearchResultsLayout.topResult(SearchResults.of("Two Windows", searched.result, emptyList()))
        assertEquals("the top result", SuggestionType.ALBUM, top?.type)

        scenario("getAlbum", "from-search", "the album of the top result, songs in track order")
        val album = remote { it.getAlbum(top!!.id) }

        val songs = album.songs.orEmpty()
        assertEquals("the album's songs in order", listOf("Open Shutters", "Her Side of the Glass", "His Side of the Glass", "Curtains Drawn"), songs.map { it.title })
        assertEquals("track numbers", listOf(1, 2, 3, 4), songs.map { it.track })
    }

    /**
     * TC-SRCH-05-I: Play on a top result that is an artist: `getArtist` lists the albums (`Harbour Lights` and `Words Without
     * Music` for `Lumen Fields`), each opens with `getAlbum`, and together they give the songs the shuffle picks from.
     */
    @Test
    @SpecRequirement("SUB-SEARCH-001")
    fun playOnTheTopResultArtistReachesTheAlbumsAndSongsOfTheArtist() {
        val searched = search("Lumen Fields", name = "play-artist", expected = "the artist named like the query is the top result")
        val top = SearchResultsLayout.topResult(SearchResults.of("Lumen Fields", searched.result, emptyList()))
        assertEquals("the top result", SuggestionType.ARTIST, top?.type)

        scenario("getArtist", "from-search", "the artist of the top result with its albums")
        val artist = remote { it.getArtist(top!!.id) }
        val albums = artist.albums.orEmpty()
        val names = albums.mapNotNull { it.name }.toSet()
        assertTrue("the artist's albums: $names", names.containsAll(listOf("Harbour Lights", "Words Without Music")))

        val titles = HashSet<String>()
        for (album in albums.filter { it.name == "Harbour Lights" || it.name == "Words Without Music" }) {
            scenario("getAlbum", "from-search", "an album of the top result artist")
            titles += remote { it.getAlbum(album.id!!) }.songs.orEmpty().mapNotNull { it.title }
        }
        val expected = setOf(
            "Foghorn Overture", "Salt on the Rail", "Gulls Over Pier Nine", "Lanterns on the Quay", "Slack Water", "Harbour Lights",
            "Embedded Verse", "Timed Chorus", "Plain Page", "Both Ways", "Silent Page",
        )
        assertEquals("songs of the two albums", expected, titles)
    }

    private companion object {
        /** The one-second tracks of the generated folder `gf-shorts` (`Tick 001` to `Tick 600`). */
        const val SHORT_TRACKS = 600
    }
}
