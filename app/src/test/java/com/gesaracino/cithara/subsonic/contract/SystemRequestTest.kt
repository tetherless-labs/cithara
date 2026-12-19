package com.gesaracino.cithara.subsonic.contract

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.testutil.subsonic.Fixture
import com.gesaracino.cithara.testutil.subsonic.FixtureDispatcher
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import okio.ByteString.Companion.encodeUtf8
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call
import java.net.InetAddress
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/**
 * TEST-005, system operations: what Cithara sends for `ping`, `getLicense` and
 * `getOpenSubsonicExtensions`, through the real client (`SubsonicClientRule`) and a mock server
 * that answers with the in-memory fixtures of `FixtureDispatcher`.
 *
 * Expected values come from the specification (`Endpoints/ping.md`, `getLicense.md`,
 * `getOpenSubsonicExtensions.md`: none of the three has a parameter, since 1.0.0 for the first two)
 * and from the authentication rules of `api-reference.md`, not from the client's code. The one
 * value read from the client is the declared protocol version, which `v` must equal.
 *
 * Nothing here prints or asserts a credential value: `RequestAssertions` checks the shape of `t`
 * and `s`, and that `t` is md5(password + salt), without exposing them.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class SystemRequestTest {
    private val mock = MockWebServer()
    private val dispatcher = FixtureDispatcher(OPERATIONS.map { okFixture(it) })

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @Before
    fun startServer() {
        mock.dispatcher = dispatcher
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }

    private fun takeRequest(): RecordedRequest {
        val request = mock.takeRequest(5, TimeUnit.SECONDS)
        assertNotNull("the client sent no request", request)
        return request!!
    }

    /** Executes [call], checks the mock served the fixture of [operation], and returns the request. */
    private fun send(operation: String, call: Call<ApiResponse>): RecordedRequest {
        val response = call.execute()
        assertTrue("the mock server answered HTTP ${response.code()}", response.isSuccessful)
        val request = takeRequest()
        assertTrue("an operation had no fixture: ${dispatcher.unmatched}", dispatcher.unmatched.isEmpty())
        assertEquals(listOf("spec-dfbfccf/$operation/ok"), dispatcher.served.takeLast(1))
        return request
    }

    /**
     * Method, path and the common parameters of every request: `u`, `v` (the client's declared
     * version), `c` and `f=json`, plus token credentials (`t` and `s`) or, when [legacy], `p`.
     */
    private fun RequestAssertions.common(
        client: Subsonic,
        name: String,
        legacy: Boolean = false,
        user: String = subsonic.user,
        password: String = subsonic.password,
    ) = apply {
        method("GET")
        path("/rest/$name")
        operation(name)
        parameter("v", client.apiVersion.versionString)
        parameter("c", "Cithara")
        parameter("f", "json")
        if (legacy) passwordCredentials(user) else tokenCredentials(user, password)
    }

    // ---- ping ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-007")
    fun pingSendsTheCommonParametersWithTokenAuthentication() {
        val client = subsonic.client(lowSecurity = false)

        RequestAssertions.of(send("ping", client.systemClient.ping()))
            .common(client, "ping")
            .onlyParameters(*TOKEN_COMMON)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-007")
    fun pingInLegacyModeSendsThePasswordAndNoTokenOrSalt() {
        val client = subsonic.client(lowSecurity = true)

        RequestAssertions.of(send("ping", client.systemClient.ping()))
            .common(client, "ping", legacy = true)
            .onlyParameters(*LEGACY_COMMON)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001")
    fun pingOfASignedInClientSendsTheTokenParameters() {
        val client = subsonic.signIn(lowSecurity = false)

        RequestAssertions.of(send("ping", client.systemClient.ping()))
            .common(client, "ping")
            .onlyParameters(*TOKEN_COMMON)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001")
    fun pingOfASignedInLegacyClientSendsThePassword() {
        val client = subsonic.signIn(lowSecurity = true)

        RequestAssertions.of(send("ping", client.systemClient.ping()))
            .common(client, "ping", legacy = true)
            .onlyParameters(*LEGACY_COMMON)
    }

    @Test
    @SpecRequirement("SUB-REQ-001")
    fun pingDeclaresAWellFormedProtocolVersion() {
        val client = subsonic.client()

        val sent = RequestAssertions.of(send("ping", client.systemClient.ping()))

        // `v` is compared with the client's own constant everywhere; here, that it is a version.
        assertTrue(
            "the declared version is not major.minor.patch",
            Regex("[0-9]+\\.[0-9]+\\.[0-9]+").matches(client.apiVersion.versionString),
        )
        sent.parameter("v", client.apiVersion.versionString)
    }

    @Test
    @SpecRequirement("SUB-REQ-007")
    fun pingIsAddressedUnderTheServerBasePathAndWithoutViewSuffix() {
        val base = subsonic.server().address
        val client = subsonic.client(subsonic.server().copy(address = "$base/music/navidrome"))

        RequestAssertions.of(send("ping", client.systemClient.ping()))
            .method("GET")
            .path("/music/navidrome/rest/ping")
            .operation("ping")
    }

    @Test
    @SpecRequirement("SUB-REQ-007")
    fun pingWithATrailingSlashInTheAddressDoesNotDoubleTheSlash() {
        val base = subsonic.server().address
        val client = subsonic.client(subsonic.server().copy(address = "$base/"))

        RequestAssertions.of(send("ping", client.systemClient.ping()))
            .method("GET")
            .path("/rest/ping")
    }

    @Test
    @SpecRequirement("SUB-AUTH-005", "SUB-AUTH-002")
    fun pingEncodesAUserNameWithUnicodeAndReservedCharacters() {
        val user = "Zoë & Co #1 100%+"
        val client = subsonic.client(subsonic.server(lowSecurity = false).copy(username = user))

        RequestAssertions.of(send("ping", client.systemClient.ping()))
            .common(client, "ping", user = user)
            .encodedValue("u", user)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005", "SUB-AUTH-002")
    fun pingTokenOfAPasswordWithReservedCharactersIsTheMd5OfPasswordAndSalt() {
        val password = "p&ss #+% w0rd"
        val client = subsonic.client(subsonic.server(lowSecurity = false).copy(password = password))

        RequestAssertions.of(send("ping", client.systemClient.ping()))
            .common(client, "ping", password = password)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun pingInLegacyModeEncodesAUserNameWithUnicodeAndReservedCharacters() {
        val user = "Zoë & Co #1 100%+"
        val client = subsonic.client(subsonic.server(lowSecurity = true).copy(username = user))

        RequestAssertions.of(send("ping", client.systemClient.ping()))
            .common(client, "ping", legacy = true, user = user)
            .encodedValue("u", user)
    }

    @Test
    @SpecRequirement("SUB-AUTH-003")
    fun pingSendsASaltOfAtLeastSixCharacters() {
        val client = subsonic.client(lowSecurity = false)

        val salt = send("ping", client.systemClient.ping()).requestUrl!!.queryParameter("s").orEmpty()

        // The value of the salt is not printed.
        assertTrue("the salt has fewer than six characters (${salt.length})", salt.length >= 6)
    }

    @Test
    fun pingKeepsTheStoredSaltAndTokenAcrossCalls() {
        val client = subsonic.client(lowSecurity = false)

        val first = send("ping", client.systemClient.ping()).requestUrl!!
        val second = send("ping", client.systemClient.ping()).requestUrl!!

        assertNotNull(first.queryParameter("s"))
        assertNotNull(first.queryParameter("t"))
        // Not assertEquals: its message would print the salt and the token.
        assertTrue("two pings of one client used different salts", first.queryParameter("s") == second.queryParameter("s"))
        assertTrue("two pings of one client used different tokens", first.queryParameter("t") == second.queryParameter("t"))
    }

    // ---- getLicense (declared, never called by Cithara) ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-007")
    fun getLicenseNeverCalledSendsOnlyTheCommonParameters() {
        val client = subsonic.client(lowSecurity = false)

        RequestAssertions.of(send("getLicense", client.systemClient.getLicense()))
            .common(client, "getLicense")
            .onlyParameters(*TOKEN_COMMON)
    }

    // ---- getOpenSubsonicExtensions ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-007")
    fun getOpenSubsonicExtensionsSendsOnlyTheCommonParameters() {
        val client = subsonic.client(lowSecurity = false)

        RequestAssertions.of(send("getOpenSubsonicExtensions", client.systemClient.getOpenSubsonicExtensions()))
            .common(client, "getOpenSubsonicExtensions")
            .onlyParameters(*TOKEN_COMMON)
    }

    // ---- Legacy mode on the two other operations (ping has its own test above) ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun getLicenseNeverCalledInLegacyModeSendsThePassword() {
        val client = subsonic.client(lowSecurity = true)

        RequestAssertions.of(send("getLicense", client.systemClient.getLicense()))
            .common(client, "getLicense", legacy = true)
            .onlyParameters(*LEGACY_COMMON)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun getOpenSubsonicExtensionsInLegacyModeSendsThePassword() {
        val client = subsonic.client(lowSecurity = true)

        RequestAssertions.of(send("getOpenSubsonicExtensions", client.systemClient.getOpenSubsonicExtensions()))
            .common(client, "getOpenSubsonicExtensions", legacy = true)
            .onlyParameters(*LEGACY_COMMON)
    }

    private companion object {
        val OPERATIONS = listOf("ping", "getLicense", "getOpenSubsonicExtensions")

        /** `u`, `v`, `c`, `f` and the token pair. */
        val TOKEN_COMMON = arrayOf("u", "v", "c", "f", "t", "s")

        /** `u`, `v`, `c`, `f` and the password. */
        val LEGACY_COMMON = arrayOf("u", "v", "c", "f", "p")

        const val OK_BODY = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""

        /** A stand-in answer for [operation]: only the request is under test, not the answer. */
        fun okFixture(operation: String) = Fixture(
            formatVersion = Fixture.FORMAT_VERSION,
            metadata = Fixture.Metadata(
                server = "spec",
                serverVersion = "dfbfccf",
                imageDigest = "n/a",
                operation = operation,
                scenario = "ok",
                recordedAt = LocalDate.parse("2026-11-26"),
                expected = "Any well-formed ok answer: the test checks the request, not the parsing.",
                specRef = "Endpoints/$operation.md",
                source = Fixture.Source.SPECIFICATION_EXAMPLE,
            ),
            request = Fixture.Request("GET", "/rest/$operation", emptyMap(), emptyMap()),
            response = Fixture.Response(
                status = 200,
                headers = listOf("Content-Type" to "application/json"),
                body = OK_BODY.encodeUtf8(),
                binary = null,
            ),
            origin = "SystemRequestTest",
        )
    }
}
