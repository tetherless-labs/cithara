@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 (RecordedRequest) is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.gonic

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.servertest.support.SkipCategory
import com.gesaracino.cithara.servertest.support.SkipLedger
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.media.MediaAnswerCheck
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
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
import java.io.File
import java.util.UUID

/**
 * INTEG-032: what the assessment attributes to Gonic alone, confirmed or refuted on the live server and pinned as
 * regression cases (inventory area SRV and LIB, evidence `docs/api/evidence/server-gonic.md` sections 2 to 10). The
 * class runs on every server and every case skips on the others (`not applicable`: the behaviour is Gonic's).
 *
 * What is run, by group (the finding each one confirms or refutes in brackets; every case measures first and prints
 * `INTEG-032 measure: ...` lines, so a refutation shows in the run):
 * - **Scan status** (F-05): the status of a library with tracks carries a `count` that equals the songs of the
 *   dataset; the status without `count` on an empty library (`needs configuration`: an empty library cannot be made
 *   on the shared server); `startScan` followed by a poll (exclusive runs only: it rescans the shared library).
 * - **Unknown operations** (F-09): an operation Gonic has no route for, and the share operations, answer HTTP 200
 *   with error 70 "view not found", in JSON and in the XML that Gonic sends when `f` is absent; the production
 *   classifier reads that as "not supported", and still reads error 70 of an unknown song id as "not found".
 * - **Play counts** (F-26): a "now playing" scrobble raises the play count, and so does the play that follows.
 * - **By year** (F-27): `byYear` answers newest first whatever the order of `fromYear` and `toYear`.
 * - **Playlist indexes**: `updatePlaylist` addresses the raw lines of the playlist file while `getPlaylist` drops
 *   the lines it cannot resolve, so a list with such a line shifts the client's positions. The line is made through
 *   the API: Gonic accepts the id of an internet radio station as a playlist item and then cannot list it.
 * - **Formats**: `stream` produces `mp3` and `opus` only; any other `format` is ignored and a bit rate below the
 *   file's own gives Opus in Ogg whatever was asked (F-12 on the client side belongs to INTEG-023).
 * - **Missing art and media errors** (F-03): `getCoverArt` of an album without art and of an unknown id, and
 *   `stream` of an unknown id, answer HTTP 200 with an error document; the production check of media answers
 *   refuses each of them.
 *
 * F-03 (MEDIA-003, MEDIA-004), F-05 (LIB-001) and F-09 (PROTO-001, EXT-002) are fixed in the client; these cases are
 * about what the server does, which does not change with the fix, so none carries `@OpenFinding`.
 *
 * Writes (all removed in a `finally`): one playlist and one internet radio station named `it-i032-<random>`, in
 * [playlistRawLines] only. The scrobbles of [aNowPlayingScrobbleRaisesThePlayCount] cannot be taken back: Gonic has
 * no call to reduce a play count, so the case uses a song that no other suite touches ([PLAY_SONG]) and reads only
 * the difference around its own calls. Nothing else changes the server. No wrong password is sent.
 *
 * Scenarios are named `quirk-<short-name>`. Nothing prints a credential, a request line or an address; the answers
 * shown are status codes, error codes, content types, sizes and the first bytes of media.
 */
@RunWith(AndroidJUnit4::class)
class GonicSpecificSuite {

    private val sut = ServerUnderTest.current()

    @get:Rule
    val live = LiveRoute(sut)

    private val expectations get() = sut.expectations

    private companion object {
        /** A song nobody else plays: the suites of INTEG-025 use Foghorn Overture, Slack Water and Open Shutters. */
        const val PLAY_SONG_ALBUM = "Midnight Mixtape"
        const val PLAY_SONG = "Closing Shift"
        const val FORMAT_ALBUM = "Format Sampler"
        const val FORMAT_SONG = "Sine in FLAC"
        const val NO_ART_ALBUM = "Тихие Огни"
        const val RADIO_STREAM = "http://radio:8000/test.ogg"

        /** A well-formed id of each kind that no item has. */
        const val MISSING_ALBUM = "al-987654"
        const val MISSING_TRACK = "tr-987654"
    }

    // ---- helpers ---------------------------------------------------------------------------------------------

    private fun gonicOnly() {
        if (sut.name != "gonic") {
            SkipLedger.skip(SkipCategory.NOT_APPLICABLE, "the cases of this class are about Gonic's own behaviour; ${expectations.displayName} is not Gonic")
        }
    }

    private fun measure(text: String) = println("INTEG-032 measure: $text")

