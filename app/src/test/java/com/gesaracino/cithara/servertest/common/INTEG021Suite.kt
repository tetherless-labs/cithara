@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 (RecordedRequest) is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.common

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.remote.ArtistIndex
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.RemoteResult
import com.gesaracino.cithara.library.remote.SubsonicLibraryApi
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.OpenFinding
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.servertest.support.SkipCategory
import com.gesaracino.cithara.servertest.support.SkipLedger
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.AlbumWithSongsID3
import com.gesaracino.cithara.subsonic.models.ArtistID3
import com.gesaracino.cithara.subsonic.models.ArtistWithAlbumsID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.MusicFolder
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.Starred2
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.subsonic.utils.EmptyDateTypeAdapter
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import kotlinx.coroutines.runBlocking
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call
import java.io.File
import java.util.Calendar
import java.util.Date

/**
 * INTEG-021: the real API client against each live server for browsing, lists and library sync (inventory areas
 * HOME and LIB: TC-HOME-01-I to TC-HOME-12-I and TC-LIB-01-I to TC-LIB-23-I). Every request goes through [LiveRoute],
 * so a `-PserverRecord=true` run records it; without the switch it only forwards. Every case names the scenario of
 * what it sends.
 *
 * What is run, by group (the group titles are the comments in the body):
 * - **Library sync** (LIB-02, LIB-03, LIB-23): `LibraryRemoteDataSource` with the route's client: the paging of
 *   `getAlbumList2` (`alphabeticalByName`, pages of 500 and of 5), the end of the list, `getScanStatus` and
 *   `getArtists` as change tokens (`lastScan`, `lastModified`: only some servers send them, F-21), `getStarred2`, and
 *   the classification of an answer for an unknown music folder. None of it depends on a token a server may not send.
 * - **Browsing by tags** (LIB-08, LIB-10, LIB-12, LIB-16): `getAlbum` (multi-disc order, discs in sub-directories,
 *   a compilation, an album by two artists, header counts), `getSong`, `getArtist`, `getArtistInfo2`,
 *   `getAlbumInfo2`, the answer for an id that does not exist, the asset-link and "Go to" lookups.
 * - **Folder browsing** (LIB-17 to LIB-21, F-20): `getMusicFolders`, `getIndexes` for every folder, the songs at the
 *   root of a folder (`child`), `getMusicDirectory` down to a song, the recursive collection of "Play folder", the
 *   folder-only list of "Download folder", and the active library as `musicFolderId`.
 * - **Genres, years and random songs** (LIB-04 to LIB-07, HOME-02, HOME-03): `getGenres`, the genre page
 *   (`getRandomSongs` with `genre`, `getSongsByGenre` in pages of 100 and 500), the filter page, the decade page, the
 *   Discovery and Shuffle samples. F-15 (LMS ignores `genre`, `fromYear`, `toYear`) is covered by a pair of cases per
 *   behaviour (see below).
 * - **Album lists and Home** (HOME-01, HOME-10 to HOME-12, LIB-15): `byYear` for the New releases section, the two
 *   Flashback probes (F-27: Gonic and Ampache do not honour the reversed range), `newest`, `recent` and `frequent`,
 *   the refresh bundle of the Home tab (including `getShares` where the server has no handler), `getBookmarks`.
 * - **Starred sections and artist radio** (HOME-05 to HOME-07, HOME-09, LIB-11, LIB-13, LIB-14): the starred song,
 *   album and artist are starred, read back through `getStarred2` with a parsable date and unstarred; `getTopSongs` by
 *   artist name and, where declared, by artist id; `getSimilarSongs` and `getSimilarSongs2`; the albums an artist's
 *   Play all and Shuffle read.
 *
 * The repositories and view models read the active server from the preferences (`App.getSubsonicClientInstance(false)`),
 * which the route does not touch, so the cases drive the production clients and the production `LibraryRemoteDataSource`
 * directly with the parameters the repositories send (named in each case; `RequestAssertions` checks them on the wire).
 * The Home sections and Library pages are therefore not run; their requests are.
 *
 * What a server is expected to do comes from `ServerExpectations` (unsupported operations, extensions) and from the
 * dataset files: `tools/api-compat/dataset/expected.yaml` gives the album and song counts of the server
 * (`count_adjustments`, read here because the Kotlin deltas of `ServerExpectations` are older than the observed
 * values) and the effect of every dataset case on the counts; `spec.yaml` is the source of the names and tags the
 * cases look for. Ids are found by browsing, never typed in.
 *
 * Open findings: F-15 and F-27 are server behaviours that Cithara works around or still depends on. For each one a
 * pair of cases checks the same thing: the plain case runs where the server conforms and is skipped as `open finding`
 * where the finding lists the server; the case with `@OpenFinding` runs where the server is affected (an expected
 * failure today, "finding fixed" the day the server or Cithara changes) and is skipped as `not applicable` elsewhere.
 * F-20 (root songs not read) and F-21 (sync signals only Navidrome sends) are fixed by LIB-002 and LIB-007, so their
 * cases carry no annotation: a failure there is a regression.
 *
 * Writes: only the starred sections case stars three items of the dataset (a song of the short tracks, the short
 * tracks' album and their artist, chosen so that no other suite uses them) and unstars them in a `finally`. Nothing
 * asserts on the full starred list, on playlists or on a play queue. The change tokens are compared with themselves
 * only in an exclusive run (`CITHARA_IT_EXCLUSIVE=true`), because a scan started by another suite moves them.
 *
 * Nothing prints a credential, a request line or an address; `RequestAssertions` messages name parameters only.
 */
@RunWith(AndroidJUnit4::class)
class INTEG021Suite {

    private val sut = ServerUnderTest.current()

    @get:Rule
    val live = LiveRoute(sut)

    private val expectations get() = sut.expectations

    // ---- helpers ---------------------------------------------------------------------------------------------

    private val account: ServerUnderTest.Account get() = sut.assumeAccount(AccountRole.USER)

    private val subsonic by lazy { live.client(account) }

    private val source by lazy { LibraryRemoteDataSource(SubsonicLibraryApi(subsonic)) }

    private fun scenario(operation: String, name: String, expected: String) {
        live.scenario(operation, name, expected = expected)
    }

    /** Setup reads: named `lookup` so that the meaningful exchange of a case is the last one under its own name. */
    private fun lookup(operation: String) = scenario(operation, "lookup", "a read that finds a dataset item by its name")

    private fun measure(text: String) = println("INTEG-021 measure: ${sut.name} $text")

    private fun notApplicable(reason: String): Nothing = SkipLedger.skip(SkipCategory.NOT_APPLICABLE, reason)

    /** The answer of a call that must reach the server: HTTP 200 and an envelope. */
    private fun envelopeOf(call: Call<ApiResponse>): SubsonicResponse {
        val response = call.execute()
        assertTrue("the server answered HTTP ${response.code()}", response.isSuccessful)
        return response.body()!!.subsonicResponse
    }

    /** An envelope whose status is ok. */
    private fun ok(call: Call<ApiResponse>): SubsonicResponse {
        val envelope = envelopeOf(call)
        assertEquals("status (error code ${envelope.error?.code})", ResponseStatus.OK, envelope.status)
        return envelope
    }

    /** The value of a library request, or the case fails with the classified error code (never a request). */
    private fun <T> remote(block: suspend (LibraryRemoteDataSource) -> RemoteResult<T>): T =
        when (val result = runBlocking { block(source) }) {
            is RemoteResult.Success -> result.value
            is RemoteResult.Failure -> throw AssertionError("the library request failed: ${result.error.code}")
        }

    private fun currentYear(): Int = Calendar.getInstance().get(Calendar.YEAR)

    /** The whole catalogue in pages of 500, as the sync reads it. */
    private fun catalogue(): List<AlbumID3> {
        lookup("getAlbumList2")
        val albums = ArrayList<AlbumID3>()
        var offset = 0
        while (true) {
            val page = remote { it.getAlbumListPage("alphabeticalByName", PAGE, offset, null) }
            albums += page
            if (page.size < PAGE) return albums
            offset += PAGE
            assertTrue("the catalogue does not end", offset < 10_000)
        }
    }

    private fun artistIndex(): ArtistIndex {
        lookup("getArtists")
        return remote { it.getArtistIndex(null) }
    }

    private fun albumsNamed(name: String): List<AlbumID3> = catalogue().filter { it.name == name }

    private fun albumNamed(name: String): AlbumID3 {
        val found = albumsNamed(name)
        assertTrue("the catalogue has no album '$name'", found.isNotEmpty())
        return found.first()
    }

    /** `getAlbum` of [id]; with [named] the exchange is recorded under that scenario instead of `lookup`. */
    private fun albumWithSongs(id: String, named: String? = null, expected: String = ""): AlbumWithSongsID3 {
        if (named == null) lookup("getAlbum") else scenario("getAlbum", named, expected)
        return remote { it.getAlbum(id) }
    }

    /** Every song of every album called [name] (a server may split one dataset album into several). */
    private fun songsOfAlbumsNamed(name: String): List<Child> =
        albumsNamed(name).flatMap { albumWithSongs(it.id!!).songs.orEmpty() }

    private fun songNamed(album: String, title: String): Child {
        val found = songsOfAlbumsNamed(album).filter { it.title == title }
        assertTrue("the album '$album' has no song '$title'", found.isNotEmpty())
        return found.first()
    }

    private fun artistNamed(name: String): ArtistID3 {
        val found = artistIndex().artists.filter { it.name == name }
        assertTrue("the artist index has no artist '$name'", found.isNotEmpty())
        return found.first()
    }

    private fun artistWithAlbums(id: String): ArtistWithAlbumsID3 {
        lookup("getArtist")
        return remote { it.getArtist(id) }
    }

    private fun genresOf(song: Child): List<String> =
        song.genre.orEmpty().split(Regex("\\s*[,;]\\s*")).filter { it.isNotBlank() }

    private fun titles(songs: List<Child>): Set<String> = songs.mapNotNull { it.title }.toSet()

