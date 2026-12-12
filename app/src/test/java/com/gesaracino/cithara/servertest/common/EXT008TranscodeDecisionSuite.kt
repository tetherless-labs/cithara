package com.gesaracino.cithara.servertest.common

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.servertest.support.SkipCategory
import com.gesaracino.cithara.servertest.support.SkipLedger
import com.gesaracino.cithara.subsonic.RetrofitClient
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
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.ConnectionPool
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call
import retrofit2.http.Body
import retrofit2.http.POST
import retrofit2.http.QueryMap
import retrofit2.http.Url
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/**
 * How Cithara sends `getTranscodeDecision`: a POST with the standard parameters in the URL and the client's
 * capabilities as a JSON body. Production has no such method (the extension is not used), so the suite sends the
 * call through the production Retrofit instance with this one interface, as `PROTO001Wire` does for a GET.
 */
interface EXT008Wire {
    @POST
    fun decide(@Url operation: String, @QueryMap params: Map<String, String>, @Body body: RequestBody): Call<ResponseBody>
}

private fun JsonObject.str(name: String): String? = get(name)?.takeIf { it.isJsonPrimitive }?.asString

private fun JsonObject?.field(name: String): String = this?.get(name)?.let { if (it.isJsonPrimitive) it.asString else it.toString() } ?: "-"

/**
 * EXT-008 (discovery, no assertion about what a server answers): what the `transcoding` extension
 * (`getTranscodeDecision`, `getTranscodeStream`) says and does on the four servers that declare it (LMS, Navidrome,
 * Gonic, Ampache), to decide whether it should replace MEDIA-006's per-server table of transcoding formats
 * (decision record A22 in `API_ARCHITECTURE_TARGET.md`). Nextcloud Music does not declare it: every case is skipped
 * there as "capability not declared".
 *
 * **What is sent, per server.** Two songs of the dataset (a FLAC and an MP3, as MEDIA-005) and four simulated clients,
 * one decision request each (16 per server, plus the unit probe below):
 * - `all`: plays FLAC, MP3, Ogg Opus and AAC directly (direct-play profiles for each); asks, in this order, for Opus,
 *   MP3 and AAC when a transcode is needed.
 * - `mp3`: plays only MP3, asks only for MP3.
 * - `aac` and `flac` (no limit): play and ask for AAC only, FLAC only: the two settings that the others never ask
 *   for, where the decision and `stream` may disagree (Navidrome drops AAC profiles; Gonic makes FLAC for lossless
 *   sources only).
 * - the limit (`maxAudioBitrate` and `maxTranscodingAudioBitrate`, in bits per second as the specification says):
 *   none, 128000 (Cithara's usual cap; above the bitrate of both dataset files) and 48000 (below both, so that the
 *   limit has to change the answer).
 *
 * The stream the decision names is then fetched once with a plain request: `getTranscodeStream` with the
 * `transcodeParams` of the answer (also for a direct-play decision that carries them), or, where a direct-play
 * decision carries none, `stream` with `format=raw`. For the first stream of each kind (song and way of getting it)
 * one `Range: bytes=N-` request and one `offset` request (10 s) follow, to see whether the extension gives seeking.
 * Then one malformed request (a body that is not JSON) and one unsupported request (a valid body whose only target
 * is a format no server makes). About 60 requests per server in all, on 30-second files.
 *
 * **Where it goes.** The decision requests go through [LiveRoute] (`-PserverRecord=true` records the answers as
 * `getTranscodeDecision/ext008-*.json`; the fixture format has no field for a JSON request body, so the scenario name
 * and `metadata.expected` say what was sent). The streams are fetched from the live server directly with a plain
 * OkHttp client (HTTP/1.1, `Accept-Encoding: identity`; as `MEDIA005StreamMeasurement` does, because the route
 * re-serves every answer with the framing of the mock server and so hides chunked or length-less answers and
 * `Accept-Ranges`), and recorded header-only (`getTranscodeStream/ext008-*.json` or `stream/ext008-*.json`) when
 * recording is on. A run with Ampache's transcoder (`AMPACHE_TRANSCODE=1`) writes `ext008-transcode-*`.
 * `app/build/ext008/<server>-<variant>.tsv` has one row per decision.
 *
 * **Nothing here asserts a server behaviour** (the shared servers also run in other configurations), except that every
 * request got an HTTP answer. The measured values go to the output and to the table. Nothing is printed that carries a
 * credential, an address, a query or a `transcodeParams`.
 */
