@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 (RecordedRequest) is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.common

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servers.TokenSignIn
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.OpenFinding
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.servertest.support.SkipCategory
import com.gesaracino.cithara.servertest.support.SkipLedger
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.media.MediaAnswerCheck
import com.gesaracino.cithara.subsonic.media.MediaUrlFactory
import com.gesaracino.cithara.subsonic.media.TranscodeFormats
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.subsonic.profile.ServerPolicies
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import mockwebserver3.RecordedRequest
import okhttp3.ConnectionPool
import okhttp3.ExperimentalOkHttpApi
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * INTEG-023: the real API client against each live server for media delivery (inventory areas PLAY, MEDIA, DL, ART):
 * `stream` in each mode, byte ranges, `timeOffset`, `download`, `getCoverArt`, the answers to ids that do not exist,
 * and a password with reserved characters. Every request goes through [LiveRoute], so a `-PserverRecord=true` run
 * records it (a binary answer as its first bytes, its SHA-256 and its length); without the switch it only forwards.
 *
 * **How a media request is made.** The URL text is the production one: `MediaUrlFactory(client.url, client.params)`,
 * which is what `MusicUtil.getStreamUri`, `getDownloadUri`, `getTranscodedDownloadUri` and
 * `CustomGlideRequest.createUrl` build from the active server. (Those read the active server from the preferences and
 * so do not see the route; the client of the route has the same address and parameters.) The request is then sent by
 * a plain OkHttp client to the route, because the player, the downloader and the image loader are not on the JVM, and
 * the answer is judged with the production guard `MediaAnswerCheck`, which `MediaResponseGuard` (playback, streaming
 * cache, in-app downloads), the cover fetcher and the folder download all use. The bytes stay in memory.
 *
 * What is run, by group:
 * - **Songs in each mode** (TC-PLAY-01/02/03, TC-MEDIA-01/02/03/04/16/17, SUB-MEDIA-001): every format of the dataset
 *   as the original file; `raw` with no limit; the formats and bitrates Cithara offers (`arrays.xml`) answered with
 *   audio or a refusal, never an error taken for audio; a bitrate limit that makes a server transcode; an album as a
 *   queue; the sign-in method carried by the media request.
 * - **F-12** (the formats offered are not what each server produces): the measure is printed for every server and
 *   format (`INTEG-023 measure:`), and [everyFormatTheAppOffersIsDeliveredAsAsked] checks that every format the app
 *   offers for this server (MEDIA-006: `TranscodeFormats`) arrives as that container.
 * - **Seeking** (TC-PLAY-04/05, TC-MEDIA-06/15, SUB-MEDIA-004, OS-MEDIA-001, F-13): byte ranges on a direct stream
 *   (206, `Content-Range`, the right bytes, 416 past the end); a range on a transcoded stream (honoured, ignored or
 *   refused: all three are valid, the answer must be consistent); `timeOffset` on a transcode where the server declares
 *   `transcodeOffset`, and ignored on a direct stream and where it is not declared; a podcast episode.
 * - **Downloads** (TC-DL-01/02/03/04/06/07/09/11): the original file, ranges (resume), a transcoded download, every
 *   song of two albums (one with reserved characters in its name and paths).
 * - **Covers** (TC-ART-01/02/06, SUB-MEDIA-003, F-16): an image with the size asked, the original without `size`, the
 *   artist image, an item without art, and a name or a folder where a cover id is due.
 * - **Errors** (TC-PLAY-31, F-03, SUB-ERR-002, SUB-ERR-004): an unknown or malformed id on `stream`, `download` and
 *   `getCoverArt`, a wrong password and a token refusal on a media request. Servers send these as HTTP 200 with an XML
 *   error, with an empty body or with a real 4xx; the guard must refuse every one of them.
 * - **Reserved characters** (F-02, SUB-AUTH-005, C-04): a stream, a download and a cover with the fixed password of the
 *   `SPECIAL` account (`a&b#c+d%41 ...`), in Legacy and in token mode, and ids with reserved characters.
 * - **Replay gain** (TC-MEDIA-12): the values the server reports for a song of the dataset.
 *
 * What a server is expected to do comes from `ServerExpectations` (the extensions it declares, its sign-in, its
 * accounts) and from the dataset (`tools/api-compat/dataset/spec.yaml`: titles, formats, durations, cover sizes). What
 * the expectations do not say is read from the answers: a server that sends the original where a transcode was asked
 * has no transcoder in this install, and the case is skipped as `needs configuration`; a server that ignores `size`
 * (Ampache without `resize_images`) likewise. The only name written in the code is the song the Nextcloud Music scan
 * leaves out (`expected.yaml`, `nc-formats`).
 *
 * Every case is run, or skipped with a ledger reason. Open findings: F-12 (the Ampache-with-a-transcoder twins), F-13
 * (the ledger row of Nextcloud with `ffmpeg`).
 * F-02 and F-03 are fixed (MEDIA-001, MEDIA-003, MEDIA-004), so their cases carry no annotation: a failure there is a
 * regression. F-13 and F-16 are decisions of the app (what it sends for a saved position, which cover ids it asks for,
 * which size by default); the cases here establish what each server answers, which is what those decisions rest on,
 * and print it. The default image size is MEDIA-008's and is not tested here.
 *
 * **Variants of the environment** (read from the environment of the Gradle command, as INTEG-033 and INTEG-034 do):
 * `AMPACHE_TRANSCODE=1` (Ampache with a transcoder) and `NEXTCLOUD_VARIANT=ffmpeg` (Nextcloud Music with `ffmpeg`).
 * Unset, both are the shared default install, and nothing in a case changes there except that the twin cases below are
 * skipped as not applicable.
 * - Ampache with a transcoder transcodes what nobody asked it to (FLAC, Ogg, M4A and WAV become MP3 at 128 kbps, MP3,
 *   Opus and WMA stay), does not pass `format=raw` on, applies the stream rules to `download` (transcode, no range
 *   answered) and starts any stream at `timeOffset`. Cases that state a need of Cithara's (the original file for a raw
 *   stream and for a download, byte ranges on a download) keep their assertions: the plain case is skipped there as an
 *   open finding and an `@OpenFinding("F-12")` twin (`...OnAmpacheWithATranscoder`) runs the same assertions, expected
 *   to fail. Cases that describe the server (the formats a plain stream delivers, the queue, `timeOffset` on a direct
 *   stream) assert the measured behaviour per variant, with a comment.
 * - Nextcloud Music with `ffmpeg` transcodes (Opus, AAC, MP3, FLAC) with no length and answers 416 to a range, and ignores
 *   `timeOffset`: the transcoding cases that skip for lack of a transcoder in the default install run there, and
 *   [aTranscodedStreamCanBeSoughtByARangeOrByTimeOffset] records F-13 in the ledger for it.
 *
 * Not covered here because no media request is involved (TC-PLAY-17/20/21/22/23/38, TC-MEDIA-07/10, TC-DL-05/08/17/18,
 * TC-ART-08): the saved queue, similar songs and random songs belong to the browsing and queue suites; the streaming
 * cache, the pre-cache, the downloads table and the data-saving mode are client logic. Their media requests are the
 * ones tested here.
 *
 * Failed sign-ins: one request, the wrong-password stream ([aWrongPasswordOnAMediaRequestIsRefusedNotServedAsMedia]);
 * the other error cases use a valid account. No case writes to a server.
 *
 * Nothing prints a credential, a request line or an address; messages name the answer's status, content type and kind.
 */
@RunWith(AndroidJUnit4::class)
class INTEG023Suite {

    private val sut = ServerUnderTest.current()

    @get:Rule
    val live = LiveRoute(sut)

    private val expectations get() = sut.expectations

    // ---- what the dataset holds (tools/api-compat/dataset/spec.yaml) -----------------------------------------

    private class DatasetFormat(val title: String, val suffix: String, val kind: String)

    private val datasetFormats = listOf(
        DatasetFormat("Sine in FLAC", "flac", "flac"),
        DatasetFormat("Sine in MP3", "mp3", "mp3"),
        DatasetFormat("Sine in Ogg Vorbis", "ogg", "ogg-vorbis"),
        DatasetFormat("Sine in Opus", "opus", "ogg-opus"),
        DatasetFormat("Sine in AAC", "m4a", "mp4"),
        DatasetFormat("Sine in WAV", "wav", "wav"),
        DatasetFormat("Sine in WMA", "wma", "wma"),
    )

    /** An album with an image, the size of that image in pixels (`artwork` of spec.yaml) and the kind of file. */
    private class DatasetCover(val album: String, val pixels: Int, val kind: String)

    private val coversWithArt = listOf(
        DatasetCover("Orchard Suite", 500, "jpeg"),
        DatasetCover("Harbour Lights", 600, "jpeg"),
        DatasetCover("Summer Tape", 400, "png"),
    )

    private val albumsWithoutArt = listOf("Тихие Огни", "Format Sampler", "Long Road Home")

    private val reservedAlbum = "Sparks & Embers + Ashes #3 (100% Live)"

    /** `expected.yaml` `nc-formats`: the Nextcloud Music scan does not take the WMA file as audio. */
    private fun scanLeavesOut(title: String): Boolean = expectations.name == "nextcloud" && title == "Sine in WMA"

    // ---- the variants of the test environment -------------------------------------------------------------------------

    /**
     * Ampache with a transcoder (`AMPACHE_TRANSCODE=1` in the environment of the Gradle command, what `init.sh` applied:
     * the variant of MEDIA-005). Unset or `0` is the shared install, with none. The environment variable is the only
     * source: INTEG-033 and INTEG-034 read it the same way.
     */
    private val ampacheTranscodes: Boolean
        get() = expectations.name == "ampache" && System.getenv("AMPACHE_TRANSCODE")?.trim() == "1"

    /** Nextcloud Music with `ffmpeg` (`NEXTCLOUD_VARIANT=ffmpeg`): `stream` transcodes. Unset or empty is the stock image. */
    private val nextcloudFfmpeg: Boolean
        get() = expectations.name == "nextcloud" && System.getenv("NEXTCLOUD_VARIANT")?.trim() == "ffmpeg"

