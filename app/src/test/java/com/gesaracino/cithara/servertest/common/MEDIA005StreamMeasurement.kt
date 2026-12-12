package com.gesaracino.cithara.servertest.common

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.servertest.support.SkipCategory
import com.gesaracino.cithara.servertest.support.SkipLedger
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.media.MediaUrlFactory
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.testutil.subsonic.FixtureDescription
import com.gesaracino.cithara.testutil.subsonic.FixtureWriter
import com.gesaracino.cithara.testutil.subsonic.RawExchange
import com.gesaracino.cithara.testutil.subsonic.RawRequest
import com.gesaracino.cithara.testutil.subsonic.RawResponse
import com.gesaracino.cithara.testutil.subsonic.RecordingSwitch
import com.gesaracino.cithara.testutil.subsonic.RecordingTarget
import com.gesaracino.cithara.testutil.subsonic.SanitizedBody
import com.gesaracino.cithara.testutil.subsonic.SanitizedExchange
import com.gesaracino.cithara.testutil.subsonic.Sanitizer
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import okhttp3.ConnectionPool
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/**
 * MEDIA-005 (discovery, no assertion): what `stream` returns on a live server for each format Cithara offers, each
 * bitrate and two sources (a FLAC and an MP3 of the dataset), with a plain request, with `Range: bytes=N-` and with
 * `timeOffset`. It feeds MEDIA-006 (which formats a server really produces) and MEDIA-007 (are ranges honoured, is
 * `timeOffset` honoured, is the length known).
 *
 * **It runs only in a measurement run**: `CITHARA_IT_MEASURE=true` in the environment of the Gradle command. Otherwise
 * the case is skipped through the ledger (needs configuration), so a normal integration run does not spend time on it:
 *
 * ```
 * CITHARA_IT_MEASURE=true ./gradlew testFullDebugUnitTest -PserverIt=<server> \
 *     -PserverSecrets=<secrets file of the server> --tests '*MEDIA005StreamMeasurement*'
 * ```
 *
 * For the other configurations of the shared servers add the variable of the variant to the same command:
 * `AMPACHE_TRANSCODE=1` (Ampache with a transcoder, variant `transcode`) or `NEXTCLOUD_VARIANT=ffmpeg` (Nextcloud
 * Music with ffmpeg, variant `ffmpeg`); anything else is the variant `default`. Nothing else changes between variants.
 *
 * **It talks to the live server directly** (`sut.baseUrl`, a plain OkHttp client: HTTP/1.1, `Accept-Encoding:
 * identity` as the player sends it, no redirect followed, no cache, no recording through [LiveRoute]), because the route
 * re-serves every answer with the framing of the mock server and so hides the server's own (chunked or not, length or
 * none, `Accept-Ranges`). The URL text is the production one (`MediaUrlFactory` with the parameters of the client).
 * Credentials come from the `USER` account of the secrets file, are sent and never stored: the fixtures hold the
 * placeholders `{{u}}`, `{{t}}`, `{{s}}` (or `{{p}}`).
 *
 * **What is written.**
 * - `app/src/test/resources/subsonic/<server>-<version>/stream/measure-<variant>-<source>-<format>-<bitrate>[-repeat|-range|-offset].json`:
 *   header-only fixtures in the recorder's shape (status, every response header kept by the sanitiser plus
 *   `Content-Length`, `Transfer-Encoding` and `Content-Encoding` when the server sent them, `binary` with the first 40
 *   bytes, the number of bytes received and the SHA-256 of what was received). The fixture format has no field for the
 *   request headers or for the verdict, so `metadata.expected` carries them in the fixed form
 *   `measured, not asserted | request header: <Range: bytes=N-|none> | cap hit: <yes|no> | verdict: <text>`, which
 *   `Media005TableTest` reads back. The fixture format has no `measured` source either: they are `recorded` (the
 *   image digest is the pinned one). A fixture of the same name is replaced.
 * - `app/build/media005/<server>-<variant>.tsv`: one row per server, variant, source, format, bitrate and mode.
 *
 * The whole answer is read up to [CAP] bytes (the dataset files are far smaller) and the table says when the cap was hit.
 *
 * Nothing is printed that carries a credential, an address or a query.
 */