    /**
     * The seven songs whose genre tag includes Jazz (dataset spec). "Señorita del Mañana" also has Soul: a server shows
     * only one of the two in `genre` and which one is not stable (LMS 3.82.0 sent Soul first after a rescan), so a
     * Jazz list is checked by these titles, never by the `genre` field.
     */
    private val jazzTitles = setOf("Open Shutters", "Her Side of the Glass", "His Side of the Glass", "Curtains Drawn", "Été à Montréal", "Señorita del Mañana", "Ångström Waltz")

    /** Drops the requests of the setup reads, so that `takeRequests` gives the case's own. */
    private fun drain() {
        live.takeRequests()
    }

    private fun requestsOf(operation: String): List<RecordedRequest> =
        live.takeRequests().filter { it.requestUrl!!.pathSegments.last() == operation }

    /** An id of the right shape for this server that no item has: a real id with its digits replaced. */
    private fun missingIdLike(realId: String): String {
        val digits = Regex("\\d+$").find(realId) ?: return "zz-it-i021-missing"
        return realId.substring(0, digits.range.first) + "987654"
    }

    // ---- the dataset facts that depend on the server ---------------------------------------------------------

    /**
     * The album and song counts and the cases of `tools/api-compat/dataset/expected.yaml`, section
     * `count_adjustments`: what the server shows of the nominal 17 albums and 663 songs.
     */
    private object Dataset {
        const val NOMINAL_ALBUMS = 17
        const val NOMINAL_SONGS = 663

        private val lines: List<String> by lazy {
            var dir: File? = File(System.getProperty("user.dir")).absoluteFile
            while (dir != null && !File(dir, "tools/api-compat/dataset/expected.yaml").isFile) dir = dir.parentFile
            val file = checkNotNull(dir) { "tools/api-compat/dataset/expected.yaml not found above the working folder" }
                .let { File(it, "tools/api-compat/dataset/expected.yaml") }
            val all = file.readLines()
            val start = all.indexOfFirst { it.startsWith("count_adjustments:") }
            val end = all.indexOfFirst { it.startsWith("per_server:") }
            check(start >= 0 && end > start) { "expected.yaml has no count_adjustments section" }
            all.subList(start + 1, end)
        }

        /** The lines of one server's one section (`albums` or `songs`). */
        private fun section(server: String, kind: String): List<String> {
            val first = lines.indexOfFirst { it == "  $server:" }
            check(first >= 0) { "expected.yaml has no count_adjustments for $server" }
            val rest = lines.drop(first + 1)
            val serverBlock = rest.takeWhile { it.startsWith("    ") || it.isBlank() || it.trimStart().startsWith("#") }
            val kindStart = serverBlock.indexOfFirst { it == "    $kind:" }
            check(kindStart >= 0) { "expected.yaml has no $kind for $server" }
            return serverBlock.drop(kindStart + 1).takeWhile { it.startsWith("      ") || it.isBlank() }
        }

        fun delta(server: String, kind: String): Int {
            val line = section(server, kind).first { it.trim().startsWith("documented_delta:") }
            return line.substringAfter(':').trim().toInt()
        }

        /** The delta of one dataset case (`al-orchard`, `t-noalbum-01`, ...), or 0 when the file does not list it. */
        fun component(server: String, kind: String, specId: String): Int =
            section(server, kind).firstOrNull { it.contains("spec_id: $specId,") }
                ?.let { Regex("delta: (-?\\d+)").find(it)?.groupValues?.get(1)?.toInt() } ?: 0
    }

    private val datasetKey get() = expectations.displayName.lowercase().replace(' ', '-')

    private val documentedAlbums get() = Dataset.NOMINAL_ALBUMS + Dataset.delta(datasetKey, "albums")

    private val documentedSongs get() = Dataset.NOMINAL_SONGS + Dataset.delta(datasetKey, "songs")

    /** Servers the findings document lists as affected, confirmed on the live servers on 2026-11-25. */
    private fun affectedBy(finding: String): Boolean = sut.name in when (finding) {
        "F-15" -> setOf("lms") // getRandomSongs ignores genre, fromYear and toYear
        // songs in the library root arrive under child (Nextcloud Music: folders view); Ampache does the same (observed)
        "F-20" -> setOf("lms", "nextcloud", "ampache")
        "F-27" -> setOf("gonic", "ampache") // byYear: the reversed range is not honoured
        else -> emptySet()
    }

    /** The plain case of a behaviour that a finding lists for some servers: skipped there, the twin runs instead. */
    private fun skipWhereOpen(finding: String, twin: String) {
        if (affectedBy(finding)) {
            SkipLedger.skip(SkipCategory.OPEN_FINDING, "${expectations.displayName} is listed by $finding: $twin covers it")
        }
    }

    /** The case with `@OpenFinding`: it runs only where the finding lists the server. */
    private fun runOnlyWhereOpen(finding: String) {
        if (!affectedBy(finding)) notApplicable("$finding does not list ${expectations.displayName}: the plain case covers it")
    }

    // ==== Library sync (LIB-02, LIB-03, LIB-23; F-21) =====================================================

    /**
     * TC-LIB-02-I: the catalogue sweep in pages of 5 reaches every album once and ends on the short page, with the
     * count the dataset file gives for this server and the songs in the headers adding up to its song count.
     */
    @Test
    @SpecRequirement("SUB-LIST-001", "SUB-BROWSE-001", "SUB-RESP-003")
    fun theAlbumCatalogueSweepPagesToTheDocumentedCount() {
        val expectedAlbums = documentedAlbums
        val expectedSongs = documentedSongs
        scenario("getAlbumList2", "catalogue-pages-of-five", "alphabeticalByName pages of 5 by offset until a short page")
        val albums = ArrayList<AlbumID3>()
        var offset = 0
        var pages = 0
        while (true) {
            val page = remote { it.getAlbumListPage("alphabeticalByName", 5, offset, null) }
            pages++
            assertTrue("a page of 5 has ${page.size}", page.size <= 5)
            albums += page
            if (page.size < 5) break
            offset += 5
            assertTrue("the sweep does not end", pages < 100)
        }

        val sent = requestsOf("getAlbumList2")
        assertEquals("one request per page", pages, sent.size)
        sent.forEachIndexed { index, request ->
            RequestAssertions.of(request).method("GET").operation("getAlbumList2")
                .parameter("type", "alphabeticalByName").parameter("size", "5").parameter("offset", (index * 5).toString())
                .lacksParameters("musicFolderId", "fromYear", "toYear")
        }
        assertEquals("distinct albums in the sweep", albums.size, albums.mapNotNull { it.id }.toSet().size)
        assertEquals("albums in the sweep", expectedAlbums, albums.size)
        assertEquals("songs in the album headers", expectedSongs, albums.sumOf { it.songCount ?: 0 })
        for (album in albums) {
            assertFalse("an album has no id", album.id.isNullOrBlank())
            assertFalse("an album has no name", album.name.isNullOrBlank())
        }
    }

    /**
     * TC-LIB-02-I: Cithara's own page (500): the whole catalogue is one short page, and the page after it is an empty
     * list that the sync reads as the end (SUB-RESP-003: a missing list is an empty result).
     */
    @Test
    @SpecRequirement("SUB-LIST-001", "SUB-RESP-003")
    fun theCataloguePageOf500IsShortAndThePageAfterTheEndIsEmpty() {
        scenario("getAlbumList2", "catalogue-page-500", "alphabeticalByName, size 500, offset 0: every album")
        val first = remote { it.getAlbumListPage("alphabeticalByName", 500, 0, null) }
        scenario("getAlbumList2", "past-the-end", "an offset past the last album: an empty list, status ok")
        val past = remote { it.getAlbumListPage("alphabeticalByName", 500, 500, null) }

        assertEquals("albums in the first page", documentedAlbums, first.size)
        assertTrue("the page after the end is not empty", past.isEmpty())
        val sent = live.takeRequests()
        RequestAssertions.of(sent[0]).operation("getAlbumList2").parameter("size", "500").parameter("offset", "0")
        RequestAssertions.of(sent[1]).operation("getAlbumList2").parameter("size", "500").parameter("offset", "500")
    }

    /** The names with reserved and non-Latin characters come back exactly as the dataset wrote them (NFC). */
    @Test
    @SpecRequirement("SUB-BROWSE-001")
    fun albumNamesWithReservedAndNonLatinCharactersAreExact() {
        val names = catalogue().mapNotNull { it.name }.toSet()

        for (expected in listOf("Sparks & Embers + Ashes #3 (100% Live)", "Café Nocturne", "Тихие Огни", "夜明けの地図", "Harbour Lights")) {
            assertTrue("the catalogue has no album '$expected'", expected in names)
        }
    }