@RunWith(AndroidJUnit4::class)
@SpecRequirement("OS-EXT-005", "SUB-MEDIA-001", "OS-MEDIA-001")
class EXT008TranscodeDecisionSuite {

    private val sut = ServerUnderTest.current()

    @get:Rule
    val live = LiveRoute(sut)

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

    private val variant: String
        get() = if (sut.name == "ampache" && System.getenv("AMPACHE_TRANSCODE")?.trim() == "1") "transcode" else "default"

    private val prefix: String get() = if (variant == "default") "ext008-" else "ext008-$variant-"

    // ---- what is sent --------------------------------------------------------------------------------------------

    private class Source(val label: String, val titles: List<String>)

    private val sources = listOf(
        Source("flac", listOf("Foghorn Overture", "Sine in FLAC")),
        Source("mp3", listOf("Short Way Home", "Sine in MP3")),
    )

    /** A simulated client: [label] names it in scenarios, [profiles] is the JSON of its profiles (no limit). */
    private class ClientKind(val label: String, val summary: String, val profiles: String, val limits: List<Int> = LIMITS)

    private val clients = listOf(
        ClientKind(
            "all", "plays flac, mp3, ogg-opus and aac; asks for opus, mp3, aac",
            """
            "directPlayProfiles":[
              {"containers":["flac"],"audioCodecs":["flac"],"protocols":["http"]},
              {"containers":["mp3"],"audioCodecs":["mp3"],"protocols":["http"]},
              {"containers":["ogg"],"audioCodecs":["opus"],"protocols":["http"]},
              {"containers":["aac","mp4","m4a"],"audioCodecs":["aac"],"protocols":["http"]}],
            "transcodingProfiles":[
              {"container":"ogg","audioCodec":"opus","protocol":"http"},
              {"container":"mp3","audioCodec":"mp3","protocol":"http"},
              {"container":"aac","audioCodec":"aac","protocol":"http"}]
            """,
        ),
        ClientKind(
            "mp3", "plays only mp3; asks for mp3",
            """
            "directPlayProfiles":[
              {"containers":["mp3"],"audioCodecs":["mp3"],"protocols":["http"]}],
            "transcodingProfiles":[
              {"container":"mp3","audioCodec":"mp3","protocol":"http"}]
            """,
        ),
        // The two formats of the settings that the first two clients never ask for: where the decision and `stream` may disagree.
        ClientKind(
            "aac", "plays only aac; asks for aac",
            """
            "directPlayProfiles":[
              {"containers":["aac","mp4","m4a"],"audioCodecs":["aac"],"protocols":["http"]}],
            "transcodingProfiles":[
              {"container":"aac","audioCodec":"aac","protocol":"http"}]
            """,
            limits = listOf(0),
        ),
        ClientKind(
            "flac", "plays only flac; asks for flac",
            """
            "directPlayProfiles":[
              {"containers":["flac"],"audioCodecs":["flac"],"protocols":["http"]}],
            "transcodingProfiles":[
              {"container":"flac","audioCodec":"flac","protocol":"http"}]
            """,
            limits = listOf(0),
        ),
    )

    private fun bodyOf(kind: ClientKind, limit: Int): String {
        val limitFields = if (limit > 0) ""","maxAudioBitrate":$limit,"maxTranscodingAudioBitrate":$limit""" else ""
        return """{"name":"Cithara","platform":"Android"$limitFields,${kind.profiles.trim()}}"""
    }

    private fun jsonBody(text: String): RequestBody = text.toRequestBody("application/json".toMediaType())

    // ---- what comes back -----------------------------------------------------------------------------------------