@RunWith(AndroidJUnit4::class)
@SpecRequirement("SUB-MEDIA-001", "SUB-MEDIA-004", "OS-MEDIA-001")
class MEDIA005StreamMeasurement {

    private val sut = ServerUnderTest.current()
    private val subsonic: SubsonicClientRule = sut.newClientRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(SkipLedger()).around(subsonic)

    private val http: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .protocols(listOf(Protocol.HTTP_1_1))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .build()

    // ---- the variant, from the environment (read as INTEG-023, INTEG-033 and INTEG-034 do) --------------------------

    private val variant: String
        get() = when {
            sut.name == "ampache" && System.getenv("AMPACHE_TRANSCODE")?.trim() == "1" -> "transcode"
            sut.name == "nextcloud" && System.getenv("NEXTCLOUD_VARIANT")?.trim() == "ffmpeg" -> "ffmpeg"
            else -> "default"
        }

    // ---- what is measured --------------------------------------------------------------------------------------------

    /** A source song: the label of the fixtures, the dataset titles to try in order (the first the server indexes is used) and its suffix. */
    private class Source(val label: String, val titles: List<String>, val suffix: String)

    private val sources = listOf(
        Source("flac", listOf("Foghorn Overture", "Sine in FLAC"), "flac"),
        Source("mp3", listOf("Short Way Home", "Sine in MP3"), "mp3"),
    )

    /** `null` is no `format` at all (the setting "Let the server decide"). */
    private val formats: List<String?> = listOf(null, "raw", "mp3", "opus", "aac", "flac")
    private val bitrates = listOf("0", "128")

    /** The offset asked for, in seconds: a third of the 30-second sources, so that a honoured offset shows plainly. */
    private val offsetSeconds = 10

    /** What one request gave. */
    private class Answer(
        val status: Int,
        val headers: Headers,
        val bytes: ByteArray,
        val capHit: Boolean,
        /** The class of the exception that ended the exchange early, or null. */
        val failure: String?,
        val sha256: String,
    ) {
        val received: Int get() = bytes.size
        val contentLength: Long? get() = headers["Content-Length"]?.trim()?.toLongOrNull()
        /** A 206 answer starts inside the file, so its first bytes name no container: "slice". */
        val container: String get() = if (status == 206) "slice" else containerOf(bytes)
        val isMedia: Boolean get() = status in 200..299 && container in MEDIA_CONTAINERS
    }

    /** One row of the table. */
    private class Row(
        val source: String,
        val format: String,
        val bitrate: String,
        val mode: String,
        /** The request URL as sent: credentials in it, never printed; only the sanitised query is stored. */
        val url: String,
        val answer: Answer,
        val requestHeader: String,
        val verdict: String,
    )

    private fun fetch(url: String, range: String?): Answer {
        val request = Request.Builder()
            .url(url)
            .header("Accept-Encoding", "identity")
            .apply { if (range != null) header("Range", range) }
            .build()
        val buffer = java.io.ByteArrayOutputStream()
        var capHit = false
        var failure: String? = null
        return try {
            http.newCall(request).execute().use { response ->
                try {
                    val source = response.body.source()
                    val chunk = ByteArray(16 * 1024)
                    while (true) {
                        if (buffer.size() >= CAP) {
                            capHit = true
                            break
                        }
                        val read = source.read(chunk, 0, minOf(chunk.size, CAP - buffer.size()))
                        if (read < 0) break
                        buffer.write(chunk, 0, read)
                    }
                } catch (e: IOException) {
                    failure = e.javaClass.simpleName
                }
                val bytes = buffer.toByteArray()
                Answer(response.code, response.headers, bytes, capHit, failure, sha256Of(bytes))
            }
        } catch (e: IOException) {
            Answer(0, Headers.headersOf(), ByteArray(0), false, e.javaClass.simpleName, sha256Of(ByteArray(0)))
        }
    }