    /**
     * TC-LIB-02-I, F-21: `getScanStatus` is read as the change token of the sweep. The answer is a scan state; the
     * token `lastScan` and the count are read when the server sends them (the specification defines `scanning` and
     * `count` only). A server without a token still has a sweep that works, shown by the case above.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-003", "SUB-RESP-003")
    fun theScanStatusIsReadAsTheChangeToken() {
        scenario("getScanStatus", "change-token", "scanning, and lastScan and count where the server sends them")

        val status = remote { it.getScanStatus() }

        measure("getScanStatus: lastScan ${if (status.lastScan != null) "sent" else "not sent"}, count ${status.count ?: "not sent"}, scanning ${status.isScanning}")
        status.lastScan?.let {
            assertNotNull("lastScan '$it' is not a date the client can read", EmptyDateTypeAdapter.parse(it))
        }
        // The count is not the number of songs on every server (Ampache counts 700 items for 663 songs), so it is only read.
        status.count?.let { assertTrue("the scan count $it is negative", it >= 0) }
        RequestAssertions.of(live.takeRequests().single()).operation("getScanStatus")
    }

    /**
     * TC-LIB-02-I, F-21: one pass of the catalogue sync as `AlbumCatalogueSynchronizer` runs it: `getScanStatus`, the
     * pages of 500, `getScanStatus` again. The pass completes with every album whether or not the server sends a change
     * token (only Navidrome sends `lastScan`); without a token the next refresh simply reads the pages again, which is
     * what is printed. A scan running at that moment (`scanning`) would only abandon the sweep, not fail it.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-003", "SUB-LIST-001", "SUB-RESP-003")
    fun aSyncPassCompletesWhetherOrNotTheServerSendsAChangeToken() {
        scenario("getScanStatus", "sync-before", "the scan status before the sweep")
        val before = remote { it.getScanStatus() }
        scenario("getAlbumList2", "sync-sweep", "the sweep: pages of 500 until a short page")
        val albums = ArrayList<AlbumID3>()
        var offset = 0
        while (true) {
            val page = remote { it.getAlbumListPage("alphabeticalByName", PAGE, offset, null) }
            albums += page
            if (page.size < PAGE) break
            offset += PAGE
        }
        scenario("getScanStatus", "sync-after", "the scan status after the sweep")
        val after = remote { it.getScanStatus() }

        measure("sync pass: change token ${if (before.lastScan != null && after.lastScan != null) "sent" else "not sent: every refresh reads the pages again"}")
        assertEquals("albums of the sweep", documentedAlbums, albums.size)
        assertEquals(
            listOf("getScanStatus", "getAlbumList2", "getScanStatus"),
            live.takeRequests().map { it.requestUrl!!.pathSegments.last() },
        )
    }

    /**
     * The tokens are compared with themselves: `lastScan` and the artist index `lastModified` stay equal between two
     * reads while nothing scans. A scan started by another suite moves them, so this runs only in an exclusive run.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-003", "SUB-RESP-003")
    fun theChangeTokensDoNotMoveWhileNothingScans() {
        if (System.getenv("CITHARA_IT_EXCLUSIVE") != "true") {
            SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "runs only in an exclusive run")
        }
        scenario("getScanStatus", "change-token-twice", "lastScan equal in two reads")
        val first = remote { it.getScanStatus() }
        val second = remote { it.getScanStatus() }
        val index1 = artistIndex()
        val index2 = artistIndex()

        if (first.lastScan == null && index1.lastModified == null) {
            notApplicable("${expectations.displayName} sends neither lastScan nor lastModified (F-21)")
        }
        assertEquals("lastScan between two reads", first.lastScan, second.lastScan)
        assertEquals("lastModified between two reads", index1.lastModified, index2.lastModified)
    }

    /** TC-LIB-03-I: the artist index flattened in server order; every artist has an id and a name. */
    @Test
    @SpecRequirement("SUB-BROWSE-001", "SUB-RESP-003")
    fun theArtistIndexListsTheAlbumArtistsOfTheDataset() {
        scenario("getArtists", "index", "index groups of artists with id, name, albumCount")

        val index = remote { it.getArtistIndex(null) }

        measure("getArtists: ${index.artists.size} artists, lastModified ${index.lastModified?.let { "sent ($it ms)" } ?: "not sent"}")
        assertTrue("the artist index is empty", index.artists.isNotEmpty())
        for (artist in index.artists) {
            assertFalse("an artist has no id", artist.id.isNullOrBlank())
            assertFalse("an artist has no name", artist.name.isNullOrBlank())
        }
        assertEquals("an artist is listed twice", index.artists.size, index.artists.mapNotNull { it.id }.toSet().size)
        val names = index.artists.mapNotNull { it.name }.toSet()
        for (expected in listOf("Lumen Fields", "Oriel Hart", "Dust & Echoes", "Renée Caillaux", "Северный Ветер", "星屑ラジオ", "Test Pattern Orchestra", "Tick Tock Quartet", "The Quartz Ensemble")) {
            assertTrue("the artist index has no artist '$expected'", expected in names)
        }
        val requests = requestsOf("getArtists")
        RequestAssertions.of(requests.last()).operation("getArtists").lacksParameters("musicFolderId")
    }

    /**
     * TC-LIB-23-I, SUB-RESP-003: a sweep that asks for a music folder that does not exist. Cithara's classification
     * gives a result for any answer (a list, an empty list, an error code), never an exception; what each server
     * does is printed. Navidrome answers error 70 to `getArtists`, which the sync reads as an empty index.
     */
    @Test
    @SpecRequirement("SUB-RESP-003")
    fun anUnknownMusicFolderIsClassifiedNotThrown() {
        scenario("getArtists", "unknown-folder", "getArtists with a music folder that does not exist")
        val artists = runBlocking { source.getArtistIndex("987654") }
        scenario("getAlbumList2", "unknown-folder", "getAlbumList2 with a music folder that does not exist")
        val albums = runBlocking { source.getAlbumListPage("alphabeticalByName", 500, 0, "987654") }

        measure("unknown folder: getArtists ${describe(artists)}, getAlbumList2 ${describe(albums)}")
        for (result in listOf(artists, albums)) {
            if (result is RemoteResult.Failure) {
                assertTrue("the failure is a network or cache one: ${result.error.code}", result.error.code != "NETWORK" && result.error.code != "NOT_NETWORK_FRESH")
            }
        }
    }

    private fun describe(result: RemoteResult<*>): String = when (result) {
        is RemoteResult.Success -> "ok"
        is RemoteResult.Failure -> result.error.code
    }

    /** TC-HOME-09-I: `getStarred2` through the sync's data source always gives the three lists, empty or not. */
    @Test
    @SpecRequirement("SUB-RESP-003", "SUB-BROWSE-001")
    fun theStarredAnswerAlwaysHasItsThreeLists() {
        scenario("getStarred2", "lists", "starred2 with artist, album and song lists, each possibly empty")

        val starred = remote { it.getStarred2() }

        assertNotNull(starred.artists)
        assertNotNull(starred.albums)
        assertNotNull(starred.songs)
        RequestAssertions.of(live.takeRequests().single()).operation("getStarred2").lacksParameters("musicFolderId")
    }

    // ==== Browsing by tags (LIB-08, LIB-10, LIB-12, LIB-16) ===============================================

    /**
     * TC-LIB-08-I: a multi-disc album in one directory: the songs come in disc, then track order, carry their disc
     * number, and the header counts are the album's.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-001")
    fun theAlbumPageReadsAMultiDiscAlbumInDiscThenTrackOrder() {
        val header = albumNamed("Harbour Lights")
        scenario("getAlbum", "multi-disc", "Harbour Lights: two discs, songs in disc then track order")
        drain()

        val album = remote { it.getAlbum(header.id!!) }

        val songs = album.songs.orEmpty()
        assertEquals("songs of Harbour Lights", 6, songs.size)
        assertEquals(
            "songs in disc, then track order",
            listOf("Foghorn Overture", "Salt on the Rail", "Gulls Over Pier Nine", "Lanterns on the Quay", "Slack Water", "Harbour Lights"),
            songs.map { it.title },
        )
        assertEquals("disc numbers", listOf(1, 1, 1, 2, 2, 2), songs.map { it.discNumber ?: 1 })
        assertEquals("header song count", 6, album.songCount)
        assertEquals("header year", 1978, album.year)
        for (song in songs) {
            assertFalse("a song has no id", song.id.isBlank())
            assertEquals("year of '${song.title}'", 1978, song.year)
            assertTrue("a song has no duration", (song.duration ?: 0) > 0)
            assertFalse("a song is a directory", song.isDir)
        }
        val discTitles = album.discTitles.orEmpty().map { it.title }
        measure("Harbour Lights discTitles $discTitles, albumId on songs ${songs.count { it.albumId != null }}/6, artistId on songs ${songs.count { it.artistId != null }}/6")
        if (discTitles.isNotEmpty()) assertEquals(listOf("Daybreak", "Nightfall"), discTitles)
        RequestAssertions.of(requestsOf("getAlbum").single()).operation("getAlbum").hasParameters("id")
    }

    /**
     * TC-LIB-08-I: the album whose discs sit in sub-directories is one album on some servers and two on others; the
     * dataset file says which (`al-orchard` in `count_adjustments`). The six songs are there either way.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-001")
    fun anAlbumWithDiscsInSubdirectoriesFollowsTheDatasetFile() {
        val expectedExtra = Dataset.component(datasetKey, "albums", "al-orchard")

        val albums = albumsNamed("Orchard Suite")
        val songs = albums.flatMap {
            albumWithSongs(it.id!!, "disc-subdirectories", "Orchard Suite: one album of 6 songs or one album per disc folder").songs.orEmpty()
        }

        assertEquals("albums called Orchard Suite", 1 + expectedExtra, albums.size)
        assertEquals("songs of Orchard Suite", 6, songs.size)
        assertEquals("titles", setOf("Thaw", "First Blossom", "Rain Over Pruned Boughs", "Windfall", "Harvest Table", "Last Leaves"), titles(songs))
        assertEquals("year", setOf(1965), songs.map { it.year }.toSet())
        assertEquals("songs in the album headers", 6, albums.sumOf { it.songCount ?: 0 })
    }

    /** TC-LIB-08-I: a compilation keeps the artist of each song; the flag is true wherever the server sends it. */
    @Test
    @SpecRequirement("SUB-BROWSE-001")
    fun aCompilationKeepsTheTrackArtistOfEverySong() {
        val albums = albumsNamed("Summer Tape")
        val songs = albums.flatMap {
            albumWithSongs(it.id!!, "compilation", "Summer Tape: a compilation with its own artist on each song").songs.orEmpty()
        }

        assertTrue("the catalogue has no album 'Summer Tape'", albums.isNotEmpty())
        assertEquals("songs of Summer Tape", 4, songs.size)
        assertEquals("track artists", setOf("Fenwick Lane", "Nadia Velluto", "Lumen Fields", "Oriel Hart"), songs.mapNotNull { it.artist }.toSet())
        measure("Summer Tape: ${albums.size} album(s), album artist '${albums.first().artist}', isCompilation ${albums.map { it.isCompilation }}")
        for (album in albums) assertTrue("the compilation flag is false", album.isCompilation != false)
        assertTrue("the album artist does not say Various Artists", albums.any { it.artist.orEmpty().contains("Various") || it.displayArtist.orEmpty().contains("Various") })
    }

