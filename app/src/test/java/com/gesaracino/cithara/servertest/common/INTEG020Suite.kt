@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 (RecordedRequest) is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.common

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.interfaces.SystemCallback
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.SystemRepository
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servers.TokenSignIn
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.OpenFinding
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.servertest.support.SkipCategory
import com.gesaracino.cithara.servertest.support.SkipLedger
import com.gesaracino.cithara.subsonic.SubsonicApiException
import com.gesaracino.cithara.subsonic.auth.PasswordConsentListener
import com.gesaracino.cithara.subsonic.auth.SignInMethod
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.subsonic.profile.NetworkProfileFetcher
import com.gesaracino.cithara.subsonic.profile.ProfileFetch
import com.gesaracino.cithara.subsonic.protocol.OperationVersions
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.ui.server.ServerStatus
import com.gesaracino.cithara.ui.server.SystemServerConnectionChecker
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
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * INTEG-020: the real API client against each live server for sign-in and discovery (inventory area SRV:
 * TC-SRV-01-I, TC-SRV-05-I, TC-SRV-06-I, TC-SRV-10-I, TC-SRV-14-I). Every request goes through [LiveRoute], so a
 * `-PserverRecord=true` run records it; without the switch it only forwards.
 *
 * What is run, by group:
 * - **The three sign-in modes, as the server answers them** (the client directly, or a raw request for what the
 *   client never sends): `ping` in token mode (`t` and `s`), in Legacy mode (`p=enc:<hex>`, what Cithara's Legacy
 *   sign-in sends) and with a plain `p`.
 * - **The error codes of `ping`**: 41 (a server that cannot check a token), 40 (a wrong password) and 10 (a
 *   required parameter is missing).
 * - **Cithara's sign-in** through the production path (`SystemRepository.checkUserCredential` with the clients of
 *   the route, so nothing is saved: no preference, no server row): the token first and the encoded password on 41
 *   (over "HTTPS", which the mock server has no TLS for, the repository is given that answer; over HTTP it asks
 *   first), a saved Legacy method, a wrong password that is never retried, and the connection check of the server
 *   list and form (`SystemServerConnectionChecker`).
 * - **Discovery**: the start-up handshake of `NetworkProfileFetcher` (`ping` and `getOpenSubsonicExtensions`), the
 *   extension list against the expectations, the list before any sign-in, the version check (what the server
 *   reports, and no operation the server implements is refused by it), and the API-key sign-in.
 *
 * What a server is expected to do comes from `ServerExpectations`, never from a server name: the way a token
 * sign-in behaves ([TokenSignIn]), the extension names, the operations, the software name and version.
 *
 * Every case is run, or skipped with a ledger reason: `not applicable` (the case is about behaviour the server does
 * not have: a token refusal on a server that checks tokens) or `capability not declared` (the API-key cases on a
 * server that does not declare `apiKeyAuthentication`). `needs configuration` comes from a missing account. The
 * only case that covers an open finding is [clientSignsInWithAnApiKey] (F-06). F-01 (token sign-in refused with 41,
 * answered by a retry with the password) and F-22 (the server's API version is read and no operation is refused
 * that the server implements) are fixed by AUTH-003 and EXT-006, so their cases carry no annotation: a failure
 * there is a regression, not an open finding.
 *
 * Failed sign-ins: two per run, one request each (the direct 40 case and the never-retried case), because
 * Navidrome locks valid requests after five failures in 20 s and LMS throttles after five. The token refusal and
 * the missing parameter are not wrong passwords. No case changes the state of a server, and none asserts on the
 * library.
 *
 * Nothing prints a credential, a request line or an address; `RequestAssertions` messages name parameters only.
 */
@RunWith(AndroidJUnit4::class)
class INTEG020Suite {

    private val sut = ServerUnderTest.current()

    @get:Rule
    val live = LiveRoute(sut)

    private val expectations get() = sut.expectations

    // ---- helpers ---------------------------------------------------------------------------------------------

    private fun user(): ServerUnderTest.Account = sut.assumeAccount(AccountRole.USER)

    private fun notApplicable(reason: String): Nothing = SkipLedger.skip(SkipCategory.NOT_APPLICABLE, reason)

    private fun md5Hex(text: String): String =
        MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun encoded(secret: String): String = "enc:" + secret.toByteArray().joinToString("") { "%02x".format(it) }

