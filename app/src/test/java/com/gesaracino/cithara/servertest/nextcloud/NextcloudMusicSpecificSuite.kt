@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 (RecordedRequest) is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.nextcloud

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.interfaces.SystemCallback
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.SystemRepository
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servers.TokenSignIn
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.servertest.support.SkipCategory
import com.gesaracino.cithara.servertest.support.SkipLedger
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.SubsonicApiException
import com.gesaracino.cithara.subsonic.auth.PasswordConsentListener
import com.gesaracino.cithara.subsonic.auth.SignInMethod
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.media.MediaUrlFactory
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.ui.adapter.AlbumTrackRows
import com.gesaracino.cithara.ui.server.ServerStatus
import com.gesaracino.cithara.ui.server.SignInHint
import com.gesaracino.cithara.ui.server.SystemServerConnectionChecker
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.ConnectionPool
import okhttp3.ExperimentalOkHttpApi
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * INTEG-034: what the assessment says of Nextcloud Music (the Music app 3.3.1 on Nextcloud 34), run against the live
 * server and kept as regression tests (evidence `docs/api/evidence/server-nextcloud-music.md` sections 2 to 10 and 12;
 * findings F-01, F-13 and F-30; requirements SUB-AUTH-001, OS-AUTH-001, OS-AUTH-002, SUB-QUEUE-001, SUB-BROWSE-001,
 * SUB-MEDIA-001, SUB-MEDIA-004, OS-MEDIA-001 and SUB-REQ-007). Every request goes through [LiveRoute], so a
 * `-PserverRecord=true` run records it; without the switch it only forwards. The scenarios are named `quirk-<short-name>`,
 * so the recordings land in the `quirks` of the Nextcloud Music fixtures.
 *
 * The class runs on every server and its cases apply to Nextcloud Music only: elsewhere each case is skipped as
 * `not applicable`. Each behaviour is **confirmed** (the case passes) or **refuted** (the case asserts what the server
 * really does, and the comment on the case says what the evidence said); the measured values are printed as
 * `INTEG-034 measure:`.
 *
 * What is run, by group:
 * - **Sign-in** (F-01, OS-AUTH-001, OS-AUTH-002): a request that carries a token (`t`) is answered with error 41, HTTP 200,
 *   even with a `p` next to it; Cithara reads it as "method refused", never as a wrong password; the production sign-in
 *   then retries with the password over HTTPS, and over plain HTTP asks the user first. F-01 is fixed (AUTH-003), so
 *   these cases carry no `@OpenFinding`: a failure is a regression.
 * - **The address** (F-30, SUB-REQ-007): the host root (the host's HTML 404), the address without `/rest` (the host's
 *   HTTP 401, not the front page the evidence expected), and the pretty-URL form (a working address on this install),
 *   asked for through the route (the live host is kept, the path of the app is replaced); what the app's connection
 *   check says of an address without the app path.
 * - **The play queue** (SUB-QUEUE-001): `getPlayQueue` of an account that never saved a queue answers `"playQueue": []`
 *   (an array where an object is expected), and Cithara's parser reads it as no queue. Exclusive (see below).
 * - **Multi-disc numbering** (SUB-BROWSE-001): `track` is `100 x disc + n` on a multi-disc album and not on a
 *   single-disc album whose tracks are tagged disc 1 (measured here: `nc-single-disc-numbering` settled), `discNumber`
 *   is the real disc, `getAlbum` orders by disc then track, `discTitles` is never sent, and the app groups the rows by
 *   `discNumber`.
 * - **Transcoding** (F-13, OS-MEDIA-001, SUB-MEDIA-001, SUB-MEDIA-004): with `ffmpeg` on the server a transcoded
 *   `stream` has no `Content-Length` and no `Accept-Ranges`, and a `Range` other than `bytes=0-` is answered HTTP 416
 *   with no body (those cases need the ffmpeg variant); without `ffmpeg` the original file is sent whatever `format` and
 *   `maxBitRate` ask (the plain variant); `timeOffset` is ignored in both and `transcodeOffset` is not declared.
 *
 * **Configuration variant.** The shared test server runs without `ffmpeg`. The cases that need a transcoder read the
 * environment variable `NEXTCLOUD_VARIANT` (`run-integration.sh` exports it, and Gradle's test JVM inherits the caller's
 * environment) and are skipped as `needs configuration` unless it is `ffmpeg`; the case of the plain variant is skipped
 * as `not applicable` when it is. A variable that does not match the server fails the case (the transcode did not
 * happen, or happened), which is how a wrong setting shows.
 *
 * **Exclusive cases** run only when the environment variable `CITHARA_IT_EXCLUSIVE` is `true` and are skipped otherwise
 * as `needs configuration` ("runs only in an exclusive run"): the never-saved play queue (the shared accounts' queues
 * are written by the other suites). It writes nothing.
 *
 * **Framing.** The route re-serves each answer with the mock server's own framing (a `Content-Length`), so a
 * length-less answer cannot be seen through it: the case that asks for the framing of a transcode talks to the live
 * server directly with a plain OkHttp client (`sut.baseUrl`, nothing recorded) and says so; the same request also goes
 * through the route, for the recordings.
 *
 * Failed sign-ins: none (a token refusal is not a wrong password). Every request is a read: nothing is written to the
 * server. Nothing prints a credential, a request line or an address; messages name statuses and kinds only.
 */
@RunWith(AndroidJUnit4::class)
class NextcloudMusicSpecificSuite {

    private val sut = ServerUnderTest.current()

    @get:Rule
    val live = LiveRoute(sut)

    private val expectations get() = sut.expectations

    @Before
    fun onlyOnNextcloudMusic() {
        if (sut.name != "nextcloud") {
            SkipLedger.skip(SkipCategory.NOT_APPLICABLE, "these behaviours are Nextcloud Music's own (${expectations.displayName} is not Nextcloud Music)")
        }
    }