    /** TC-LIB-08-I: an album by two artists has its four songs, and both artists appear on them. */
    @Test
    @SpecRequirement("SUB-BROWSE-001")
    fun anAlbumByTwoArtistsKeepsBothNames() {
        val albums = albumsNamed("Two Windows")
        val songs = albums.flatMap {
            albumWithSongs(it.id!!, "two-artists", "Two Windows: an album with two album artists").songs.orEmpty()
        }

        assertEquals("albums called Two Windows", 1, albums.size)
        assertEquals("songs", 4, songs.size)
        val credited = (songs.mapNotNull { it.artist } + albums.mapNotNull { it.artist } + albums.mapNotNull { it.displayArtist }).joinToString(" | ")
        assertTrue("Mira Okonkwo is not credited", credited.contains("Mira Okonkwo"))
        assertTrue("Tomas Lindqvist is not credited", credited.contains("Tomas Lindqvist"))
        measure("Two Windows: album artist '${albums.single().artist}', artistId ${if (albums.single().artistId != null) "sent" else "not sent"}")
    }

    /** TC-LIB-08-I: `getSong` returns the tags of songs whose names carry reserved and non-Latin characters. */
    @Test
    @SpecRequirement("SUB-BROWSE-001")
    fun getSongReturnsTheTagsOfSongsWithReservedAndNonLatinNames() {
        val cases = listOf(
            Triple("Sparks & Embers + Ashes #3 (100% Live)", "Salt & Pepper", "Dust & Echoes"),
            Triple("Sparks & Embers + Ashes #3 (100% Live)", "She Said \"Maybe\"", "Dust & Echoes"),
            Triple("Café Nocturne", "Été à Montréal", "Renée Caillaux"),
            Triple("夜明けの地図", "路地裏の猫", "星屑ラジオ"),
            Triple("Тихие Огни", "Первый снег", "Северный Ветер"),
        )
        val seeds = cases.map { (album, title, _) -> songNamed(album, title) }
        drain()

        cases.forEachIndexed { index, (album, title, artist) ->
            scenario("getSong", "tags-${index + 1}", "$title: the tags of the dataset")
            val song = ok(subsonic.browsingClient.getSong(seeds[index].id)).song
            assertNotNull("getSong gave no song", song)
            assertEquals("title", title, song!!.title)
            assertEquals("album of '$title'", album, song.album)
            assertEquals("artist of '$title'", artist, song.artist)
            assertTrue("duration of '$title' is ${song.duration}", (song.duration ?: 0) in 5..40)
            assertFalse("suffix of '$title'", song.suffix.isNullOrBlank())
        }
        val sent = live.takeRequests()
        assertEquals(cases.size, sent.size)
        sent.forEachIndexed { index, request ->
            RequestAssertions.of(request).operation("getSong").parameter("id", seeds[index].id)
        }
    }

    /**
     * TC-LIB-23-I: an id that no item has is answered inside HTTP 200 with a failed status. Cithara drops its cached
     * album or artist only for error 70, so the code each server uses is the finding; it is printed. Servers answer
     * the codes 70 (not found), 10 (a parameter) or 0 (generic), never an HTTP error.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-001", "SUB-RESP-003")
    fun anIdThatDoesNotExistIsAnEnvelopeWithAnErrorCode() {
        val album = albumNamed("Harbour Lights")
        val artist = artistNamed("Lumen Fields")
        val song = songNamed("Harbour Lights", "Slack Water")
        drain()

        val answers = listOf(
            "getAlbum" to envelopeOf(subsonic.browsingClient.getAlbum(missingIdLike(album.id!!))),
            "getArtist" to envelopeOf(subsonic.browsingClient.getArtist(missingIdLike(artist.id!!))),
            "getSong" to envelopeOf(subsonic.browsingClient.getSong(missingIdLike(song.id))),
        )

        for ((operation, answer) in answers) {
            assertEquals("$operation status", ResponseStatus.FAILED, answer.status)
            assertNotNull("$operation: a failed answer has no error", answer.error)
            measure("$operation of a missing id: error ${answer.error!!.code}")
        }
        assertEquals("getAlbum of a missing id", 70, answers[0].second.error!!.code)
        assertEquals("getArtist of a missing id", 70, answers[1].second.error!!.code)
    }

    /** TC-LIB-10-I: the artist page reads the artist's albums; its own albums carry the artist's id. */
    @Test
    @SpecRequirement("SUB-BROWSE-001")
    fun theArtistPageListsTheArtistsOwnAlbums() {
        val artist = artistNamed("Lumen Fields")
        drain()
        scenario("getArtist", "own-albums", "Lumen Fields: its albums with artistId")

        val page = remote { it.getArtist(artist.id!!) }

        val albums = page.albums.orEmpty()
        val own = albums.filter { it.artistId == artist.id }
        assertEquals("the artist's name", "Lumen Fields", page.name)
        assertTrue("the own albums are ${own.mapNotNull { it.name }}", own.mapNotNull { it.name }.containsAll(listOf("Harbour Lights", "Words Without Music")))
        measure("Lumen Fields: ${albums.size} albums, ${own.size} with the artist's id, appearsOn ${page.appearsOn?.size ?: "not sent"}, albumCount ${page.albumCount}")
        RequestAssertions.of(requestsOf("getArtist").single()).operation("getArtist").hasParameters("id")
    }

    /**
     * TC-LIB-12-I: the artist page's one `getArtistInfo2` (no `count`, no `includeNotPresent`): an ok answer whose
     * `artistInfo2` the page reads (biography, Last.fm link, similar artists); the backdrop is loaded only when the
     * object is there, so its presence is printed.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-001")
    fun theArtistInfoIsAnOkAnswerWithWhatThePageReads() {
        val artist = artistNamed("Lumen Fields")
        drain()
        scenario("getArtistInfo2", "page", "artistInfo2 with biography, lastFmUrl and similarArtist, each possibly absent")

        val answer = ok(subsonic.browsingClient.getArtistInfo2(artist.id!!))

        val info = answer.artistInfo2
        measure("getArtistInfo2: artistInfo2 ${if (info != null) "sent" else "not sent"}, biography ${if (info?.biography.isNullOrBlank()) "empty" else "sent"}, similar artists ${info?.similarArtists?.size ?: 0}")
        info?.similarArtists.orEmpty().forEach {
            assertFalse("a similar artist has no name", it.name.isNullOrBlank())
        }
        RequestAssertions.of(live.takeRequests().single()).operation("getArtistInfo2").parameter("id", artist.id!!).lacksParameters("count", "includeNotPresent")
    }

    /** TC-LIB-08-I: `getAlbumInfo2` for the notes of the album page: an ok answer, the notes may be absent. */
    @Test
    @SpecRequirement("SUB-BROWSE-001")
    fun theAlbumInfoIsAnOkAnswerWithTheNotesWhenThereAreSome() {
        val album = albumNamed("Harbour Lights")
        drain()
        scenario("getAlbumInfo2", "page", "albumInfo with notes and lastFmUrl, each possibly absent")

        val answer = ok(subsonic.browsingClient.getAlbumInfo2(album.id!!))

        measure("getAlbumInfo2: albumInfo ${if (answer.albumInfo != null) "sent" else "not sent"}, notes ${if (answer.albumInfo?.notes.isNullOrBlank()) "empty" else "sent"}")
        RequestAssertions.of(live.takeRequests().single()).operation("getAlbumInfo2").parameter("id", album.id!!)
    }

    /**
     * TC-LIB-16-I and TC-LIB-22-I: "Go to album" and "Go to artist" (and an asset link) resolve from a song: the song
     * carries an album id and an artist id, `getAlbum` and `getArtist` answer ok for them, and the album lists the song.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-001")
    fun goToAlbumAndGoToArtistResolveFromASong() {
        val seed = songNamed("Harbour Lights", "Slack Water")
        drain()
        scenario("getSong", "go-to", "a song with albumId and artistId")
        val song = ok(subsonic.browsingClient.getSong(seed.id)).song!!

        assertFalse("the song has no album id: 'Go to album' would be hidden", song.albumId.isNullOrBlank())
        assertFalse("the song has no artist id: 'Go to artist' would be hidden", song.artistId.isNullOrBlank())
        scenario("getAlbum", "go-to-album", "getAlbum of the song's albumId")
        val album = ok(subsonic.browsingClient.getAlbum(song.albumId!!)).album
        scenario("getArtist", "go-to-artist", "getArtist of the song's artistId")
        val artist = ok(subsonic.browsingClient.getArtist(song.artistId!!)).artist

        assertEquals("Harbour Lights", album!!.name)
        assertTrue("the album does not list the song", album.songs.orEmpty().any { it.id == song.id })
        assertEquals("Lumen Fields", artist!!.name)
    }

    // ==== Folder browsing (LIB-17 to LIB-21; F-20) =========================================================

    private fun musicFolders(): List<MusicFolder> {
        lookup("getMusicFolders")
        return ok(subsonic.browsingClient.getMusicFolders()).musicFolders?.musicFolders.orEmpty()
    }

    /** TC-LIB-17-I: the folder list: at least one folder, each with an id and a name (an entry without an id is skipped). */
    @Test
    @SpecRequirement("SUB-BROWSE-002")
    fun theMusicFolderListHasFoldersWithIdsAndNames() {
        scenario("getMusicFolders", "list", "musicFolder entries with id and name")

        val folders = ok(subsonic.browsingClient.getMusicFolders()).musicFolders?.musicFolders.orEmpty()

        assertTrue("the server lists no music folder", folders.isNotEmpty())
        for (folder in folders) {
            assertFalse("a folder has no id", folder.id.isNullOrBlank())
            assertFalse("a folder has no name", folder.name.isNullOrBlank())
        }
        assertEquals("a folder is listed twice", folders.size, folders.mapNotNull { it.id }.toSet().size)
        measure("getMusicFolders: ${folders.size} folder(s)")
    }