    /** What a decision request got. [json] is null when the body is not JSON. */
    private class Decision(val status: Int, val contentType: String?, val text: String) {
        val json: JsonObject? = try {
            JsonParser.parseString(text).takeIf { it.isJsonObject }?.asJsonObject
        } catch (e: Exception) {
            null
        }
        private val envelope: JsonObject? get() = json?.get("subsonic-response")?.takeIf { it.isJsonObject }?.asJsonObject
        val envelopeStatus: String? get() = envelope?.str("status")
        val node: JsonObject? get() = envelope?.get("transcodeDecision")?.takeIf { it.isJsonObject }?.asJsonObject
        val errorCode: Int? get() = envelope?.get("error")?.takeIf { it.isJsonObject }?.asJsonObject?.get("code")?.takeIf { it.isJsonPrimitive }?.asInt
        val canDirectPlay: Boolean get() = node?.get("canDirectPlay")?.asBoolean == true
        val canTranscode: Boolean get() = node?.get("canTranscode")?.asBoolean == true
        val params: String? get() = node?.str("transcodeParams")?.takeIf { it.isNotEmpty() }
        val source: JsonObject? get() = node?.get("sourceStream")?.takeIf { it.isJsonObject }?.asJsonObject
        val target: JsonObject? get() = node?.get("transcodeStream")?.takeIf { it.isJsonObject }?.asJsonObject
        val reasons: String get() = node?.get("transcodeReason")?.let { if (it.isJsonArray) it.asJsonArray.joinToString("; ") { r -> r.asString } else it.toString() }.orEmpty()
        val errorReason: String get() = node?.str("errorReason").orEmpty()
    }

    /** What one media request gave. */
    private class Answer(
        val status: Int,
        val headers: Headers,
        val bytes: ByteArray,
        val capHit: Boolean,
        val failure: String?,
        val sha256: String,
    ) {
        val received: Int get() = bytes.size
        val container: String get() = if (status == 206) "slice" else containerOf(bytes)
        val isMedia: Boolean get() = status in 200..299 && container in MEDIA_CONTAINERS
    }