    /**
     * The plain case of a need of Cithara's (the original file for a download, a raw stream, ranges on a download) that
     * Ampache with a transcoder does not meet: skipped there as an open finding, and the `@OpenFinding("F-12")` twin
     * with the same assertions runs instead. Elsewhere nothing happens.
     */
    private fun skipWhereAmpacheTranscodes(twin: String) {
        if (ampacheTranscodes) {
            skip(SkipCategory.OPEN_FINDING, "Ampache with a transcoder transcodes the original that was asked for (F-12: format=raw is not passed on, download follows the stream rules): $twin covers it")
        }
    }

    /** The twin of such a case: it runs only on Ampache with a transcoder, where it is expected to fail (F-12). */
    private fun onlyWhereAmpacheTranscodes() {
        if (!ampacheTranscodes) {
            skip(SkipCategory.NOT_APPLICABLE, "the case runs only on Ampache with a transcoder (AMPACHE_TRANSCODE=1); this run is ${expectations.displayName} in its default configuration for this suite")
        }
    }

    // ---- helpers: the answer --------------------------------------------------------------------------------------

    private class Fetched(val status: Int, val headers: Headers, val bytes: ByteArray) {
        val contentType: String? get() = headers["Content-Type"]
        val kind: String get() = kindOf(bytes)

        /** Ogg is `audio/ogg` on most servers and `application/ogg` on Ampache. */
        val isAudioType: Boolean get() = contentType.orEmpty().lowercase().let { it.startsWith("audio/") || it.startsWith("application/ogg") }
        val refusal: MediaAnswerCheck.Refusal? by lazy {
            if (status in 200..299) MediaAnswerCheck.refusalOf(contentType, bytes.copyOf(minOf(bytes.size, MediaAnswerCheck.HEAD_SIZE))) else null
        }

        /** True when the production guard, or the HTTP status, stops the answer from being taken as media. */
        val refused: Boolean get() = status !in 200..299 || refusal != null

        /** What a message may say about the answer: no URL, no body. */
        fun describe(): String = "HTTP $status, $kind, ${bytes.size} bytes, ${contentType ?: "no content type"}"

        /** The shape of a refusal for the printed measures. */
        fun refusalShape(): String = when {
            status !in 200..299 -> "HTTP $status"
            // The outcome's class only: its text is the server's own message, which can echo what was sent.
            refusal != null -> "HTTP $status with $kind (${refusal!!.outcome.javaClass.simpleName}, code ${refusal!!.subsonicCode})"
            else -> "media ($kind)"
        }

        override fun toString(): String = "Fetched($status, ${bytes.size} bytes)"
    }

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    /** GET [url] (a media URL of the route), with a `Range` header when [range] is given; at most [limit] bytes are kept. */
    private fun fetch(url: String, range: String? = null, limit: Long = Long.MAX_VALUE): Fetched {
        val request = Request.Builder().url(url).apply { range?.let { header("Range", it) } }.build()
        http.newCall(request).execute().use { response ->
            val source = response.body.source()
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            while (total < limit) {
                val read = source.read(buffer, 0, minOf(buffer.size.toLong(), limit - total).toInt())
                if (read < 0) break
                out.write(buffer, 0, read)
                total += read
            }
            return Fetched(response.code, response.headers, out.toByteArray())
        }
    }

    /** [fetch] after naming the fixture the exchange is recorded under. */
    private fun fetchAs(
        operation: String,
        scenario: String,
        expected: String,
        url: String,
        range: String? = null,
        limit: Long = Long.MAX_VALUE,
    ): Fetched {
        live.scenario(operation, scenario, expected = expected, specRef = "Endpoints/$operation.md")
        return fetch(url, range, limit)
    }

    private fun urls(client: Subsonic) = MediaUrlFactory(client.url, client.params)

    private fun transcoding(format: String, bitrate: String) = MediaUrlFactory.Transcoding(bitrate, format)

    private fun envelopeOf(call: Call<ApiResponse>): SubsonicResponse {
        val response = call.execute()
        assertTrue("the server answered HTTP ${response.code()}", response.isSuccessful)
        return response.body()!!.subsonicResponse
    }

    private fun measure(text: String) = println("INTEG-023 measure: ${expectations.name} $text")

    private fun skip(category: SkipCategory, reason: String): Nothing = SkipLedger.skip(category, reason)

    // ---- helpers: what is on the server --------------------------------------------------------------------------

    /** The song of the dataset called [title] (an exact title match of `search3`), or null. */
    private fun findSong(client: Subsonic, title: String): Child? {
        songs[title]?.let { return it }
        live.scenario("search3", "media-song-lookup", expected = "the dataset song by title")
        val result = envelopeOf(client.searchingClient.search3(title, 20, 0, 0, 0, 0, 0))
        return result.searchResult3?.songs.orEmpty().firstOrNull { it.title == title }?.also { songs[title] = it }
    }

    private fun songOrSkip(client: Subsonic, title: String): Child =
        findSong(client, title) ?: skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset song '$title' is not on ${expectations.name}: load the dataset (tools/api-compat)")

    /** The albums of the dataset called [name] (a server may split one in two: Gonic files each disc directory as an album). */
    private fun albumsNamed(client: Subsonic, name: String): List<AlbumID3> {
        live.scenario("getAlbumList2", "media-album-lookup", expected = "the albums by name")
        val list = envelopeOf(client.albumSongListClient.getAlbumList2("alphabeticalByName", 500, 0, null, null)).albumList2?.albums.orEmpty()
        return list.filter { it.name == name }
    }

    private fun albumOrSkip(client: Subsonic, name: String): AlbumID3 =
        albumsNamed(client, name).firstOrNull() ?: skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset album '$name' is not on ${expectations.name}: load the dataset")

    /** The songs of every album called [name], in disc and track order. */
    private fun songsOfAlbum(client: Subsonic, name: String): List<Child> {
        val albums = albumsNamed(client, name)
        if (albums.isEmpty()) skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset album '$name' is not on ${expectations.name}: load the dataset")
        live.scenario("getAlbum", "media-album-songs", expected = "the songs of the album")
        return albums
            .flatMap { envelopeOf(client.browsingClient.getAlbum(it.id!!)).album?.songs.orEmpty() }
            .sortedWith(compareBy({ it.discNumber ?: 1 }, { it.track ?: 0 }))
    }

    private fun user(): ServerUnderTest.Account = sut.assumeAccount(AccountRole.USER)

    // ---- helpers: reading and judging bytes ----------------------------------------------------------------------

    private fun assertAudio(label: String, got: Fetched) {
        assertTrue("$label: not a success answer (${got.describe()})", got.status in 200..299)
        assertFalse("$label: the answer is an error document or empty, not audio (${got.describe()})", got.kind in setOf("xml", "json", "empty", "unknown"))
        assertTrue("$label: the content type is not audio (${got.describe()})", got.isAudioType)
        assertNotRefused(label, got.refusal)
    }

    private fun assertNotRefused(label: String, refusal: MediaAnswerCheck.Refusal?) {
        assertTrue("$label: the production guard refuses a real media answer (${refusal?.outcome?.javaClass?.simpleName})", refusal == null)
    }

    private fun assertImage(label: String, got: Fetched) {
        assertTrue("$label: not a success answer (${got.describe()})", got.status in 200..299)
        assertTrue("$label: the answer is not an image (${got.describe()})", got.kind in IMAGE_KINDS)
        assertTrue("$label: the content type is not an image (${got.describe()})", got.contentType.orEmpty().lowercase().startsWith("image/"))
        assertNotRefused(label, got.refusal)
    }

    /** The answer must not be taken for media: an HTTP error, or an answer the production guard refuses. */
    private fun assertRefused(label: String, got: Fetched) {
        assertTrue("$label: the answer would be taken as media (${got.describe()})", got.refused)
    }

    /** Width and height of a JPEG, PNG or WebP, or null. */
    private fun dimensionsOf(b: ByteArray): Pair<Int, Int>? {
        fun at(i: Int) = if (i in b.indices) b[i].toInt() and 0xff else 0
        fun be16(i: Int) = (at(i) shl 8) or at(i + 1)
        fun be32(i: Int) = (be16(i) shl 16) or be16(i + 2)
        fun le24(i: Int) = at(i) or (at(i + 1) shl 8) or (at(i + 2) shl 16)
        return when (kindOf(b)) {
            "png" -> be32(16) to be32(20)
            "jpeg" -> {
                var i = 2
                var found: Pair<Int, Int>? = null
                while (found == null && i + 9 < b.size) {
                    if (at(i) != 0xff) {
                        i++
                        continue
                    }
                    val marker = at(i + 1)
                    if (marker in 0xc0..0xcf && marker != 0xc4 && marker != 0xc8 && marker != 0xcc) {
                        found = be16(i + 7) to be16(i + 5)
                    } else {
                        i += 2 + be16(i + 2)
                    }
                }
                found
            }
            "webp" -> when (String(b, 12, 4, Charsets.ISO_8859_1)) {
                "VP8X" -> (le24(24) + 1) to (le24(27) + 1)
                "VP8 " -> ((at(26) or (at(27) shl 8)) and 0x3fff) to ((at(28) or (at(29) shl 8)) and 0x3fff)
                "VP8L" -> {
                    val v = at(21) or (at(22) shl 8) or (at(23) shl 16) or (at(24) shl 24)
                    ((v and 0x3fff) + 1) to (((v shr 14) and 0x3fff) + 1)
                }
                else -> null
            }
            else -> null
        }
    }

    private fun longestEdge(got: Fetched): Int =
        dimensionsOf(got.bytes)?.let { maxOf(it.first, it.second) } ?: throw AssertionError("the image's size cannot be read (${got.describe()})")