    /**
     * TC-LIB-17-I: tapping a folder sends `getIndexes(musicFolderId)` without `ifModifiedSince`; the answer is read for
     * its index entries (id and name). Across the folders the server lists something.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-002")
    fun everyMusicFolderOpensAnIndexWithEntries() {
        val folders = musicFolders()
        drain()

        var entries = 0
        for ((number, folder) in folders.withIndex()) {
            scenario("getIndexes", "folder-${number + 1}", "getIndexes of the music folder with index entries and, on some servers, children")
            val indexes = ok(subsonic.browsingClient.getIndexes(folder.id, null)).indexes
            assertNotNull("getIndexes of folder ${number + 1} has no indexes object", indexes)
            val artists = indexes!!.indices.orEmpty().flatMap { it.artists.orEmpty() }
            for (artist in artists) {
                assertFalse("an index entry has no id", artist.id.isNullOrBlank())
                assertFalse("an index entry has no name", artist.name.isNullOrBlank())
            }
            entries += artists.size + indexes.children.orEmpty().size
            measure("getIndexes of folder ${number + 1}: ${artists.size} entries, ${indexes.children.orEmpty().size} children")
        }

        assertTrue("no folder lists anything", entries > 0)
        val sent = requestsOf("getIndexes")
        assertEquals(folders.size, sent.size)
        sent.forEachIndexed { index, request ->
            RequestAssertions.of(request).operation("getIndexes").parameter("musicFolderId", folders[index].id!!).lacksParameters("ifModifiedSince")
        }
    }

    /**
     * F-20, TC-LIB-17-I and TC-LIB-18-I: a song stored directly in a library root arrives under `child` of the
     * folder index and Cithara reads it (LIB-002). The dataset's `Lone Single` sits in the library root. Where the
     * server has a folder view (LMS; Nextcloud Music in its folders view) it must be listed; elsewhere (tag based
     * servers) it is reachable through its album, which the catalogue shows.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-002")
    fun aSongAtTheRootOfTheLibraryIsReadFromTheFolderIndex() {
        val folders = musicFolders()
        drain()

        val rootSongs = ArrayList<Child>()
        for ((number, folder) in folders.withIndex()) {
            scenario("getIndexes", "root-song-folder-${number + 1}", "getIndexes with the song in the library root under child")
            rootSongs += ok(subsonic.browsingClient.getIndexes(folder.id, null)).indexes?.children.orEmpty()
        }

        measure("root songs in the folder index: ${rootSongs.map { it.title }}")
        if (affectedBy("F-20")) {
            assertTrue("the root song is not listed", rootSongs.any { it.title == "Lone Single" })
            val song = rootSongs.first { it.title == "Lone Single" }
            assertFalse("the root song has no id", song.id.isBlank())
            assertFalse("the root song is a directory", song.isDir)
        } else {
            assertTrue("a root song other than the dataset's is listed", rootSongs.all { it.title == "Lone Single" })
        }
    }

    /** One level of folder browsing: the entry called [name] in the index of any music folder, as `getIndexes` lists it. */
    private fun folderEntryNamed(name: String): String {
        for (folder in musicFolders()) {
            lookup("getIndexes")
            val indexes = ok(subsonic.browsingClient.getIndexes(folder.id, null)).indexes
            indexes?.indices.orEmpty().flatMap { it.artists.orEmpty() }.firstOrNull { it.name == name }?.id?.let { return it }
        }
        throw AssertionError("no music folder lists an entry '$name'")
    }

    private fun directoryOf(id: String) = ok(subsonic.browsingClient.getMusicDirectory(id)).directory

    /**
     * TC-LIB-18-I: from a folder entry down to a song: each directory has a name (the page title) and children; the
     * child directories are marked `isDir`; a file has an id and a title.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-002")
    fun directoryBrowsingWalksFromAFolderEntryToASong() {
        val start = folderEntryNamed("Lumen Fields")
        drain()

        scenario("getMusicDirectory", "artist-folder", "the directory of an artist: its albums as child directories")
        val top = directoryOf(start)
        assertNotNull("getMusicDirectory has no directory", top)
        assertFalse("the directory has no name: the page would have no title", top!!.name.isNullOrBlank())
        val children = top.children.orEmpty()
        assertTrue("the artist's directory is empty", children.isNotEmpty())
        val albumDirectory = children.firstOrNull { it.title == "Harbour Lights" }
        assertNotNull("the artist's directory does not list the album 'Harbour Lights': ${children.map { it.title }}", albumDirectory)
        assertTrue("the album is not marked isDir: Cithara would take it for a song", albumDirectory!!.isDir)

        scenario("getMusicDirectory", "album-folder", "the directory of an album: its songs as children")
        val album = directoryOf(albumDirectory.id)
        val songs = album!!.children.orEmpty().filter { !it.isDir }
        assertFalse("the album directory has no name", album.name.isNullOrBlank())
        assertTrue("the album directory lists ${songs.size} songs", songs.size >= 6)
        assertTrue("a file has no title", songs.all { !it.title.isNullOrBlank() && it.id.isNotBlank() })
        assertTrue("Foghorn Overture is not among the files", "Foghorn Overture" in titles(songs))
    }

    /**
     * TC-LIB-19-I: "Play a folder": the directory and one request per sub-directory as soon as it is found, no
     * depth cap, videos skipped. Collecting the artist folder gives both albums' songs.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-002")
    fun playingAFolderCollectsEverySongBelowIt() {
        val start = folderEntryNamed("Lumen Fields")
        drain()

        scenario("getMusicDirectory", "recursive", "a directory and each of its sub-directories")
        val songs = ArrayList<Child>()
        val pending = ArrayDeque(listOf(start))
        var requests = 0
        while (pending.isNotEmpty()) {
            val directory = directoryOf(pending.removeFirst())
            requests++
            assertTrue("the walk does not end", requests < 60)
            for (child in directory?.children.orEmpty()) {
                if (child.isDir) pending.addLast(child.id) else if (!child.isVideo) songs += child
            }
        }

        val found = titles(songs)
        for (expected in listOf("Foghorn Overture", "Slack Water", "Embedded Verse", "Silent Page")) {
            assertTrue("'$expected' is not collected: $found", expected in found)
        }
        assertEquals("a song is collected twice", songs.size, songs.map { it.id }.toSet().size)
        assertEquals("one request per directory", requests, requestsOf("getMusicDirectory").size)
    }

    /**
     * TC-LIB-20-I: "Download a folder" takes the files of that one folder only (not recursive): the album's directory
     * lists its songs, each with the id the transfer needs, and no sub-directory.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-002")
    fun downloadingAFolderListsTheFilesOfThatFolderOnly() {
        val artistFolder = folderEntryNamed("Lumen Fields")
        lookup("getMusicDirectory")
        val albumFolder = directoryOf(artistFolder)!!.children.orEmpty().first { it.title == "Words Without Music" }
        drain()
        scenario("getMusicDirectory", "download-folder", "the directory of one album: the files to download")

        val directory = directoryOf(albumFolder.id)

        val files = directory!!.children.orEmpty().filter { !it.isDir }
        assertEquals("files of Words Without Music", 5, files.size)
        assertEquals("titles", setOf("Embedded Verse", "Timed Chorus", "Plain Page", "Both Ways", "Silent Page"), titles(files))
        assertTrue("a file has no id", files.all { it.id.isNotBlank() })
        assertTrue("a file has no suffix", files.all { !it.suffix.isNullOrBlank() })
        assertTrue("the folder has a sub-directory", directory.children.orEmpty().none { it.isDir })
    }

    /**
     * TC-LIB-21-I: the active library is sent as `musicFolderId` by the sync's requests (`getAlbumList2`,
     * `getArtists`). The server answers for it: the albums and artists of its only library, which is the whole dataset.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-001", "SUB-LIST-001")
    fun theActiveLibraryIsSentAsMusicFolderId() {
        val folders = musicFolders()
        drain()

        var matched = 0
        for ((number, folder) in folders.withIndex()) {
            scenario("getAlbumList2", "folder-${number + 1}", "getAlbumList2 with musicFolderId of a library")
            val albums = runBlocking { source.getAlbumListPage("alphabeticalByName", 500, 0, folder.id) }
            scenario("getArtists", "folder-${number + 1}", "getArtists with musicFolderId of a library")
            val artists = runBlocking { source.getArtistIndex(folder.id) }
            val albumCount = (albums as? RemoteResult.Success<List<AlbumID3>>)?.value?.size
            val artistCount = (artists as? RemoteResult.Success<ArtistIndex>)?.value?.artists?.size
            measure("library ${number + 1} of ${folders.size}: albums ${describe(albums)} ${albumCount ?: ""}, artists ${describe(artists)} ${artistCount ?: ""}")
            if (albumCount == documentedAlbums) matched++
        }

        assertTrue("no library lists the whole catalogue (${documentedAlbums} albums)", matched >= 1)
        val sent = live.takeRequests()
        val albumRequests = sent.filter { it.requestUrl!!.pathSegments.last() == "getAlbumList2" }
        albumRequests.forEachIndexed { index, request ->
            RequestAssertions.of(request).operation("getAlbumList2").parameter("musicFolderId", folders[index].id!!)
        }
    }

    // ==== Genres, years and random songs (LIB-04 to LIB-07, HOME-02, HOME-03; F-15) =======================

    private fun genreValues(): List<String?> {
        lookup("getGenres")
        return ok(subsonic.browsingClient.getGenres()).genres?.genres.orEmpty().map { it.genre }
    }

    /** TC-LIB-04-I: `getGenres`: only the value is read; none is null (a null value breaks the sort). */
    @Test
    @SpecRequirement("SUB-BROWSE-001")
    fun theGenreListHasValuesAndTheSharedGenres() {
        scenario("getGenres", "list", "genre entries with value, songCount and albumCount")

        val answer = ok(subsonic.browsingClient.getGenres())

        val genres = answer.genres?.genres.orEmpty()
        val values = genres.map { it.genre }
        measure("getGenres: ${genres.size} genres")
        assertTrue("a genre has no value: $values", values.none { it.isNullOrBlank() })
        assertEquals("a genre is listed twice", values.size, values.toSet().size)
        for (expected in listOf("Classical", "Electronic", "Folk", "Jazz", "Pop", "Rock", "Soul", "Test Tone")) {
            assertTrue("the genre '$expected' is not listed: $values", expected in values)
        }
        genres.firstOrNull { it.genre == "Test Tone" }?.let { if (it.songCount > 0) assertEquals("songs of Test Tone", 600, it.songCount) }
        RequestAssertions.of(live.takeRequests().single()).operation("getGenres").lacksParameters("musicFolderId")
    }