    /** The parameters every request carries besides the credentials. */
    private fun common(user: String, c: Boolean = true): List<Pair<String, String>> =
        listOf("u" to user, "v" to "1.16.1") + (if (c) listOf("c" to "Cithara") else emptyList()) + listOf("f" to "json")

    private fun tokenCredentials(account: ServerUnderTest.Account): List<Pair<String, String>> {
        val salt = "k3v8q2xz"
        return listOf("t" to md5Hex(account.secret + salt), "s" to salt)
    }

    /** The answer of a call that must reach the server: HTTP 200 and an envelope. */
    private fun envelopeOf(call: Call<ApiResponse>): SubsonicResponse {
        val response = call.execute()
        assertTrue("the server answered HTTP ${response.code()}", response.isSuccessful)
        return response.body()!!.subsonicResponse
    }

    private fun ping(account: ServerUnderTest.Account, legacy: Boolean): SubsonicResponse =
        envelopeOf(live.client(account, legacy).systemClient.ping())

    /** What a raw answer says, read from JSON (`"status":"failed"`, `"code":41`) or from the XML some servers answer. */
    private class Reading(val status: String?, val code: Int?, val body: String) {
        override fun toString(): String = "Reading($status, $code)"
    }

    private fun read(answer: LiveRoute.RawAnswer): Reading {
        assertEquals("HTTP status of the answer", 200, answer.status)
        val body = answer.body
        val status = Regex("\"status\"\\s*:\\s*\"(\\w+)\"").find(body)?.groupValues?.get(1)
            ?: Regex("status=\"(\\w+)\"").find(body)?.groupValues?.get(1)
        val code = Regex("\"error\"\\s*:\\s*\\{[^}]*?\"code\"\\s*:\\s*(\\d+)").find(body)?.groupValues?.get(1)?.toInt()
            ?: Regex("<error\\s[^>]*?code=\"(\\d+)\"").find(body)?.groupValues?.get(1)?.toInt()
        return Reading(status, code, body)
    }

    /** `p` is `enc:` and lower-case hex pairs that decode to [secret]; the message holds no value. */
    private fun assertEncodedPassword(request: RecordedRequest, secret: String) {
        val p = request.requestUrl!!.queryParameter("p")
        assertNotNull("p is not sent", p)
        assertTrue("p is not enc: followed by lower-case hex pairs", Regex("enc:([0-9a-f]{2})*").matches(p!!))
        assertTrue("p does not decode to the password", p == encoded(secret))
    }

    /** A callback that records what a screen would get, and lets the case wait for it. */
    private open class Recorder : SystemCallback {
        val events = CopyOnWriteArrayList<String>()
        var password: String? = null
        var token: String? = null
        var type: String? = null
        var version: String? = null
        var failure: Exception? = null
        private val done = CountDownLatch(1)

        override fun onSuccess(password: String?, token: String?, salt: String?, serverType: String?, serverVersion: String?) {
            this.password = password
            this.token = token
            type = serverType
            version = serverVersion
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
            // Either the consent or an ending of the sign-in is the one answer.
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
            while (events.isEmpty() && System.nanoTime() < deadline) Thread.sleep(20)
            assertTrue("no answer reached the callback", events.isNotEmpty())
            return events.toList()
        }
    }

    /** The production sign-in with the clients of the route; [secure] says whether the address counts as HTTPS. */
    private fun signIn(server: Server, saved: SignInMethod, secure: Boolean, callback: SystemCallback) {
        SystemRepository({ secure }, { }).checkUserCredential(
            { method -> live.client(server.copy(isLowSecurity = method == SignInMethod.PASSWORD)) },
            server.address,
            saved,
            callback,
        )
    }

    // ---- the three sign-in modes, as the server answers them -------------------------------------------------

    /** TC-SRV-10-I (token side): token mode is accepted where the server can check a token, with `t` = md5(secret + `s`). */
    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-AUTH-002")
    fun pingInTokenModeIsAcceptedWhereTheServerChecksTokens() {
        val account = user()
        if (expectations.tokenSignIn == TokenSignIn.REFUSED) {
            notApplicable("${expectations.name} cannot check a token (error 41): see tokenSignInIsRefusedWithError41")
        }
        live.scenario("ping", "token-ok", expected = "ping answers ok to t and s, with type, serverVersion and openSubsonic")

        val answer = ping(account, legacy = false)

        assertEquals("ping status", ResponseStatus.OK, answer.status)
        assertFalse("the answer names no API version", answer.version.isNullOrBlank())
        RequestAssertions.of(live.takeRequests().single())
            .method("GET").operation("ping").parameter("f", "json").hasParameters("v", "c")
            .tokenCredentials(account.user, account.secret)
    }