    /** An id that has the shape of [real] and is not on the server (the kind prefix is kept: `tr-`, `al-`, `art-`). */
    private fun unknownLike(real: String): String {
        val cut = real.lastIndexOf('-')
        val head = if (cut >= 0) real.substring(0, cut + 1) else ""
        val tail = real.substring(cut + 1)
        val changed = tail.map { if (it.isDigit()) '9' else if (it.isLetter()) 'z' else it }.joinToString("")
        return head + (if (tail.all { it.isDigit() }) changed + "999999" else changed)
    }

    private fun malformedId(): String = "it-i023-" + UUID.randomUUID().toString().take(8)

    private fun assertEncodedPassword(request: RecordedRequest, secret: String) {
        val p = request.requestUrl!!.queryParameter("p")
        assertNotNull("p is not sent", p)
        val expected = "enc:" + secret.toByteArray().joinToString("") { "%02x".format(it) }
        assertTrue("p does not decode to enc: and the lower-case hex of the password", p == expected)
    }

    private fun operationOf(request: RecordedRequest): String = request.requestUrl!!.pathSegments.last()

    // ---- songs in each mode -----------------------------------------------------------------------------------------

    /**
     * TC-PLAY-01-I, TC-MEDIA-04-I, TC-MEDIA-16-I, TC-MEDIA-17-I: with no format and no bitrate (the server decides, the
     * setting "Let the server decide") every format of the dataset arrives as the original file: the bytes of the
     * container the song has, the size the server lists, an audio content type, and the credentials in the form of the
     * account's sign-in method.
     *
     * Variant (this case describes the server, it does not state a need of Cithara's): Ampache with transcoding on
     * (`AMPACHE_TRANSCODE=1`) decides to transcode FLAC, Ogg Vorbis, M4A and WAV to MP3 at the user's 128 kbps whenever
     * nothing is asked (measured: 160 kB for a 10-second file), and sends MP3, Opus and WMA as they are. There the
     * four formats are expected as MP3 and their size is not compared with the listed one.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-001", "SUB-MEDIA-002", "SUB-AUTH-005")
    fun everyFormatOfTheDatasetIsStreamedAsTheOriginalFile() {
        val account = user()
        val client = live.client(account)
        val factory = urls(client)
        val problems = mutableListOf<String>()
        var checked = 0
        for (format in datasetFormats) {
            val song = findSong(client, format.title)
            if (song == null) {
                if (scanLeavesOut(format.title)) {
                    measure("'${format.title}' is not indexed by the server")
                    continue
                }
                skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset song '${format.title}' is not on ${expectations.name}: load the dataset")
            }
            val got = fetchAs("stream", "direct-${format.suffix}", "the original file, an audio content type", factory.stream(song.id, 0, null))
            checked++
            measure("stream with no parameter of ${format.suffix}: ${got.describe()}, listed ${song.size} bytes")
            val label = "${format.suffix}"
            // Ampache with a transcoder converts these four formats to MP3 even when nothing is asked (variant below).
            val transcoded = ampacheTranscodes && format.suffix in AMPACHE_TRANSCODED_SUFFIXES
            val wantedKind = if (transcoded) "mp3" else format.kind
            if (got.status != 200) problems += "$label: ${got.describe()}"
            else if (got.kind != wantedKind) problems += "$label: delivered ${got.kind}, expected $wantedKind (the song is ${format.kind})"
            else if (!got.isAudioType) problems += "$label: content type ${got.contentType}"
            else if (!transcoded && song.size != null && got.bytes.size.toLong() != song.size) problems += "$label: ${got.bytes.size} bytes, the server lists ${song.size}"
            else if (song.suffix != null && !song.suffix.equals(format.suffix, ignoreCase = true)) problems += "$label: the server lists the suffix ${song.suffix}"
        }
        assertTrue("no format was checked", checked > 0)
        assertTrue("songs not delivered as the original file: $problems", problems.isEmpty())

        val request = live.takeRequests().first { operationOf(it) == "stream" }
        val assertions = RequestAssertions.of(request).method("GET").operation("stream").hasParameters("v", "c", "id")
        if (account.legacy) {
            assertions.passwordCredentials(account.user)
            assertEncodedPassword(request, account.secret)
        } else {
            assertions.tokenCredentials(account.user, account.secret)
        }
        assertions.lacksParameters("maxBitRate", "format", "timeOffset")
    }

    /**
     * TC-MEDIA-01-I (direct play), SUB-MEDIA-001: `format=raw` with `maxBitRate=0` (the setting "Direct play" and
     * "Original") gives the original file, whatever the source format: the container and the size the server lists, and
     * the same bytes as a request with no parameter on a server that sends the original for that too.
     *
     * Ampache with a transcoder does not meet it (F-12: `raw` is not passed on, so the request is transcoded like one
     * without a format): there this case is skipped as an open finding and [rawWithNoLimitIsTheOriginalFileOnAmpacheWithATranscoder]
     * runs the same assertions.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-001")
    fun rawWithNoLimitIsTheOriginalFile() {
        skipWhereAmpacheTranscodes("rawWithNoLimitIsTheOriginalFileOnAmpacheWithATranscoder")
        assertRawIsTheOriginalFile()
    }

    /** F-12, the twin of [rawWithNoLimitIsTheOriginalFile]: Ampache with a transcoder (`AMPACHE_TRANSCODE=1`), expected to fail there. */
    @OpenFinding("F-12")
    @Test
    @SpecRequirement("SUB-MEDIA-001")
    fun rawWithNoLimitIsTheOriginalFileOnAmpacheWithATranscoder() {
        onlyWhereAmpacheTranscodes()
        assertRawIsTheOriginalFile()
    }

    private fun assertRawIsTheOriginalFile() {
        val client = live.client(AccountRole.USER)
        val factory = urls(client)
        for (title in listOf("Sine in FLAC", "Sine in MP3", "Sine in AAC")) {
            val song = songOrSkip(client, title)
            val dataset = datasetFormats.first { it.title == title }
            val plain = fetchAs("stream", "direct-$title".lowercase().replace(' ', '-'), "the original file", factory.stream(song.id, 0, null))
            val raw = fetchAs("stream", "raw-0-$title".lowercase().replace(' ', '-'), "format=raw and maxBitRate=0 give the original file", factory.stream(song.id, 0, transcoding("raw", "0")))
            assertAudio("$title with no parameter", plain)
            assertAudio("$title raw", raw)
            assertEquals("$title: raw is not the original container (${raw.describe()})", dataset.kind, raw.kind)
            assertEquals("$title: raw has not the size the server lists", song.size, raw.bytes.size.toLong())
            assertTrue("$title: raw is not the original file (${raw.describe()} against ${plain.describe()})", raw.bytes.contentEquals(plain.bytes))
        }
    }

    /**
     * TC-MEDIA-02-I, TC-MEDIA-03-I, SUB-MEDIA-001, SUB-ERR-002 (F-12, F-03): each format and bitrate the app offers
     * (`audio_transcode_format_*_list_values`, `max_bitrate_*_list_values`), asked of an MP3 and of a FLAC, is answered
     * with audio or with a refusal the guard recognises (a 4xx, or an error document with HTTP 200): never with
     * something the player would take for audio. What each server delivered is printed. LMS answers HTTP 400 to `flac`
     * with a bitrate limit on a lossy file, and Nextcloud Music answers an error document to `flac` with a limit.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-001", "SUB-ERR-002")
    fun everyFormatAndBitrateTheAppOffersIsAnsweredWithAudioOrARefusal() {
        val client = live.client(AccountRole.USER)
        val factory = urls(client)
        val problems = mutableListOf<String>()
        for (title in listOf("Sine in MP3", "Sine in FLAC")) {
            val song = songOrSkip(client, title)
            for (format in offeredFormats()) {
                for (bitrate in OFFERED_BITRATES) {
                    val got = fetchAs("stream", "offered-$format-$bitrate", "audio, or a refusal the guard recognises", factory.stream(song.id, 0, transcoding(format, bitrate)))
                    measure("$title format=$format maxBitRate=$bitrate: ${if (got.refused) got.refusalShape() else "${got.kind}, ${got.contentType}"}")
                    if (!got.refused && (got.kind in setOf("xml", "json", "empty", "unknown") || !got.isAudioType)) {
                        problems += "$title $format/$bitrate: ${got.describe()}"
                    }
                }
            }
        }
        assertTrue("answers that are neither audio nor a refusal: $problems", problems.isEmpty())
    }

    /**
     * F-12, MEDIA-006 (SUB-MEDIA-001: "requested formats are ones the server produces"): every format the settings
     * offer for this server (`TranscodeFormats.offered`, from the active rule of the server's `type` as `ping` gives it:
     * the production path) arrives as that container, from a FLAC and from an MP3 file of the dataset, with no limit and
     * with 64 kbps. `raw` arrives as the original file. A format the server does not produce is not asked here: that it
     * is not offered is `TranscodeFormatsTest`'s, and what each server does with it is MEDIA-005's measurement.
     *
     * The bytes come from the live server directly (`toLiveServer`: a plain OkHttp client, nothing recorded), the same
     * request the route would carry. Only the first 64 KB of an answer are read.
     *
     * On the stock Ampache (no transcoder) and the stock Nextcloud Music (no ffmpeg) the original file arrives for every
     * format: that is the documented fallback, which plays. It is recorded in the ledger as needs configuration, but only
     * when every answer that is not the format asked for is the original file; any other answer fails the case. With a
     * transcoder (`AMPACHE_TRANSCODE=1`, `NEXTCLOUD_VARIANT=ffmpeg`) the original file is a failure too. Ampache with a
     * transcoder transcodes `raw` as well (it does not pass the format on, F-12): `raw` is left to
     * [rawWithNoLimitIsTheOriginalFileOnAmpacheWithATranscoder] there.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-001")
    fun everyFormatTheAppOffersIsDeliveredAsAsked() {
        val client = live.client(AccountRole.USER)
        val factory = urls(client)
        live.scenario("ping", "media-profile-type", expected = "ok, with the server's type")
        val profile = ServerProfile(type = envelopeOf(client.systemClient.ping()).type)
        val formatRules = ServerPolicies.activeRules(profile).filter { it.id in TranscodeFormats.ruleIds() }
        assertEquals("the server type is not one a format rule covers, so every format would be offered", 1, formatRules.size)
        val offered = TranscodeFormats.offered(profile).toList()
        measure("offered formats: $offered")

        val sources = listOf(
            Triple("flac", listOf("Foghorn Overture", "Sine in FLAC"), "flac"),
            Triple("mp3", listOf("Short Way Home", "Sine in MP3"), "mp3"),
        )
        val problems = mutableListOf<String>()
        val originals = mutableListOf<String>()
        for ((label, titles, original) in sources) {
            val song = titles.firstNotNullOfOrNull { findSong(client, it) }
                ?: skip(SkipCategory.NEEDS_CONFIGURATION, "no $label song of the dataset (${titles.joinToString()}) is on ${expectations.name}: load the dataset (tools/api-compat)")
            for (format in offered) {
                if (format == "raw" && ampacheTranscodes) continue
                for (bitrate in listOf("0", "64")) {
                    val got = fetch(toLiveServer(factory.stream(song.id, 0, transcoding(format, bitrate))), limit = 64 * 1024L)
                    val wanted = when (format) {
                        "raw" -> setOf(original)
                        "opus" -> setOf("ogg-opus")
                        "aac" -> setOf("aac-adts", "mp4")
                        "mp3" -> setOf("mp3")
                        "flac" -> setOf("flac")
                        else -> setOf(format)
                    }
                    val shape = if (got.refused) got.refusalShape() else got.kind
                    measure("$label format=$format maxBitRate=$bitrate: $shape, ${got.contentType}")
                    if (!got.refused && got.kind in wanted) continue
                    // Gonic transcodes only when the limit is 0 or below the source's bitrate: with a limit that is not
                    // below it the original file is the server's answer, not a missing format (a server choice, MEDIA-005).
                    if (expectations.name == "gonic" && bitrate != "0" && !got.refused && got.kind == original && (song.bitrate ?: 0) in 1..bitrate.toInt()) {
                        measure("$label format=$format maxBitRate=$bitrate: the limit is not below the source's bitrate (${song.bitrate} kbps): the original file, as Gonic does")
                        continue
                    }
                    val line = "$label $format/$bitrate: $shape"
                    // The original file where a transcode was asked: no transcoder in this install, on the two servers that need one.
                    val stockWithoutTranscoder = (expectations.name == "ampache" && !ampacheTranscodes) || (expectations.name == "nextcloud" && !nextcloudFfmpeg)
                    if (stockWithoutTranscoder && !got.refused && got.kind == original) originals += line else problems += line
                }
            }
        }
        assertTrue("formats not delivered as asked: $problems", problems.isEmpty())
        if (originals.isNotEmpty()) {
            skip(SkipCategory.NEEDS_CONFIGURATION, "no transcoder on the test server: the original file arrived for ${originals.size} of the offered formats (the documented fallback)")
        }
    }

    /** [url] (an address of the route) pointed at the live server itself; credentials and query are kept. */
    private fun toLiveServer(url: String): String {
        val live = sut.baseUrl.toHttpUrl()
        return url.toHttpUrl().newBuilder().scheme(live.scheme).host(live.host).port(live.port).build().toString()
    }