    private fun scenario(operation: String, name: String, expected: String) {
        live.scenario(operation, "quirk-$name", expected = expected)
    }

    private fun needsConfiguration(reason: String): Nothing = SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, reason)

    private val exclusiveRun: Boolean get() = System.getenv("CITHARA_IT_EXCLUSIVE") == "true"

    private fun randomName(): String = "it-i032-" + UUID.randomUUID().toString().replace("-", "").take(10)

    /** The envelope of a call that must be answered with HTTP 200. */
    private fun envelope(call: Call<ApiResponse>): SubsonicResponse {
        val response = call.execute()
        assertTrue("the server answered HTTP ${response.code()}", response.isSuccessful)
        return response.body()!!.subsonicResponse
    }

    private fun ok(call: Call<ApiResponse>): SubsonicResponse {
        val answer = envelope(call)
        assertEquals("status (error ${answer.error?.code})", ResponseStatus.OK, answer.status)
        return answer
    }

    /** A raw GET with the account's common parameters; [json] false drops `f`, so Gonic answers its default, XML. */
    private fun raw(client: Subsonic, operation: String, json: Boolean = true, vararg query: Pair<String, String>): LiveRoute.RawAnswer {
        val common = client.params.filterKeys { json || it != "f" }.toList()
        return live.get(operation, common + query.toList())
    }

    /** What an error answer says, read from JSON or from XML: status, error code and error message. */
    private class Reading(val status: String?, val code: Int?, val message: String?, val body: String) {
        override fun toString(): String = "Reading($status, $code)"
    }

    private fun read(answer: LiveRoute.RawAnswer): Reading {
        val body = answer.body
        val status = Regex("\"status\"\\s*:\\s*\"(\\w+)\"").find(body)?.groupValues?.get(1)
            ?: Regex("status=\"(\\w+)\"").find(body)?.groupValues?.get(1)
        val code = Regex("\"error\"\\s*:\\s*\\{[^}]*?\"code\"\\s*:\\s*(\\d+)").find(body)?.groupValues?.get(1)?.toInt()
            ?: Regex("<error\\s[^>]*?code=\"(\\d+)\"").find(body)?.groupValues?.get(1)?.toInt()
        // The message can hold quotes: `\"` in JSON, `&quot;` in XML.
        val message = Regex("\"error\"\\s*:\\s*\\{[^}]*?\"message\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(body)?.groupValues?.get(1)?.replace("\\\"", "\"")
            ?: Regex("<error\\s[^>]*?message=\"([^\"]*)\"").find(body)?.groupValues?.get(1)?.replace("&quot;", "\"")
        return Reading(status, code, message, body)
    }

    /** The first bytes of a media answer, for what a message may say: a file kind, never the bytes. */
    private fun kindOf(b: ByteArray): String {
        fun at(i: Int) = if (i < b.size) b[i].toInt() and 0xff else -1
        fun text(from: Int, s: String) = s.indices.all { at(from + it) == s[it].code }
        return when {
            b.isEmpty() -> "empty"
            text(0, "fLaC") -> "flac"
            text(0, "OggS") -> if (String(b, 0, minOf(b.size, 200), Charsets.ISO_8859_1).contains("OpusHead")) "ogg-opus" else "ogg-vorbis"
            text(0, "ID3") -> "mp3"
            at(0) == 0xff && (at(1) and 0xf0) == 0xf0 -> "mp3"
            at(0) == 0xff && at(1) == 0xd8 -> "jpeg"
            at(0) == '<'.code -> "xml"
            at(0) == '{'.code -> "json"
            else -> "unknown"
        }
    }

    /**
     * The album and song counts of `tools/api-compat/dataset/expected.yaml`, section `count_adjustments` (older
     * deltas in `ServerExpectations` are not trusted, see INTEG-021): the songs the dataset gives on Gonic.
     */
    private object Dataset {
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

        /** `documented_delta` of the songs of Gonic. */
        fun songDelta(): Int {
            val first = lines.indexOfFirst { it == "  gonic:" }
            check(first >= 0) { "expected.yaml has no count_adjustments for gonic" }
            val block = lines.drop(first + 1).takeWhile { it.startsWith("    ") || it.isBlank() || it.trimStart().startsWith("#") }
            val kindStart = block.indexOfFirst { it == "    songs:" }
            check(kindStart >= 0) { "expected.yaml has no songs for gonic" }
            val line = block.drop(kindStart + 1).takeWhile { it.startsWith("      ") || it.isBlank() }
                .first { it.trim().startsWith("documented_delta:") }
            return line.substringAfter(':').trim().toInt()
        }
    }

    // ---- helpers: what is on the server ----------------------------------------------------------------------

    private fun albumNamed(client: Subsonic, name: String): AlbumID3 {
        scenario("getAlbumList2", "lookup", "the albums of the dataset by name")
        val list = ok(client.albumSongListClient.getAlbumList2("alphabeticalByName", 500, 0, null, null)).albumList2?.albums.orEmpty()
        return list.firstOrNull { it.name == name }
            ?: needsConfiguration("the dataset album '$name' is not on Gonic: load the dataset (tools/api-compat)")
    }

    private fun songsOf(client: Subsonic, album: AlbumID3): List<Child> {
        scenario("getAlbum", "lookup", "the songs of an album of the dataset")
        return ok(client.browsingClient.getAlbum(album.id!!)).album?.songs.orEmpty()
    }

    private fun songTitled(client: Subsonic, albumName: String, title: String): Child =
        songsOf(client, albumNamed(client, albumName)).firstOrNull { it.title == title }
            ?: needsConfiguration("the dataset song '$title' is not on Gonic: load the dataset (tools/api-compat)")

    // ==== Scan status (F-05) ===============================================================================

    /**
     * F-05 (server side, with tracks): `getScanStatus` answers `scanning` false and a `count` that is the number of
     * tracks the library holds, which is the songs of the dataset on this server. A count of 0 would be left out
     * (the field is `omitempty`: next case).
     */
    @Test
    @SpecRequirement("SUB-RESP-002")
    fun theScanStatusOfALibraryWithTracksCarriesTheCount() {
        gonicOnly()
        val client = live.client(AccountRole.USER)
        val expectedCount = (Dataset.NOMINAL_SONGS + Dataset.songDelta()).toLong()
        scenario("getScanStatus", "scan-count", "scanning false and count: the tracks of the library")

        val status = ok(client.mediaLibraryScanningClient.getScanStatus()).scanStatus

        assertNotNull("the answer has no scanStatus", status)
        measure("getScanStatus on a library with tracks: scanning ${status!!.isScanning}, count ${status.count ?: "not sent"}, lastScan ${status.lastScan ?: "not sent"}, folderCount ${status.folderCount ?: "not sent"}")
        assertFalse("a scan is running: the case needs a quiet library", status.isScanning)
        assertEquals("count of the scan status (the dataset's songs on Gonic)", expectedCount, status.count)
        RequestAssertions.of(live.takeRequests().single()).method("GET").operation("getScanStatus")
    }

    /**
     * F-05 (server side, empty library): Gonic leaves `count` out when the library holds no track (`omitempty` on a
     * value of 0), so a client that reads `count` as always present stops. The case needs a Gonic whose music folder
     * is empty. The shared server holds the dataset and cannot be emptied safely (the music folder is changed in the
     * admin pages, for every user and every suite at once), so the case reads the status and skips as `needs
     * configuration` while the library has tracks; against an empty library it asserts the absent `count`.
     */
    @Test
    @SpecRequirement("SUB-RESP-002")
    fun theScanStatusOfAnEmptyLibraryHasNoCount() {
        gonicOnly()
        val client = live.client(AccountRole.USER)
        scenario("getScanStatus", "scan-empty-library", "scanning false and no count: a library with no track")
        val answer = raw(client, "getScanStatus")
        val body = answer.body
        val hasCount = Regex("\"count\"\\s*:").containsMatchIn(body)
        measure("getScanStatus: count ${if (hasCount) "sent" else "not sent"}")
        if (hasCount) {
            needsConfiguration("the library of the shared Gonic has tracks and cannot be emptied safely: run against a Gonic whose music folder is empty")
        }

        val status = ok(client.mediaLibraryScanningClient.getScanStatus()).scanStatus
        assertNotNull("the answer has no scanStatus", status)
        assertFalse("a scan is running", status!!.isScanning)
        assertNull("count of an empty library", status.count)
    }

    /**
     * F-05: `startScan` answers a scan status too, and the poll that follows ends with `scanning` false and the
     * same count. Runs only in an exclusive run: it rescans the library that the other suites read (the rescan of
     * an unchanged folder changes nothing, so it was run once on this Gonic and found harmless).
     */
    @Test
    @SpecRequirement("SUB-RESP-002")
    fun startScanAnswersAStatusAndThePollEndsWithTheSameCount() {
        gonicOnly()
        if (!exclusiveRun) needsConfiguration("runs only in an exclusive run: startScan rescans the library that the other suites read")
        val client = live.client(AccountRole.ADMIN)
        scenario("getScanStatus", "scan-before", "the status before the scan")
        val before = ok(client.mediaLibraryScanningClient.getScanStatus()).scanStatus!!
        scenario("startScan", "scan-start", "a scan status: scanning, with the count so far")
        val started = ok(client.mediaLibraryScanningClient.startScan()).scanStatus
        assertNotNull("startScan has no scanStatus", started)
        measure("startScan: scanning ${started!!.isScanning}, count ${started.count ?: "not sent"}")

        scenario("getScanStatus", "scan-poll", "scanning until the scan has ended")
        var polls = 0
        var last = started
        val deadline = System.nanoTime() + 60_000_000_000L
        while (last!!.isScanning && System.nanoTime() < deadline) {
            Thread.sleep(500)
            last = ok(client.mediaLibraryScanningClient.getScanStatus()).scanStatus
            polls++
        }
        measure("the scan ended after $polls polls: count ${last!!.count ?: "not sent"}")
        assertFalse("the scan has not ended after 60 s", last.isScanning)
        assertEquals("count after the scan", before.count, last.count)
    }

    // ==== Unknown operations (F-09) ========================================================================

    /**
     * F-09: an operation Gonic has no route for answers HTTP 200 with a failed envelope and error 70 "view not
     * found", after the credentials are checked; in JSON, and in XML when `f` is absent (Gonic's default).
     */
    @Test
    @SpecRequirement("SUB-ERR-003", "SUB-ERR-001")
    fun anUnknownOperationAnswersError70ViewNotFound() {
        gonicOnly()
        val client = live.client(AccountRole.USER)
        scenario("itI032NoSuchOperation", "unknown-operation-json", "HTTP 200, status failed, error 70 view not found")
        val json = raw(client, "itI032NoSuchOperation", json = true)
        scenario("itI032NoSuchOperation", "unknown-operation-xml", "the same answer as XML, as Gonic sends it without f")
        val xml = raw(client, "itI032NoSuchOperation", json = false)

        val asJson = read(json)
        val asXml = read(xml)
        measure("unknown operation: JSON HTTP ${json.status} ${asJson.status} ${asJson.code} '${asJson.message}', XML HTTP ${xml.status} ${asXml.status} ${asXml.code} '${asXml.message}' (${xml.contentType})")
        assertEquals("HTTP status (JSON)", 200, json.status)
        assertEquals("status (JSON)", "failed", asJson.status)
        assertEquals("error code (JSON)", 70, asJson.code)
        assertEquals("error message (JSON)", "view not found", asJson.message)
        assertTrue("content type (JSON): ${json.contentType}", json.contentType.orEmpty().contains("json"))
        assertEquals("HTTP status (XML)", 200, xml.status)
        assertEquals("status (XML)", "failed", asXml.status)
        assertEquals("error code (XML)", 70, asXml.code)
        assertEquals("error message (XML)", "view not found", asXml.message)
        assertTrue("content type (XML): ${xml.contentType}", xml.contentType.orEmpty().contains("xml"))
    }

    /**
     * F-09: the share operations (the matrix lists all four as unsupported by Gonic) get the same answer, and the
     * production classifier reads it as "not supported" by its code and message, while error 70 of an unknown song
     * id (same code, other message) stays "not found": the code alone cannot tell the two apart.
     */
    @Test
    @SpecRequirement("SUB-ERR-003", "SUB-ERR-001")
    fun theShareOperationsAreMissingAndTheClassifierReadsThemAsNotSupported() {
        gonicOnly()
        val client = live.client(AccountRole.USER)
        val classifier = ApiOutcomeClassifier.DEFAULT
        val calls = listOf(
            "getShares" to { client.sharingClient.getShares() },
            "createShare" to { client.sharingClient.createShare(MISSING_TRACK, "it-i032", null) },
            "updateShare" to { client.sharingClient.updateShare("sh-987654", "it-i032", null) },
            "deleteShare" to { client.sharingClient.deleteShare("sh-987654") },
        )
        for ((operation, call) in calls) {
            assertFalse("the matrix lists $operation as supported by Gonic", expectations.supportsOperation(operation))
            scenario(operation, "unsupported-share", "HTTP 200, status failed, error 70 view not found")
            val response = call().execute()
            val outcome = classifier.classify(response)
            val answer = response.body()?.subsonicResponse
            measure("$operation: HTTP ${response.code()}, ${answer?.status}, error ${answer?.error?.code} '${answer?.error?.message}', classified ${outcome.javaClass.simpleName}")
            assertEquals("$operation: HTTP status", 200, response.code())
            assertEquals("$operation: status", ResponseStatus.FAILED, answer?.status)
            assertEquals("$operation: error code", 70, answer?.error?.code)
            assertEquals("$operation: error message", "view not found", answer?.error?.message)
            assertEquals("$operation: the classifier's reading", ApiOutcome.NotSupported, outcome)
        }
        live.takeRequests()

        scenario("getSong", "unknown-id", "HTTP 200, status failed, error 70 for an id that no song has")
        val missing = client.browsingClient.getSong(MISSING_TRACK).execute()
        val missingAnswer = missing.body()?.subsonicResponse
        val missingOutcome = classifier.classify(missing)
        measure("getSong of an unknown id: HTTP ${missing.code()}, ${missingAnswer?.status}, error ${missingAnswer?.error?.code} '${missingAnswer?.error?.message}', classified ${missingOutcome.javaClass.simpleName}")
        assertEquals("getSong of an unknown id: error code", 70, missingAnswer?.error?.code)
        assertTrue("the message of an unknown id is the one of an unknown operation", missingAnswer?.error?.message != "view not found")
        assertEquals("getSong of an unknown id: the classifier's reading", ApiOutcome.NotFound, missingOutcome)
    }

    // ==== Play counts (F-26) ===============================================================================

    /**
     * F-26: Gonic adds to the play count on every `scrobble`, also with `submission=false` ("now playing"), so one
     * listen that Cithara reports as a now-playing call and a play counts twice. Measured on [PLAY_SONG]: the count
     * before, after the now-playing call and after the play (absent counts as 0). A count that stayed the same after
     * the now-playing call would refute the finding.
     */
    @Test
    @SpecRequirement("SUB-ANNOT-003")
    fun aNowPlayingScrobbleRaisesThePlayCount() {
        gonicOnly()
        val client = live.client(AccountRole.USER)
        val song = songTitled(client, PLAY_SONG_ALBUM, PLAY_SONG)
        fun playCount(name: String): Long {
            scenario("getSong", "play-count-$name", "the song with its playCount, absent while it is 0")
            return ok(client.browsingClient.getSong(song.id)).song?.playCount ?: 0L
        }
        val before = playCount("before")
        live.takeRequests()

        scenario("scrobble", "now-playing-counts", "a now playing notification: submission=false, no time; the play count goes up")
        ok(client.mediaAnnotationClient.scrobble(song.id, false))
        RequestAssertions.of(live.takeRequests().single())
            .method("GET").operation("scrobble").parameter("id", song.id).parameter("submission", "false").lacksParameters("time")
        val afterNowPlaying = playCount("after-now-playing")

        scenario("scrobble", "submission-counts", "a play: submission=true, no time; the play count goes up again")
        ok(client.mediaAnnotationClient.scrobble(song.id, true))
        val afterPlay = playCount("after-play")

        measure("play count of one song: before $before, after the now-playing call $afterNowPlaying, after the play $afterPlay")
        assertEquals("play count after a now-playing call", before + 1, afterNowPlaying)
        assertEquals("play count after the play that follows", before + 2, afterPlay)
    }

    // ==== By year (F-27) ===================================================================================

    /**
     * F-27: `getAlbumList2` type `byYear` answers newest first whether `fromYear` is below `toYear` or above it, so
     * the reversed range of the specification gives nothing different, and a request for the oldest album (a
     * reversed range with `size=1`, which Flashback sends) gets the newest. Only the albums inside the range come
     * back, whichever way round it is given.
     */
    @Test
    @SpecRequirement("SUB-LIST-001")
    fun byYearAnswersNewestFirstWhateverTheOrderOfTheRange() {
        gonicOnly()
        val client = live.client(AccountRole.USER)
        fun years(name: String, size: Int, from: Int, to: Int): List<Int> {
            scenario("getAlbumList2", "by-year-$name", "byYear from $from to $to: the albums of the range, newest first on Gonic")
            return ok(client.albumSongListClient.getAlbumList2("byYear", size, 0, from, to)).albumList2?.albums.orEmpty().map { it.year }
        }
        val forward = years("forward", 500, 1900, 2100)
        val reversed = years("reversed", 500, 2100, 1900)
        val windowForward = years("window-forward", 500, 1990, 2010)
        val windowReversed = years("window-reversed", 500, 2010, 1990)
        val oldestAsked = years("oldest", 1, 1900, 2100)
        val newestAsked = years("newest", 1, 2100, 1900)
        measure("byYear: forward $forward, reversed $reversed, window forward $windowForward, window reversed $windowReversed, size 1 forward $oldestAsked, size 1 reversed $newestAsked")

        assertTrue("the library holds no albums: load the dataset", forward.isNotEmpty())
        assertEquals("a range from 1900 to 2100 is newest first", forward.sortedDescending(), forward)
        assertEquals("the reversed range gives the same order as the forward one", forward, reversed)
        assertEquals("a window in the order of the specification is newest first", windowForward.sortedDescending(), windowForward)
        assertEquals("a window in reverse order gives the same list", windowForward, windowReversed)
        assertTrue("an album outside 1990 to 2010 in the window", windowForward.isNotEmpty() && windowForward.all { it in 1990..2010 })
        assertEquals("the oldest album asked for (1900 to 2100, size 1) is the newest", forward.take(1), oldestAsked)
        assertEquals("the newest album asked for (2100 to 1900, size 1) is the newest", forward.take(1), newestAsked)
    }

    // ==== Playlist indexes =================================================================================

    /**
     * Gonic's `updatePlaylist` removes by the index of the raw lines of the playlist file, and `getPlaylist` drops the
     * lines it cannot resolve to a song. A playlist of song A, an internet radio station and song B (the line a
     * deleted file leaves behind has the same effect; the station is the way the API can make one, and creating it
     * needs the admin account): `getPlaylist` lists A and B at positions 0 and 1, `getPlaylists` counts 3 lines, and
     * `songIndexToRemove=1`, the position of B, removes the station's line and leaves B in the list (B's raw
     * index is 2). Playlist and station are removed in a `finally`.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-002")
    fun playlistIndexesCountRawLines() {
        gonicOnly()
        val admin = live.client(AccountRole.ADMIN)
        val client = live.client(AccountRole.USER)
        val songs = songsOf(client, albumNamed(client, FORMAT_ALBUM)).filter { it.title == FORMAT_SONG || it.title == "Sine in MP3" }
        if (songs.size != 2) needsConfiguration("the dataset songs '$FORMAT_SONG' and 'Sine in MP3' are not on Gonic: load the dataset")
        val (first, second) = songs.sortedBy { it.track ?: 0 }
        val name = randomName()
        var stationId: String? = null
        var playlistId: String? = null
        try {
            scenario("createInternetRadioStation", "playlist-station", "a station, admin only, to put a line in a playlist that getPlaylist cannot list")
            ok(admin.internetRadioClient.createInternetRadioStation(RADIO_STREAM, name, null))
            scenario("getInternetRadioStations", "playlist-station", "the stations, with the id of the one just made")
            stationId = ok(admin.internetRadioClient.getInternetRadioStations()).internetRadioStations?.internetRadioStations.orEmpty()
                .firstOrNull { it.name == name }?.id
            assertNotNull("the station just made is not in the list", stationId)

            scenario("createPlaylist", "playlist-raw-lines", "a playlist of a song, a radio station id and a song: accepted")
            ok(client.playlistClient.createPlaylist(null, name, arrayListOf(first.id, stationId!!, second.id)))
            fun summary(label: String): Pair<String, Int> {
                scenario("getPlaylists", "playlist-raw-lines-$label", "the playlist with songCount of its lines")
                val found = ok(client.playlistClient.getPlaylists()).playlists?.playlists.orEmpty().single { it.name == name }
                return found.id to found.songCount
            }
            fun titles(label: String): List<String?> {
                scenario("getPlaylist", "playlist-raw-lines-$label", "the entries that resolve to a song")
                return ok(client.playlistClient.getPlaylist(playlistId!!)).playlist?.entries.orEmpty().map { it.title }
            }
            val (id, linesBefore) = summary("before")
            playlistId = id
            val listed = titles("before")
            measure("playlist of 3 lines: getPlaylists songCount $linesBefore, getPlaylist lists $listed")
            assertEquals("the lines of the playlist, as getPlaylists counts them", 3, linesBefore)
            assertEquals("the entries getPlaylist lists (the station's line is dropped)", listOf(first.title, second.title), listed)

            scenario("updatePlaylist", "playlist-remove-position-1", "songIndexToRemove=1, the position of the second song in the list")
            ok(client.playlistClient.updatePlaylist(playlistId!!, null, null, null, arrayListOf(1)))
            val afterPosition = titles("after-position-1")
            val linesAfter = summary("after-position-1").second
            measure("after songIndexToRemove=1: getPlaylist lists $afterPosition, getPlaylists songCount $linesAfter")
            assertEquals("the second song is still in the list: the index named the station's line", listOf(first.title, second.title), afterPosition)
            assertEquals("a line was removed", 2, linesAfter)
        } finally {
            playlistId?.let { runCatching { client.playlistClient.deletePlaylist(it).execute() } }
            // A playlist whose id was not read yet: find it by its name.
            if (playlistId == null) {
                runCatching {
                    client.playlistClient.getPlaylists().execute().body()?.subsonicResponse?.playlists?.playlists.orEmpty()
                        .filter { it.name == name }.forEach { client.playlistClient.deletePlaylist(it.id).execute() }
                }
            }
            stationId?.let { runCatching { admin.internetRadioClient.deleteInternetRadioStation(it).execute() } }
            if (stationId == null) {
                runCatching {
                    admin.internetRadioClient.getInternetRadioStations().execute().body()?.subsonicResponse?.internetRadioStations?.internetRadioStations.orEmpty()
                        .filter { it.name == name }.forEach { s -> s.id?.let { admin.internetRadioClient.deleteInternetRadioStation(it).execute() } }
                }
            }
        }
    }

    // ==== Formats ==========================================================================================

    /**
     * `stream` knows two transcoding formats, `mp3` and `opus` (the profile suffixes). On a FLAC file of 97 kbps:
     * `format=mp3` and `format=opus` are produced whatever `maxBitRate` is (0 or 64); any other name (`aac`, `flac`,
     * `ogg`) is ignored, so with `maxBitRate=0` the original comes back and with `maxBitRate=64` Opus in Ogg
     * (`audio/ogg`) comes back whatever was asked; `format=raw` is the original at any bit rate.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-001")
    fun streamProducesOnlyMp3AndOpus() {
        gonicOnly()
        expectations.let { assertTrue("the matrix lists the transcoding extension for Gonic", it.declaresExtension("transcoding")) }
        val client = live.client(AccountRole.USER)
        val song = songTitled(client, FORMAT_ALBUM, FORMAT_SONG)
        assertEquals("the dataset file is FLAC", "flac", song.suffix)
        val limit = 64

        class Got(val format: String, val bitRate: Int, val answer: LiveRoute.RawAnswer) {
            val kind get() = kindOf(answer.bytes)
            val type get() = answer.contentType.orEmpty().substringBefore(';').trim().lowercase()
        }

        fun stream(format: String, bitRate: Int): Got {
            scenario("stream", "format-$format-$bitRate", "stream of a FLAC file with format=$format and maxBitRate=$bitRate")
            val got = Got(format, bitRate, raw(client, "stream", true, "id" to song.id, "format" to format, "maxBitRate" to bitRate.toString()))
            measure("stream format=$format maxBitRate=$bitRate: HTTP ${got.answer.status}, ${got.type}, ${got.kind}, ${got.answer.bytes.size} bytes")
            assertEquals("stream $format $bitRate: HTTP status", 200, got.answer.status)
            return got
        }

        for (bitRate in listOf(0, limit)) {
            val mp3 = stream("mp3", bitRate)
            assertEquals("mp3 at $bitRate: kind", "mp3", mp3.kind)
            assertEquals("mp3 at $bitRate: content type", "audio/mpeg", mp3.type)
            val opus = stream("opus", bitRate)
            assertEquals("opus at $bitRate: kind", "ogg-opus", opus.kind)
            assertEquals("opus at $bitRate: content type", "audio/ogg", opus.type)
        }
        for (format in listOf("aac", "flac", "ogg")) {
            val unlimited = stream(format, 0)
            assertEquals("$format is ignored with no limit: the original comes back", "flac", unlimited.kind)
            assertEquals("$format is ignored with no limit: content type", "audio/flac", unlimited.type)
            val limited = stream(format, limit)
            assertEquals("$format is ignored with a limit: Opus comes back whatever was asked", "ogg-opus", limited.kind)
            assertEquals("$format is ignored with a limit: content type", "audio/ogg", limited.type)
        }
        for (bitRate in listOf(0, limit)) {
            val rawAnswer = stream("raw", bitRate)
            assertEquals("raw at $bitRate: the original", "flac", rawAnswer.kind)
        }
    }

    // ==== Missing art and media errors (F-03) ==============================================================

    /**
     * F-03: an album without art has no `coverArt` in its listing, and `getCoverArt` of its id is not an HTTP error
     * and not a placeholder image: it is HTTP 200 with a failed envelope, error 70 "no cover found", JSON with `f`
     * and XML without. The production check of media answers refuses both.
     */
    @Test
    @SpecRequirement("SUB-ERR-002", "SUB-MEDIA-003")
    fun missingArtIsAnErrorBodyWithHttp200() {
        gonicOnly()
        val client = live.client(AccountRole.USER)
        val album = albumNamed(client, NO_ART_ALBUM)
        measure("album without art: coverArt ${album.coverArtId ?: "absent"}")
        assertNull("the album without art lists a coverArt id", album.coverArtId)

        scenario("getCoverArt", "missing-art-json", "an album without art: HTTP 200 with a failed envelope, error 70 no cover found")
        val json = raw(client, "getCoverArt", true, "id" to album.id!!, "size" to "160")
        scenario("getCoverArt", "missing-art-xml", "the same answer as XML, as Gonic sends it without f")
        val xml = raw(client, "getCoverArt", false, "id" to album.id!!, "size" to "160")

        for ((label, answer) in listOf("JSON" to json, "XML" to xml)) {
            val reading = read(answer)
            measure("getCoverArt of an album without art ($label): HTTP ${answer.status}, ${answer.contentType}, ${reading.status}, error ${reading.code} '${reading.message}', ${answer.bytes.size} bytes")
            assertEquals("$label: HTTP status", 200, answer.status)
            assertFalse("$label: an image came back", kindOf(answer.bytes) == "jpeg" || answer.contentType.orEmpty().startsWith("image/"))
            assertEquals("$label: status", "failed", reading.status)
            assertEquals("$label: error code", 70, reading.code)
            assertTrue("$label: error message: ${reading.message}", reading.message.orEmpty().contains("no cover found"))
            assertGuardRefuses("getCoverArt ($label)", answer, 70)
        }
        assertTrue("content type (JSON): ${json.contentType}", json.contentType.orEmpty().contains("json"))
        assertTrue("content type (XML): ${xml.contentType}", xml.contentType.orEmpty().contains("xml"))
    }

    /**
     * F-03: an id that no item has gets the same HTTP 200 error from `getCoverArt` (error 70, "record not found")
     * and from `stream` (error 0, "record not found", the code Gonic gives most media errors), and the production
     * check refuses both.
     */
    @Test
    @SpecRequirement("SUB-ERR-002", "SUB-ERR-004")
    fun anUnknownMediaIdIsAnErrorBodyWithHttp200() {
        gonicOnly()
        val client = live.client(AccountRole.USER)
        scenario("getCoverArt", "unknown-cover", "an unknown id: HTTP 200 with a failed envelope, error 70")
        val cover = raw(client, "getCoverArt", true, "id" to MISSING_ALBUM, "size" to "160")
        scenario("stream", "unknown-stream", "an unknown id: HTTP 200 with a failed envelope, error 0")
        val stream = raw(client, "stream", true, "id" to MISSING_TRACK)
        scenario("download", "unknown-download", "an unknown id: HTTP 200 with a failed envelope, error 0")
        val download = raw(client, "download", true, "id" to MISSING_TRACK)

        val expected = listOf(
            Triple("getCoverArt", cover, 70),
            Triple("stream", stream, 0),
            Triple("download", download, 0),
        )
        for ((operation, answer, code) in expected) {
            val reading = read(answer)
            measure("$operation of an unknown id: HTTP ${answer.status}, ${answer.contentType}, ${reading.status}, error ${reading.code} '${reading.message}'")
            assertEquals("$operation: HTTP status", 200, answer.status)
            assertEquals("$operation: status", "failed", reading.status)
            assertEquals("$operation: error code", code, reading.code)
            assertTrue("$operation: error message: ${reading.message}", reading.message.orEmpty().contains("record not found"))
            assertGuardRefuses(operation, answer, code)
        }
    }

    /** The production check of a media answer (the guard of the player, the cache and the downloads) refuses it with the server's code. */
    private fun assertGuardRefuses(label: String, answer: LiveRoute.RawAnswer, code: Int) {
        val refusal = MediaAnswerCheck.refusalOf(answer.contentType, answer.bytes.copyOf(minOf(answer.bytes.size, MediaAnswerCheck.HEAD_SIZE)))
        assertNotNull("$label: the production check takes the error document for media", refusal)
        assertEquals("$label: the code the check reads", code, refusal!!.subsonicCode)
    }
}