    /** TC-SRV-10-I: Cithara's Legacy mode sends `p=enc:<hex>`, no `t` and no `s`, and every server accepts it. */
    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-AUTH-004")
    fun pingInLegacyModeSendsTheEncodedPasswordAndIsAccepted() {
        val account = user()
        live.scenario("ping", "enc-ok", expected = "ping answers ok to p=enc:<hex>")

        val answer = ping(account, legacy = true)

        assertEquals("ping status", ResponseStatus.OK, answer.status)
        val request = live.takeRequests().single()
        RequestAssertions.of(request)
            .method("GET").operation("ping").parameter("f", "json").hasParameters("v", "c")
            .passwordCredentials(account.user)
        assertEncodedPassword(request, account.secret)
    }

    /** SUB-AUTH-001, the server's side: a plain `p` (what old clients send, never Cithara) is accepted too. */
    @Test
    @SpecRequirement("SUB-AUTH-001")
    fun pingWithAPlainPasswordIsAccepted() {
        val account = user()
        live.scenario("ping", "plain-ok", expected = "ping answers ok to a plain p")

        val reading = read(live.get("ping", common(account.user) + ("p" to account.secret)))

        assertEquals("ping status", ResponseStatus.OK, reading.status)
    }

    // ---- the error codes of ping -----------------------------------------------------------------------------

    /** Error 41 (OS-AUTH-002): a server that cannot check a token says so, and it is not read as a wrong password. */
    @Test
    @SpecRequirement("OS-AUTH-002", "OS-AUTH-001")
    fun tokenSignInIsRefusedWithError41() {
        val account = user()
        if (expectations.tokenSignIn != TokenSignIn.REFUSED) {
            notApplicable("${expectations.name} checks a token: it answers no error 41 to a valid one")
        }
        live.scenario("ping", "token-refused", expected = "ping answers error 41 to a request with t, whatever the password")

        val answer = ping(account, legacy = false)

        assertEquals("ping status", ResponseStatus.FAILED, answer.status)
        val error = answer.error
        assertNotNull("a failed answer has no error", error)
        assertEquals("error code", SubsonicApiException.TOKEN_NOT_SUPPORTED, error!!.code)
        assertFalse("the error has no message", error.message.isNullOrBlank())
        val exception = SubsonicApiException(error.code, error.message)
        assertTrue("41 must read as a refused method", exception.isMethodRefused)
        assertFalse("41 must not read as a wrong password", exception.isWrongCredentials)
        assertEquals(ServerStatus.MethodRefused, ServerStatus.fromError(exception))
    }

    /** Error 40 (OS-AUTH-002): a wrong password, in the account's own sign-in method. One failed sign-in. */
    @Test
    @SpecRequirement("OS-AUTH-002")
    fun aWrongPasswordIsError40() {
        val account = user()
        val wrong = live.server(account).copy(password = account.secret + "-wrong")
        live.scenario("ping", "wrong-password", expected = "ping answers error 40 with a message, HTTP 200")

        val answer = envelopeOf(live.client(wrong).systemClient.ping())

        assertEquals("ping status", ResponseStatus.FAILED, answer.status)
        val error = answer.error
        assertNotNull("a failed answer has no error", error)
        assertEquals("error code", SubsonicApiException.WRONG_CREDENTIALS, error!!.code)
        assertFalse("the error has no message", error.message.isNullOrBlank())
        val exception = SubsonicApiException(error.code, error.message)
        assertTrue(exception.isWrongCredentials)
        assertEquals(ServerStatus.WrongCredentials(), ServerStatus.fromError(exception))
    }

    /** Error 10: a request without its required parameter `c` (client name), valid credentials. Not a failed sign-in. */
    @Test
    @SpecRequirement("SUB-AUTH-001")
    fun aMissingRequiredParameterIsError10() {
        val account = user()
        live.scenario("ping", "missing-client-name", expected = "ping answers error 10 when c is missing")

        val reading = read(live.get("ping", common(account.user, c = false) + ("p" to encoded(account.secret))))

        assertEquals("ping status", ResponseStatus.FAILED, reading.status)
        assertEquals("error code", 10, reading.code)
        val exception = SubsonicApiException(reading.code, "required parameter")
        assertFalse("10 must not read as a wrong password", exception.isWrongCredentials)
        assertFalse("10 must not read as a refused method", exception.isMethodRefused)
        assertTrue("10 reads as the server's own message", ServerStatus.fromError(exception) is ServerStatus.Failed)
    }