    /**
     * TC-MEDIA-02-I, TC-MEDIA-03-I: a bitrate limit makes a server that has a transcoder send a smaller file in the
     * format asked (Opus at 64 kbps for a FLAC). A server that sends the original has no transcoder in this install
     * (Ampache: none configured; Nextcloud Music: no `ffmpeg`): the case is skipped for it.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-001")
    fun aBitrateLimitMakesAServerWithATranscoderSendASmallerFileInTheFormatAsked() {
        val client = live.client(AccountRole.USER)
        val song = songOrSkip(client, "Foghorn Overture")
        val got = fetchAs("stream", "transcode-opus-64", "an Ogg Opus stream smaller than the original", urls(client).stream(song.id, 0, transcoding("opus", "64")))
        if (!got.refused && got.kind == "flac") {
            skip(SkipCategory.NEEDS_CONFIGURATION, "${expectations.name} sent the original file where Opus at 64 kbps was asked: no transcoder is configured in this install")
        }
        assertAudio("opus at 64 kbps", got)
        assertEquals("the delivered format", "ogg-opus", got.kind)
        assertTrue("the transcode (${got.bytes.size} bytes) is not smaller than the original (${song.size} bytes)", got.bytes.size < song.size!!)
    }

    /**
     * TC-PLAY-02-I, TC-PLAY-03-I, TC-MEDIA-10-I: a queue started from an album streams every song in order, and Next and
     * Previous ask again for a neighbour: each song answers audio of its own container (the first bytes are enough: the
     * player reads ahead and stops). Variant: Ampache with a transcoder converts the Ogg Vorbis files to MP3 when nothing
     * is asked, so there the container expected is MP3.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-001")
    fun anAlbumQueueStreamsEverySongInOrderAndAgain() {
        val client = live.client(AccountRole.USER)
        val factory = urls(client)
        val queue = songsOfAlbum(client, "Orchard Suite")
        assertTrue("the album has ${queue.size} songs, the dataset has 6", queue.size >= 6)
        val order = queue + queue[1] + queue[0] // Next, Next ..., then Previous twice
        for ((position, song) in order.withIndex()) {
            val got = fetchAs("stream", "queue-album", "audio, the first bytes of each song of the album", factory.stream(song.id, 0, null), limit = 8192)
            assertAudio("queue position $position", got)
            assertEquals("queue position $position: the container", if (ampacheTranscodes) "mp3" else "ogg-vorbis", got.kind)
        }
    }

    /** MEDIA-12 (TC-MEDIA-12-I): the replay gain the server reports for a song of the dataset with gain tags. */
    @Test
    @SpecRequirement("SUB-MEDIA-001")
    fun theServerReportsTheReplayGainOfASong() {
        val client = live.client(AccountRole.USER)
        val song = songOrSkip(client, "Foghorn Overture")
        live.scenario("getSong", "replay-gain", expected = "replayGain with the gains and peaks of the file")
        val reported = envelopeOf(client.browsingClient.getSong(song.id)).song?.replayGain
        assertNotNull("no replayGain in the answer", reported)
        // spec.yaml: t-harbour-1-01 track_gain_db -7.4, track_peak 0.95, album_gain_db -8.1, album_peak 0.99.
        assertEquals("track gain", -7.4f, reported!!.trackGain ?: Float.NaN, 0.05f)
        assertEquals("album gain", -8.1f, reported.albumGain ?: Float.NaN, 0.05f)
        // LMS sends the gains only (expected.yaml, lms-replay-gain).
        reported.trackPeak?.let { assertEquals("track peak", 0.95f, it, 0.01f) }
        reported.albumPeak?.let { assertEquals("album peak", 0.99f, it, 0.01f) }
        measure("replay gain peaks sent: ${reported.trackPeak != null}")
    }

    // ---- seeking ------------------------------------------------------------------------------------------------------