    private fun fetch(url: String, range: String?): Answer {
        val request = Request.Builder()
            .url(url)
            .header("Accept-Encoding", "identity")
            .apply { if (range != null) header("Range", range) }
            .build()
        val buffer = ByteArrayOutputStream()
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

    /** One row of the table: a decision, the stream it named and what that stream was. */
    private class Row(
        val scenario: String,
        val client: String,
        val limit: Int,
        val source: String,
        val decision: Decision,
        val how: String,
        val stream: Answer?,
        val verdict: String,
        val rangeNote: String,
        val offsetNote: String,
    )

    // ---- the cases -----------------------------------------------------------------------------------------------

    /**
     * The whole matrix on one server: 16 decisions, their streams, and the probes for ranges and `offset`.
     * Skipped on a server that does not declare the extension.
     */
    @Test
    @SpecRequirement("OS-EXT-005", "SUB-MEDIA-001", "OS-MEDIA-001")
    fun decisionsAndTheStreamsTheyNameOnEachServer() {
        sut.assumeExtensionDeclared("transcoding")
        val account = sut.assumeAccount(AccountRole.USER)
        val client = live.client(account)
        val songs = sources.associate { it.label to songFor(client, it) }
        val liveRest = liveRestUrl()
        val liveParams = client.params
        val rows = ArrayList<Row>()
        val probed = HashSet<String>()
        try {
            for (source in sources) {
                val song = songs.getValue(source.label)
                println("EXT-008 measure: ${sut.name} source ${source.label}: listed suffix ${song.suffix}, ${song.size} bytes, ${song.duration} s")
                for (kind in clients) {
                    for (limit in kind.limits) {
                        rows += oneDecision(client, liveRest, liveParams, song, source, kind, limit, probed)
                    }
                }
            }
        } finally {
            writeTsv(rows)
        }
        assertTrue("every decision request got an HTTP answer", rows.all { it.decision.status in 100..599 })
    }

    /**
     * The unit of the limits: the specification's example sends bits per second (`512000`); Ampache's source reads
     * `maxAudioBitrate` as kilobits per second. The same client with a limit of 48 (48 kbps if read as kilobits) on the
     * FLAC file (about 96 kbps): a server that reads kilobits refuses direct play, one that reads bits sees no limit.
     */
    @Test
    @SpecRequirement("OS-EXT-005")
    fun theUnitOfTheBitrateLimitIsVisibleOnEachServer() {
        sut.assumeExtensionDeclared("transcoding")
        val account = sut.assumeAccount(AccountRole.USER)
        val client = live.client(account)
        val source = sources.first()
        val song = songFor(client, source)
        val row = oneDecision(client, liveRestUrl(), client.params, song, source, clients.first(), 48, HashSet())
        assertTrue("an HTTP answer", row.decision.status in 100..599)
    }

    /** A body that is not JSON: how the server says so (the specification does not say). */
    @Test
    @SpecRequirement("OS-EXT-005")
    fun aMalformedDecisionRequestIsAnswered() {
        sut.assumeExtensionDeclared("transcoding")
        val account = sut.assumeAccount(AccountRole.USER)
        val client = live.client(account)
        val song = songFor(client, sources.first())
        val scenario = "${prefix}malformed-body"
        live.scenario(
            "getTranscodeDecision", scenario,
            expected = "measured, not asserted | request: POST with the body '{\"name\":\"Cithara\",' (JSON cut off), mediaType song | how the server refuses a body that is not JSON",
            specRef = "Endpoints/getTranscodeDecision.md",
        )
        val decision = send(client, song.id, "song", jsonBody("{\"name\":\"Cithara\","))
        println("EXT-008 measure: ${sut.name} malformed body: ${shape(decision)}")
        assertTrue("an HTTP answer", decision.status in 100..599)
    }

    /** A valid body whose only target is a format no server makes: how the server says that it cannot serve this client. */
    @Test
    @SpecRequirement("OS-EXT-005")
    fun anUnsupportedDecisionRequestIsAnswered() {
        sut.assumeExtensionDeclared("transcoding")
        val account = sut.assumeAccount(AccountRole.USER)
        val client = live.client(account)
        val song = songFor(client, sources.first())
        // Not named "unsupported-...": UnsupportedOperationContractTest takes every fixture with that word for an operation a server lacks.
        val scenario = "${prefix}no-such-target"
        live.scenario(
            "getTranscodeDecision", scenario,
            expected = "measured, not asserted | request: a client with no direct-play profile whose only transcoding target is wma/asf over http, flac source | how the server says that it cannot serve this client",
            specRef = "Endpoints/getTranscodeDecision.md",
        )
        val body = """{"name":"Cithara","platform":"Android","directPlayProfiles":[],"transcodingProfiles":[{"container":"asf","audioCodec":"wma","protocol":"http"}]}"""
        val decision = send(client, song.id, "song", jsonBody(body))
        println("EXT-008 measure: ${sut.name} unsupported target: ${shape(decision)}")
        assertTrue("an HTTP answer", decision.status in 100..599)
    }

    // ---- one decision and its stream -----------------------------------------------------------------------------

    private fun oneDecision(
        client: Subsonic,
        liveRest: String,
        liveParams: Map<String, String>,
        song: Child,
        source: Source,
        kind: ClientKind,
        limit: Int,
        probed: MutableSet<String>,
    ): Row {
        val limitLabel = if (limit == 0) "nolimit" else "limit$limit"
        val scenario = "$prefix${kind.label}-$limitLabel-${source.label}"
        live.scenario(
            "getTranscodeDecision", scenario,
            expected = "measured, not asserted | client: ${kind.summary} | limit: ${if (limit == 0) "none" else "$limit bps"} | source: ${source.label} file of the dataset",
            specRef = "Extensions/transcoding.md",
        )
        val decision = send(client, song.id, "song", jsonBody(bodyOf(kind, limit)))

        val params = decision.params
        var how = "none"
        var stream: Answer? = null
        var verdict: String
        var rangeNote = "-"
        var offsetNote = "-"
        if (decision.node == null) {
            verdict = "no decision: ${shape(decision)}"
        } else if (!decision.canDirectPlay && !decision.canTranscode) {
            verdict = "no way to play (errorReason: ${decision.errorReason.ifBlank { "-" }})"
        } else {
            val operation: String
            val url: String
            val urlOf: (Int) -> String
            if (params != null) {
                operation = "getTranscodeStream"
                how = "getTranscodeStream"
                urlOf = { offset -> streamUrl(liveRest, liveParams, song.id, params, offset) }
            } else {
                operation = "stream"
                how = "stream raw (no transcodeParams)"
                urlOf = { offset -> MediaUrlFactory(liveRest, liveParams).stream(song.id, offset, MediaUrlFactory.Transcoding("0", "raw")) }
            }
            url = urlOf(0)
            stream = fetch(url, null)
            verdict = streamVerdict(decision, source, song, stream)
            writeStreamFixture(operation, scenario, url, stream, "measured, not asserted | the stream named by the decision ${scenario.removePrefix(prefix)} | plain request | verdict: $verdict")

            // The probes: the first stream of each kind only.
            val key = "${source.label}|$how|${decision.target.field("container")}|${decision.canDirectPlay}"
            if (stream.isMedia && probed.add(key)) {
                val start = maxOf(1, stream.received / 4)
                val ranged = fetch(url, "bytes=$start-")
                rangeNote = rangeVerdict(stream, ranged, start)
                writeStreamFixture(operation, "$scenario-range", url, ranged, "measured, not asserted | request header: Range: bytes=$start- | verdict: $rangeNote")
                val offsetUrl = urlOf(OFFSET_SECONDS)
                val offset = fetch(offsetUrl, null)
                offsetNote = offsetVerdict(stream, offset)
                writeStreamFixture(operation, "$scenario-offset", offsetUrl, offset, "measured, not asserted | offset of $OFFSET_SECONDS s | verdict: $offsetNote")
            }
        }

        val row = Row(scenario, kind.label, limit, source.label, decision, how, stream, verdict, rangeNote, offsetNote)
        val s = decision.source
        val t = decision.target
        val actualKbps = stream?.takeIf { it.isMedia && song.duration != null && song.duration!! > 0 }?.let { it.received * 8.0 / song.duration!! / 1000 }
        println(
            "EXT-008 measure: ${sut.name} ${kind.label} $limitLabel ${source.label}: HTTP ${decision.status}, directPlay=${decision.canDirectPlay} transcode=${decision.canTranscode}, " +
                "params ${if (params != null) "yes" else "no"}, source ${s.field("container")}/${s.field("codec")} ${s.field("audioBitrate")}, " +
                "target ${t.field("container")}/${t.field("codec")} ${t.field("audioBitrate")}, reasons [${decision.reasons.ifBlank { "-" }}], " +
                "via $how, stream ${stream?.let { "HTTP ${it.status} ${it.container} ${it.received} bytes" + (actualKbps?.let { k -> " (%.0f kbps)".format(k) } ?: "") } ?: "-"}; $verdict; range: $rangeNote; offset: $offsetNote",
        )
        return row
    }

    private fun send(client: Subsonic, mediaId: String, mediaType: String, body: RequestBody): Decision {
        val query = client.params + mapOf("mediaId" to mediaId, "mediaType" to mediaType)
        val wire = RetrofitClient(client).retrofit.create(EXT008Wire::class.java)
        wire.decide("getTranscodeDecision", query, body).execute().let { response ->
            val raw = (if (response.isSuccessful) response.body() else response.errorBody())?.use { it.string() }.orEmpty()
            return Decision(response.code(), response.headers()["Content-Type"], raw)
        }
    }

    /** The answer in one line without a value that could be a secret: status, content type, envelope status, code. */
    private fun shape(d: Decision): String =
        "HTTP ${d.status}, ${d.contentType ?: "no content type"}, envelope ${d.envelopeStatus ?: "none"}" +
            (d.errorCode?.let { ", error code $it" } ?: "") +
            (if (d.node != null) ", canDirectPlay=${d.canDirectPlay} canTranscode=${d.canTranscode} errorReason='${d.errorReason}'" else "") +
            (if (d.json == null) ", body ${d.text.take(80).replace(Regex("\\s+"), " ")}" else "")

    private fun liveRestUrl(): String = sut.baseUrl.trimEnd('/') + "/rest/"

    private fun streamUrl(liveRest: String, params: Map<String, String>, id: String, transcodeParams: String, offset: Int): String {
        val builder = (liveRest + "getTranscodeStream").toHttpUrl().newBuilder()
        params.forEach { (name, value) -> builder.addQueryParameter(name, value) }
        builder.addQueryParameter("mediaId", id)
        builder.addQueryParameter("mediaType", "song")
        builder.addQueryParameter("transcodeParams", transcodeParams)
        if (offset > 0) builder.addQueryParameter("offset", offset.toString())
        return builder.build().toString()
    }

    // ---- verdicts ------------------------------------------------------------------------------------------------

    /** Whether the stream agrees with what the decision said it would be. */
    private fun streamVerdict(decision: Decision, source: Source, song: Child, stream: Answer): String {
        if (stream.status == 0) return "no answer (${stream.failure})"
        if (stream.status !in 200..299) return "refused: HTTP ${stream.status}"
        if (!stream.isMedia) return "not audio: ${stream.container}"
        val said = if (decision.canDirectPlay) decision.source.field("codec") else decision.target.field("codec")
        val expectedContainer = containerFor(said)
        val head = if (decision.canDirectPlay) "direct play" else "transcode"
        val length = stream.headers["Content-Length"]?.let { "length $it" } ?: "no length (${stream.headers["Transfer-Encoding"] ?: "no Transfer-Encoding"})"
        val ranges = "Accept-Ranges ${stream.headers["Accept-Ranges"] ?: "-"}"
        val same = expectedContainer == null || stream.container in expectedContainer
        val agreement = if (same) "matches the decision ($said)" else "DIFFERS from the decision (said $said, bytes are ${stream.container})"
        val fileIs = if (decision.canDirectPlay && stream.container != source.label) "; source file is ${source.label}, bytes are ${stream.container}" else ""
        return "$head: ${stream.container}, $length, $ranges, $agreement$fileIs"
    }

    private fun containerFor(codec: String): Set<String>? = when (codec.lowercase()) {
        "flac" -> setOf("flac")
        "mp3" -> setOf("mp3")
        "opus" -> setOf("ogg-opus")
        "vorbis" -> setOf("ogg-vorbis")
        "aac" -> setOf("aac-adts", "mp4")
        else -> null
    }

    private fun rangeVerdict(plain: Answer, got: Answer, start: Int): String = when {
        got.status == 0 -> "no answer (${got.failure})"
        got.status == 206 -> "honoured: 206 ${got.headers["Content-Range"] ?: "without Content-Range"}"
        got.status == 200 -> "ignored: 200 with ${got.received} of ${plain.received} bytes"
        got.status == 416 -> "refused: 416"
        else -> "HTTP ${got.status}"
    }

    private fun offsetVerdict(plain: Answer, got: Answer): String {
        if (got.status == 0) return "no answer (${got.failure})"
        if (got.status !in 200..299) return "HTTP ${got.status}"
        if (!got.isMedia) return "not audio: ${got.container}"
        val share = got.received.toDouble() / plain.received.coerceAtLeast(1)
        val percent = "%.0f".format(share * 100)
        return when {
            got.sha256 == plain.sha256 -> "ignored: identical to the plain answer"
            share < 0.97 -> "honoured: ${got.received} of ${plain.received} bytes ($percent%)"
            else -> "ignored: ${got.received} of ${plain.received} bytes ($percent%, not shorter)"
        }
    }

    // ---- sources -------------------------------------------------------------------------------------------------

    private fun songFor(client: Subsonic, source: Source): Child {
        for (title in source.titles) {
            val response = client.searchingClient.search3(title, 20, 0, 0, 0, 0, 0).execute()
            if (!response.isSuccessful) continue
            val found = response.body()?.subsonicResponse?.searchResult3?.songs.orEmpty().firstOrNull { it.title == title }
            if (found != null) return found
        }
        SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "no ${source.label} song of the dataset (${source.titles.joinToString()}) is on ${sut.name}: load the dataset (tools/api-compat)")
    }