    // ---- Cithara's sign-in (production path, nothing saved) --------------------------------------------------

    /**
     * TC-SRV-06-I, OS-AUTH-001, F-01: a server saved with the default token method. Where the server checks tokens it is
     * one token request. Where it answers 41 (REFUSED) and the address is HTTPS, the next request carries the
     * encoded password and the sign-in ends with the password method, which the caller would save.
     */
    @Test
    @SpecRequirement("OS-AUTH-001", "SUB-AUTH-001", "SUB-AUTH-004")
    fun signInWithTheDefaultMethodEndsSignedInOverHttps() {
        val account = user()
        val server = live.server(account, legacy = false)
        live.scenario("ping", "signin-default-method", expected = "token first; on 41 a second ping with p=enc:<hex>")
        val callback = Recorder()

        signIn(server, SignInMethod.TOKEN, secure = true, callback)

        assertEquals(listOf("success"), callback.await())
        val sent = live.takeRequests()
        if (expectations.tokenSignIn == TokenSignIn.REFUSED) {
            assertEquals("a token ping, then one with the password", 2, sent.size)
            RequestAssertions.of(sent[0]).operation("ping").tokenCredentials(account.user, account.secret)
            RequestAssertions.of(sent[1]).operation("ping").passwordCredentials(account.user)
            assertEncodedPassword(sent[1], account.secret)
            assertNotNull("the password method is what was accepted", callback.password)
            assertNull(callback.token)
        } else {
            assertEquals("one token ping", 1, sent.size)
            RequestAssertions.of(sent.single()).operation("ping").tokenCredentials(account.user, account.secret)
            assertNotNull(callback.token)
            assertNull(callback.password)
        }
        assertFalse("the server did not say what it is", callback.type.isNullOrBlank())
        assertFalse("the server did not say its version", callback.version.isNullOrBlank())
    }

    /**
     * OS-AUTH-001 over plain HTTP: where the server refuses the token, nothing with the password is sent before the user
     * agrees (one request, the token one, and the screen is asked); elsewhere the sign-in is the same one token ping.
     */
    @Test
    @SpecRequirement("OS-AUTH-001")
    fun signInOverPlainHttpAsksBeforeSendingThePassword() {
        val account = user()
        val server = live.server(account, legacy = false)
        live.scenario("ping", "signin-over-http", expected = "token ping only; the password is sent only after the user agrees")
        val callback = ConsentRecorder()

        signIn(server, SignInMethod.TOKEN, secure = false, callback)

        val sent: List<RecordedRequest>
        if (expectations.tokenSignIn == TokenSignIn.REFUSED) {
            assertEquals(listOf("consent"), callback.awaitFirst())
            sent = live.takeRequests()
            assertEquals("the password must not be sent before the user agrees", 1, sent.size)
            RequestAssertions.of(sent.single()).operation("ping").tokenCredentials(account.user, account.secret)
            assertTrue((callback.failure as SubsonicApiException).isMethodRefused)
        } else {
            assertEquals(listOf("success"), callback.awaitFirst())
            sent = live.takeRequests()
            assertEquals(1, sent.size)
            RequestAssertions.of(sent.single()).operation("ping").tokenCredentials(account.user, account.secret)
        }
    }

    /** TC-SRV-10-I: a server saved as Legacy signs in with one request that carries the encoded password. */
    @Test
    @SpecRequirement("SUB-AUTH-004", "SUB-AUTH-001")
    fun aSavedLegacyServerSignsInWithOneEncodedPasswordRequest() {
        val account = user()
        val server = live.server(account, legacy = true)
        live.scenario("ping", "signin-legacy", expected = "one ping with p=enc:<hex>, no t and no s")
        val callback = Recorder()

        signIn(server, SignInMethod.PASSWORD, secure = true, callback)

        assertEquals(listOf("success"), callback.await())
        val sent = live.takeRequests().single()
        RequestAssertions.of(sent).operation("ping").passwordCredentials(account.user)
        assertEncodedPassword(sent, account.secret)
        assertNotNull(callback.password)
        assertNull(callback.token)
    }