    /**
     * The genre page's request (LIB-05): `getRandomSongs(size=500, genre, fromYear=0, toYear=3000)` returns exactly
     * the songs of that genre. Jazz has seven songs in the dataset.
     */
    private fun checkGenreFilter() {
        scenario("getRandomSongs", "genre-page", "getRandomSongs with genre Jazz, years 0 to 3000: only Jazz songs")

        val songs = ok(subsonic.albumSongListClient.getRandomSongs(500, 0, 3000, "Jazz")).randomSongs?.songs.orEmpty()

        assertEquals("the Jazz songs (a song of another genre or a missing one)", jazzTitles, titles(songs))
        assertEquals("a song is listed twice", songs.size, songs.map { it.id }.toSet().size)
        RequestAssertions.of(live.takeRequests().single()).operation("getRandomSongs")
            .parameter("size", "500").parameter("genre", "Jazz").parameter("fromYear", "0").parameter("toYear", "3000")
    }

    /** TC-LIB-05-I, SUB-LIST-002: the genre page request returns the genre's songs. */
    @Test
    @SpecRequirement("SUB-LIST-002", "SUB-LIST-001")
    fun randomSongsOfAGenreAreTheSongsOfThatGenre() {
        skipWhereOpen("F-15", "randomSongsOfAGenreAreTheSongsOfThatGenreOnAServerThatIgnoresTheFilter")
        checkGenreFilter()
    }

    /** F-15: LMS returns random songs of any genre and year for `getRandomSongs` (confirmed on LMS 3.82.0). */
    @OpenFinding("F-15")
    @Test
    @SpecRequirement("SUB-LIST-002")
    fun randomSongsOfAGenreAreTheSongsOfThatGenreOnAServerThatIgnoresTheFilter() {
        runOnlyWhereOpen("F-15")
        checkGenreFilter()
    }

    /** The decade page's request (LIB-07): `getRandomSongs(size=500, fromYear=Y, toYear=Y+10)`: only songs of those years. */
    private fun checkYearFilter() {
        scenario("getRandomSongs", "decade-page", "getRandomSongs from 1965 to 1975: the six songs of 1965")

        val songs = ok(subsonic.albumSongListClient.getRandomSongs(500, 1965, 1975)).randomSongs?.songs.orEmpty()

        assertTrue("a song outside 1965 to 1975 is in the list: ${songs.mapNotNull { it.year }.toSet()}", songs.all { (it.year ?: 0) in 1965..1975 })
        assertEquals("the songs of 1965", setOf("Thaw", "First Blossom", "Rain Over Pruned Boughs", "Windfall", "Harvest Table", "Last Leaves"), titles(songs))
        RequestAssertions.of(live.takeRequests().single()).operation("getRandomSongs")
            .parameter("size", "500").parameter("fromYear", "1965").parameter("toYear", "1975").lacksParameters("genre")
    }

    /** TC-LIB-07-I, SUB-LIST-002: the decade page request returns the songs of the years. */
    @Test
    @SpecRequirement("SUB-LIST-002")
    fun randomSongsOfADecadeAreTheSongsOfThoseYears() {
        skipWhereOpen("F-15", "randomSongsOfADecadeAreTheSongsOfThoseYearsOnAServerThatIgnoresTheFilter")
        checkYearFilter()
    }

    /** F-15, years part: LMS ignores `fromYear` and `toYear` (confirmed on LMS 3.82.0). */
    @OpenFinding("F-15")
    @Test
    @SpecRequirement("SUB-LIST-002")
    fun randomSongsOfADecadeAreTheSongsOfThoseYearsOnAServerThatIgnoresTheFilter() {
        runOnlyWhereOpen("F-15")
        checkYearFilter()
    }

    /**
     * TC-LIB-05-I: the genre page's second request, `getSongsByGenre(genre, count, offset)` (pages of 100) and the
     * Filter page's (`count=500`): paging reaches all 600 songs of `Test Tone`, in pages that do not overlap.
     */
    @Test
    @SpecRequirement("SUB-LIST-001", "SUB-LIST-002")
    fun songsByGenrePageThroughALongGenre() {
        scenario("getSongsByGenre", "pages", "getSongsByGenre of Test Tone, pages of 100 and 500")

        fun page(count: Int, offset: Int) = ok(subsonic.albumSongListClient.getSongsByGenre("Test Tone", count, offset)).songsByGenre?.songs.orEmpty()
        val first = page(100, 0)
        val second = page(100, 100)
        val big = page(500, 0)
        val rest = page(500, 500)

        assertEquals("first page of 100", 100, first.size)
        assertEquals("second page of 100", 100, second.size)
        assertTrue("the pages overlap", (first.map { it.id } intersect second.map { it.id }.toSet()).isEmpty())
        assertEquals("the page of 500", 500, big.size)
        assertEquals("the page after 500", 100, rest.size)
        assertEquals("a song is on both big pages", 600, (big + rest).map { it.id }.toSet().size)
        assertTrue("a song is not of the genre", (first + second + big + rest).all { "Test Tone" in genresOf(it) })
        val sent = live.takeRequests()
        RequestAssertions.of(sent[1]).operation("getSongsByGenre").parameter("genre", "Test Tone").parameter("count", "100").parameter("offset", "100")
        RequestAssertions.of(sent[3]).operation("getSongsByGenre").parameter("count", "500").parameter("offset", "500")
    }

    /**
     * TC-LIB-06-I: the Filter page sends one `getSongsByGenre(genre, 500, 0)` per selected genre; each answer is the
     * songs of that genre only. An unknown genre is an empty list on most servers and error 70 on LMS (printed).
     */
    @Test
    @SpecRequirement("SUB-LIST-002")
    fun eachSelectedGenreAnswersItsOwnSongs() {
        scenario("getSongsByGenre", "filter-jazz", "getSongsByGenre Jazz count 500")
        val jazz = ok(subsonic.albumSongListClient.getSongsByGenre("Jazz", 500, 0)).songsByGenre?.songs.orEmpty()
        scenario("getSongsByGenre", "filter-soul", "getSongsByGenre Soul count 500")
        val soul = ok(subsonic.albumSongListClient.getSongsByGenre("Soul", 500, 0)).songsByGenre?.songs.orEmpty()
        scenario("getSongsByGenre", "unknown-genre", "getSongsByGenre of a genre nobody has")
        val unknown = envelopeOf(subsonic.albumSongListClient.getSongsByGenre("Zz Not A Genre", 500, 0))

        assertEquals("the Jazz songs", 7, jazz.size)
        // A song with two genres shows one of them in `genre` and the order is not stable, so the songs are checked by title, not by that field.
        assertEquals("the Jazz songs are ${titles(jazz)}: a song is not Jazz or one is missing", jazzTitles, titles(jazz))
        assertEquals("a Jazz song is listed twice", jazz.size, jazz.map { it.id }.toSet().size)
        assertTrue("the Soul songs are ${titles(soul)}", titles(soul).containsAll(listOf("Closing Shift", "Taxi Rank Blues", "Smørrebrød Blues")))
        assertTrue("the Soul songs are ${soul.size}", soul.size in 3..4)
        measure("getSongsByGenre of an unknown genre: ${unknown.status} ${unknown.error?.code ?: ""}")
        if (unknown.status == ResponseStatus.OK) {
            assertTrue("an unknown genre has songs", unknown.songsByGenre?.songs.orEmpty().isEmpty())
        } else {
            assertEquals("error code of an unknown genre", 70, unknown.error?.code)
        }
    }

    /** A genre whose name has `&` (`R&B`) is sent encoded and finds its one song, where the server has the genre. */
    @Test
    @SpecRequirement("SUB-LIST-002", "SUB-BROWSE-001")
    fun aGenreNameWithAnAmpersandIsSentEncoded() {
        if ("R&B" !in genreValues()) notApplicable("${expectations.displayName} has no genre 'R&B' (it keeps one genre of a multi-valued tag)")
        drain()
        scenario("getSongsByGenre", "reserved-character", "getSongsByGenre of R&B: the one song of that genre")

        val songs = ok(subsonic.albumSongListClient.getSongsByGenre("R&B", 500, 0)).songsByGenre?.songs.orEmpty()

        assertEquals("songs of R&B", setOf("Salt & Pepper"), titles(songs))
        RequestAssertions.of(live.takeRequests().single()).operation("getSongsByGenre").encodedValue("genre", "R&B")
    }

    /** TC-HOME-02-I: Discovery: `getRandomSongs(size=10)`: ten songs, each readable by the rating filter. */
    @Test
    @SpecRequirement("SUB-LIST-001")
    fun theDiscoverySampleIsTenRandomSongs() {
        scenario("getRandomSongs", "discovery", "getRandomSongs size 10: ten songs with id, title and userRating when rated")

        val songs = ok(subsonic.albumSongListClient.getRandomSongs(10, null, null)).randomSongs?.songs.orEmpty()

        assertEquals("songs in the Discovery sample", 10, songs.size)
        assertEquals("a song is listed twice", 10, songs.map { it.id }.toSet().size)
        for (song in songs) {
            assertFalse("a song has no title", song.title.isNullOrBlank())
            assertTrue("userRating ${song.userRating} is not 0 to 5", (song.userRating ?: 0) in 0..5)
        }
        RequestAssertions.of(live.takeRequests().single()).operation("getRandomSongs").parameter("size", "10").lacksParameters("genre", "fromYear", "toYear")
    }

    /** TC-HOME-03-I: Shuffle all: `getRandomSongs(size=100)`: a hundred songs, and a second call gives another selection. */
    @Test
    @SpecRequirement("SUB-LIST-001")
    fun shuffleAllIsAHundredRandomSongsAndEachCallDiffers() {
        scenario("getRandomSongs", "shuffle-all", "getRandomSongs size 100: a hundred distinct songs")

        val first = ok(subsonic.albumSongListClient.getRandomSongs(100, null, null)).randomSongs?.songs.orEmpty()
        val second = ok(subsonic.albumSongListClient.getRandomSongs(100, null, null)).randomSongs?.songs.orEmpty()

        assertEquals("songs in the first call", 100, first.size)
        assertEquals("songs in the second call", 100, second.size)
        assertEquals("a song is listed twice", 100, first.map { it.id }.toSet().size)
        assertTrue("two calls gave the same songs in the same order", first.map { it.id } != second.map { it.id })
        RequestAssertions.of(live.takeRequests().first()).operation("getRandomSongs").parameter("size", "100")
    }