    // ---- output --------------------------------------------------------------------------------------------------

    private fun writeTsv(rows: List<Row>) {
        val folder = File(System.getProperty("user.dir"), "build/ext008").apply { mkdirs() }
        val file = File(folder, "${sut.name}-$variant.tsv")
        val lines = ArrayList<String>()
        lines += TSV_COLUMNS.joinToString("\t")
        for (row in rows) {
            val d = row.decision
            val s = d.source
            val t = d.target
            val a = row.stream
            lines += listOf(
                sut.name, variant, row.client, if (row.limit == 0) "none" else row.limit.toString(), row.source,
                d.status.toString(), d.canDirectPlay.toString(), d.canTranscode.toString(), if (d.params != null) "yes" else "no",
                d.reasons, d.errorReason,
                s.field("container"), s.field("codec"), s.field("audioBitrate"), s.field("audioChannels"), s.field("audioSamplerate"), s.field("audioBitdepth"),
                t.field("container"), t.field("codec"), t.field("audioBitrate"), t.field("audioChannels"), t.field("audioSamplerate"), t.field("audioBitdepth"),
                row.how,
                a?.status?.toString() ?: "-", a?.headers?.get("Content-Type") ?: "-", a?.headers?.get("Content-Length") ?: "-",
                a?.headers?.get("Transfer-Encoding") ?: "-", a?.headers?.get("Accept-Ranges") ?: "-", a?.container ?: "-", a?.received?.toString() ?: "-",
                row.verdict, row.rangeNote, row.offsetNote,
            ).joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ') }
        }
        file.writeText(lines.joinToString("\n") + "\n")
        println("EXT-008 measure: ${sut.name} ${rows.size} rows written to build/ext008/${file.name}")
    }