    /** OS-AUTH-002: a wrong password (error 40) ends the sign-in at once; another method cannot fix it. The second failed sign-in of the run. */
    @Test
    @SpecRequirement("OS-AUTH-002", "OS-AUTH-001")
    fun aWrongPasswordIsNeverRetriedWithAnotherMethod() {
        val account = user()
        val saved = SignInMethod.of(account.legacy)
        val wrong = live.server(account, legacy = account.legacy).copy(password = account.secret + "-wrong")
        live.scenario("ping", "signin-wrong-password", expected = "error 40, one request, no second method tried")
        val callback = Recorder()

        signIn(wrong, saved, secure = true, callback)

        assertEquals(listOf("error"), callback.await())
        assertEquals("a wrong password must not be tried with another method", 1, live.takeRequests().size)
        val error = callback.failure as SubsonicApiException
        assertTrue("the failure is not error 40", error.isWrongCredentials)
        // AUTH-006: the hint names the secret a server expects exactly when its token sign-in does not take the account
        // password (the answer's own type reaches the status, so the real sign-in carries it). Ampache's rule is about a
        // token only: its plain password sign-in accepts the account password, so an error 40 there has no hint.
        val status = ServerStatus.fromError(error)
        assertTrue("the status is not wrong credentials: $status", status is ServerStatus.WrongCredentials)
        val tokenOnlyRule = expectations.name == "ampache"
        assertEquals(
            "the hint of error 40 on ${expectations.name} in the $saved method",
            expectations.tokenSignIn != TokenSignIn.WORKS && !(tokenOnlyRule && saved == SignInMethod.PASSWORD),
            status.hint != null,
        )
    }

    /**
     * TC-SRV-01-I and TC-SRV-05-I: the check of the server list and the form shows the software and version the server
     * reports ("Navidrome 0.64.2", the build in brackets cut), for the account's own method. A server saved with the
     * default token method that refuses it over plain HTTP is "method refused", never "wrong credentials".
     */
    @Test
    @SpecRequirement("OS-AUTH-002", "SUB-AUTH-001")
    fun theConnectionCheckShowsTheServerSoftwareAndVersion() {
        val account = user()
        live.scenario("ping", "connection-check", expected = "online with the software and version of the ping answer")

        val ownMethod = check(live.server(account))

        assertTrue("the check of the account's method is not online: $ownMethod", ownMethod is ServerStatus.Online)
        val detail = (ownMethod as ServerStatus.Online).detail.orEmpty()
        assertTrue("the status line does not start with the software name", detail.startsWith(expectations.displayName, ignoreCase = true))
        assertTrue("the status line does not hold the version", detail.contains(expectations.version))
        assertFalse("the build number was not cut", detail.contains("("))

        val byDefault = check(live.server(account, legacy = false))
        if (expectations.tokenSignIn == TokenSignIn.REFUSED) {
            assertEquals("a refused token is not a wrong password", ServerStatus.MethodRefused, byDefault)
        } else {
            assertTrue("the default method is not online: $byDefault", byDefault is ServerStatus.Online)
        }
    }

    private fun check(server: Server): ServerStatus {
        val answered = CountDownLatch(1)
        var status: ServerStatus? = null
        SystemServerConnectionChecker().check(server) {
            status = it
            answered.countDown()
        }
        assertTrue("the check did not answer", answered.await(30, TimeUnit.SECONDS))
        return status!!
    }

    // ---- discovery ---------------------------------------------------------------------------------------------

    /** What the start-up handshake of the app (`NetworkProfileFetcher`: `ping`, then `getOpenSubsonicExtensions`) learns. */
    private fun handshake(account: ServerUnderTest.Account): ProfileFetch.Answer {
        val fetch = runBlocking { NetworkProfileFetcher(addressFor = { it.address }).fetch(live.server(account)) }
        assertTrue("the start-up handshake got no answer from the network", fetch is ProfileFetch.Answer)
        return fetch as ProfileFetch.Answer
    }