    /**
     * TC-PLAY-04-I, TC-PLAY-05-I, TC-MEDIA-15-I, SUB-MEDIA-004: a direct stream answers byte ranges as a seek and a
     * reconnect need them: 206 with the matching `Content-Range`, exactly the bytes asked for, an open-ended range from
     * the middle of the file, and 416 for a start past the end.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-004")
    fun aDirectStreamAnswersByteRanges() {
        val client = live.client(AccountRole.USER)
        val factory = urls(client)
        val song = songOrSkip(client, "Sine in MP3")
        val url = factory.stream(song.id, 0, null)
        val whole = fetchAs("stream", "direct-mp3", "the original file", url)
        assertAudio("the whole file", whole)
        val total = whole.bytes.size

        for ((range, from, to) in listOf(Triple("bytes=0-99", 0, 99), Triple("bytes=100-199", 100, 199), Triple("bytes=${total - 50}-", total - 50, total - 1), Triple("bytes=0-", 0, total - 1))) {
            val got = fetchAs("stream", "direct-range", "206 with Content-Range and the bytes asked for", url, range = range)
            assertEquals("$range: HTTP status", 206, got.status)
            assertEquals("$range: Content-Range", "bytes $from-$to/$total", got.headers["Content-Range"])
            assertTrue("$range: the bytes are not those of the file", got.bytes.contentEquals(whole.bytes.copyOfRange(from, to + 1)))
        }
        val past = fetchAs("stream", "direct-range-past-end", "416 for a range that starts after the end", url, range = "bytes=${total + 1000}-")
        assertEquals("a range past the end: HTTP status", 416, past.status)

        // A seek to the middle of a 12-minute song (the dataset's longest) does not read from the start.
        val long = songOrSkip(client, "Long Road Home")
        val middle = fetchAs("stream", "direct-range-long", "206, 100 bytes from the middle of the song", factory.stream(long.id, 0, null), range = "bytes=2000000-2000099")
        assertEquals("the middle of the long song: HTTP status", 206, middle.status)
        assertEquals(100, middle.bytes.size)
        assertTrue("the answer has no Content-Range", middle.headers["Content-Range"].orEmpty().startsWith("bytes 2000000-2000099/"))
    }

    /**
     * TC-PLAY-05-I: fast-forward and rewind on a podcast episode are ranges on the server's copy of the episode, asked
     * with its `streamId`. The channel and the downloaded episode are INTEG-026's (the local feed): a server that has
     * none is skipped, and Navidrome has no podcasts.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-004")
    fun aPodcastEpisodeAnswersByteRanges() {
        sut.assumeOperationSupported("getPodcasts")
        val client = live.client(AccountRole.USER)
        live.scenario("getPodcasts", "media-episodes", expected = "the channels with their episodes")
        val channels = envelopeOf(client.podcastClient.getPodcasts(true, null)).podcasts?.channels.orEmpty()
        val episode = channels.flatMap { it.episodes.orEmpty() }.firstOrNull { it.status == "completed" && it.streamId != null }
            ?: skip(SkipCategory.NEEDS_CONFIGURATION, "${expectations.name} holds no downloaded podcast episode: the channel of the local feed is created and downloaded by INTEG-026")
        val url = urls(client).stream(episode.streamId, 0, null)
        val got = fetchAs("stream", "podcast-range", "206 with Content-Range for a range inside the episode", url, range = "bytes=1000-1099")
        assertEquals("HTTP status", 206, got.status)
        assertEquals(100, got.bytes.size)
    }

    /**
     * TC-MEDIA-06-I, SUB-MEDIA-004, F-13: a transcoded stream (Opus at 64 kbps of a FLAC) asked for a byte range answers in
     * one of three consistent ways: 206 with the matching `Content-Range` (a finished copy in the server's cache:
     * Navidrome, Gonic), 200 with the whole stream (the range is ignored: LMS; the player must read and discard), or 416
     * (Nextcloud Music 3.3.1 with `ffmpeg`). Which one is printed. A server that sends the original answers 206.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-004")
    fun aRangeOnATranscodedStreamIsHonouredIgnoredOrRefusedConsistently() {
        val client = live.client(AccountRole.USER)
        val song = songOrSkip(client, "Foghorn Overture")
        val url = urls(client).stream(song.id, 0, transcoding("opus", "64"))
        val whole = fetchAs("stream", "transcode-opus-64", "the transcoded stream from the start", url)
        assertAudio("the transcoded stream", whole)

        val got = fetchAs("stream", "transcode-opus-64-range", "206, 200 or 416, consistent with the whole stream", url, range = "bytes=100-199")
        when (got.status) {
            206 -> {
                assertTrue("206 without Content-Range for bytes 100-199", got.headers["Content-Range"].orEmpty().startsWith("bytes 100-199/"))
                assertTrue("the 100 bytes are not those of the stream", got.bytes.contentEquals(whole.bytes.copyOfRange(100, 200)))
            }
            200 -> assertEquals("a range that is ignored gives the whole stream", whole.bytes.size, got.bytes.size)
            416 -> assertFalse("a refused range carries audio", got.kind in AUDIO_KINDS)
            else -> throw AssertionError("a range on a transcoded stream is answered with HTTP ${got.status}")
        }
        measure("range on a transcoded stream (${whole.kind}): HTTP ${got.status}, Accept-Ranges ${got.headers["Accept-Ranges"]}")
    }

    /**
     * F-13, SUB-MEDIA-004, OS-MEDIA-001: a transcoded stream (Opus at 64 kbps of a FLAC) can be sought by some means the
     * server offers: a byte range answered 206 with the right bytes (a server that sends the original, or a finished
     * copy in a cache), or `timeOffset` where the server declares `transcodeOffset` and starts the stream later. A
     * server with neither (Nextcloud Music 3.3.1 with `ffmpeg`: 416 to any range but `bytes=0-`, `timeOffset` ignored)
     * gives the app nothing to seek with: that is F-13, recorded in the ledger as an open finding for it (the finding
     * is about what the app assumes, which this server shows to be wrong; the case passes elsewhere).
     */
    @Test
    @SpecRequirement("SUB-MEDIA-004", "OS-MEDIA-001")
    fun aTranscodedStreamCanBeSoughtByARangeOrByTimeOffset() {
        val client = live.client(AccountRole.USER)
        val factory = urls(client)
        val song = songOrSkip(client, "Foghorn Overture")
        val url = factory.stream(song.id, 0, transcoding("opus", "64"))
        val whole = fetchAs("stream", "transcode-opus-64", "the transcoded stream from the start", url)
        assertAudio("the transcoded stream", whole)
        val ranged = fetchAs("stream", "transcode-opus-64-range", "206 with the bytes asked for, or a range that is not honoured", url, range = "bytes=100-199")
        val byRange = ranged.status == 206 &&
            ranged.headers["Content-Range"].orEmpty().startsWith("bytes 100-199/") &&
            ranged.bytes.contentEquals(whole.bytes.copyOfRange(100, 200))
        var byOffset = false
        if (!byRange && expectations.declaresExtension("transcodeOffset")) {
            val later = fetchAs("stream", "transcode-opus-64-offset-10", "a stream that starts 10 seconds into the song", factory.stream(song.id, 10, transcoding("opus", "64")))
            val duration = (song.duration ?: 30).toDouble()
            byOffset = later.status == 200 && later.kind == whole.kind && abs(later.bytes.size.toDouble() / whole.bytes.size - (1.0 - 10 / duration)) < 0.12
        }
        measure("seeking a transcoded stream (${whole.kind}): by range $byRange, by timeOffset $byOffset (range answered HTTP ${ranged.status})")
        if (!byRange && !byOffset) {
            skip(SkipCategory.OPEN_FINDING, "F-13: ${expectations.name} cannot seek a transcoded stream: a range is answered HTTP ${ranged.status} and timeOffset ${if (expectations.declaresExtension("transcodeOffset")) "does not start the stream later" else "is not declared"}")
        }
    }

    /**
     * TC-PLAY-04-I (transcodeOffset), TC-MEDIA-06-I (transcodeOffset), OS-MEDIA-001, F-13: where the server declares
     * `transcodeOffset`, a transcoded stream with `timeOffset=N` starts N seconds into the song: its size is the
     * share of the whole stream that is left (10 s into a 30 s song leaves a third less). A server that sends the
     * original where a transcode was asked is skipped (needs configuration).
     */
    @Test
    @SpecRequirement("OS-MEDIA-001", "SUB-MEDIA-004")
    fun timeOffsetStartsATranscodedStreamLaterWhereTheServerDeclaresIt() {
        sut.assumeExtensionDeclared("transcodeOffset")
        val client = live.client(AccountRole.USER)
        val factory = urls(client)
        val song = songOrSkip(client, "Foghorn Overture")
        val duration = (song.duration ?: 30).toDouble()
        val whole = fetchAs("stream", "transcode-opus-64", "the transcoded stream from the start", factory.stream(song.id, 0, transcoding("opus", "64")))
        assertAudio("the transcoded stream", whole)
        if (whole.kind == "flac") {
            skip(SkipCategory.NEEDS_CONFIGURATION, "${expectations.name} declares transcodeOffset but sent the original file where Opus was asked: no transcoder is configured in this install")
        }
        for (offset in listOf(10, 20)) {
            val got = fetchAs("stream", "transcode-opus-64-offset-$offset", "a stream that starts $offset seconds into the song", factory.stream(song.id, offset, transcoding("opus", "64")))
            assertAudio("timeOffset=$offset", got)
            val share = got.bytes.size.toDouble() / whole.bytes.size
            val expected = 1.0 - offset / duration
            assertTrue("timeOffset=$offset: the stream holds $share of the whole one, about $expected is due", abs(share - expected) < 0.12)
        }
        val requests = live.takeRequests().filter { operationOf(it) == "stream" }
        RequestAssertions.of(requests.last()).operation("stream").parameter("timeOffset", "20").parameter("format", "opus").parameter("maxBitRate", "64")
    }

    /**
     * OS-MEDIA-001, F-13: a direct stream ignores `timeOffset` on every server: the whole original file comes back, so
     * a client that seeks with it on a direct stream restarts at 0 (the app sends it for transcodes only).
     *
     * Variant (this case describes the server): Ampache with a transcoder (`AMPACHE_TRANSCODE=1`) has no direct stream
     * here, because it transcodes a request with no format and does not pass `format=raw` on (F-12). The stream it
     * sends is a transcode (MP3), and `timeOffset` starts it later (measured: 10 s into the 30-second FLAC leaves 320 979
     * of the 481 058 bytes of the whole transcode). There the case asserts that: an MP3 that is the share of the transcode
     * without an offset that is left, for the request with no format and for the one with `raw`.
     */
    @Test
    @SpecRequirement("OS-MEDIA-001")
    fun timeOffsetIsIgnoredOnADirectStream() {
        val client = live.client(AccountRole.USER)
        val factory = urls(client)
        val song = songOrSkip(client, "Foghorn Overture")
        for ((name, transcoding) in listOf("none" to null, "raw" to transcoding("raw", "0"))) {
            if (ampacheTranscodes) {
                val whole = fetchAs("stream", "direct-offset-$name-from-start", "the transcode the server makes of an original that was asked for", factory.stream(song.id, 0, transcoding))
                val later = fetchAs("stream", "direct-offset-$name", "the same transcode, started 10 seconds into the song", factory.stream(song.id, 10, transcoding))
                assertAudio("stream with no offset ($name)", whole)
                assertAudio("stream with timeOffset ($name)", later)
                assertEquals("a transcoder was expected: the stream is not the original file ($name)", "mp3", whole.kind)
                assertEquals("the stream with timeOffset ($name)", "mp3", later.kind)
                val share = later.bytes.size.toDouble() / whole.bytes.size
                val expected = 1.0 - 10.0 / (song.duration ?: 30)
                measure("timeOffset=10 on a stream with ${if (transcoding == null) "no format" else "format=raw"}: ${later.bytes.size} of ${whole.bytes.size} bytes")
                assertTrue("timeOffset=10 ($name): the stream holds $share of the whole one, about $expected is due", abs(share - expected) < 0.12)
                continue
            }
            val got = fetchAs("stream", "direct-offset-$name", "the whole original file, timeOffset ignored", factory.stream(song.id, 10, transcoding))
            assertAudio("direct stream with timeOffset ($name)", got)
            assertEquals("a direct stream with timeOffset ($name) is not the whole file", song.size, got.bytes.size.toLong())
            assertEquals("flac", got.kind)
        }
    }

