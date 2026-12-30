@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.support

import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.testutil.subsonic.FixtureDescription
import com.gesaracino.cithara.testutil.subsonic.RecordingDispatcher
import com.gesaracino.cithara.testutil.subsonic.RecordingSwitch
import com.gesaracino.cithara.testutil.subsonic.RecordingTarget
import com.gesaracino.cithara.testutil.subsonic.Sanitizer
import com.gesaracino.cithara.testutil.subsonic.Secrets
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ConnectionPool
import okhttp3.ExperimentalOkHttpApi
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit

/**
 * The route every integration suite sends its requests through (INTEG-020, for every later suite):
 *
 * ```
 * Cithara's real client  ->  MockWebServer on 127.0.0.1 (random port)  ->  RecordingDispatcher  ->  the live server
 * ```
 *
 * The dispatcher forwards each request unchanged and gives the client the live answer unchanged. When the run was
 * started with `-PserverRecord=true` it also writes each exchange as a sanitised fixture (TEST-004); otherwise it
 * only forwards. A suite never skips because recording is off.
 *
 * One rule per class, nothing else to declare (it holds the [SkipLedger] as its outermost rule, the client rule
 * of `SubsonicClientRule` for the set-up and tear-down of the connectivity shadow, the cache and the log level, and
 * the mock server):
 *
 * ```
 * private val sut = ServerUnderTest.current()
 *
 * @get:Rule
 * val live = LiveRoute(sut)
 *
 * @Test
 * fun pingWorks() {
 *     val account = sut.assumeAccount(AccountRole.USER)
 *     live.scenario("ping", "ok", expected = "ok with the server's type and version", specRef = "Endpoints/ping.md")
 *     val response = live.client(account).systemClient.ping().execute()
 *     ...
 * }
 * ```
 *
 * - **Clients**: [client] (a role, or a [ServerUnderTest.Account]) and [server] build the same objects as
 *   `ServerUnderTest.server(account)` and `SubsonicClientRule.client(server)` would, but with the address of the mock server. The address keeps
 *   the path of the live one (Nextcloud Music: `/index.php/apps/music/subsonic`). They never write to the preferences,
 *   so the stale bindings of `ActiveServer` and `NetworkGraph` to the first Robolectric application (follow-up FU-19)
 *   cannot reach a case. Do not call `SubsonicClientRule.signIn` through [clientRule] in a suite: it writes the
 *   preferences, and after a token sign-in a second `signIn(lowSecurity = true)` keeps the old token and salt
 *   (follow-up FU-39), and `MusicUtil` memoises its URL transport for a second. A case that needs the production
 *   sign-in path uses `SystemRepository.checkUserCredential(clients, address, saved, callback)`, which saves nothing.
 * - **Scenario**: [scenario] names the fixture the next exchanges of one operation are written under, with the
 *   hand-written `expected` and `specRef`. The last call for an operation wins, so call it before each request.
 *   **A request whose operation got no call is forwarded and answered but not written** (it would be an `ok` file
 *   holding whatever the server answered, for example an unknown-id error, and `LibraryRemoteContractTest` takes `ok` as
 *   the baseline of an operation). While recording, the rule prints one line per case, `INTEG-LR not recorded (no
 *   scenario named): <operation> x<count>, ... [<case>]` (names and counts only, never a query), so the suite author
 *   sees what was left out; name the scenario with a call to [scenario] before the request to record it.
 * - **Raw requests**: [get] sends a GET that the client would not send (a missing parameter, no credentials, `apiKey`,
 *   a plain `p`) through the same route.
 * - **Problems**: when the case passes, the rule fails it if the recorder had a problem (an unreachable live server, a
 *   fixture that could not be written: [RecordingDispatcher.assertNoProblems]).
 * - **Media and long requests**: the whole answer is held in memory, so a binary answer (`stream`, `getCoverArt`)
 *   passes unchanged and is recorded as its first bytes, its SHA-256 and its length, never the bytes. The forwarding
 *   read timeout is 120 s, so a slow scan or a long download is not cut by the route.
 *
 * **FU-51** (`SanitizerTest` timed out once after 10 s on an exchange client, mock server, forwarding OkHttp, server):
 * the forwarding client of [RecordingDispatcher.forwardingClient] keeps connections in a pool and does not retry. A
 * server that closes an idle connection just as the pool reuses it then fails (or stalls on a half-closed socket)
 * with nothing to retry it. [forwardingClient] here keeps no idle connection (every forward opens its own: the
 * servers are on 127.0.0.1, so it costs nothing), retries once on a connection failure, speaks HTTP/1.1 only, and has
 * a connect timeout of 10 s, a read timeout of 120 s and no call timeout.
 *
 * Secrets: the sanitiser knows the user name and secret of every account of the secrets file. Nothing here prints
 * an address, a query or a secret.
 *
 * @param sut the server under test
 * @param liveBaseUrl the address the recorder forwards to (the server's own, except in a self-test of the route)
 * @param recording whether to write fixtures (the gate's `-PserverRecord=true`, except in a self-test)
 * @param outputRoot where fixtures go: the source tree's `app/src/test/resources/subsonic` unless a self-test gives a folder
 * @param withLedger false when the class declares its own [SkipLedger]
 * @param forwardingClient the client that talks to the live server
 */
