@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.testutil.subsonic

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * How recording is switched on, and where fixtures land (TEST-004).
 *
 * Recording is switched on by the Gradle property `-PserverRecord=true`, which `app/build.gradle`
 * (INTEG-001) hands to the gated tests as the system property [PROPERTY]. That wiring exists only
 * for a run of the gated package (`-PserverIt=<server>`), so a plain unit-test run never records.
 * Integration suites run through the [RecordingDispatcher] in every run and never skip because
 * recording is off: it forwards in any case and writes only when this switch is on
 * (`-PserverRecord=true`). The fixtures are written into [defaultOutputRoot], the source tree
 * `app/src/test/resources/subsonic/`, unless the caller gives another folder (the unit tests give a
 * temporary one and never write into the source tree).
 */
object RecordingSwitch {
    /** The system property that `-PserverRecord=true` sets (`cithara.serverIt.record`). */
    const val PROPERTY = "cithara.serverIt.record"

    /** Whether recording is on: [PROPERTY] is `true`. [read] is the property lookup (a test gives its own). */
    fun isEnabled(read: (String) -> String? = System::getProperty): Boolean = read(PROPERTY) == "true"

    /**
     * The source-tree folder of the fixtures: `src/test/resources/subsonic` of the module the test
     * runs in (Gradle runs unit tests with the module folder, `app/`, as working directory).
     */
    fun defaultOutputRoot(): File = File(System.getProperty("user.dir"), "src/test/resources/subsonic")
}

/**
 * A mockwebserver3 [Dispatcher] that forwards each request Cithara sends to a live server and
 * records the exchange as a fixture (TEST-004). Point Cithara's client at the mock server that has
 * this dispatcher; no production seam is needed.
 *
 * ```
 * val live = "http://127.0.0.1:4601".toHttpUrl()
 * val secrets = Secrets(user = ..., password = ...)           // read from the secrets file, never printed
 * val recorder = RecordingDispatcher(live, RecordingTarget("navidrome", "0.64.2", digest), Sanitizer.forServer(live, secrets))
 * mock.dispatcher = recorder
 * recorder.scenario("getAlbum", "multi-disc")                  // the fixture's name; default "ok"
 * recorder.describe("getAlbum", "multi-disc", expected = "...", specRef = "Endpoints/getAlbum.md")
 * // ... drive the real client against mock.url("/") ...
 * recorder.assertNoProblems()
 * ```
 *
 * - The client gets the live answer unchanged (status, headers, body), except that the transport
 *   headers are the mock server's own and that a `Location` header pointing at the live server is
 *   rewritten to the mock server, so that a redirect keeps passing through the recorder.
 * - The request is forwarded with its method, path, query, form body and headers (not `Host`,
 *   `Accept-Encoding`, `Content-Length`, `Connection`). Redirects are not followed here: the client
 *   sees them. The live base URL's path is not added: the client's base URL carries the same one.
 * - Only `.../rest/<operation>[.view]` is captured. Other requests are forwarded and counted in
 *   [notCaptured] (their path, never the query).
 * - When recording is off ([RecordingSwitch.isEnabled] false) the dispatcher still forwards, but
 *   writes nothing. When it is on, each captured exchange is sanitised ([Sanitizer]) and written at
 *   once by [FixtureWriter]; a later exchange of the same operation and scenario replaces the file
 *   (the last one wins), keeping the hand-written `expected` and `specRef`.
 * - An operation with no [scenario] call is written as scenario `defaultScenario` (`ok`) by default. The integration
 *   suites' route ([com.gesaracino.cithara.servertest.support.LiveRoute]) sets `recordUnnamed = false`: such a request
 *   is still forwarded and answered, but nothing is written (an `ok` file holding an error answer would be taken as the
 *   baseline of the operation) and its operation name is kept in [unnamed].
 * - A failure to forward answers the client with **502** and a text naming the exception class; a
 *   failure to write is kept in [problems] and does not change the answer. Neither stores anything.
 * - The whole answer is held in memory, so a very long stream is not a good thing to record.
 *
 * Nothing in the messages, the [problems] or `toString` of the captured types holds a query or a
 * secret.
 */
