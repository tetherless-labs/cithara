@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.testutil.subsonic

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import okio.Buffer
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * A mockwebserver3 [Dispatcher] that answers each request with a [Fixture], chosen by operation
 * and scenario. Set it on a server with `mock.dispatcher = FixtureDispatcher(...)`.
 *
 * Routing: a request to `.../rest/<operation>` or `.../rest/<operation>.view` is answered by the
 * fixture of that operation. When one operation has several fixtures (scenarios), [select] picks
 * the scenario to serve; without a selection the answer is an error, never a silent default.
 *
 * Errors are explicit HTTP answers whose plain-text body names the operation (never the query
 * string, which carries credentials):
 * - no fixture for the operation: **404**, "No fixture for operation 'x'. Operations with fixtures: ...";
 * - several scenarios and none selected: **409**, naming the operation and its scenarios.
 *
 * Caching headers of the recorded answer (`Cache-Control`, `Expires`, `Pragma`, `ETag`,
 * `Last-Modified`, `Age`) are stripped, so that OkHttp's cache cannot answer a replay;
 * `keepCachingHeaders = true` keeps them for a test of caching. Transport headers
 * (`Content-Length`, `Content-Encoding`, `Transfer-Encoding`, `Connection`, `Keep-Alive`) are
 * always dropped, because the body is replayed decoded and the server sets its own length.
 * A binary fixture is replayed with its recorded first bytes as the whole body.
 *
 * The dispatcher is safe to use from the server's threads and the test's thread.
 */
class FixtureDispatcher(
    fixtures: Collection<Fixture> = emptyList(),
    private val keepCachingHeaders: Boolean = false,
) : Dispatcher() {

    private val byOperation = ConcurrentHashMap<String, MutableMap<String, Fixture>>()
    private val selected = ConcurrentHashMap<String, String>()
    private val servedIds: MutableList<String> = Collections.synchronizedList(ArrayList())
    private val unmatchedNames: MutableList<String> = Collections.synchronizedList(ArrayList())

    init {
        fixtures.forEach { add(it) }
    }

    /** Registers [fixture]. Two fixtures with the same id are a mistake and throw. */
    fun add(fixture: Fixture): FixtureDispatcher {
        val scenarios = byOperation.getOrPut(fixture.metadata.operation) { Collections.synchronizedMap(LinkedHashMap()) }
        synchronized(scenarios) {
            require(fixture.metadata.scenario !in scenarios) { "Fixture ${fixture.id} is already registered" }
            scenarios[fixture.metadata.scenario] = fixture
        }
        return this
    }

    /** Loads `<server>-<serverVersion>/<operation>/<scenario>.json` with [FixtureLoader] and registers it. */
    fun add(server: String, serverVersion: String, operation: String, scenario: String): FixtureDispatcher =
        add(FixtureLoader.load(server, serverVersion, operation, scenario))

    /** Serves [scenario] for [operation] from now on. Throws when no such fixture is registered. */
    fun select(operation: String, scenario: String): FixtureDispatcher {
        val known = byOperation[operation]?.keys?.toList().orEmpty()
        require(scenario in known) {
            "No fixture for operation '$operation' with scenario '$scenario'. Registered scenarios: ${known.ifEmpty { listOf("none") }.joinToString()}"
        }
        selected[operation] = scenario
        return this
    }

    /** The ids ([Fixture.id]) of the fixtures served so far, in order, repeats included. */
    val served: List<String> get() = synchronized(servedIds) { servedIds.toList() }

    /** The operation (or, for a path outside /rest/, the path) of each request answered with an error, in order. */
    val unmatched: List<String> get() = synchronized(unmatchedNames) { unmatchedNames.toList() }

    /** The ids of registered fixtures that were never served. */
    val neverServed: List<String>
        get() {
            val done = served.toSet()
            return byOperation.values.flatMap { it.values }.map { it.id }.filter { it !in done }.sorted()
        }

    override fun dispatch(request: RecordedRequest): MockResponse {
        val path = request.requestUrl?.encodedPath ?: request.path.orEmpty().substringBefore('?')
        val segments = path.split('/').filter { it.isNotEmpty() }
        val operation = segments.lastOrNull()?.removeSuffix(".view")
        if (operation == null || segments.size < 2 || segments[segments.size - 2] != "rest") {
            unmatchedNames += path
            return error(404, "No fixture serves path '$path': not a /rest/<operation> request.")
        }
        val scenarios = byOperation[operation]
        if (scenarios.isNullOrEmpty()) {
            unmatchedNames += operation
            val known = byOperation.keys.sorted().ifEmpty { listOf("none") }
            return error(404, "No fixture for operation '$operation'. Operations with fixtures: ${known.joinToString()}.")
        }
        val fixture = synchronized(scenarios) {
            selected[operation]?.let { scenarios[it] } ?: scenarios.values.singleOrNull()
        }
        if (fixture == null) {
            unmatchedNames += operation
            return error(
                409,
                "Operation '$operation' has several fixtures (${synchronized(scenarios) { scenarios.keys.toList() }.joinToString()}) " +
                    "and none is selected: call select(\"$operation\", <scenario>).",
            )
        }
        servedIds += fixture.id
        return respond(fixture)
    }

    private fun respond(fixture: Fixture): MockResponse {
        val response = fixture.response
        val builder = MockResponse.Builder().code(response.status)
        for ((name, value) in response.headers) {
            val lower = name.lowercase()
            if (lower in TRANSPORT_HEADERS) continue
            if (!keepCachingHeaders && lower in CACHING_HEADERS) continue
            builder.addHeader(name, value)
        }
        val body = Buffer()
        body.write(response.binary?.firstBytes ?: response.body)
        return builder.body(body).build()
    }

    private fun error(code: Int, message: String): MockResponse =
        MockResponse.Builder()
            .code(code)
            .addHeader("Content-Type", "text/plain; charset=utf-8")
            .body(message)
            .build()

    private companion object {
        val CACHING_HEADERS = setOf("cache-control", "expires", "pragma", "etag", "last-modified", "age")
        val TRANSPORT_HEADERS = setOf("content-length", "content-encoding", "transfer-encoding", "connection", "keep-alive")
    }
}