    /**
     * OS-MEDIA-001, F-08: a server that does not declare `transcodeOffset` ignores `timeOffset` even on a stream it
     * transcodes or is asked to: the stream has the size it has without it. The app must not use `timeOffset` there.
     */
    @Test
    @SpecRequirement("OS-MEDIA-001")
    fun aServerWithoutTranscodeOffsetIgnoresTimeOffset() {
        if (expectations.declaresExtension("transcodeOffset")) {
            skip(SkipCategory.NOT_APPLICABLE, "${expectations.name} declares transcodeOffset: see timeOffsetStartsATranscodedStreamLaterWhereTheServerDeclaresIt")
        }
        val client = live.client(AccountRole.USER)
        val factory = urls(client)
        val song = songOrSkip(client, "Foghorn Overture")
        val from = fetchAs("stream", "transcode-opus-64", "the stream from the start", factory.stream(song.id, 0, transcoding("opus", "64")))
        val later = fetchAs("stream", "transcode-opus-64-offset-10", "the same stream: timeOffset is ignored", factory.stream(song.id, 10, transcoding("opus", "64")))
        assertAudio("from the start", from)
        assertAudio("timeOffset=10", later)
        assertEquals("timeOffset changed the stream of a server that does not declare transcodeOffset", from.bytes.size, later.bytes.size)
    }

    // ---- downloads ----------------------------------------------------------------------------------------------------

    /**
     * TC-DL-01-I, TC-DL-11-I, SUB-MEDIA-002: `download` returns the original file of a song, byte for byte what a direct
     * stream returns, with the size the server lists.
     *
     * Ampache with a transcoder does not meet it (F-12: `download` goes through the stream rules there, so a FLAC
     * arrives as MP3): skipped there as an open finding, and [aDownloadIsTheOriginalFileOnAmpacheWithATranscoder] runs it.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-002")
    fun aDownloadIsTheOriginalFile() {
        skipWhereAmpacheTranscodes("aDownloadIsTheOriginalFileOnAmpacheWithATranscoder")
        assertDownloadIsTheOriginalFile()
    }

    /** F-12, the twin of [aDownloadIsTheOriginalFile]: Ampache with a transcoder, expected to fail there. */
    @OpenFinding("F-12")
    @Test
    @SpecRequirement("SUB-MEDIA-002")
    fun aDownloadIsTheOriginalFileOnAmpacheWithATranscoder() {
        onlyWhereAmpacheTranscodes()
        assertDownloadIsTheOriginalFile()
    }

    private fun assertDownloadIsTheOriginalFile() {
        val client = live.client(AccountRole.USER)
        val factory = urls(client)
        for (title in listOf("Sine in FLAC", "Sine in MP3", "Sine in Opus")) {
            val song = songOrSkip(client, title)
            val downloaded = fetchAs("download", "original-file", "the original file", factory.download(song.id))
            val streamed = fetchAs("stream", "direct", "the original file", factory.stream(song.id, 0, null))
            assertAudio("$title downloaded", downloaded)
            assertEquals("$title: HTTP status", 200, downloaded.status)
            assertEquals("$title: the size the server lists", song.size, downloaded.bytes.size.toLong())
            assertTrue("$title: the download is not the file the stream sends", downloaded.bytes.contentEquals(streamed.bytes))
        }
    }

    /**
     * TC-DL-01-I (resume): a download answers byte ranges, so an interrupted one can continue. Ampache with a transcoder
     * answers a range on a download with HTTP 200 and the whole (transcoded) file (F-12): skipped there as an open
     * finding, and [aDownloadAnswersByteRangesOnAmpacheWithATranscoder] runs it.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-002", "SUB-MEDIA-004")
    fun aDownloadAnswersByteRanges() {
        skipWhereAmpacheTranscodes("aDownloadAnswersByteRangesOnAmpacheWithATranscoder")
        assertDownloadAnswersByteRanges()
    }

    /** F-12, the twin of [aDownloadAnswersByteRanges]: Ampache with a transcoder, expected to fail there. */
    @OpenFinding("F-12")
    @Test
    @SpecRequirement("SUB-MEDIA-002", "SUB-MEDIA-004")
    fun aDownloadAnswersByteRangesOnAmpacheWithATranscoder() {
        onlyWhereAmpacheTranscodes()
        assertDownloadAnswersByteRanges()
    }

    private fun assertDownloadAnswersByteRanges() {
        val client = live.client(AccountRole.USER)
        val factory = urls(client)
        val song = songOrSkip(client, "Sine in FLAC")
        val url = factory.download(song.id)
        val whole = fetchAs("download", "original-file", "the original file", url)
        assertAudio("the whole download", whole)
        val half = whole.bytes.size / 2
        val tail = fetchAs("download", "original-file-range", "206 with the second half of the file", url, range = "bytes=$half-")
        assertEquals("HTTP status", 206, tail.status)
        assertEquals("Content-Range", "bytes $half-${whole.bytes.size - 1}/${whole.bytes.size}", tail.headers["Content-Range"])
        assertTrue("the second half is not the end of the file", tail.bytes.contentEquals(whole.bytes.copyOfRange(half, whole.bytes.size)))
    }

    /**
     * TC-DL-09-I: a transcoded download (a `stream` request with the download format and bitrate) is audio: MP3 at
     * 64 kbps of a FLAC (a limit below the file's own bitrate, or Gonic sends the original). Where the server transcodes
     * it is an MP3 of about 64 kbps for the length of the song; a server that sends the original is skipped.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-001", "SUB-MEDIA-002")
    fun aTranscodedDownloadIsAnAudioFileOfTheFormatAskedWhereTheServerTranscodes() {
        val client = live.client(AccountRole.USER)
        val song = songOrSkip(client, "Foghorn Overture")
        val got = fetchAs("stream", "transcoded-download-mp3-64", "an MP3 of about 64 kbps", urls(client).transcodedDownload(song.id, transcoding("mp3", "64")))
        assertAudio("transcoded download", got)
        if (got.kind == "flac") {
            skip(SkipCategory.NEEDS_CONFIGURATION, "${expectations.name} sent the original file where MP3 at 64 kbps was asked: no transcoder is configured in this install")
        }
        assertEquals("the delivered format", "mp3", got.kind)
        // 64 kbps for the length of the song: 64 000 / 8 bytes a second.
        val expected = 64_000.0 / 8 * (song.duration ?: 30)
        assertTrue("the transcoded download has ${got.bytes.size} bytes, about ${expected.toLong()} are due at 64 kbps", abs(got.bytes.size - expected) < expected * 0.25)
    }

    /**
     * TC-DL-02-I, TC-DL-03-I, TC-DL-04-I, TC-DL-06-I, TC-DL-07-I: downloading an album, an artist, a playlist, a folder
     * or the queue is one `download` per song. Every song of two albums arrives with the size the server lists: the
     * album with the multi-disc Ogg files, and the one whose name and paths hold `&`, `+`, `#`, `%` and quotes.
     * Ampache with a transcoder converts the Ogg and FLAC files to MP3 on `download` (F-12): skipped there as an open
     * finding, and [everySongOfAnAlbumIsDownloadedOnAmpacheWithATranscoder] runs it.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-002", "SUB-AUTH-005")
    fun everySongOfAnAlbumIsDownloaded() {
        skipWhereAmpacheTranscodes("everySongOfAnAlbumIsDownloadedOnAmpacheWithATranscoder")
        assertEverySongOfAnAlbumIsDownloaded()
    }

    /** F-12, the twin of [everySongOfAnAlbumIsDownloaded]: Ampache with a transcoder, expected to fail there. */
    @OpenFinding("F-12")
    @Test
    @SpecRequirement("SUB-MEDIA-002", "SUB-AUTH-005")
    fun everySongOfAnAlbumIsDownloadedOnAmpacheWithATranscoder() {
        onlyWhereAmpacheTranscodes()
        assertEverySongOfAnAlbumIsDownloaded()
    }

    private fun assertEverySongOfAnAlbumIsDownloaded() {
        val client = live.client(AccountRole.USER)
        val factory = urls(client)
        for (album in listOf("Orchard Suite", reservedAlbum)) {
            val songs = songsOfAlbum(client, album)
            assertEquals("the dataset has 6 songs in '$album'", 6, songs.size)
            for (song in songs) {
                val got = fetchAs("download", "album-songs", "the original file of each song", factory.download(song.id))
                assertAudio("'${song.title}' of '$album'", got)
                assertEquals("'${song.title}' of '$album': the size the server lists", song.size, got.bytes.size.toLong())
            }
        }
    }

    // ---- covers -----------------------------------------------------------------------------------------------------

    /** The cover id the app asks for: the `coverArt` value of the album, or null when the server gave none. */
    private fun coverOf(client: Subsonic, album: String): String? = albumOrSkip(client, album).coverArtId