    // ---- what the dataset holds (tools/api-compat/dataset/spec.yaml and expected.yaml) -----------------------------

    private val harbour = "Harbour Lights" // al-harbour: both discs in one directory, FLAC, tracks 1-01 to 2-03
    private val harbourTitles = listOf("Foghorn Overture", "Salt on the Rail", "Gulls Over Pier Nine", "Lanterns on the Quay", "Slack Water", "Harbour Lights")
    private val orchard = "Orchard Suite" // al-orchard: discs in two sub-directories, Ogg Vorbis
    private val orchardTitles = listOf("Thaw", "First Blossom", "Rain Over Pruned Boughs", "Windfall", "Harvest Table", "Last Leaves")
    private val accents = "Café Nocturne" // al-accents: one disc, every track tagged disc 1 (nc-single-disc-numbering was "unknown")
    private val accentsTitles = listOf("Été à Montréal", "Señorita del Mañana", "Smørrebrød Blues", "Ångström Waltz")
    private val flacTitle = "Foghorn Overture" // t-harbour-1-01: FLAC, 30 s, the lossless source of the transcodes

    // ---- helpers --------------------------------------------------------------------------------------------------

    private fun measure(text: String) = println("INTEG-034 measure: ${sut.name} $text")

    private fun skip(category: SkipCategory, reason: String): Nothing = SkipLedger.skip(category, reason)

    private val exclusiveRun: Boolean get() = System.getenv("CITHARA_IT_EXCLUSIVE") == "true"

    /** True when the test server was started with `ffmpeg` (`NEXTCLOUD_VARIANT=ffmpeg`, see the class comment). */
    private val ffmpegVariant: Boolean get() = System.getenv("NEXTCLOUD_VARIANT") == "ffmpeg"

    private fun needsFfmpeg() {
        if (!ffmpegVariant) skip(SkipCategory.NEEDS_CONFIGURATION, "needs the ffmpeg variant of the server (NEXTCLOUD_VARIANT=ffmpeg): the shared server has no transcoder")
    }

    private fun account(role: AccountRole = AccountRole.USER): ServerUnderTest.Account = sut.assumeAccount(role)

    private fun scenario(operation: String, name: String, expected: String) {
        live.scenario(operation, "quirk-$name", expected = expected, specRef = "Endpoints/$operation.md")
    }

    /** Setup reads: named `lookup`, so that the exchange of the case keeps its own scenario. */
    private fun lookup(operation: String) {
        live.scenario(operation, "lookup", expected = "a read that finds a dataset item")
    }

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

    private fun md5Hex(text: String): String =
        MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun encoded(secret: String): String = "enc:" + secret.toByteArray().joinToString("") { "%02x".format(it) }

    /** The parameters every raw request carries besides the credentials. */
    private fun common(user: String?): List<Pair<String, String>> =
        (if (user != null) listOf("u" to user) else emptyList()) + listOf("v" to "1.16.1", "c" to "Cithara", "f" to "json")

    /** A raw request's parameters with the Legacy credentials (`p=enc:<hex>`) of [account], which Nextcloud Music accepts. */
    private fun legacyParams(account: ServerUnderTest.Account, vararg extra: Pair<String, String>): List<Pair<String, String>> =
        common(account.user) + ("p" to encoded(account.secret)) + extra

    /** A raw request's parameters with the token credentials (`t`, `s`) of [account]. */
    private fun tokenParams(account: ServerUnderTest.Account): List<Pair<String, String>> {
        val salt = UUID.randomUUID().toString().replace("-", "").take(12)
        return common(account.user) + listOf("t" to md5Hex(account.secret + salt), "s" to salt)
    }

    /** The `subsonic-response` object of a raw JSON answer. */
    private fun envelopeJson(answer: LiveRoute.RawAnswer): JsonObject {
        assertEquals("HTTP status of the answer", 200, answer.status)
        return JsonParser.parseString(answer.body).asJsonObject.getAsJsonObject("subsonic-response")
    }

    private fun errorCode(envelope: JsonObject): Int? = envelope.getAsJsonObject("error")?.get("code")?.asInt

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .followRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    /** What an HTTP request got: the status, the headers (the route re-serves its own framing: see [direct]) and the body. */
    private class Fetched(val status: Int, val headers: Headers, val bytes: ByteArray, val contentLength: Long) {
        val contentType: String get() = headers["Content-Type"].orEmpty()
        val chunked: Boolean get() = headers["Transfer-Encoding"].orEmpty().contains("chunked", ignoreCase = true)
        val body: String get() = String(bytes, Charsets.UTF_8)
        override fun toString(): String = "Fetched($status, ${bytes.size} bytes)"
    }