    /** Header-only fixture of a media answer, written only when the run records (`-PserverRecord=true`). */
    private fun writeStreamFixture(operation: String, scenario: String, url: String, answer: Answer, expected: String) {
        if (!sut.recording || answer.status !in 100..599) return
        val live = sut.baseUrl.toHttpUrl()
        val sanitizer = Sanitizer.forServer(live, LiveRoute.secretsOf(sut))
        val target = RecordingTarget(
            server = LiveRoute.fixtureFolderName(sut),
            serverVersion = LiveRoute.fixtureVersion(sut),
            imageDigest = LiveRoute.imageDigest(sut.name) ?: throw IllegalStateException("No pinned image digest for ${sut.name} in tools/api-compat/servers/${sut.name}/versions.env"),
            recordedAt = LocalDate.now(),
        )
        val writer = FixtureWriter(RecordingSwitch.defaultOutputRoot())
        val parsed = url.toHttpUrl()
        val raw = RawExchange(
            RawRequest("GET", parsed.encodedPath, parsed.encodedQuery),
            RawResponse(answer.status, answer.headers.map { it.first to it.second }, answer.bytes),
        )
        val clean = sanitizer.sanitize(raw)
        val framing = answer.headers.filter { it.first.lowercase() in FRAMING_HEADERS }.map { it.first to it.second }
        val headers = (clean.headers + framing).sortedBy { it.first.lowercase() }
        val body: SanitizedBody = if (answer.isMedia || answer.status == 206) {
            SanitizedBody.Binary(Sanitizer.hexOf(answer.bytes.copyOf(minOf(40, answer.received))), answer.sha256, answer.received.toLong())
        } else {
            clean.body
        }
        val exchange = SanitizedExchange(clean.operation, clean.method, clean.path, clean.query, clean.form, clean.status, headers, body)
        // A measurement replaces an older one of the same name (the writer would keep the old description).
        writer.fileFor(target, operation, scenario).delete()
        writer.write(target, scenario, exchange, FixtureDescription(expected, "Endpoints/${if (operation == "stream") "stream" else "getTranscodeStream"}.md"))
    }