    /**
     * TC-ART-01-I, TC-ART-06-I, SUB-MEDIA-003: `getCoverArt` with a `size` (160 for the queue, 300 and 500 for the
     * setting) answers an image no larger than asked, in the format of the source (JPEG, PNG or WebP). A server that
     * sends the original whatever the size (Ampache without `resize_images`) is skipped.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-003")
    fun aCoverIsAnImageNoLargerThanTheSizeAsked() {
        val client = live.client(AccountRole.USER)
        val factory = urls(client)
        var checked = 0
        for (cover in coversWithArt) {
            val id = coverOf(client, cover.album)
            if (id == null) {
                measure("'${cover.album}' has no coverArt")
                continue
            }
            val original = fetchAs("getCoverArt", "no-size", "the image without a size", factory.cover(id, -1))
            assertImage("'${cover.album}' without size", original)
            for (size in listOf(160, 300, 500)) {
                val got = fetchAs("getCoverArt", "size-$size", "an image whose longest edge is at most $size", factory.cover(id, size))
                assertImage("'${cover.album}' size=$size", got)
                if (size == 160 && longestEdge(got) > 160 && longestEdge(got) == longestEdge(original)) {
                    skip(SkipCategory.NEEDS_CONFIGURATION, "${expectations.name} ignores size (the image keeps its ${longestEdge(got)} px): image resizing is not enabled in this install")
                }
                assertTrue("'${cover.album}' size=$size: the image is ${longestEdge(got)} px", longestEdge(got) <= size)
            }
            checked++
        }
        assertTrue("no album of the dataset has a coverArt on ${expectations.name}", checked > 0)
    }

    /**
     * TC-ART-06-I (original size), SUB-MEDIA-003: without `size` the server sends the image as stored, never upscaled: no
     * larger than the dataset's picture (500, 600 and 400 px; Gonic limits it to 600 px, Nextcloud Music to 380) and
     * not smaller than the one a `size` of 160 gives. This is what every list thumbnail costs while the app sends no size.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-003")
    fun aCoverWithoutSizeIsTheStoredImageAndNotLargerThanItsSource() {
        val client = live.client(AccountRole.USER)
        val factory = urls(client)
        var checked = 0
        for (cover in coversWithArt) {
            val id = coverOf(client, cover.album) ?: continue
            val original = fetchAs("getCoverArt", "no-size", "the image without a size", factory.cover(id, -1))
            val small = fetchAs("getCoverArt", "size-160", "an image whose longest edge is at most 160", factory.cover(id, 160))
            assertImage("'${cover.album}' without size", original)
            assertImage("'${cover.album}' size=160", small)
            measure("'${cover.album}' without size: ${longestEdge(original)} px, ${original.bytes.size} bytes; size=160: ${longestEdge(small)} px, ${small.bytes.size} bytes")
            assertTrue("'${cover.album}': ${longestEdge(original)} px is larger than the ${cover.pixels} px picture", longestEdge(original) <= cover.pixels)
            assertTrue("'${cover.album}': the image without size is smaller than the one with size 160", longestEdge(original) >= longestEdge(small))
            assertEquals("'${cover.album}': image kind", cover.kind, original.kind)
            checked++
        }
        assertTrue("no album of the dataset has a coverArt on ${expectations.name}", checked > 0)
    }

    /**
     * TC-ART-02-I: the artist image the artist page asks for: where `getArtists` gives the artist a `coverArt`, it is an
     * image at the size asked. Navidrome and Nextcloud Music give this artist none, and the page then shows its
     * placeholder.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-003")
    fun anArtistImageIsServedWhereTheServerGivesOne() {
        val client = live.client(AccountRole.USER)
        live.scenario("getArtists", "media-artist-cover", expected = "the artists with their coverArt")
        val artists = envelopeOf(client.browsingClient.getArtists()).artists?.indices.orEmpty().flatMap { it.artists.orEmpty() }
        val artist = artists.firstOrNull { it.name == "Lumen Fields" }
            ?: skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset artist 'Lumen Fields' is not on ${expectations.name}: load the dataset")
        val id = artist.coverArtId ?: skip(SkipCategory.NOT_APPLICABLE, "${expectations.name} gives the artist no coverArt: the artist page shows its placeholder")
        val got = fetchAs("getCoverArt", "artist-size-160", "an image of the artist", urls(client).cover(id, 160))
        assertImage("artist image", got)
    }

    /**
     * TC-ART-01-I, F-03, F-16 (matrix row M-08): an item without art. The answer is a placeholder image (Navidrome, Ampache,
     * Nextcloud Music), an error document the guard refuses (Gonic), or an HTTP error (LMS, which also gives the album no
     * `coverArt`): never something that is neither. The shape each server chose is printed.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-003", "SUB-ERR-002")
    fun anItemWithoutArtGetsAPlaceholderImageOrARefusal() {
        val client = live.client(AccountRole.USER)
        val factory = urls(client)
        for (name in albumsWithoutArt) {
            val album = albumOrSkip(client, name)
            val id = album.coverArtId ?: album.id!!
            val got = fetchAs("getCoverArt", "no-art", "a placeholder image, or a refusal", factory.cover(id, 160))
            measure("album without art ('$name', coverArt ${if (album.coverArtId != null) "given" else "absent"}): ${if (got.refused) got.refusalShape() else "image ${got.kind}, ${dimensionsOf(got.bytes)}"}")
            if (album.coverArtId != null) {
                assertImage("'$name' has a coverArt", got)
            } else if (!got.refused) {
                assertImage("'$name' has no art: the placeholder", got)
            }
        }
    }

    /**
     * F-16 (SUB-MEDIA-003): the app asks for a cover with a name as the id (the index and folder rows pass the artist's
     * or the folder's name). Every server refuses that, each in its own way (an error 70, 10 or 0 inside HTTP 200, or an
     * HTTP 400): the answer is never an image, and the guard recognises each refusal.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-003", "SUB-ERR-002")
    fun aCoverRequestWithANameInPlaceOfAnIdIsRefused() {
        val client = live.client(AccountRole.USER)
        val factory = urls(client)
        for (name in listOf("Lumen Fields", "Music/Lumen Fields", "Dust & Echoes")) {
            val got = fetchAs("getCoverArt", "name-as-id", "a refusal: a name is not a cover id", factory.cover(name, 160))
            measure("cover with a name as id: ${got.refusalShape()}")
            assertRefused("a cover asked with a name as the id", got)
            assertFalse("an image answered a name used as a cover id", got.kind in IMAGE_KINDS)
        }
    }

    // ---- errors in the answer ------------------------------------------------------------------------------------------

    /**
     * TC-PLAY-31-I, F-03, SUB-ERR-002, SUB-ERR-004: a song that is not on the server (an id of the right shape that does
     * not exist, and an id of no shape) on `stream` and `download`. Servers answer HTTP 200 with an XML error (Navidrome,
     * Gonic, Ampache, Nextcloud Music) or a real HTTP 400 (LMS). The player, the streaming cache and the downloader
     * must refuse every one: `MediaAnswerCheck` (the guard's decision) must find a refusal in each 200, with the Subsonic
     * code that the screens read.
     */
    @Test
    @SpecRequirement("SUB-ERR-002", "SUB-ERR-004", "SUB-MEDIA-002")
    fun aSongThatIsNotOnTheServerIsRefusedOnStreamAndDownload() {
        val client = live.client(AccountRole.USER)
        val factory = urls(client)
        val real = songOrSkip(client, "Sine in MP3")
        val unknown = unknownLike(real.id)
        for ((kind, id) in listOf("unknown id" to unknown, "malformed id" to malformedId())) {
            val streamed = fetchAs("stream", "unknown-id", "an error the guard refuses, never audio", factory.stream(id, 0, null))
            val downloaded = fetchAs("download", "unknown-id", "an error the guard refuses, never a file", factory.download(id))
            measure("stream of the $kind: ${streamed.refusalShape()}")
            measure("download of the $kind: ${downloaded.refusalShape()}")
            assertRefused("stream of the $kind", streamed)
            assertRefused("download of the $kind", downloaded)
            for (got in listOf(streamed, downloaded)) {
                assertFalse("audio answered the $kind", got.kind in AUDIO_KINDS)
                // A 200 that is refused carries the Subsonic code the screens read, or is empty or text.
                got.refusal?.let { assertTrue("the refusal of the $kind is $it", it.outcome !is ApiOutcome.Ok) }
            }
        }
    }

    /**
     * F-03, F-16, SUB-ERR-002, SUB-ERR-004: a cover that is not on the server (an id of the right shape that does not
     * exist, and an id of no shape) is refused (an error 70, 10 or 0 inside HTTP 200, or an HTTP 400 or 404) or answered
     * with a placeholder image (Ampache does that for an album id that does not exist). Whatever the shape, the cover
     * fetcher and the cover provider must never show an error document as an image: an answer that is not refused must
     * be a real image.
     */
    @Test
    @SpecRequirement("SUB-ERR-002", "SUB-ERR-004", "SUB-MEDIA-003")
    fun aCoverThatIsNotOnTheServerIsRefused() {
        val client = live.client(AccountRole.USER)
        val factory = urls(client)
        val real = coversWithArt.firstNotNullOfOrNull { coverOf(client, it.album) }
            ?: skip(SkipCategory.NEEDS_CONFIGURATION, "no dataset album has a coverArt on ${expectations.name}")
        for ((kind, id) in listOf("unknown id" to unknownLike(real), "malformed id" to malformedId())) {
            val got = fetchAs("getCoverArt", "unknown-id", "an error the guard refuses, never an image", factory.cover(id, 160))
            measure("cover of the $kind: ${if (got.refused) got.refusalShape() else "placeholder image ${got.kind}"}")
            if (!got.refused) assertImage("cover of the $kind", got)
        }
    }

    /**
     * F-03, OS-AUTH-002, SUB-ERR-002: a media request with a wrong password is answered with an authentication error
     * (HTTP 200 with error 40 on most servers) that the guard classifies as wrong credentials, never with audio. One
     * request: it counts as a failed sign-in (Navidrome locks valid requests after five in 20 s, LMS throttles).
     */
    @Test
    @SpecRequirement("SUB-ERR-002", "OS-AUTH-002")
    fun aWrongPasswordOnAMediaRequestIsRefusedNotServedAsMedia() {
        val account = user()
        val client = live.client(account)
        val song = songOrSkip(client, "Sine in MP3")
        val wrong = live.client(live.server(account).copy(password = account.secret + "-wrong"))
        val got = fetchAs("stream", "wrong-password", "an authentication error the guard refuses", urls(wrong).stream(song.id, 0, null))
        measure("stream with a wrong password: ${got.refusalShape()}")
        assertRefused("stream with a wrong password", got)
        assertFalse("audio answered a wrong password", got.kind in AUDIO_KINDS)
        got.refusal?.let { assertTrue("the refusal is ${it.outcome.javaClass.simpleName}, not WrongCredentials", it.outcome == ApiOutcome.WrongCredentials) }
    }

    /**
     * F-01, F-03, OS-AUTH-002: a server that cannot check a token (Nextcloud Music) answers a token media request with
     * error 41 inside HTTP 200; the guard classifies it as a refused method, and nothing is played. Elsewhere the token is
     * valid and the case does not apply.
     */
    @Test
    @SpecRequirement("SUB-ERR-002", "OS-AUTH-002")
    fun aTokenOnAMediaRequestIsRefusedWhereTheServerCannotCheckTokens() {
        val account = user()
        if (expectations.tokenSignIn != TokenSignIn.REFUSED) {
            skip(SkipCategory.NOT_APPLICABLE, "${expectations.name} checks a token: it answers a valid one")
        }
        val song = songOrSkip(live.client(account, legacy = true), "Sine in MP3")
        val tokenClient = live.client(account, legacy = false)
        val got = fetchAs("stream", "token-refused", "error 41 the guard refuses", urls(tokenClient).stream(song.id, 0, null))
        assertRefused("stream with a token", got)
        assertFalse("audio answered a token the server cannot check", got.kind in AUDIO_KINDS)
        got.refusal?.let { assertTrue("the refusal is ${it.outcome.javaClass.simpleName}, not MethodRefused(41)", it.outcome == ApiOutcome.MethodRefused(41)) }
    }