class LiveRoute(
    private val sut: ServerUnderTest = ServerUnderTest.current(),
    private val liveBaseUrl: String = sut.baseUrl,
    private val recording: Boolean = sut.recording,
    private val outputRoot: () -> File = RecordingSwitch::defaultOutputRoot,
    private val withLedger: Boolean = true,
    private val forwardingClient: OkHttpClient = forwardingClient(),
) : TestRule {

    private var mock = MockWebServer()
    private var dispatcher: RecordingDispatcher? = null
    private var mockBase: String? = null
    private var mockPort = 0

    /** One listener of the route and how many of its requests [takeRequests] has handed out (a refusal ends one and opens the next). */
    private class Listener(val server: MockWebServer, var taken: Int = 0)

    private val listeners = ArrayList<Listener>()
    private var refusing = false

    @Volatile
    private var answerFault: AnswerFault? = null
    private val replaced = java.util.concurrent.atomic.AtomicInteger()

    @Volatile
    private var injection: Injection? = null
    private val injected = java.util.concurrent.atomic.AtomicInteger()

    /** The client rule of the route (connectivity, cache, log level); its base URL is the mock server's. */
    val clientRule: SubsonicClientRule = SubsonicClientRule({ baseUrl })

    /** The address a client of this route uses (the mock server's, with the live path); only while a case runs. */
    val baseUrl: String
        get() = checkNotNull(mockBase) { "The route is not running: use it as a @Rule and call it from a case" }

    /** The recorder of this case. */
    val recorder: RecordingDispatcher
        get() = checkNotNull(dispatcher) { "The route is not running: use it as a @Rule and call it from a case" }

    /** Requests that reached the mock server in this case, whatever they were. */
    val requestCount: Int get() = synchronized(listeners) { listeners.sumOf { it.server.requestCount } }

    /**
     * The requests that reached the route since the last call (or the start of the case), oldest first, as the
     * client or [get] sent them: for `RequestAssertions.of(request)` on what Cithara put on the wire. A request
     * line carries the credentials: never put one in a message.
     */
    fun takeRequests(): List<RecordedRequest> = synchronized(listeners) {
        val taken = ArrayList<RecordedRequest>()
        for (listener in listeners) {
            val total = listener.server.requestCount
            repeat(total - listener.taken) {
                taken += listener.server.takeRequest(5, TimeUnit.SECONDS) ?: throw AssertionError("a request was counted but not recorded")
            }
            listener.taken = total
        }
        taken
    }

    // ---- fault injection (INTEG-027 and later; off unless a case switches it on) ---------------------------------

    /**
     * Fault: connections are refused. The route stops listening on its port, so a request is refused by the
     * operating system and **nothing reaches the live server** (the client's failure happens before it dispatches
     * anything). [acceptConnections] listens on the same port again. Requests refused while the route is down are
     * not counted: they never reached it.
     */
    fun refuseConnections() {
        check(!refusing) { "connections are already refused" }
        refusing = true
        mock.shutdown()
    }

    /** Ends [refuseConnections]: the route listens on its port again, with the same dispatcher. */
    fun acceptConnections() {
        check(refusing) { "connections are not refused" }
        val next = MockWebServer()
        next.dispatcher = mock.dispatcher
        next.start(InetAddress.getByName("127.0.0.1"), mockPort)
        synchronized(listeners) { listeners += Listener(next) }
        mock = next
        refusing = false
    }

    /**
     * Fault: the live server answers, the client does not get its answer. For each request of one of [operations]
     * (wire names), up to [times] of them, the route forwards it to the live server (which applies it) and then
     * hands the client an HTTP [status] with a short plain-text body and no Subsonic envelope, as a gateway that
     * timed out does. The recorder still records what the live server really answered. [clearFaults] ends it.
     */
    @JvmOverloads
    fun replaceAnswers(operations: Set<String>, times: Int = Int.MAX_VALUE, status: Int = 504) {
        require(operations.isNotEmpty() && times > 0 && status in 400..599)
        answerFault = AnswerFault(operations, status, java.util.concurrent.atomic.AtomicInteger(times))
        installFaultDispatcher()
    }

    /**
     * Fault: the route answers for the live server. For each request of one of [operations] (wire names), up to
     * [times] of them, the route does NOT forward it: the live server never sees it, and the client gets the given
     * HTTP [status] with [body] and, when [contentType] is not null, that `Content-Type`. It stands for a reverse
     * proxy or gateway in front of the server, or for a server-side failure shape (a 404 page, a 502, an error 0
     * body). Requests of other operations are forwarded as usual. [injectedAnswers] counts the answers given;
     * [clearFaults] ends it.
     */
    @JvmOverloads
    fun answerWith(operations: Set<String>, status: Int, contentType: String?, body: String, times: Int = Int.MAX_VALUE) {
        require(operations.isNotEmpty() && times > 0 && status in 100..599)
        injection = Injection(operations, status, contentType, body, java.util.concurrent.atomic.AtomicInteger(times))
        installFaultDispatcher()
    }

    /** How many answers [answerWith] has given in this case. */
    val injectedAnswers: Int get() = injected.get()

    /**
     * Fault: the answer is late. Each request of one of [operations] (wire names) is forwarded to the live server at
     * once (which applies it) and its answer is then held back from the client until [releaseAnswers] (or [clearFaults],
     * or [maxHoldSeconds], whichever comes first). While it is held the client's call, and so the delivery pass that
     * made it, is still running: a case can act in that window. Off unless a case calls it. [heldAnswers] counts the
     * requests whose answer is being held (or was).
     */
    @JvmOverloads
    fun holdAnswers(operations: Set<String>, maxHoldSeconds: Long = 45) {
        require(operations.isNotEmpty() && maxHoldSeconds > 0)
        hold = Hold(operations, maxHoldSeconds)
        installFaultDispatcher()
    }

    /** How many answers [holdAnswers] has held so far in this case. */
    val heldAnswers: Int get() = hold?.arrived?.get() ?: heldBeforeRelease

    /** Lets the answers held by [holdAnswers] go to the client and ends the hold: later requests are answered at once. */
    fun releaseAnswers() {
        val current = hold ?: return
        heldBeforeRelease = current.arrived.get()
        hold = null
        current.release.countDown()
    }

    @Volatile
    private var heldBeforeRelease = 0

    @Volatile
    private var hold: Hold? = null

    private class Hold(val operations: Set<String>, val maxSeconds: Long) {
        val release = java.util.concurrent.CountDownLatch(1)
        val arrived = java.util.concurrent.atomic.AtomicInteger()
    }

    /** One dispatcher for the faults that act on the answer: it forwards, then replaces or holds the answer as asked. */
    private fun installFaultDispatcher() {
        val inner = recorder
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val fault = answerFault
                val operation = request.requestUrl?.pathSegments?.lastOrNull()
                val stand = injection
                if (stand != null && operation in stand.operations && stand.remaining.getAndDecrement() > 0) {
                    injected.incrementAndGet()
                    return MockResponse.Builder().code(stand.status).apply {
                        if (stand.contentType != null) addHeader("Content-Type", stand.contentType)
                    }.body(stand.body).build()
                }
                var answer: MockResponse? = null
                if (fault != null && operation in fault.operations && fault.remaining.getAndDecrement() > 0) {
                    inner.dispatch(request)
                    replaced.incrementAndGet()
                    answer = MockResponse.Builder().code(fault.status).addHeader("Content-Type", "text/plain").body("gateway timeout").build()
                }
                if (answer == null) answer = inner.dispatch(request)
                val held = hold
                if (held != null && operation in held.operations) {
                    held.arrived.incrementAndGet()
                    held.release.await(held.maxSeconds, TimeUnit.SECONDS)
                }
                return answer
            }
        }
    }

    /**
     * Passes every later answer through [change] before the client gets it, so that a case can note the status of an
     * answer, or translate an address in it that only the containers can resolve. [clearFaults] ends it.
     */
    fun changeAnswers(change: (RecordedRequest, MockResponse) -> MockResponse) {
        val inner = mock.dispatcher
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = change(request, inner.dispatch(request))
        }
    }

    /** How many answers [replaceAnswers] has replaced in this case. */
    val replacedAnswers: Int get() = replaced.get()

    /** Ends every fault: the route forwards and answers as it does by default. */
    fun clearFaults() {
        answerFault = null
        injection = null
        releaseAnswers()
        if (refusing) acceptConnections()
        dispatcher?.let { mock.dispatcher = it }
    }

    private class Injection(val operations: Set<String>, val status: Int, val contentType: String?, val body: String, val remaining: java.util.concurrent.atomic.AtomicInteger)

    private class AnswerFault(val operations: Set<String>, val status: Int, val remaining: java.util.concurrent.atomic.AtomicInteger)

    /** The [Server] for [account] whose address is the route's. [legacy] defaults to the account's `_AUTH`. Do not print it. */
    @JvmOverloads
    fun server(account: ServerUnderTest.Account, legacy: Boolean = account.legacy): Server =
        sut.server(account).copy(address = baseUrl, isLowSecurity = legacy)

    /** The real client of the account of [role] (the case is skipped as `sut.assumeAccount` says when there is none). */
    @JvmOverloads
    fun client(role: AccountRole, legacy: Boolean? = null): Subsonic {
        val account = sut.assumeAccount(role)
        return client(account, legacy ?: account.legacy)
    }

    /** The real client of [account], signing in with the Legacy (`p=enc:`) method when [legacy], else the token. */
    @JvmOverloads
    fun client(account: ServerUnderTest.Account, legacy: Boolean = account.legacy): Subsonic =
        clientRule.client(server(account, legacy))

    /** The client with [server]'s credentials, whose address is already the route's (see [server]). */
    fun client(server: Server): Subsonic = clientRule.client(server)

    /**
     * Names the fixture that the next exchanges of [operation] are written under, and gives its hand-written parts.
     * It writes nothing when recording is off. Returns the route for chaining.
     */
    @JvmOverloads
    fun scenario(
        operation: String,
        scenario: String,
        expected: String = FixtureDescription.EXPECTED_TO_WRITE,
        specRef: String = "Endpoints/$operation.md",
    ): LiveRoute = apply {
        recorder.scenario(operation, scenario).describe(operation, scenario, expected, specRef)
    }

    /**
     * A GET to `/rest/<operation>` that goes through the route. [query] is encoded here. Use it for what the
     * client never sends. Never put the result in a message: [RawAnswer.toString] shows the status only.
     */
    fun get(operation: String, query: List<Pair<String, String>> = emptyList()): RawAnswer {
        val url = baseUrl.toHttpUrl().newBuilder()
            .addPathSegment("rest")
            .addPathSegment(operation)
            .apply { query.forEach { (name, value) -> addQueryParameter(name, value) } }
            .build()
        rawClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
            return RawAnswer(response.code, response.header("Content-Type"), response.body.bytes())
        }
    }

    /** What a raw GET got: [bytes] for a media answer, [body] for the same bytes read as UTF-8 text. */
    class RawAnswer(val status: Int, val contentType: String?, val bytes: ByteArray) {
        val body: String by lazy { String(bytes, Charsets.UTF_8) }

        override fun toString(): String = "RawAnswer($status, ${bytes.size} bytes)"
    }

    private val rawClient: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private var caseName: String = "?"

    override fun apply(base: Statement, description: Description): Statement {
        val routed = object : Statement() {
            override fun evaluate() {
                caseName = "${description.testClass?.simpleName ?: description.className.substringAfterLast('.')}.${description.methodName}"
                start()
                try {
                    clientRule.apply(base, description).evaluate()
                } catch (t: Throwable) {
                    stop()
                    throw t
                }
                stop()
                recorder.assertNoProblems()
            }
        }
        return if (withLedger) SkipLedger().apply(routed, description) else routed
    }

    private fun start() {
        val live = liveBaseUrl.toHttpUrl()
        val secrets = secretsOf(sut)
        val target = RecordingTarget(
            server = fixtureFolderName(sut),
            serverVersion = fixtureVersion(sut),
            imageDigest = if (recording) {
                imageDigest(sut.name) ?: throw IllegalStateException("No pinned image digest for ${sut.name} in tools/api-compat/servers/${sut.name}/versions.env: a recording needs it")
            } else {
                PLACEHOLDER_DIGEST
            },
        )
        val recorder = RecordingDispatcher(
            liveBaseUrl = live,
            target = target,
            sanitizer = Sanitizer.forServer(live, secrets),
            outputRoot = outputRoot(),
            recording = recording,
            client = forwardingClient,
            recordUnnamed = false,
        )
        dispatcher = recorder
        mock.dispatcher = recorder
        val loopback = InetAddress.getByName("127.0.0.1")
        // MockWebServer enables SO_REUSEADDR only for an explicit port. Without it, Linux refuses to listen on the
        // port again (acceptConnections) while the connections that refuseConnections closed wait in TIME_WAIT.
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        mock.start(loopback, port)
        mockPort = mock.port
        synchronized(listeners) { listeners += Listener(mock) }
        // The address is spelled out: the mock server's own host name may be "localhost".
        mockBase = withPathOf(live, "http://127.0.0.1:${mock.port}/".toHttpUrl())
    }

    private fun stop() {
        releaseAnswers()
        reportUnnamed()
        try {
            mock.shutdown()
        } catch (_: Exception) {
            // A server that is already down is what the case wanted.
        }
    }

    /** One line per case: the operations (names and counts only) that were answered but not written for lack of a scenario. */
    private fun reportUnnamed() {
        val unnamed = dispatcher?.unnamed.orEmpty()
        if (unnamed.isEmpty()) return
        val counts = unnamed.groupingBy { it }.eachCount().entries.joinToString(", ") { "${it.key} x${it.value}" }
        println("INTEG-LR not recorded (no scenario named): $counts [$caseName]")
    }

    companion object {
        private const val PLACEHOLDER_DIGEST = "sha256:0000000000000000000000000000000000000000000000000000000000000000"

        /**
         * The client that talks to the live server (see FU-51 in the class description): no idle connection kept,
         * one retry on a connection failure, HTTP/1.1, connect 10 s, read 120 s, no call timeout, no redirect
         * followed (the Cithara client must see it), no cache.
         */
        fun forwardingClient(): OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .protocols(listOf(Protocol.HTTP_1_1))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS)
            .build()

        /** The mock server's origin with the path of [live] (a Nextcloud Music address has one). */
        private fun withPathOf(live: HttpUrl, mockRoot: HttpUrl): String =
            mockRoot.newBuilder().encodedPath(live.encodedPath).build().toString().trimEnd('/')

        /** The user and secret of every account: the sanitiser removes them wherever they appear. */
        internal fun secretsOf(sut: ServerUnderTest): Secrets {
            val accounts = sut.roles.mapNotNull { sut.account(it) }
            val primary = sut.account(AccountRole.USER) ?: accounts.firstOrNull()
            // The web password (`<ROLE>_WEB_PASSWORD`) of every account is masked too, the primary's included.
            val others = accounts.filter { it !== primary }.flatMap { listOf(it.user, it.secret) } +
                accounts.mapNotNull { it.webPassword }
            return Secrets(user = primary?.user, password = primary?.secret, others = others)
        }

        /** The folder name of the fixtures of a server: `navidrome`, `nextcloud-music` (not the gate's `nextcloud`). */
        internal fun fixtureFolderName(sut: ServerUnderTest): String =
            sut.expectations.displayName.lowercase().replace(' ', '-')

        /** `SERVER_VERSION` of the secrets file without its build suffix, else the version of the expectations. */
        internal fun fixtureVersion(sut: ServerUnderTest): String =
            sut.version?.substringBefore(' ')?.takeIf { it.isNotBlank() && !it.contains('/') } ?: sut.expectations.version

        /**
         * `sha256:<64 hex>` of the image pinned in `tools/api-compat/servers/<server>/versions.env`
         * (the line `<SERVER>_IMAGE=repo:tag@sha256:...`), or null when there is none.
         */
        internal fun imageDigest(server: String): String? {
            val root = repositoryRoot() ?: return null
            val file = File(root, "tools/api-compat/servers/$server/versions.env").takeIf { it.isFile } ?: return null
            val key = "${server.uppercase()}_IMAGE="
            val line = file.readLines().firstOrNull { it.startsWith(key) } ?: return null
            return Regex("@(sha256:[0-9a-f]{64})").find(line)?.groupValues?.get(1)
        }

        private fun repositoryRoot(): File? {
            var dir: File? = File(System.getProperty("user.dir")).absoluteFile
            while (dir != null) {
                if (File(dir, "tools/api-compat/servers").isDirectory) return dir
                dir = dir.parentFile
            }
            return null
        }
    }
}