    /**
     * A request for more songs than a server allows (SUB-LIST-001: sizes are sent unchanged): the answer is the
     * server's cap, not an error. Navidrome and Nextcloud Music cap `getRandomSongs` at 500; the others give 600.
     */
    @Test
    @SpecRequirement("SUB-LIST-001")
    fun aRandomSongsRequestAboveTheCapIsAnsweredWithTheCap() {
        scenario("getRandomSongs", "size-600", "getRandomSongs size 600: up to 600 distinct songs, at least the cap of 500")

        val songs = ok(subsonic.albumSongListClient.getRandomSongs(600, null, null)).randomSongs?.songs.orEmpty()

        measure("getRandomSongs size 600: ${songs.size} songs")
        assertTrue("${songs.size} songs for size 600", songs.size in 500..600)
        assertEquals("a song is listed twice", songs.size, songs.map { it.id }.toSet().size)
        RequestAssertions.of(live.takeRequests().single()).operation("getRandomSongs").parameter("size", "600")
    }

    // ==== Album lists and Home (HOME-01, HOME-10 to HOME-12, LIB-15; F-27) ================================

    /** TC-HOME-10-I: New releases: `byYear` with `fromYear=toYear=` a year: only that year's albums come back. */
    @Test
    @SpecRequirement("SUB-LIST-001")
    fun byYearWithOneYearListsOnlyThatYear() {
        scenario("getAlbumList2", "by-year-one-year", "byYear 2012 to 2012: the albums of 2012")
        val albums = ok(subsonic.albumSongListClient.getAlbumList2("byYear", 500, 0, 2012, 2012)).albumList2?.albums.orEmpty()
        scenario("getAlbumList2", "new-releases", "byYear with the current year twice, size 500: the albums of this year, usually none")
        val thisYear = ok(subsonic.albumSongListClient.getAlbumList2("byYear", 500, 0, currentYear(), currentYear())).albumList2?.albums.orEmpty()

        assertEquals("albums of 2012", listOf("Café Nocturne"), albums.map { it.name })
        assertTrue("an album of another year is listed for ${currentYear()}", thisYear.all { it.year == currentYear() })
        val sent = live.takeRequests()
        RequestAssertions.of(sent[0]).operation("getAlbumList2").parameter("type", "byYear").parameter("fromYear", "2012").parameter("toYear", "2012")
        RequestAssertions.of(sent[1]).operation("getAlbumList2").parameter("size", "500").parameter("fromYear", currentYear().toString()).parameter("toYear", currentYear().toString())
    }

    /** The decades Flashback shows: the two probes of `AlbumRepository.getDecades`, then every ten years. */
    private fun flashbackDecades(): List<Int> {
        scenario("getAlbumList2", "flashback-oldest", "byYear 1900 to this year, size 1: the oldest album")
        val oldest = ok(subsonic.albumSongListClient.getAlbumList2("byYear", 1, 0, 1900, currentYear())).albumList2?.albums.orEmpty()
        scenario("getAlbumList2", "flashback-newest", "byYear this year to 1900 (reversed range), size 1: the newest album")
        val newest = ok(subsonic.albumSongListClient.getAlbumList2("byYear", 1, 0, currentYear(), 1900)).albumList2?.albums.orEmpty()
        assertTrue("a probe is empty", oldest.isNotEmpty() && newest.isNotEmpty())
        measure("Flashback probes: oldest ${oldest.first().year}, newest ${newest.first().year}")
        val first = oldest.first().year
        val last = newest.first().year
        return (first - first % 10..last - last % 10 step 10).toList()
    }

    /** TC-HOME-11-I, SUB-LIST-001: Flashback finds every decade of the dataset (1960 to 2020) from the two probes. */
    @Test
    @SpecRequirement("SUB-LIST-001")
    fun flashbackFindsEveryDecadeOfTheDataset() {
        skipWhereOpen("F-27", "flashbackFindsEveryDecadeOfTheDatasetOnAServerThatIgnoresTheReversedRange")

        val decades = flashbackDecades()

        assertEquals("decades", listOf(1960, 1970, 1980, 1990, 2000, 2010, 2020), decades)
        val sent = live.takeRequests()
        RequestAssertions.of(sent[0]).operation("getAlbumList2").parameter("type", "byYear").parameter("size", "1").parameter("fromYear", "1900")
        RequestAssertions.of(sent[1]).operation("getAlbumList2").parameter("type", "byYear").parameter("size", "1").parameter("toYear", "1900")
    }

    /** F-27: Gonic answers newest first and Ampache by name whatever the range, so Flashback shows one decade. */
    @OpenFinding("F-27")
    @Test
    @SpecRequirement("SUB-LIST-001")
    fun flashbackFindsEveryDecadeOfTheDatasetOnAServerThatIgnoresTheReversedRange() {
        runOnlyWhereOpen("F-27")

        val decades = flashbackDecades()

        assertEquals("decades", listOf(1960, 1970, 1980, 1990, 2000, 2010, 2020), decades)
    }

    /**
     * TC-HOME-12-I and TC-LIB-15-I: Most played, Recently played and Recently added: `getAlbumList2` of the types
     * `frequent`, `recent` and `newest`, size 20. The play-based lists may be empty on a server nobody played on;
     * `newest` has albums. No list is longer than the size, and every album has an id and a name.
     */
    @Test
    @SpecRequirement("SUB-LIST-001")
    fun theHomeAlbumListsFrequentRecentAndNewestAnswerTheirSize() {
        val lists = listOf("frequent", "recent", "newest").associateWith { type ->
            scenario("getAlbumList2", "home-$type", "getAlbumList2 type $type, size 20")
            ok(subsonic.albumSongListClient.getAlbumList2(type, 20, 0, null, null)).albumList2?.albums.orEmpty()
        }

        for ((type, albums) in lists) {
            assertTrue("$type has ${albums.size} albums", albums.size <= 20)
            assertTrue("an album of $type has no id or name", albums.all { !it.id.isNullOrBlank() && !it.name.isNullOrBlank() })
            measure("getAlbumList2 $type: ${albums.size} albums")
        }
        assertTrue("newest has no albums", lists.getValue("newest").isNotEmpty())
        live.takeRequests().forEachIndexed { index, request ->
            RequestAssertions.of(request).operation("getAlbumList2").parameter("type", listOf("frequent", "recent", "newest")[index]).parameter("size", "20")
        }
    }

    /** TC-HOME-12-I: `getAlbumList2` type `random` (the Albums sample) returns five distinct albums for size 5. */
    @Test
    @SpecRequirement("SUB-LIST-001")
    fun theRandomAlbumListReturnsTheSizeAsked() {
        scenario("getAlbumList2", "random", "getAlbumList2 type random, size 5")

        val albums = ok(subsonic.albumSongListClient.getAlbumList2("random", 5, 0, null, null)).albumList2?.albums.orEmpty()

        assertEquals("albums", 5, albums.size)
        assertEquals("an album is listed twice", 5, albums.mapNotNull { it.id }.toSet().size)
    }

    /**
     * TC-HOME-01-I: the pull-to-refresh of the Home tab: the random sample, New releases, the two Flashback probes,
     * the starred songs, the three album lists and the bookmarks are each answered ok; `getShares` is answered ok where
     * the server has a handler and with an error envelope (never an HTTP error) where it has none, so that the section
     * shows its own notice.
     */
    @Test
    @SpecRequirement("SUB-LIST-001", "SUB-RESP-003")
    fun theHomeRefreshIsAnsweredSectionBySection() {
        scenario("getRandomSongs", "home-refresh", "getRandomSongs size 10")
        ok(subsonic.albumSongListClient.getRandomSongs(10, null, null))
        scenario("getAlbumList2", "home-new-releases", "byYear of this year")
        ok(subsonic.albumSongListClient.getAlbumList2("byYear", 500, 0, currentYear(), currentYear()))
        scenario("getAlbumList2", "home-flashback-oldest", "byYear 1900 to this year")
        ok(subsonic.albumSongListClient.getAlbumList2("byYear", 1, 0, 1900, currentYear()))
        scenario("getAlbumList2", "home-flashback-newest", "byYear this year to 1900")
        ok(subsonic.albumSongListClient.getAlbumList2("byYear", 1, 0, currentYear(), 1900))
        scenario("getStarred2", "home-refresh", "one getStarred2 for every starred section")
        ok(subsonic.albumSongListClient.getStarred2())
        for (type in listOf("frequent", "recent", "newest")) {
            scenario("getAlbumList2", "home-refresh-$type", "getAlbumList2 type $type size 20")
            ok(subsonic.albumSongListClient.getAlbumList2(type, 20, 0, null, null))
        }
        scenario("getBookmarks", "home-refresh", "the bookmarks of the account")
        ok(subsonic.bookmarksClient.getBookmarks())
        scenario("getShares", "home-refresh", "the shares, or an error envelope where the server has no sharing")
        val shares = envelopeOf(subsonic.sharingClient.getShares())

        if (expectations.supportsOperation("getShares")) {
            assertEquals("getShares status", ResponseStatus.OK, shares.status)
        } else {
            assertEquals("getShares on a server without sharing", ResponseStatus.FAILED, shares.status)
            assertNotNull("getShares: a failed answer has no error", shares.error)
            measure("getShares has no handler: error ${shares.error!!.code}")
        }
    }

    /**
     * TC-HOME-04-I: Continue listening: `getBookmarks` is an ok answer whose bookmarks (none on a fresh account) each
     * carry the song, a position and the dates the resume store compares. Creating bookmarks is INTEG-025.
     */
    @Test
    @SpecRequirement("SUB-RESP-003")
    fun theBookmarksAnswerCarriesWhatTheResumeStoreReads() {
        scenario("getBookmarks", "continue-listening", "the bookmarks: entry, position, created and changed")

        val bookmarks = ok(subsonic.bookmarksClient.getBookmarks()).bookmarks?.bookmarks.orEmpty()

        measure("getBookmarks: ${bookmarks.size} bookmark(s)")
        for (bookmark in bookmarks) {
            assertNotNull("a bookmark has no song", bookmark.entry)
            assertTrue("a bookmark position is negative", bookmark.position >= 0)
        }
        RequestAssertions.of(live.takeRequests().single()).operation("getBookmarks")
    }