    private companion object {
        const val CAP = 4 * 1024 * 1024

        /** The limits in bits per second (the specification's unit); 0 sends none. */
        val LIMITS = listOf(0, 128000, 48000)

        /** The offset asked for, in seconds: a third of the 30-second sources. */
        const val OFFSET_SECONDS = 10

        val FRAMING_HEADERS = setOf("content-length", "transfer-encoding", "content-encoding")

        val TSV_COLUMNS = listOf(
            "server", "variant", "client", "limit_bps", "source", "http", "canDirectPlay", "canTranscode", "transcodeParams",
            "transcodeReason", "errorReason",
            "src_container", "src_codec", "src_bitrate", "src_channels", "src_samplerate", "src_bitdepth",
            "dst_container", "dst_codec", "dst_bitrate", "dst_channels", "dst_samplerate", "dst_bitdepth",
            "stream_via", "stream_http", "content_type", "content_length", "transfer_encoding", "accept_ranges", "container", "bytes",
            "verdict", "range", "offset",
        )

        val MEDIA_CONTAINERS = setOf("mp3", "flac", "ogg-vorbis", "ogg-opus", "aac-adts", "mp4", "wav", "wma")

        fun sha256Of(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        /** The container of the first bytes of an answer (the same rules as `MEDIA005StreamMeasurement`, which keeps its copy private). */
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