    /** TC-SRV-14-I: the handshake reads the software, the versions and the extension list, per server (OS-EXT-001). */
    @Test
    @SpecRequirement("OS-EXT-001")
    fun theStartUpHandshakeReadsTheServerAndItsExtensions() {
        sut.assumeOperationSupported("getOpenSubsonicExtensions")
        val account = user()
        live.scenario("ping", "handshake", expected = "ping with openSubsonic true, type and serverVersion")
        live.scenario("getOpenSubsonicExtensions", "handshake", expected = "the server's extension list, each with versions")

        val answer = handshake(account)

        assertEquals("openSubsonic flag", expectations.openSubsonic, answer.openSubsonic)
        assertTrue("type '${answer.type}' is not the software ${expectations.displayName}", answer.type.equals(expectations.displayName, ignoreCase = true))
        assertTrue("serverVersion '${answer.serverVersion}' does not hold ${expectations.version}", answer.serverVersion.orEmpty().contains(expectations.version))
        assertFalse("no API version", answer.apiVersion.isNullOrBlank())
        val extensions = checkNotNull(answer.extensions) { "the extensions request got no clear answer" }
        val names = extensions.mapNotNull { it.name }.toSet()
        assertEquals("extensions the server declares", expectations.extensions, names)
        for (extension in extensions) {
            assertFalse("${extension.name} has no version", extension.versions.isNullOrEmpty())
            assertTrue("${extension.name} has a version below 1", extension.versions!!.all { it >= 1 })
        }
    }

    /** OS-EXT-001, TC-SRV-14-I: the extension list as the client reads it (`getOpenSubsonicExtensions`) is what the matrix expects. */
    @Test
    @SpecRequirement("OS-EXT-001")
    fun theExtensionListIsWhatTheExpectationsSay() {
        sut.assumeOperationSupported("getOpenSubsonicExtensions")
        val account = user()
        live.scenario("getOpenSubsonicExtensions", "ok", expected = "the list of extensions with their versions")

        val answer = envelopeOf(live.client(account).systemClient.getOpenSubsonicExtensions())

        assertEquals("status", ResponseStatus.OK, answer.status)
        val extensions = answer.openSubsonicExtensions.orEmpty()
        assertEquals(expectations.extensions, extensions.mapNotNull { it.name }.toSet())
        assertEquals("an extension is listed twice", extensions.size, extensions.mapNotNull { it.name }.toSet().size)
        // What the app reads: the extensions it uses must be offered at version 1, or the check `supports(name, 1)` is false.
        for (used in listOf("songLyrics", "transcodeOffset", "formPost", "topSongsByArtistId")) {
            if (expectations.declaresExtension(used)) {
                assertTrue("$used is not offered at version 1", extensions.first { it.name == used }.versions.orEmpty().contains(1))
            }
        }
    }

    /**
     * `getOpenSubsonicExtensions` before any sign-in (F-06: the list should be readable before the secret is known).
     * The specification makes it public; a server may still ask for credentials. Either way the answer is a Subsonic
     * envelope with the list or with error 10 (no `u`) or 40: never an HTTP error, never another code. What each server
     * does is printed for the record.
     */
    @Test
    @SpecRequirement("OS-EXT-001")
    fun theExtensionListBeforeSignInIsTheListOrAskForCredentials() {
        sut.assumeOperationSupported("getOpenSubsonicExtensions")
        live.scenario("getOpenSubsonicExtensions", "no-credentials", expected = "the list without credentials, or error 10")

        val reading = read(live.get("getOpenSubsonicExtensions", listOf("v" to "1.16.1", "c" to "Cithara", "f" to "json")))

        if (reading.status == ResponseStatus.OK) {
            val names = Regex("\"name\"\\s*:\\s*\"([A-Za-z]+)\"").findAll(reading.body).map { it.groupValues[1] }.toSet()
            assertEquals("the public list differs from the signed-in one", expectations.extensions, names)
            println("INTEG-020 measure: ${expectations.name} getOpenSubsonicExtensions without credentials: list")
        } else {
            assertEquals(ResponseStatus.FAILED, reading.status)
            assertTrue("error ${reading.code} is neither 10 nor 40", reading.code in listOf(10, 40))
            println("INTEG-020 measure: ${expectations.name} getOpenSubsonicExtensions without credentials: error ${reading.code}")
        }
    }