    // ---- the case ----------------------------------------------------------------------------------------------------

    @Test
    @SpecRequirement("SUB-MEDIA-001", "SUB-MEDIA-004", "OS-MEDIA-001")
    fun streamFormatsLengthsRangesAndTimeOffsetPerServer() {
        if (System.getenv("CITHARA_IT_MEASURE")?.trim() != "true") {
            SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "runs only in a measurement run (CITHARA_IT_MEASURE=true)")
        }
        val account = sut.assumeAccount(AccountRole.USER)
        val client = subsonic.client(sut.server(account))

        val pinnedVersion = LiveRoute.fixtureVersion(sut)
        val pingVersion = pingVersionOf(client)
        val versionAgrees = pingVersion == null || pingVersion.removePrefix("v") == sut.expectations.version.removePrefix("v") || pingVersion.removePrefix("v") == pinnedVersion.removePrefix("v")
        println("MEDIA-005 measure: ${sut.name} variant=$variant ping version ${pingVersion ?: "not given"}, fixtures folder version $pinnedVersion, ${if (versionAgrees) "same" else "DIFFERENT: no fixture is written"}")

        val factory = MediaUrlFactory(client.url, client.params)
        val rows = ArrayList<Row>()
        try {
            for (source in sources) {
                val song = songFor(client, source)
                println("MEDIA-005 measure: ${sut.name} source ${source.label}: '${song.title}' listed suffix ${song.suffix}, ${song.size} bytes, ${song.duration} s")
                for (format in formats) {
                    for (bitrate in bitrates) {
                        rows += measureCombination(factory, song, source, format, bitrate)
                    }
                }
            }
        } finally {
            writeTsv(rows)
        }
        if (versionAgrees) writeFixtures(rows) else fail("the server says it is version $pingVersion and the fixtures are pinned to $pinnedVersion: nothing was written to the fixtures; tell the orchestrator before a new folder is created")
    }

    /** Plain request (repeated once when the first answer was chunked), then the same with a range and with `timeOffset`. */
    private fun measureCombination(factory: MediaUrlFactory, song: Child, source: Source, format: String?, bitrate: String): List<Row> {
        val formatLabel = format ?: "none"
        val rows = ArrayList<Row>()
        fun urlOf(offset: Int): String {
            // No format: nothing is sent for the bitrate 0 ("Let the server decide"); 128 is the limit alone.
            if (format != null) return factory.stream(song.id, offset, MediaUrlFactory.Transcoding(bitrate, format))
            val base = factory.stream(song.id, offset, null)
            return if (bitrate == "0") base else base.toHttpUrl().newBuilder().addQueryParameter("maxBitRate", bitrate).build().toString()
        }

        fun add(mode: String, url: String, answer: Answer, requestHeader: String, verdict: String): Row {
            val row = Row(source.label, formatLabel, bitrate, mode, url, answer, requestHeader, verdict)
            rows += row
            println("MEDIA-005 measure: ${sut.name} ${source.label} format=$formatLabel maxBitRate=$bitrate $mode: HTTP ${answer.status}, ${answer.container}, ${answer.received} bytes, length ${answer.contentLength ?: "none"}, ${answer.headers["Transfer-Encoding"] ?: "not chunked"}, ranges ${answer.headers["Accept-Ranges"] ?: "-"}; $verdict")
            return row
        }

        val plainUrl = urlOf(0)
        val plain = fetch(plainUrl, null)
        add("plain", plainUrl, plain, "none", plainVerdict(plain))
        var reference = plain
        // Navidrome serves a transcode first chunked, then from its cache with a length: measure the second answer too.
        if (plain.status in 200..299 && plain.contentLength == null) {
            val again = fetch(plainUrl, null)
            add("plain-repeat", plainUrl, again, "none", plainVerdict(again))
            reference = again
        }

        val start = if (reference.isMedia && !reference.capHit && reference.received >= 16) maxOf(1, reference.received / 4) else 4096
        val rangeHeader = "bytes=$start-"
        val ranged = fetch(plainUrl, rangeHeader)
        add("range", plainUrl, ranged, "Range: $rangeHeader", rangeVerdict(reference, ranged, start))

        val offsetUrl = urlOf(offsetSeconds)
        val offset = fetch(offsetUrl, null)
        add("offset", offsetUrl, offset, "none", offsetVerdict(reference, offset))
        return rows
    }

    private fun plainVerdict(answer: Answer): String = when {
        answer.status == 0 -> "no answer (${answer.failure})"
        answer.status !in 200..299 -> "refused: HTTP ${answer.status}${errorCodeHint(answer)}"
        !answer.isMedia -> "not audio: ${answer.container}${errorCodeHint(answer)}"
        answer.contentLength != null -> "audio ${answer.container}, length known (${answer.contentLength})"
        else -> "audio ${answer.container}, length unknown (${answer.headers["Transfer-Encoding"] ?: "no Transfer-Encoding"}), ${answer.received} bytes read"
    }

    private fun rangeVerdict(plain: Answer, got: Answer, start: Int): String {
        if (got.status == 0) return "no answer (${got.failure})"
        val sameAsPlain = plain.isMedia && !plain.capHit
        return when (got.status) {
            206 -> {
                val range = Regex("bytes (\\d+)-(\\d+)/(\\d+|\\*)").matchEntire(got.headers["Content-Range"].orEmpty().trim())
                val first = range?.groupValues?.get(1)?.toLongOrNull()
                val last = range?.groupValues?.get(2)?.toLongOrNull()
                val total = range?.groupValues?.get(3)
                val matches = if (first == start.toLong() && sameAsPlain && start + got.received <= plain.received) {
                    if (got.bytes.contentEquals(plain.bytes.copyOfRange(start, start + got.received))) ", the bytes are those of the plain answer" else ", the bytes differ from the plain answer"
                } else ""
                when {
                    range == null -> "206 without a valid Content-Range (${got.headers["Content-Range"] ?: "none"})"
                    first != start.toLong() -> "206 but from $first, not $start"
                    last != null && got.received.toLong() != last - first + 1 && !got.capHit -> "honoured: 206 bytes $first-$last/$total but ${got.received} bytes arrived"
                    else -> "honoured: 206 bytes $first-$last/$total$matches"
                }
            }
            200 -> when {
                !got.isMedia -> "200 not audio: ${got.container}"
                sameAsPlain && got.received == plain.received -> "ignored: 200 with the whole answer (${got.received} bytes)"
                else -> "ignored: 200 with ${got.received} bytes (the plain answer had ${plain.received})"
            }
            416 -> "refused: 416${got.headers["Content-Range"]?.let { " (Content-Range $it)" }.orEmpty()}"
            else -> "other: HTTP ${got.status}${errorCodeHint(got)}"
        }
    }

    private fun offsetVerdict(plain: Answer, got: Answer): String {
        if (got.status == 0) return "no answer (${got.failure})"
        if (got.status !in 200..299) return "refused: HTTP ${got.status}${errorCodeHint(got)}"
        if (!got.isMedia) return "refused: ${got.container}${errorCodeHint(got)}"
        if (!plain.isMedia) return "no reference: the plain answer was not audio, the offset answer is ${got.container} (${got.received} bytes)"
        val share = got.received.toDouble() / plain.received.coerceAtLeast(1)
        val percent = "%.0f".format(share * 100)
        val sameHead = got.bytes.copyOf(minOf(got.received, 40)).contentEquals(plain.bytes.copyOf(minOf(plain.received, 40)))
        val head = if (sameHead) "same first bytes" else "different first bytes"
        return when {
            got.sha256 == plain.sha256 && got.received == plain.received -> "ignored: identical to the plain answer"
            share < 0.97 -> "honoured: ${got.received} of ${plain.received} bytes ($percent%), $head"
            else -> "ignored: ${got.received} of ${plain.received} bytes ($percent%, not shorter), $head"
        }
    }

    /** The error `code` of a Subsonic XML or JSON refusal, when the body is one. */
    private fun errorCodeHint(answer: Answer): String {
        val text = String(answer.bytes, 0, minOf(answer.received, 600), Charsets.UTF_8)
        val code = Regex("code=\"(\\d+)\"").find(text)?.groupValues?.get(1) ?: Regex("\"code\"\\s*:\\s*(\\d+)").find(text)?.groupValues?.get(1)
        return if (code != null) ", Subsonic error code $code" else ""
    }

    // ---- sources and version -----------------------------------------------------------------------------------------

    private fun songFor(client: Subsonic, source: Source): Child {
        for (title in source.titles) {
            val response = client.searchingClient.search3(title, 20, 0, 0, 0, 0, 0).execute()
            if (!response.isSuccessful) continue
            val found = response.body()?.subsonicResponse?.searchResult3?.songs.orEmpty().firstOrNull { it.title == title }
            if (found != null) return found
        }
        SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "no ${source.label} song of the dataset (${source.titles.joinToString()}) is on ${sut.name}: load the dataset (tools/api-compat)")
    }

    private fun pingVersionOf(client: Subsonic): String? = try {
        client.systemClient.ping().execute().body()?.subsonicResponse?.serverVersion?.substringBefore(' ')?.takeIf { it.isNotBlank() }
    } catch (e: IOException) {
        null
    }

    // ---- output ------------------------------------------------------------------------------------------------------

    private fun writeTsv(rows: List<Row>) {
        val folder = File(System.getProperty("user.dir"), "build/media005").apply { mkdirs() }
        val file = File(folder, "${sut.name}-$variant.tsv")
        val lines = ArrayList<String>()
        lines += TSV_COLUMNS.joinToString("\t")
        for (row in rows) {
            val a = row.answer
            lines += listOf(
                sut.name, variant, row.source, row.format, row.bitrate, row.mode,
                if (a.status == 0) "no answer" else a.status.toString(),
                a.headers["Content-Type"] ?: "",
                a.headers["Content-Length"] ?: "",
                a.headers["Transfer-Encoding"] ?: "",
                a.headers["Accept-Ranges"] ?: "",
                a.headers["Content-Range"] ?: "",
                a.headers.names().filter { it.contains("duration", ignoreCase = true) }.joinToString("; ") { "$it: ${a.headers[it]}" },
                a.container,
                a.received.toString(),
                if (a.capHit) "yes" else "no",
                row.requestHeader,
                row.verdict,
            ).joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ') }
        }
        file.writeText(lines.joinToString("\n") + "\n")
        println("MEDIA-005 measure: ${sut.name} ${rows.size} rows written to build/media005/${file.name}")
    }

    /** The header-only fixtures of every row that was answered. */
    private fun writeFixtures(rows: List<Row>) {
        val live = sut.baseUrl.toHttpUrl()
        val sanitizer = Sanitizer.forServer(live, LiveRoute.secretsOf(sut))
        val target = RecordingTarget(
            server = LiveRoute.fixtureFolderName(sut),
            serverVersion = LiveRoute.fixtureVersion(sut),
            imageDigest = LiveRoute.imageDigest(sut.name) ?: throw IllegalStateException("No pinned image digest for ${sut.name} in tools/api-compat/servers/${sut.name}/versions.env"),
            recordedAt = LocalDate.now(),
        )
        val writer = FixtureWriter(RecordingSwitch.defaultOutputRoot())
        var written = 0
        for (row in rows) {
            val answer = row.answer
            if (answer.status !in 100..599) continue // no HTTP answer: only the table has it
            val scenario = scenarioOf(row)
            // The writer keeps the hand-written description of an existing fixture; a measurement replaces it.
            writer.fileFor(target, "stream", scenario).delete()
            writer.write(target, scenario, exchangeOf(row, sanitizer), FixtureDescription(expectedOf(row), "Endpoints/stream.md"))
            written++
        }
        println("MEDIA-005 measure: ${sut.name} $written fixtures written under stream/")
    }

    private fun scenarioOf(row: Row): String {
        val suffix = when (row.mode) {
            "plain" -> ""
            "plain-repeat" -> "-repeat"
            else -> "-${row.mode}"
        }
        return "measure-$variant-${row.source}-${row.format}-${row.bitrate}$suffix"
    }

    private fun expectedOf(row: Row): String =
        "measured, not asserted | request header: ${row.requestHeader} | cap hit: ${if (row.answer.capHit) "yes" else "no"} | verdict: ${row.verdict}"

    /** The sanitised exchange: the credentials of the request and every address are replaced, the body is reduced to its first bytes. */
    private fun exchangeOf(row: Row, sanitizer: Sanitizer): SanitizedExchange {
        val answer = row.answer
        val parsed = row.url.toHttpUrl()
        val raw = RawExchange(
            RawRequest("GET", parsed.encodedPath, parsed.encodedQuery),
            RawResponse(answer.status, answer.headers.map { it.first to it.second }, answer.bytes),
        )
        val clean = sanitizer.sanitize(raw)
        val framing = answer.headers.filter { it.first.lowercase() in FRAMING_HEADERS }.map { it.first to it.second }
        val headers = (clean.headers + framing).sortedBy { it.first.lowercase() }
        val prefix = when (val body = clean.body) {
            is SanitizedBody.Binary -> answer.bytes.copyOf(minOf(40, answer.received))
            is SanitizedBody.Text -> body.text.toByteArray().let { it.copyOf(minOf(40, it.size)) }
            is SanitizedBody.Json -> body.tree.toString().toByteArray().let { it.copyOf(minOf(40, it.size)) }
            SanitizedBody.Empty -> ByteArray(0)
        }
        return SanitizedExchange(
            operation = clean.operation,
            method = clean.method,
            path = clean.path,
            query = clean.query,
            form = clean.form,
            status = clean.status,
            headers = headers,
            body = SanitizedBody.Binary(Sanitizer.hexOf(prefix), answer.sha256, answer.received.toLong()),
        )
    }

    private companion object {
        /** The most bytes of one answer that are read. */
        const val CAP = 4 * 1024 * 1024

        val FRAMING_HEADERS = setOf("content-length", "transfer-encoding", "content-encoding")

        val TSV_COLUMNS = listOf(
            "server", "variant", "source", "format", "bitrate", "mode", "status", "content_type", "content_length",
            "transfer_encoding", "accept_ranges", "content_range", "duration_header", "container", "bytes_received",
            "cap_hit", "request_header", "verdict",
        )

        val MEDIA_CONTAINERS = setOf("mp3", "flac", "ogg-vorbis", "ogg-opus", "aac-adts", "mp4", "wav", "wma")

        fun sha256Of(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        /** The container of the first bytes of an answer, or what an error answer looks like. */
        fun containerOf(b: ByteArray): String {
            fun at(i: Int) = if (i < b.size) b[i].toInt() and 0xff else -1
            fun text(from: Int, s: String) = s.indices.all { at(from + it) == s[it].code }
            return when {
                b.isEmpty() -> "empty"
                text(0, "fLaC") -> "flac"
                text(0, "OggS") -> if (String(b, 0, minOf(b.size, 200), Charsets.ISO_8859_1).contains("OpusHead")) "ogg-opus" else "ogg-vorbis"
                text(0, "ID3") -> "mp3"
                at(0) == 0xff && (at(1) and 0xf0) == 0xf0 -> if ((at(1) and 0x06) == 0) "aac-adts" else "mp3"
                text(0, "RIFF") && text(8, "WAVE") -> "wav"
                text(4, "ftyp") -> "mp4"
                at(0) == 0x30 && at(1) == 0x26 && at(2) == 0xb2 -> "wma"
                text(0, "<!DOCTYPE") || text(0, "<html") -> "html"
                at(0) == '<'.code -> "xml"
                at(0) == '{'.code -> "json"
                else -> "unknown"
            }
        }
    }
}