    // ==== Starred sections and artist radio (HOME-05 to HOME-07, HOME-09, LIB-11, LIB-13, LIB-14) ==========

    /** Stars [id] (a song), [albumId] or [artistId], reads `getStarred2` back, unstars, and reads it again. */
    private fun starAndReadBack(kind: String, id: String?, albumId: String?, artistId: String?, present: (Starred2) -> Date?) {
        try {
            scenario("star", kind, "star one $kind")
            ok(subsonic.mediaAnnotationClient.star(id, albumId, artistId))
            scenario("getStarred2", "after-star-$kind", "getStarred2 lists the starred $kind with its starred date")
            val starred = remote { it.getStarred2() }
            val date = present(starred)
            assertNotNull("the starred $kind is not in getStarred2 or its starred date cannot be read", date)
        } finally {
            runCatching { subsonic.mediaAnnotationClient.unstar(id, albumId, artistId).execute() }
        }
        scenario("getStarred2", "after-unstar-$kind", "getStarred2 no longer lists the unstarred $kind")
        val after = remote { it.getStarred2() }
        assertTrue("the $kind is still starred after unstar", present(after) == null)
    }

    /** TC-HOME-09-I and TC-HOME-05-I: a starred song is in `getStarred2` with a date the client reads; unstar removes it. */
    @Test
    @SpecRequirement("SUB-BROWSE-001", "SUB-RESP-003")
    fun aStarredSongIsListedWithItsDate() {
        val song = songNamed("Short Cuts", "Tick 377")
        drain()

        starAndReadBack("song", song.id, null, null) { it.songs.orEmpty().firstOrNull { s -> s.id == song.id }?.starred }

        val operations = live.takeRequests().map { it.requestUrl!!.pathSegments.last() }
        assertEquals(listOf("star", "getStarred2", "unstar", "getStarred2"), operations)
    }

    /** TC-HOME-09-I: a starred album is in `getStarred2` with a date. */
    @Test
    @SpecRequirement("SUB-BROWSE-001", "SUB-RESP-003")
    fun aStarredAlbumIsListedWithItsDate() {
        val album = albumNamed("Short Cuts")
        drain()

        starAndReadBack("album", null, album.id, null) { it.albums.orEmpty().firstOrNull { a -> a.id == album.id }?.starred }
    }

    /** TC-HOME-09-I, TC-HOME-06-I, TC-HOME-07-I: a starred artist is in `getStarred2` with a date (the Best of and Radio tiles). */
    @Test
    @SpecRequirement("SUB-BROWSE-001", "SUB-RESP-003")
    fun aStarredArtistIsListedWithItsDate() {
        val artist = artistNamed("Tick Tock Quartet")
        drain()

        starAndReadBack("artist", null, null, artist.id) { it.artists.orEmpty().firstOrNull { a -> a.id == artist.id }?.starred }
    }

    /**
     * TC-LIB-11-I, TC-HOME-06-I, TC-HOME-07-I: the artist page, Best of and Radio ask `getTopSongs(artist=<name>,
     * count)`: an ok answer with at most `count` songs (a server without an external source answers an empty list),
     * and every song listed is by that artist.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-001")
    fun theTopSongsOfAnArtistAreAskedByName() {
        scenario("getTopSongs", "by-name", "getTopSongs of an artist by name, count 20")

        val songs = ok(subsonic.browsingClient.getTopSongs("Lumen Fields", 20)).topSongs?.songs.orEmpty()

        measure("getTopSongs by name: ${songs.size} songs")
        assertTrue("more than 20 songs", songs.size <= 20)
        assertTrue("a song is not by the artist", songs.all { it.artist.orEmpty().contains("Lumen Fields") })
        RequestAssertions.of(live.takeRequests().single()).operation("getTopSongs").parameter("artist", "Lumen Fields").parameter("count", "20").lacksParameters("id")
    }

    /** TC-LIB-11-I, OS-EXT-004: with `topSongsByArtistId` declared, the artist id is sent and the songs are the artist's. */
    @Test
    @SpecRequirement("SUB-BROWSE-001")
    fun theTopSongsOfAnArtistAreAskedByIdWhereTheServerDeclaresIt() {
        sut.assumeExtensionDeclared("topSongsByArtistId")
        val artist = artistNamed("Lumen Fields")
        drain()
        scenario("getTopSongs", "by-artist-id", "getTopSongs of an artist by id, count 20")

        val songs = ok(subsonic.browsingClient.getTopSongsByArtistId(artist.id!!, 20)).topSongs?.songs.orEmpty()

        measure("getTopSongs by id: ${songs.size} songs")
        assertTrue("more than 20 songs", songs.size <= 20)
        assertTrue("a song is not by the artist", songs.all { it.artist.orEmpty().contains("Lumen Fields") })
        RequestAssertions.of(live.takeRequests().single()).operation("getTopSongs").parameter("id", artist.id!!).parameter("count", "20").lacksParameters("artist")
    }

    /**
     * TC-HOME-05-I: Made for you: tapping a song asks `getSong(id)`, then `getSimilarSongs(id, 20)`; the artist radio
     * asks `getSimilarSongs2(artistId, 20)`. Each is an answer inside HTTP 200 that the app reads as "nothing to play"
     * when it has no songs: an ok list of at most 20 songs, each with an id (empty where the server has no similarity
     * source), or, where the server has the feature switched off (Ampache without `show_similar`), a failed status with
     * its error code. The outcome is printed.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-001")
    fun theInstantMixAsksForSimilarSongs() {
        val seed = songNamed("Harbour Lights", "Slack Water")
        val artist = artistNamed("Lumen Fields")
        drain()
        scenario("getSimilarSongs", "instant-mix", "getSimilarSongs of a song, count 20")
        val byTrack = envelopeOf(subsonic.browsingClient.getSimilarSongs(seed.id, 20))
        scenario("getSimilarSongs2", "artist-mix", "getSimilarSongs2 of an artist, count 20")
        val byArtist = envelopeOf(subsonic.browsingClient.getSimilarSongs2(artist.id!!, 20))

        for ((operation, answer) in listOf("getSimilarSongs" to byTrack, "getSimilarSongs2" to byArtist)) {
            val songs = (answer.similarSongs?.songs ?: answer.similarSongs2?.songs).orEmpty()
            measure("$operation: ${answer.status}, ${songs.size} songs${answer.error?.let { ", error ${it.code}" } ?: ""}")
            if (answer.status == ResponseStatus.OK) {
                assertTrue("$operation: more than 20 songs", songs.size <= 20)
                assertTrue("$operation: a song has no id", songs.all { it.id.isNotBlank() })
            } else {
                assertEquals("$operation status", ResponseStatus.FAILED, answer.status)
                assertNotNull("$operation: a failed answer has no error", answer.error)
            }
        }
        val sent = live.takeRequests()
        RequestAssertions.of(sent[0]).operation("getSimilarSongs").parameter("id", seed.id).parameter("count", "20")
        RequestAssertions.of(sent[1]).operation("getSimilarSongs2").parameter("id", artist.id!!).parameter("count", "20")
    }

    /**
     * TC-LIB-13-I and TC-LIB-14-I: the artist page's Play all and Shuffle read `getArtist` and then `getAlbum` for each
     * album. The songs kept are those whose artist id or name is the artist's; the artist's own albums give all eleven
     * songs of Lumen Fields; each album's header count is the number of songs it lists (Shuffle chooses albums by it).
     */
    @Test
    @SpecRequirement("SUB-BROWSE-001")
    fun playAllAndShuffleReadTheArtistsAlbumsAndKeepTheArtistsSongs() {
        val artist = artistNamed("Lumen Fields")
        val page = artistWithAlbums(artist.id!!)
        drain()

        scenario("getAlbum", "play-all", "getAlbum for each album of the artist")
        val albums = page.albums.orEmpty().map { header -> header to remote { ds -> ds.getAlbum(header.id!!) } }
        val kept = albums.flatMap { (_, full) ->
            full.songs.orEmpty().filter { it.artistId == artist.id || it.artist.equals("Lumen Fields", ignoreCase = true) }
        }

        for ((header, full) in albums) {
            assertEquals("header song count of '${header.name}' and of its page", full.songs.orEmpty().size, full.songCount)
            assertEquals("header song count in the artist's list and on its page", header.songCount, full.songCount)
        }
        val keptTitles = titles(kept)
        for (expected in listOf("Foghorn Overture", "Salt on the Rail", "Gulls Over Pier Nine", "Lanterns on the Quay", "Slack Water", "Harbour Lights", "Embedded Verse", "Timed Chorus", "Plain Page", "Both Ways", "Silent Page")) {
            assertTrue("'$expected' is not among the songs kept: $keptTitles", expected in keptTitles)
        }
    }

    // ==== The Library tab (LIB-01) ==========================================================================

    /**
     * TC-LIB-01-I: the Library tab's requests: the folders, the albums sample (a catalogue page), the artists, the
     * genres (shuffled client side), the playlists (read only) and the scan status are each answered ok.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-001", "SUB-LIST-001")
    fun theLibraryTabSectionsAreEachAnswered() {
        scenario("getMusicFolders", "library-tab", "the music folders")
        ok(subsonic.browsingClient.getMusicFolders())
        scenario("getAlbumList2", "library-tab", "a catalogue page")
        ok(subsonic.albumSongListClient.getAlbumList2("alphabeticalByName", 500, 0, null, null, null))
        scenario("getArtists", "library-tab", "the artist index")
        ok(subsonic.browsingClient.getArtists(null))
        scenario("getGenres", "library-tab", "the genres")
        ok(subsonic.browsingClient.getGenres())
        scenario("getPlaylists", "library-tab", "the playlists of the account")
        val playlists = ok(subsonic.playlistClient.getPlaylists()).playlists
        scenario("getScanStatus", "library-tab", "the scan status")
        ok(subsonic.mediaLibraryScanningClient.getScanStatus())

        assertNotNull("getPlaylists has no playlists object", playlists)
        assertEquals(6, live.takeRequests().size)
    }

    private companion object {
        const val PAGE = 500
    }
}