    private fun fetch(url: String, range: String? = null): Fetched {
        val request = Request.Builder().url(url).apply { range?.let { header("Range", it) } }.build()
        http.newCall(request).execute().use { response ->
            val out = ByteArrayOutputStream()
            val source = response.body.source()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = source.read(buffer, 0, buffer.size)
                if (read < 0) break
                out.write(buffer, 0, read)
            }
            return Fetched(response.code, response.headers, out.toByteArray(), response.body.contentLength())
        }
    }

    /** [url] (an address of the route) pointed at the live server itself; path, credentials and query are kept. */
    private fun direct(url: String): String {
        val liveBase = sut.baseUrl.toHttpUrl()
        return url.toHttpUrl().newBuilder().scheme(liveBase.scheme).host(liveBase.host).port(liveBase.port).build().toString()
    }

    /** A GET through the route to [path] of the host (the route keeps the live host and replaces the app path), with [query]. */
    private fun throughRoute(path: String, query: List<Pair<String, String>> = emptyList()): Fetched {
        val url = live.baseUrl.toHttpUrl().newBuilder().encodedPath(path).apply {
            query.forEach { (name, value) -> addQueryParameter(name, value) }
        }.build()
        return fetch(url.toString())
    }

    /** The address of the route without the app path: what a user gets by typing the bare host. */
    private fun hostRootAddress(): String =
        live.baseUrl.toHttpUrl().newBuilder().encodedPath("/").build().toString().trimEnd('/')

    private fun looksLikeHtml(answer: Fetched): Boolean =
        answer.contentType.contains("html", ignoreCase = true) || answer.body.trimStart().startsWith("<!", ignoreCase = true) ||
            answer.body.contains("<html", ignoreCase = true)

    private fun urls(client: Subsonic) = MediaUrlFactory(client.url, client.params)

    /** The id of the song of the dataset called [title] (an exact title match of `search3`), or null. */
    private fun findSong(client: Subsonic, title: String): Child? {
        lookup("search3")
        val result = envelopeOf(client.searchingClient.search3(title, 20, 0, 0, 0, 0, 0))
        return result.searchResult3?.songs.orEmpty().firstOrNull { it.title == title }
    }

    private fun songOrSkip(client: Subsonic, title: String): Child =
        findSong(client, title) ?: skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset song '$title' is not on ${expectations.displayName}: load the dataset")

    /** The id of the one album of the dataset called [name]; the dataset's albums are one each on this server. */
    private fun albumIds(client: Subsonic, name: String): List<String> {
        lookup("getAlbumList2")
        val list = envelopeOf(client.albumSongListClient.getAlbumList2("alphabeticalByName", 500, 0, null, null)).albumList2?.albums.orEmpty()
        return list.filter { it.name == name }.mapNotNull { it.id }
    }

    private fun albumIdOrSkip(client: Subsonic, name: String): String {
        val ids = albumIds(client, name)
        if (ids.isEmpty()) skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset album '$name' is not on ${expectations.displayName}: load the dataset")
        assertEquals("albums called '$name' (one album each on Nextcloud Music)", 1, ids.size)
        return ids.single()
    }

    // ==== Sign-in (F-01, OS-AUTH-001, OS-AUTH-002) ============================================================

    /**
     * F-01, OS-AUTH-002, evidence section 2 "Token auth": any request that carries `t` is refused before anything else
     * with error 41 "Token-based authentication not supported", HTTP 200, in the requested format, because only a hash of
     * the API password is stored. Confirmed on the live server for the app's own request, for a `t` with a `p` next to it
     * (the password is not looked at) and for an empty `t`. Cithara reads the answer as "method refused": never as a wrong
     * password (error 40), which is what F-01 was about.
     */
    @Test
    @SpecRequirement("OS-AUTH-002", "SUB-AUTH-001", "SUB-ERR-001")
    fun aTokenSignInIsAnsweredWithError41() {
        assertEquals("the expectations say the token is refused", TokenSignIn.REFUSED, expectations.tokenSignIn)
        val account = account()

        scenario("ping", "token-refused", "ping with t and s answers error 41, HTTP 200")
        val answer = envelopeOf(live.client(account, legacy = false).systemClient.ping())
        measure("token ping: status ${answer.status}, error ${answer.error?.code}")
        assertEquals("status of a token ping", ResponseStatus.FAILED, answer.status)
        assertEquals("error code of a token ping", SubsonicApiException.TOKEN_NOT_SUPPORTED, answer.error?.code)
        assertTrue("the message does not speak of the token", answer.error?.message.orEmpty().contains("token", ignoreCase = true))
        RequestAssertions.of(live.takeRequests().single()).operation("ping").tokenCredentials(account.user, account.secret)

        val refusal = SubsonicApiException(answer.error!!.code, answer.error!!.message)
        assertTrue("error 41 is a refused method", refusal.isMethodRefused)
        assertFalse("error 41 is not a wrong password", refusal.isWrongCredentials)
        assertEquals("what the server list shows", ServerStatus.MethodRefused, ServerStatus.fromError(refusal))
        assertEquals(
            "what the classifier makes of it",
            ApiOutcome.MethodRefused(SubsonicApiException.TOKEN_NOT_SUPPORTED),
            ApiOutcomeClassifier.DEFAULT.forSubsonicError(answer.error!!.code, answer.error!!.message),
        )

        scenario("ping", "token-refused-with-password", "t next to a valid p is still error 41: the password is not looked at")
        val both = envelopeJson(live.get("ping", tokenParams(account) + ("p" to encoded(account.secret))))
        assertEquals("t with a valid p: status", "failed", both.get("status").asString)
        assertEquals("t with a valid p: error code", 41, errorCode(both))

        scenario("ping", "token-refused-empty", "an empty t is error 41 too")
        val empty = envelopeJson(live.get("ping", common(account.user) + listOf("t" to "", "s" to "k3v8q2xz")))
        assertEquals("an empty t: status", "failed", empty.get("status").asString)
        assertEquals("an empty t: error code", 41, errorCode(empty))

        scenario("ping", "password-accepted", "the same request with p=enc:<hex> and no t is ok")
        val password = envelopeJson(live.get("ping", legacyParams(account)))
        assertEquals("the Legacy password: status", "ok", password.get("status").asString)
        live.takeRequests()
    }

    /** A callback that records what a screen would get, and lets the case wait for it (the shape of `INTEG020Suite`'s). */
    private open class Recorder : SystemCallback {
        val events = CopyOnWriteArrayList<String>()
        var password: String? = null
        var token: String? = null
        var failure: Exception? = null
        private val done = CountDownLatch(1)

        override fun onSuccess(password: String?, token: String?, salt: String?, serverType: String?, serverVersion: String?) {
            this.password = password
            this.token = token
            events += "success"
            done.countDown()
        }

        override fun onNetworkFailure(exception: Exception) {
            failure = exception
            events += "network"
            done.countDown()
        }

        override fun onError(exception: Exception) {
            failure = exception
            events += "error"
            done.countDown()
        }

        fun await(): List<String> {
            assertTrue("no answer reached the callback", done.await(30, TimeUnit.SECONDS))
            return events.toList()
        }
    }

    /** A screen that can ask the user before the password goes over plain HTTP. */
    private class ConsentRecorder : Recorder(), PasswordConsentListener {
        override fun onPasswordConsentNeeded(refusal: Exception) {
            failure = refusal
            events += "consent"
        }

        fun awaitFirst(): List<String> {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (events.isEmpty() && System.nanoTime() < deadline) Thread.sleep(20)
            assertTrue("no answer reached the callback", events.isNotEmpty())
            return events.toList()
        }
    }

    /** The production sign-in with the clients of the route; [secure] says whether the address counts as HTTPS. */
    private fun signIn(server: Server, secure: Boolean, callback: SystemCallback) {
        SystemRepository({ secure }, { }).checkUserCredential(
            { method -> live.client(server.copy(isLowSecurity = method == SignInMethod.PASSWORD)) },
            server.address,
            SignInMethod.TOKEN,
            callback,
        )
    }

    /**
     * F-01 (fixed by AUTH-003), OS-AUTH-001, evidence section 10 risk 1: the account saved with the default method signs in
     * over HTTPS with two pings, the token first (error 41), then the same account with `p=enc:<hex>`, and ends with the
     * password method as the one that works. The mock server has no TLS, so the repository is told the address is secure
     * (as in `INTEG020Suite`). No `@OpenFinding`: a failure here is a regression.
     */
    @Test
    @SpecRequirement("OS-AUTH-001", "OS-AUTH-002", "SUB-AUTH-004")
    fun theProductionSignInRetriesWithThePasswordAfterError41OverHttps() {
        val account = account()
        val server = live.server(account, legacy = false)
        scenario("ping", "signin-token-then-password", "a token ping (error 41), then a ping with p=enc:<hex>")
        val callback = Recorder()

        signIn(server, secure = true, callback)

        assertEquals(listOf("success"), callback.await())
        val sent = live.takeRequests()
        assertEquals("a token ping, then one with the password", 2, sent.size)
        RequestAssertions.of(sent[0]).operation("ping").tokenCredentials(account.user, account.secret)
        RequestAssertions.of(sent[1]).operation("ping").passwordCredentials(account.user)
        val p = sent[1].requestUrl!!.queryParameter("p")
        assertEquals("the second ping carries the encoded password", encoded(account.secret), p)
        assertNotNull("the password method is what was accepted", callback.password)
        assertNull(callback.token)
    }

    /** F-01, OS-AUTH-001 over plain HTTP: after error 41 nothing with the password is sent until the user agrees. */
    @Test
    @SpecRequirement("OS-AUTH-001", "OS-AUTH-002")
    fun theProductionSignInAsksBeforeSendingThePasswordOverHttp() {
        val account = account()
        val server = live.server(account, legacy = false)
        scenario("ping", "signin-over-http", "a token ping only (error 41); the password is sent only after the user agrees")
        val callback = ConsentRecorder()

        signIn(server, secure = false, callback)

        assertEquals(listOf("consent"), callback.awaitFirst())
        val sent = live.takeRequests()
        assertEquals("the password must not be sent before the user agrees", 1, sent.size)
        RequestAssertions.of(sent.single()).operation("ping").tokenCredentials(account.user, account.secret)
        assertTrue((callback.failure as SubsonicApiException).isMethodRefused)
    }

    // ==== The address (F-30, SUB-REQ-007) =====================================================================

    /**
     * F-30, evidence section 1 "Base URL" and section 10 risk 2: the Subsonic API lives at
     * `/index.php/apps/music/subsonic/rest/<operation>`; `/rest/ping` is not a Nextcloud route. Asked for through the
     * route (which keeps the live host and takes the path as given), the host root's `/rest/ping` is **not a Subsonic answer**:
     * the host's own HTML 404 page, 4.9 KB (confirmed; the status is pinned). The address without `/rest`
     * (`.../index.php/apps/music/subsonic`) is **refuted in part**: the evidence said it is routed to the app's front page
     * (HTML); on the live server it is the host's HTTP 401 with a 43-byte JSON body (the front page needs a Nextcloud
     * session), still not the API. The control, the full address, answers ok.
     */
    @Test
    @SpecRequirement("SUB-REQ-007", "SUB-RESP-001")
    fun theHostRootAndTheAddressWithoutRestAnswerTheHostsPageNotTheApi() {
        val account = account()
        val query = legacyParams(account)
        val appPath = live.baseUrl.toHttpUrl().encodedPath // /index.php/apps/music/subsonic

        scenario("ping", "address-host-root", "the bare host: /rest/ping is the host's HTML page, not a Subsonic answer")
        val root = throughRoute("/rest/ping", query)
        measure("address: host root /rest/ping -> HTTP ${root.status}, ${root.contentType.substringBefore(';')}, ${root.bytes.size} bytes, html=${looksLikeHtml(root)}")
        assertFalse("the host root answered a Subsonic envelope", root.body.contains("subsonic-response"))
        assertTrue("the host root's answer is not an HTML page (${root.contentType})", looksLikeHtml(root))
        assertEquals("HTTP status of the host root's /rest/ping", 404, root.status)

        // The address without /rest: the host's refusal of the app's front page (no session), never the API.
        scenario("ping", "address-without-rest", "the app path without /rest: the host's HTTP 401 (the front page needs a session), not the API")
        val noRest = fetch(live.baseUrl.toHttpUrl().newBuilder().apply { query.forEach { (n, v) -> addQueryParameter(n, v) } }.build().toString())
        measure("address: $appPath without /rest -> HTTP ${noRest.status}, ${noRest.contentType.substringBefore(';')}, ${noRest.bytes.size} bytes, html=${looksLikeHtml(noRest)}")
        assertFalse("the address without /rest answered a Subsonic envelope", noRest.body.contains("subsonic-response"))
        assertEquals("HTTP status of the address without /rest", 401, noRest.status)

        scenario("ping", "address-full", "the full address answers the Subsonic envelope")
        val full = envelopeJson(live.get("ping", query))
        assertEquals("the full address: status", "ok", full.get("status").asString)
        live.takeRequests()
    }

    /**
     * F-30, test plan NC-05, evidence section 1 (INFER: "pretty-URL variant when the host has front-controller rewriting"):
     * the pretty form `/apps/music/subsonic` (no `index.php`) **is** an address of the test install (the Docker image's
     * Apache rewrites paths): a raw ping and the app's own client both get ok through it. So there are two working
     * addresses on this install and a bare host that does not work; which forms work depends on the install, which is
     * why F-30's hint cannot name one form. A host without rewriting would turn this case red.
     */
    @Test
    @SpecRequirement("SUB-REQ-007")
    fun thePrettyUrlFormIsAlsoAnAddressOfTheTestInstall() {
        val account = account()
        scenario("ping", "address-pretty-url", "the pretty-URL form /apps/music/subsonic/rest/ping answers the Subsonic envelope on this install")
        val raw = throughRoute("/apps/music/subsonic/rest/ping", legacyParams(account))
        measure("address: pretty form -> HTTP ${raw.status}, ${raw.contentType.substringBefore(';')}, ${raw.bytes.size} bytes, subsonic=${raw.body.contains("subsonic-response")}")
        assertEquals("HTTP status of the pretty form", 200, raw.status)
        assertEquals("the pretty form's ping status", "ok", JsonParser.parseString(raw.body).asJsonObject.getAsJsonObject("subsonic-response").get("status").asString)

        val pretty = live.server(account).copy(address = live.baseUrl.toHttpUrl().newBuilder().encodedPath("/apps/music/subsonic").build().toString().trimEnd('/'))
        val answer = ok(live.client(pretty).systemClient.ping())
        assertEquals("the app's ping through the pretty form", ResponseStatus.OK, answer.status)
        live.takeRequests()
    }

    /**
     * F-30: with the bare host typed as the server address, the client's ping gets the host's page, and the connection
     * check of the server list and form reports a failure that is **not** "online", not "wrong credentials" and not
     * "method refused", and it carries the hint that the address may be incomplete (AUTH-006: the host's HTML 404 is no
     * Subsonic answer). What the app shows is printed.
     */
    @Test
    @SpecRequirement("SUB-REQ-007", "OS-AUTH-002")
    fun theConnectionCheckOfTheBareHostIsAFailureNotOnline() {
        val account = account()
        val bare = live.server(account).copy(address = hostRootAddress())
        scenario("ping", "address-host-root-check", "the connection check of the bare host: the host's page, a failure")
        val latch = CountDownLatch(1)
        var status: ServerStatus? = null
        SystemServerConnectionChecker().check(bare) {
            status = it
            latch.countDown()
        }
        assertTrue("the check did not answer", latch.await(30, TimeUnit.SECONDS))
        measure("connection check of the bare host: ${status!!::class.simpleName}")
        assertFalse("a bare host was taken for a working server: $status", status is ServerStatus.Online)
        assertFalse("a bare host was taken for a wrong password", status is ServerStatus.WrongCredentials)
        assertFalse("a bare host was taken for a refused method", status is ServerStatus.MethodRefused)
        assertEquals("the host's page is a failure with the address hint", ServerStatus.Failed("404", SignInHint.ADDRESS_INCOMPLETE), status)
        live.takeRequests()
    }

    // ==== The play queue (SUB-QUEUE-001) ======================================================================

    /**
     * SUB-QUEUE-001, evidence section 10 risk 4 (`SC:965-977`): `getPlayQueue` of an account that never saved a queue is
     * an ok answer whose `playQueue` is the **empty array `[]`**, where a saved queue is an object (`entry`, `current`,
     * `position`, ...): a typed Gson object field fails on it. Cithara's parser (`PlayQueueDeserializer`) reads it as no
     * queue, so the request through the client gives a null queue and not an error.
     *
     * Exclusive: it needs an account whose queue no suite has written (the shared ones are written by INTEG-025), so it
     * runs in a fresh stack. It reads the queue of the first of the LIMITED, SPECIAL and ADMIN accounts and writes nothing;
     * an account that already holds a queue is skipped as `needs configuration`.
     */
    @Test
    @SpecRequirement("SUB-QUEUE-001", "SUB-RESP-002")
    fun getPlayQueueAnswersAnEmptyArrayBeforeAnySave() {
        if (!exclusiveRun) skip(SkipCategory.NEEDS_CONFIGURATION, "runs only in an exclusive run")
        val account = listOf(AccountRole.LIMITED, AccountRole.SPECIAL, AccountRole.ADMIN).firstNotNullOfOrNull { sut.account(it) }
            ?: sut.assumeAccount(AccountRole.ADMIN)

        scenario("getPlayQueue", "never-saved-raw", "an account that never saved a queue: ok with playQueue as an empty array")
        val envelope = envelopeJson(live.get("getPlayQueue", legacyParams(account)))
        val member = envelope.get("playQueue")
        measure("getPlayQueue of an account that never saved: status ${envelope.get("status")?.asString}, playQueue ${member?.let { if (it.isJsonArray) "array(${it.asJsonArray.size()})" else if (it.isJsonObject) "object(${it.asJsonObject.size()})" else "other" } ?: "absent"}")
        assertEquals("status", "ok", envelope.get("status").asString)
        if (member != null && member.isJsonObject && member.asJsonObject.has("entry")) {
            skip(SkipCategory.NEEDS_CONFIGURATION, "the ${account.role} account already has a saved queue: needs a fresh stack")
        }
        assertNotNull("playQueue is absent", member)
        assertTrue("playQueue is not an array", member!!.isJsonArray)
        assertEquals("playQueue is not empty", 0, member.asJsonArray.size())

        scenario("getPlayQueue", "never-saved", "the same answer read by Cithara: no queue")
        val queue = ok(live.client(account).bookmarksClient.getPlayQueue()).playQueue
        assertTrue("Cithara read a queue out of an empty array", queue == null || queue.entries.orEmpty().isEmpty())
        live.takeRequests()
    }

    // ==== Multi-disc numbering (SUB-BROWSE-001) ===============================================================

    /** The songs of the album [name] as `getAlbum` lists them, and the raw JSON object of that album. */
    private fun albumOf(account: ServerUnderTest.Account, name: String, scenarioName: String): Pair<List<Child>, JsonObject> {
        val client = live.client(account)
        val id = albumIdOrSkip(client, name)
        scenario("getAlbum", scenarioName, "the songs of '$name' as the server numbers them: track, discNumber, no discTitles")
        val songs = ok(client.browsingClient.getAlbum(id)).album?.songs.orEmpty()
        scenario("getAlbum", "$scenarioName-raw", "the raw album object, for the members the model lacks")
        val raw = envelopeJson(live.get("getAlbum", legacyParams(account, "id" to id))).getAsJsonObject("album")
        live.takeRequests()
        return songs to raw
    }

    private fun assertDiscNumbering(name: String, titles: List<String>, songs: List<Child>, raw: JsonObject) {
        measure("multi-disc '$name': tracks ${songs.map { it.track }}, discs ${songs.map { it.discNumber }}")
        assertEquals("titles of '$name' in the order getAlbum lists them", titles, songs.map { it.title })
        assertEquals("track of '$name' is 100 x disc + n", listOf(101, 102, 103, 201, 202, 203), songs.map { it.track })
        assertEquals("discNumber of '$name'", listOf(1, 1, 1, 2, 2, 2), songs.map { it.discNumber })
        assertEquals(
            "getAlbum orders by disc then track",
            songs.sortedWith(compareBy({ it.discNumber ?: 1 }, { it.track ?: 0 })).map { it.id },
            songs.map { it.id },
        )
        assertFalse("discTitles is sent", raw.has("discTitles"))
        // What the app does with it: the rows are grouped by discNumber, with a header before the first track of each disc.
        assertEquals("discs of '$name' the album page counts", 2, AlbumTrackRows.discCount(songs))
        assertEquals(
            "rows that get a disc header",
            listOf(0, 3),
            songs.indices.filter { AlbumTrackRows.showDiscHeader(songs, it, 2) },
        )
    }

    /**
     * SUB-BROWSE-001, evidence section 10 risk 7 (`Track.php:327-347`, B-07), `expected.yaml` `nc-multi-disc`: on a multi-disc
     * album `track` is `100 x disc + n` (101, 102, 103, 201, 202, 203), `discNumber` is the real disc, `getAlbum` lists the
     * songs by disc then track (and file name), each album is one album whether its discs share a directory (Harbour Lights)
     * or sit in sub-directories (Orchard Suite), and `discTitles` is never sent (the discs' subtitles of the dataset are lost).
     * Confirmed. The app groups the rows by `discNumber` (`AlbumTrackRows`), so the page shows two discs with their headers
     * whatever the track numbers say.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-001")
    fun aMultiDiscAlbumNumbersItsTracksAsHundredTimesTheDiscPlusN() {
        val account = account()
        val (harbourSongs, harbourRaw) = albumOf(account, harbour, "multi-disc-one-directory")
        assertDiscNumbering(harbour, harbourTitles, harbourSongs, harbourRaw)
        val (orchardSongs, orchardRaw) = albumOf(account, orchard, "multi-disc-sub-directories")
        assertDiscNumbering(orchard, orchardTitles, orchardSongs, orchardRaw)
    }

    /**
     * SUB-BROWSE-001, `expected.yaml` `nc-single-disc-numbering` (status `unknown`: "whether tracks of a one-disc album
     * tagged disc 1 become 101..104 is not stated"). **Settled: they do not.** Café Nocturne, one disc whose tracks are all
     * tagged disc 1, keeps its tags: `track` 1 to 4 and `discNumber` 1 on every song. The `100 x disc + n` rule applies
     * only where the album has more than one disc (Harbour Lights, Orchard Suite above). The app shows no disc header.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-001")
    fun aSingleDiscAlbumTaggedDiscOneKeepsItsTrackNumbers() {
        val account = account()
        val (songs, raw) = albumOf(account, accents, "single-disc-tagged-one")
        measure("single-disc '$accents' tagged disc 1: tracks ${songs.map { it.track }}, discs ${songs.map { it.discNumber }}")
        assertEquals("titles of '$accents'", accentsTitles, songs.map { it.title })
        assertEquals("discNumber of '$accents'", listOf(1, 1, 1, 1), songs.map { it.discNumber })
        assertEquals("track of '$accents' (not 101 to 104)", listOf(1, 2, 3, 4), songs.map { it.track })
        assertFalse("discTitles is sent", raw.has("discTitles"))
        assertEquals("one disc: no disc header", 1, AlbumTrackRows.discCount(songs))
        assertTrue("an album of one disc shows a disc header", songs.indices.none { AlbumTrackRows.showDiscHeader(songs, it, 1) })
    }

    // ==== Transcoding (F-13, OS-MEDIA-001, SUB-MEDIA-001, SUB-MEDIA-004) ======================================

    private fun mp3At128(client: Subsonic, id: String?): String =
        urls(client).stream(id, 0, MediaUrlFactory.Transcoding("128", "mp3"))

    /**
     * F-13, OS-MEDIA-001, evidence 12.3 "Transcoded response": with `ffmpeg` the track is transcoded on the fly, HTTP 200,
     * the `Content-Type` of the target format (`audio/mpeg`), **no `Content-Length`** and **no `Accept-Ranges`**. A player
     * can therefore neither know the length nor ask for a range.
     *
     * The framing is read with a plain OkHttp client straight to the live server (`sut.baseUrl`, nothing recorded), because
     * the route re-serves every answer with the mock server's own framing and a length. The same request also goes through
     * the route, for the recordings. Needs the ffmpeg variant (`NEXTCLOUD_VARIANT=ffmpeg`).
     */
    @Test
    @SpecRequirement("OS-MEDIA-001", "SUB-MEDIA-001", "SUB-MEDIA-004")
    fun aTranscodedStreamHasNoLengthAndNoRanges() {
        needsFfmpeg()
        val client = live.client(account())
        val song = songOrSkip(client, flacTitle)
        val url = mp3At128(client, song.id)

        val answer = fetch(direct(url))
        measure("transcode (mp3 128): HTTP ${answer.status}, ${answer.bytes.size} bytes, chunked=${answer.chunked}, content-length=${answer.headers["Content-Length"]}, accept-ranges=${answer.headers["Accept-Ranges"]}, type=${answer.contentType}")
        assertEquals("HTTP status of the transcode", 200, answer.status)
        assertTrue("the answer is not MP3 (${answer.contentType}): the server did not transcode, is NEXTCLOUD_VARIANT right?", answer.contentType.startsWith("audio/mpeg"))
        assertTrue("the transcode has no bytes", answer.bytes.size > 10_000)
        assertNull("the transcode has a Content-Length", answer.headers["Content-Length"])
        assertEquals("the transcode's length is known", -1L, answer.contentLength)
        assertNull("the transcode declares Accept-Ranges", answer.headers["Accept-Ranges"])

        scenario("stream", "transcode-no-length", "a transcode to MP3 at 128: audio/mpeg, no Content-Length and no Accept-Ranges when read from the server directly")
        val viaRoute = fetch(url)
        assertEquals("through the route: HTTP status", 200, viaRoute.status)
        assertTrue("through the route: not MP3 (${viaRoute.contentType})", viaRoute.contentType.startsWith("audio/mpeg"))
        assertTrue("through the route: no bytes", viaRoute.bytes.size > 10_000)
        live.takeRequests()
    }

    /**
     * F-13, SUB-MEDIA-004, evidence 12.3 "Range on a transcoded response" (`AudioTranscodeResponse.php:88-106`): any `Range`
     * header other than exactly `bytes=0-` is answered **HTTP 416 with an empty body** (and no `Content-Range`), the
     * start of a range inside the stream as much as one past its end; `bytes=0-` is a plain 200 with the stream. So a
     * player that resumes at a byte offset after a dropped connection is refused. Needs the ffmpeg variant.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-004")
    fun aRangeOnATranscodedStreamIsAnsweredHttp416UnlessItStartsAtZero() {
        needsFfmpeg()
        val client = live.client(account())
        val song = songOrSkip(client, flacTitle)
        val url = mp3At128(client, song.id)

        scenario("stream", "transcode-range-from-zero", "Range: bytes=0- on a transcode is a plain 200 with the stream")
        val fromZero = fetch(url, range = "bytes=0-")
        measure("transcode, Range bytes=0-: HTTP ${fromZero.status}, ${fromZero.bytes.size} bytes")
        assertEquals("bytes=0-: HTTP status", 200, fromZero.status)
        assertTrue("bytes=0-: not MP3 (${fromZero.contentType})", fromZero.contentType.startsWith("audio/mpeg"))
        assertTrue("bytes=0-: no bytes", fromZero.bytes.size > 10_000)

        for ((name, range) in listOf("inside" to "bytes=100-199", "open-ended" to "bytes=5000-", "from-one" to "bytes=1-")) {
            scenario("stream", "transcode-range-$name", "Range: $range on a transcode is HTTP 416 with an empty body")
            val got = fetch(url, range = range)
            measure("transcode, Range $range: HTTP ${got.status}, ${got.bytes.size} bytes, content-range=${got.headers["Content-Range"]}")
            assertEquals("$range: HTTP status", 416, got.status)
            assertEquals("$range: the body is not empty", 0, got.bytes.size)
            assertNull("$range: a Content-Range was sent", got.headers["Content-Range"])
        }
        live.takeRequests()
    }

    /**
     * F-13, OS-MEDIA-001, evidence 12.3 `timeOffset`: `timeOffset` is not a parameter of `stream` and the extension
     * `transcodeOffset` is not declared (the extension list has the five of section 4), so a request with it restarts the
     * stream at 0. Asked on a transcode (needs the ffmpeg variant), 15 s into a 30 s song: the answer is the whole stream
     * (the same size as without the parameter, within 2 %), not the half that is left.
     */
    @Test
    @SpecRequirement("OS-MEDIA-001", "SUB-MEDIA-004")
    fun timeOffsetIsIgnoredOnATranscodedStream() {
        needsFfmpeg()
        val client = live.client(account())
        val song = songOrSkip(client, flacTitle)
        val factory = urls(client)
        val transcoding = MediaUrlFactory.Transcoding("128", "mp3")

        scenario("stream", "transcode-offset-none", "the transcode from the start, without timeOffset")
        val whole = fetch(factory.stream(song.id, 0, transcoding))
        scenario("stream", "transcode-offset-15", "the same transcode with timeOffset=15: still from the start, whole")
        val offset = fetch(factory.stream(song.id, 15, transcoding))
        val ratio = offset.bytes.size.toDouble() / whole.bytes.size
        measure("timeOffset=15 on a transcode: ${offset.bytes.size} bytes against ${whole.bytes.size} without it (ratio $ratio)")
        assertEquals("without timeOffset: HTTP status", 200, whole.status)
        assertEquals("with timeOffset: HTTP status", 200, offset.status)
        assertTrue("without timeOffset: not MP3 (${whole.contentType}): the server did not transcode, is NEXTCLOUD_VARIANT right?", whole.contentType.startsWith("audio/mpeg"))
        assertTrue("timeOffset=15 gave ${offset.bytes.size} bytes against ${whole.bytes.size}: the server honoured it", ratio in 0.98..1.02)
        live.takeRequests()
    }

    /**
     * OS-MEDIA-001, evidence section 4 and 6: `timeOffset` is ignored on a stream that is not transcoded too (the original
     * file is sent from byte 0), so the answer with `timeOffset=10` is the same bytes as without it; and the extension
     * `transcodeOffset` is not declared by the server (the live list has `apiKeyAuthentication`, `formPost`,
     * `getPodcastEpisode`, `songLyrics` and `indexBasedQueue`), which is what lets the app know. Runs on both variants:
     * with no `format` and no `maxBitRate`, nothing is transcoded.
     */
    @Test
    @SpecRequirement("OS-MEDIA-001", "OS-EXT-001")
    fun timeOffsetIsIgnoredOnTheOriginalFileAndTranscodeOffsetIsNotDeclared() {
        val account = account()
        assertFalse("the expectations declare transcodeOffset", expectations.declaresExtension("transcodeOffset"))
        scenario("getOpenSubsonicExtensions", "extensions", "the five extensions of Nextcloud Music, without transcodeOffset")
        val list = envelopeJson(live.get("getOpenSubsonicExtensions", common(null)))
        val names = list.getAsJsonArray("openSubsonicExtensions").map { it.asJsonObject.get("name").asString }.toSet()
        measure("extensions: ${names.sorted()}")
        assertFalse("the server declares transcodeOffset", "transcodeOffset" in names)
        assertEquals("the extension list against the expectations", expectations.extensions, names)

        val client = live.client(account)
        val song = songOrSkip(client, flacTitle)
        val factory = urls(client)
        scenario("stream", "original", "stream with no format and no bitrate: the original file")
        val whole = fetch(factory.stream(song.id, 0, null))
        scenario("stream", "original-time-offset", "stream with timeOffset=10: the original file again, from byte 0")
        val offset = fetch(factory.stream(song.id, 10, null))
        measure("timeOffset=10 on the original: ${offset.bytes.size} bytes against ${whole.bytes.size}")
        assertEquals("without timeOffset: HTTP status", 200, whole.status)
        assertEquals("with timeOffset: HTTP status", 200, offset.status)
        assertTrue("the original is not FLAC (${whole.contentType})", whole.contentType.startsWith("audio/flac"))
        assertEquals("size with timeOffset=10", whole.bytes.size, offset.bytes.size)
        assertEquals("the bytes with timeOffset=10 are not the original from the start", sha256Hex(whole.bytes), sha256Hex(offset.bytes))
        live.takeRequests()
    }

    /**
     * F-13, SUB-MEDIA-001, evidence 12.3 "Not transcoded" and section 6: without `ffmpeg`, `format` and `maxBitRate` are
     * read but nothing can be done with them: the original FLAC is sent (the same bytes as `download`), with a
     * `Content-Length` and the file's own `Content-Type` (`audio/flac; charset=utf-8`), no `Accept-Ranges` on the plain 200
     * (the evidence said so), and a single range is answered 206 with `Content-Range`. That is the case for the plain
     * variant: skipped as `not applicable` on the ffmpeg variant, where the transcode answers differently.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-001", "SUB-MEDIA-004")
    fun withoutFfmpegTheOriginalFileIsSentWhateverFormatAndBitrateAskFor() {
        if (ffmpegVariant) skip(SkipCategory.NOT_APPLICABLE, "the server transcodes (the ffmpeg variant): this is the behaviour of the plain variant")
        val client = live.client(account())
        val song = songOrSkip(client, flacTitle)
        val factory = urls(client)

        scenario("download", "original", "download of the song: the original file")
        val original = fetch(factory.download(song.id))
        assertEquals("download: HTTP status", 200, original.status)
        assertTrue("download: no bytes", original.bytes.size > 10_000)

        scenario("stream", "no-transcoder-format-ignored", "stream with format=mp3 and maxBitRate=64 without ffmpeg: the original file")
        val url = factory.stream(song.id, 0, MediaUrlFactory.Transcoding("64", "mp3"))
        val streamed = fetch(direct(url)) // direct: the framing of the live server (Content-Length, Accept-Ranges)
        measure("format=mp3 maxBitRate=64 without ffmpeg: HTTP ${streamed.status}, ${streamed.bytes.size} bytes against ${original.bytes.size}, type=${streamed.contentType}, content-length=${streamed.headers["Content-Length"]}, accept-ranges=${streamed.headers["Accept-Ranges"]}")
        assertEquals("stream: HTTP status", 200, streamed.status)
        assertTrue("stream: not the file's own type (${streamed.contentType}): did the server transcode? is NEXTCLOUD_VARIANT right?", streamed.contentType.startsWith("audio/flac"))
        assertEquals("stream: Content-Length", original.bytes.size.toLong(), streamed.contentLength)
        assertEquals("stream: the bytes are the original file's", sha256Hex(original.bytes), sha256Hex(streamed.bytes))
        assertNull("stream: Accept-Ranges on the plain 200", streamed.headers["Accept-Ranges"])

        scenario("stream", "no-transcoder-range", "a range on the original, with format=mp3 asked: 206 with Content-Range")
        val ranged = fetch(url, range = "bytes=100-199")
        assertEquals("range: HTTP status", 206, ranged.status)
        assertEquals("range: Content-Range", "bytes 100-199/${original.bytes.size}", ranged.headers["Content-Range"])
        assertEquals("range: the bytes are those of the file", sha256Hex(original.bytes.copyOfRange(100, 200)), sha256Hex(ranged.bytes))
        live.takeRequests()
    }
}