class RecordingDispatcher(
    liveBaseUrl: HttpUrl,
    private val target: RecordingTarget,
    private val sanitizer: Sanitizer,
    outputRoot: File = RecordingSwitch.defaultOutputRoot(),
    private val recording: Boolean = RecordingSwitch.isEnabled(),
    private val defaultScenario: String = "ok",
    private val client: OkHttpClient = forwardingClient(),
    private val recordUnnamed: Boolean = true,
) : Dispatcher() {

    private val live: HttpUrl = liveBaseUrl
    private val liveOrigin: String = live.newBuilder().encodedPath("/").query(null).fragment(null).build().toString().trimEnd('/')
    private val writer = FixtureWriter(outputRoot)
    private val scenarios = ConcurrentHashMap<String, String>()
    private val descriptions = ConcurrentHashMap<String, FixtureDescription>()
    private val writtenFiles: MutableList<File> = Collections.synchronizedList(ArrayList())
    private val problemList: MutableList<String> = Collections.synchronizedList(ArrayList())
    private val notCapturedPaths: MutableList<String> = Collections.synchronizedList(ArrayList())
    private val unnamedOperations: MutableList<String> = Collections.synchronizedList(ArrayList())
    private val writeLock = Any()

    /** Names the scenario under which the next exchanges of [operation] are written. */
    fun scenario(operation: String, scenario: String): RecordingDispatcher = apply { scenarios[operation] = scenario }

    /** The hand-written `expected` and `specRef` of a fixture that does not exist yet (an existing one keeps its own). */
    fun describe(operation: String, scenario: String, expected: String, specRef: String): RecordingDispatcher =
        apply { descriptions["$operation/$scenario"] = FixtureDescription(expected, specRef) }

    /** The fixture files written so far, in order (a re-written file appears again). */
    val written: List<File> get() = synchronized(writtenFiles) { writtenFiles.toList() }

    /** What went wrong, one line each: the operation and the exception class and message (never a value). */
    val problems: List<String> get() = synchronized(problemList) { problemList.toList() }

    /** The paths (no query) of the forwarded requests that are not `/rest/<operation>` and so were not captured. */
    val notCaptured: List<String> get() = synchronized(notCapturedPaths) { notCapturedPaths.toList() }

    /**
     * The operation names (never a query), one per request, of the requests that were forwarded and answered but not
     * written because the operation had no [scenario] and `recordUnnamed` is false. Filled only while recording.
     */
    val unnamed: List<String> get() = synchronized(unnamedOperations) { unnamedOperations.toList() }

    /** Fails when forwarding or writing failed. */
    fun assertNoProblems() {
        val list = problems
        check(list.isEmpty()) { "The recorder had ${list.size} problem(s): ${list.joinToString("; ")}" }
    }

    override fun dispatch(request: RecordedRequest): MockResponse {
        val url = request.requestUrl ?: return text(400, "The recording proxy could not read the request URL.")
        val method = request.method ?: return text(400, "The recording proxy could not read the request method.")
        val operation = Sanitizer.operationOf(url.encodedPath)
        val formBody = formBodyOf(request)

        val forwarded = try {
            forward(request, method, url)
        } catch (e: IOException) {
            problemList += "${operation ?: "(not an operation)"}: could not reach the live server (${e::class.simpleName})"
            return text(502, "The recording proxy could not reach the live server (${e::class.simpleName}).")
        }

        if (operation == null) {
            notCapturedPaths += url.encodedPath
        } else {
            capture(operation, RawExchange(RawRequest(method, url.encodedPath, url.encodedQuery, formBody), forwarded))
        }
        return answer(forwarded, url)
    }

    private fun forward(request: RecordedRequest, method: String, url: HttpUrl): RawResponse {
        val liveUrl = live.newBuilder().encodedPath(url.encodedPath).encodedQuery(url.encodedQuery).build()
        val builder = Request.Builder().url(liveUrl)
        for ((name, value) in request.headers) {
            if (name.lowercase() !in NOT_FORWARDED) builder.addHeader(name, value)
        }
        val bytes = request.body.snapshot().toByteArray()
        val body = if (method == "GET" || method == "HEAD") null
        else bytes.toRequestBody(request.headers["Content-Type"]?.toMediaTypeOrNull())
        builder.method(method, body)
        client.newCall(builder.build()).execute().use { response ->
            val headers = response.headers.map { it.first to it.second }
            return RawResponse(response.code, headers, response.body.bytes())
        }
    }

    private fun capture(operation: String, exchange: RawExchange) {
        if (!recording) return
        val named = scenarios[operation]
        if (named == null && !recordUnnamed) {
            unnamedOperations += operation
            return
        }
        val scenario = named ?: defaultScenario
        try {
            val sanitized = sanitizer.sanitize(exchange)
            val file = synchronized(writeLock) {
                writer.write(target, scenario, sanitized, descriptions["$operation/$scenario"])
            }
            writtenFiles += file
        } catch (e: Exception) {
            // Messages of the writer and the loader name a field or a file, never a value.
            problemList += "$operation/$scenario: ${e::class.simpleName}: ${e.message}"
        }
    }

    private fun answer(live: RawResponse, requestUrl: HttpUrl): MockResponse {
        val builder = MockResponse.Builder().code(live.status)
        for ((name, value) in live.headers) {
            val lower = name.lowercase()
            if (lower in TRANSPORT_HEADERS) continue
            val shown = if (lower == "location" && value.startsWith(liveOrigin)) ownOrigin(requestUrl) + value.removePrefix(liveOrigin) else value
            builder.addHeader(name, shown)
        }
        val body = Buffer()
        body.write(live.body)
        return builder.body(body).build()
    }

    private fun ownOrigin(requestUrl: HttpUrl): String =
        requestUrl.newBuilder().encodedPath("/").query(null).fragment(null).build().toString().trimEnd('/')

    private fun formBodyOf(request: RecordedRequest): String? {
        val isForm = request.headers["Content-Type"]?.startsWith("application/x-www-form-urlencoded") == true
        return if (isForm) request.body.snapshot().utf8() else null
    }

    private fun text(code: Int, message: String): MockResponse =
        MockResponse.Builder().code(code).addHeader("Content-Type", "text/plain; charset=utf-8").body(message).build()

    companion object {
        private val NOT_FORWARDED = setOf(
            "host", "accept-encoding", "content-length", "connection", "keep-alive", "transfer-encoding",
            "expect", "upgrade", "proxy-connection", "te", "trailer",
        )
        private val TRANSPORT_HEADERS = setOf("content-length", "content-encoding", "transfer-encoding", "connection", "keep-alive")

        /** The client that talks to the live server: no redirects followed, no retries, no cache, generous timeouts. */
        fun forwardingClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
    }
}