    // ---- reserved characters --------------------------------------------------------------------------------------------

    /** The account whose fixed password holds reserved characters, or a skip that says why there is none. */
    private fun specialAccount(): ServerUnderTest.Account {
        val account = sut.assumeAccount(AccountRole.SPECIAL)
        if (account.secret.none { it in "&#+% ;\"'" || it.code > 127 }) {
            skip(SkipCategory.NEEDS_CONFIGURATION, "the SPECIAL account of ${expectations.name} has no reserved character in its secret (init.sh sets the fixed test password): run init.sh again")
        }
        return account
    }

    /**
     * F-02, C-04, SUB-AUTH-005, TC-MEDIA-17-I: a stream, a download and a cover for an account whose password holds `&`,
     * `#`, `+`, `%`, a space and an accent. In Legacy mode the password travels as `enc:` and its hex (the colon is
     * `%3A`), in token mode as a token; either way `u`, `v` and `c` survive. The servers answer with audio and an
     * image, not with a sign-in error. Navidrome, Gonic and Ampache have the account; LMS and Nextcloud Music have only
     * secrets of letters, digits and hyphens.
     */
    @Test
    @SpecRequirement("SUB-AUTH-005", "SUB-AUTH-004", "SUB-MEDIA-002")
    fun streamDownloadAndCoverWorkWithAPasswordOfReservedCharacters() {
        val account = specialAccount()
        val modes = buildList {
            add(true)
            if (expectations.tokenSignIn == TokenSignIn.WORKS) add(false)
        }
        for (legacy in modes) {
            val method = if (legacy) "legacy" else "token"
            val client = live.client(account, legacy)
            live.scenario("ping", "special-$method", expected = "ok for the account with the reserved-character password")
            assertEquals("the $method sign-in of the account is not accepted", ResponseStatus.OK, envelopeOf(client.systemClient.ping()).status)
            val factory = urls(client)
            val song = songOrSkip(client, "Sine in MP3")
            val cover = coversWithArt.firstNotNullOfOrNull { coverOf(client, it.album) }
            live.takeRequests()

            val streamed = fetchAs("stream", "special-$method", "audio with the encoded password", factory.stream(song.id, 0, null), limit = 4096)
            val downloaded = fetchAs("download", "special-$method", "the file with the encoded password", factory.download(song.id))
            assertAudio("stream ($method)", streamed)
            assertAudio("download ($method)", downloaded)
            assertEquals("download ($method): the size the server lists", song.size, downloaded.bytes.size.toLong())
            var expectedRequests = 2
            if (cover != null) {
                val image = fetchAs("getCoverArt", "special-$method", "an image with the encoded password", factory.cover(cover, 160))
                assertImage("cover ($method)", image)
                expectedRequests++
            }

            val sent = live.takeRequests()
            assertEquals("the media requests sent", expectedRequests, sent.size)
            for (request in sent) {
                val assertions = RequestAssertions.of(request).method("GET").hasParameters("u", "v", "c", "id").encodedValue("u", account.user)
                if (legacy) {
                    assertions.passwordCredentials(account.user)
                    assertEncodedPassword(request, account.secret)
                } else {
                    assertions.tokenCredentials(account.user, account.secret)
                }
            }
        }
    }

    /**
     * F-02, SUB-AUTH-005: an id with `&`, `#`, `+`, `%`, a space and an accent is percent-encoded in each of the three
     * media URLs and reaches the server whole: the request carries the id encoded, the credentials after it are intact,
     * and the answer is a refusal for an id that does not exist (not a sign-in error, not a cut request).
     */
    @Test
    @SpecRequirement("SUB-AUTH-005", "SUB-ERR-002")
    fun anIdWithReservedCharactersIsEncodedInEveryMediaUrl() {
        val account = user()
        val client = live.client(account)
        val factory = urls(client)
        val id = "a&b#c+d%41 é"
        live.takeRequests()
        val answers = listOf(
            "stream" to fetchAs("stream", "reserved-id", "a refusal for an id that does not exist", factory.stream(id, 0, null)),
            "download" to fetchAs("download", "reserved-id", "a refusal for an id that does not exist", factory.download(id)),
            "getCoverArt" to fetchAs("getCoverArt", "reserved-id", "a refusal for an id that does not exist", factory.cover(id, 160)),
        )
        val sent = live.takeRequests()
        assertEquals(3, sent.size)
        for ((request, answer) in sent.zip(answers.map { it.second })) {
            val assertions = RequestAssertions.of(request).method("GET").hasParameters("u", "v", "c", "id").encodedValue("id", id)
            if (account.legacy) assertions.passwordCredentials(account.user) else assertions.tokenCredentials(account.user, account.secret)
            assertRefused("an id with reserved characters on ${operationOf(request)}", answer)
            if (answer.refusal != null) {
                assertFalse("the server read the credentials as wrong because of the id (${operationOf(request)})", answer.refusal!!.outcome is ApiOutcome.WrongCredentials)
            }
        }
    }

    /**
     * TC-MEDIA-17-I, SUB-AUTH-004: the media request carries the credentials of the account's own sign-in method and
     * no other: Legacy `p` as `enc:` and hex, or `t` and `s`; and a server that checks tokens accepts the token request
     * for the same song that Legacy gets (the three media operations).
     */
    @Test
    @SpecRequirement("SUB-AUTH-004", "SUB-AUTH-005")
    fun aMediaRequestCarriesTheCredentialsOfTheSignInMethodAndTheServerAcceptsBoth() {
        val account = user()
        val methods = buildList {
            add(account.legacy)
            if (expectations.tokenSignIn == TokenSignIn.WORKS && account.legacy) add(false)
            if (!account.legacy) add(true)
        }.distinct()
        val song = songOrSkip(live.client(account), "Sine in MP3")
        live.takeRequests()
        for (legacy in methods) {
            val method = if (legacy) "legacy" else "token"
            val client = live.client(account, legacy)
            val got = fetchAs("stream", "credentials-$method", "audio", urls(client).stream(song.id, 0, null), limit = 4096)
            assertAudio("stream ($method)", got)
            val request = live.takeRequests().single()
            val assertions = RequestAssertions.of(request).operation("stream")
            if (legacy) {
                assertions.passwordCredentials(account.user)
                assertEncodedPassword(request, account.secret)
            } else {
                assertions.tokenCredentials(account.user, account.secret)
            }
        }
    }

    // ---- constants ---------------------------------------------------------------------------------------------------------

    /** The formats the settings offer for Wi-Fi, mobile data and downloads (they are the same list). */
    private fun offeredFormats(): List<String> {
        val resources = ApplicationProvider.getApplicationContext<Context>().resources
        val wifi = resources.getStringArray(R.array.audio_transcode_format_wifi_list_values).toList()
        val mobile = resources.getStringArray(R.array.audio_transcode_format_mobile_list_values).toList()
        val download = resources.getStringArray(R.array.audio_transcode_format_download_list_values).toList()
        assertEquals("the lists of formats of the settings differ", wifi, mobile)
        assertEquals("the lists of formats of the settings differ", wifi, download)
        val bitrates = resources.getStringArray(R.array.max_bitrate_wifi_list_values).toList()
        assertTrue("the bitrates the cases use are not offered by the settings: $bitrates", bitrates.containsAll(OFFERED_BITRATES))
        return wifi
    }

    private companion object {
        /** `0` is "Original"; 128 is a limit every server can meet for a 10-second sine. */
        val OFFERED_BITRATES = listOf("0", "128")

        /** The dataset formats Ampache with a transcoder sends as MP3 when nothing is asked (measured; MP3, Opus and WMA stay). */
        val AMPACHE_TRANSCODED_SUFFIXES = setOf("flac", "ogg", "m4a", "wav")

        val IMAGE_KINDS = setOf("jpeg", "png", "webp", "gif")
        val AUDIO_KINDS = setOf("mp3", "flac", "ogg-vorbis", "ogg-opus", "aac-adts", "mp4", "wav", "wma")

        /** Looked up once per run: the ids of the dataset do not change while the servers are up. */
        val songs = ConcurrentHashMap<String, Child>()

        /** The container of the first bytes of an answer: audio, image, or what an error answer looks like. */
        fun kindOf(b: ByteArray): String {
            fun at(i: Int) = if (i < b.size) b[i].toInt() and 0xff else -1
            fun text(from: Int, s: String) = s.indices.all { at(from + it) == s[it].code }
            return when {
                b.isEmpty() -> "empty"
                text(0, "fLaC") -> "flac"
                text(0, "OggS") -> if (String(b, 0, minOf(b.size, 200), Charsets.ISO_8859_1).contains("OpusHead")) "ogg-opus" else "ogg-vorbis"
                text(0, "ID3") -> "mp3"
                at(0) == 0xff && (at(1) and 0xf0) == 0xf0 -> if ((at(1) and 0x06) == 0) "aac-adts" else "mp3"
                text(0, "RIFF") && text(8, "WAVE") -> "wav"
                text(0, "RIFF") && text(8, "WEBP") -> "webp"
                text(4, "ftyp") -> "mp4"
                at(0) == 0x30 && at(1) == 0x26 && at(2) == 0xb2 -> "wma"
                at(0) == 0xff && at(1) == 0xd8 -> "jpeg"
                at(0) == 0x89 && text(1, "PNG") -> "png"
                text(0, "GIF8") -> "gif"
                at(0) == '<'.code -> "xml"
                at(0) == '{'.code -> "json"
                else -> "unknown"
            }
        }
    }
}