    /**
     * The version check (F-22, SUB-REQ-003, EXT-006): the server reports its API version, and no operation it implements
     * is refused because of it (`OperationVersions`). A server that reported a version below an operation it implements
     * would lose that operation in the app.
     */
    @Test
    @SpecRequirement("SUB-REQ-003", "OS-EXT-001")
    fun theReportedApiVersionRefusesNoOperationTheServerImplements() {
        val account = user()
        live.scenario("ping", "api-version", expected = "the envelope names the Subsonic API version the server speaks")

        val reported = handshake(account).apiVersion
        assertNotNull("no API version in the ping answer", reported)
        assertTrue("the API version '$reported' is not numeric", OperationVersions.parse(reported) != null)

        @Suppress("UNCHECKED_CAST")
        val table = OperationVersions::class.java.getDeclaredField("INTRODUCED_IN")
            .apply { isAccessible = true }
            .get(null) as Map<String, String>
        assertTrue("the table of operations is empty", table.isNotEmpty())
        val refused = table.keys.filter { expectations.supportsOperation(it) && !OperationVersions.isAvailable(it, reported) }
        assertTrue("operations the server implements but its version $reported refuses: $refused", refused.isEmpty())
    }

    // ---- API key (F-06) ----------------------------------------------------------------------------------------

    /**
     * What a server declaring `apiKeyAuthentication` does with a ping that carries `apiKey` alone (AUTH-007 reads this):
     * the answer is a Subsonic envelope, ok or an error that names the key (10, 40 or 44). The account's secret is the
     * key only on some servers (it is the account password on others), so acceptance is printed, not asserted.
     */
    @Test
    @SpecRequirement("OS-AUTH-002")
    fun apiKeyAloneIsAnsweredWithAnEnvelope() {
        val account = user()
        if (!expectations.declaresExtension("apiKeyAuthentication")) {
            SkipLedger.skip(SkipCategory.CAPABILITY_NOT_DECLARED, "${expectations.name} does not declare the apiKeyAuthentication extension")
        }
        live.scenario("ping", "api-key", expected = "ping with apiKey and no u, p, t or s")

        val reading = read(live.get("ping", listOf("apiKey" to account.secret, "v" to "1.16.1", "c" to "Cithara", "f" to "json")))

        if (reading.status == ResponseStatus.OK) {
            println("INTEG-020 measure: ${expectations.name} accepts the account's secret as apiKey")
        } else {
            assertEquals(ResponseStatus.FAILED, reading.status)
            assertTrue("error ${reading.code} is not one of 10, 40, 44", reading.code in listOf(10, 40, 44))
            println("INTEG-020 measure: ${expectations.name} refuses the account's secret as apiKey: error ${reading.code}")
        }
    }

    /**
     * F-06 (OS-AUTH-003): a server that declares `apiKeyAuthentication` can be signed in to with a key, with no user
     * name. Cithara has the token and the password methods only, so this fails today and is recorded as an expected
     * failure. It observes behaviour, not the existence of a name: the production sign-in
     * ([SystemRepository.checkUserCredential], as the form and the server list run it) is run against the server, and
     * every request it sends must carry `apiKey` and none of `u`, `t`, `s` or `p`, and the server must accept it. Today
     * the sign-in sends `u`, `t` and `s`; it passes when AUTH-008 makes the sign-in choose the key for such a server.
     * Whether the account's secret is the key depends on the server (see [apiKeyAloneIsAnsweredWithAnEnvelope]); the
     * values of the credentials are never printed.
     */
    @OpenFinding("F-06")
    @Test
    @SpecRequirement("OS-AUTH-003")
    fun clientSignsInWithAnApiKey() {
        if (!expectations.declaresExtension("apiKeyAuthentication")) {
            SkipLedger.skip(SkipCategory.CAPABILITY_NOT_DECLARED, "${expectations.name} does not declare the apiKeyAuthentication extension")
        }
        val account = user()
        live.scenario("ping", "signin-api-key", expected = "the sign-in sends apiKey and no u, t, s or p, and the server accepts it")
        val callback = Recorder()

        signIn(live.server(account, legacy = false), SignInMethod.TOKEN, secure = true, callback)

        val events = callback.await()
        val sent = live.takeRequests()
        assertTrue("the sign-in sent no request", sent.isNotEmpty())
        for (request in sent) {
            val names = request.requestUrl!!.queryParameterNames
            assertTrue("the sign-in request carries no apiKey (its parameters: ${names.sorted()})", "apiKey" in names)
            assertTrue("the sign-in request carries a user credential besides the key", names.none { it in listOf("u", "t", "s", "p") })
        }
        assertEquals("the server did not accept the key sign-in", listOf("success"), events)
    }
}
