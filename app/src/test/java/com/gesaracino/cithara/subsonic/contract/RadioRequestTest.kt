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
 * TEST-008, internet radio: what Cithara sends for the four operations of `InternetRadioService`,
 * through the real client (`SubsonicClientRule`) and a mock server that answers with the in-memory
 * fixtures of `FixtureDispatcher`.
 *
 * Expected values come from the specification's parameter tables (`docs/api/evidence/spec-endpoints.md`,
 * commit dfbfccf), not from the client's code:
 *
 * | Operation | Required | Optional |
 * |---|---|---|
 * | getInternetRadioStations | none | none |
 * | createInternetRadioStation | `streamUrl`, `name` | `homepageUrl` |
 * | updateInternetRadioStation | `id`, `streamUrl`, `name` | `homepageUrl` |
 * | deleteInternetRadioStation | `id` | none |
 *
 * The specification makes `homepageUrl` optional, so a null one is omitted and a write without it
 * is a correct request (SUB-RADIO-001). A server that fails such a request (Ampache, F-19) is a
 * server behaviour, tested against the servers in the integration tasks and worked around by
 * SYNC-002; it is not a deviation of the request, so nothing here is ignored.
 *
 * Nothing here prints or asserts a credential value.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class RadioRequestTest {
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

    /**
     * Executes [call], checks the mock served the fixture of [operation], and asserts the common
     * parts: GET, path, `v`, `c`, `f` and the credentials of the chosen mode.
     */
    private fun sent(
        client: Subsonic,
        operation: String,
        call: Call<ApiResponse>,
        legacy: Boolean = false,
    ): RequestAssertions {
        val response = call.execute()
        assertTrue("the mock server answered HTTP ${response.code()}", response.isSuccessful)
        val request = takeRequest()
        assertTrue("an operation had no fixture: ${dispatcher.unmatched}", dispatcher.unmatched.isEmpty())
        assertEquals(listOf("spec-dfbfccf/$operation/ok"), dispatcher.served.takeLast(1))
        return RequestAssertions.of(request)
            .method("GET")
            .path("/rest/$operation")
            .operation(operation)
            .parameter("v", client.apiVersion.versionString)
            .parameter("c", "Cithara")
            .parameter("f", "json")
            .let { if (legacy) it.passwordCredentials(subsonic.user) else it.tokenCredentials(subsonic.user, subsonic.password) }
    }

    private fun common(legacy: Boolean = false) = if (legacy) LEGACY_COMMON else TOKEN_COMMON

    private fun tokenClient() = subsonic.client(lowSecurity = false)

    // ---- getInternetRadioStations ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-007", "SUB-RADIO-002")
    fun getInternetRadioStationsSendsOnlyTheCommonParameters() {
        val client = tokenClient()

        sent(client, "getInternetRadioStations", client.internetRadioClient.getInternetRadioStations())
            .onlyParameters(*common())
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun getInternetRadioStationsInLegacyModeSendsThePassword() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "getInternetRadioStations", client.internetRadioClient.getInternetRadioStations(), legacy = true)
            .onlyParameters(*common(legacy = true))
    }

    // ---- createInternetRadioStation ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007", "SUB-RADIO-001")
    fun createInternetRadioStationSendsTheStreamUrlTheNameAndTheHomePage() {
        val client = tokenClient()

        sent(client, "createInternetRadioStation", client.internetRadioClient.createInternetRadioStation(STREAM_URL, "Jazz FM", HOME_URL))
            .onlyParameters(*common(), "streamUrl", "name", "homepageUrl")
            .parameterValues("streamUrl", STREAM_URL)
            .parameterValues("name", "Jazz FM")
            .parameterValues("homepageUrl", HOME_URL)
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-RADIO-001")
    fun createInternetRadioStationOmitsANullHomePage() {
        val client = tokenClient()

        // homepageUrl is optional in the specification; a write without it is a valid request (F-19 is
        // an Ampache behaviour, not a deviation of the request).
        sent(client, "createInternetRadioStation", client.internetRadioClient.createInternetRadioStation(STREAM_URL, "Jazz FM", null))
            .onlyParameters(*common(), "streamUrl", "name")
            .lacksParameters("homepageUrl")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-RADIO-001")
    fun createInternetRadioStationKeepsAnEmptyHomePage() {
        val client = tokenClient()

        // An empty string is a value, not an absent one: it is sent as `homepageUrl=`.
        sent(client, "createInternetRadioStation", client.internetRadioClient.createInternetRadioStation(STREAM_URL, "Jazz FM", ""))
            .onlyParameters(*common(), "streamUrl", "name", "homepageUrl")
            .parameterValues("homepageUrl", "")
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun createInternetRadioStationInLegacyModeSendsThePasswordAndTheParameters() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "createInternetRadioStation", client.internetRadioClient.createInternetRadioStation(STREAM_URL, "Jazz FM", HOME_URL), legacy = true)
            .onlyParameters(*common(legacy = true), "streamUrl", "name", "homepageUrl")
            .parameterValues("streamUrl", STREAM_URL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun createInternetRadioStationEncodesANameWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "createInternetRadioStation", client.internetRadioClient.createInternetRadioStation(STREAM_URL, SPECIAL, HOME_URL))
            .encodedValue("name", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun createInternetRadioStationEncodesUrlsThatHaveTheirOwnQuery() {
        val client = tokenClient()

        sent(client, "createInternetRadioStation", client.internetRadioClient.createInternetRadioStation(STREAM_URL_WITH_QUERY, "Jazz FM", HOME_URL_WITH_QUERY))
            .onlyParameters(*common(), "streamUrl", "name", "homepageUrl")
            .encodedValue("streamUrl", STREAM_URL_WITH_QUERY)
            .encodedValue("homepageUrl", HOME_URL_WITH_QUERY)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun createInternetRadioStationEncodesUrlsWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "createInternetRadioStation", client.internetRadioClient.createInternetRadioStation(SPECIAL, "Jazz FM", SPECIAL))
            .encodedValue("streamUrl", SPECIAL)
            .encodedValue("homepageUrl", SPECIAL)
    }

    // ---- updateInternetRadioStation ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007", "SUB-RADIO-001")
    fun updateInternetRadioStationSendsTheIdTheStreamUrlTheNameAndTheHomePage() {
        val client = tokenClient()

        sent(client, "updateInternetRadioStation", client.internetRadioClient.updateInternetRadioStation(STATION_ID, STREAM_URL, "Jazz FM", HOME_URL))
            .onlyParameters(*common(), "id", "streamUrl", "name", "homepageUrl")
            .parameterValues("id", STATION_ID)
            .parameterValues("streamUrl", STREAM_URL)
            .parameterValues("name", "Jazz FM")
            .parameterValues("homepageUrl", HOME_URL)
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-RADIO-001")
    fun updateInternetRadioStationOmitsANullHomePage() {
        val client = tokenClient()

        sent(client, "updateInternetRadioStation", client.internetRadioClient.updateInternetRadioStation(STATION_ID, STREAM_URL, "Jazz FM", null))
            .onlyParameters(*common(), "id", "streamUrl", "name")
            .lacksParameters("homepageUrl")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-RADIO-001")
    fun updateInternetRadioStationKeepsAnEmptyHomePage() {
        val client = tokenClient()

        sent(client, "updateInternetRadioStation", client.internetRadioClient.updateInternetRadioStation(STATION_ID, STREAM_URL, "Jazz FM", ""))
            .onlyParameters(*common(), "id", "streamUrl", "name", "homepageUrl")
            .parameterValues("homepageUrl", "")
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun updateInternetRadioStationInLegacyModeSendsThePasswordAndTheParameters() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "updateInternetRadioStation", client.internetRadioClient.updateInternetRadioStation(STATION_ID, STREAM_URL, "Jazz FM", HOME_URL), legacy = true)
            .onlyParameters(*common(legacy = true), "id", "streamUrl", "name", "homepageUrl")
            .parameterValues("id", STATION_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun updateInternetRadioStationEncodesTheNameAndTheIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "updateInternetRadioStation", client.internetRadioClient.updateInternetRadioStation(SPECIAL, STREAM_URL, SPECIAL, HOME_URL))
            .encodedValue("id", SPECIAL)
            .encodedValue("name", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun updateInternetRadioStationEncodesUrlsThatHaveTheirOwnQuery() {
        val client = tokenClient()

        sent(client, "updateInternetRadioStation", client.internetRadioClient.updateInternetRadioStation(STATION_ID, STREAM_URL_WITH_QUERY, "Jazz FM", HOME_URL_WITH_QUERY))
            .encodedValue("streamUrl", STREAM_URL_WITH_QUERY)
            .encodedValue("homepageUrl", HOME_URL_WITH_QUERY)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun updateInternetRadioStationEncodesUrlsWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "updateInternetRadioStation", client.internetRadioClient.updateInternetRadioStation(STATION_ID, SPECIAL, "Jazz FM", SPECIAL))
            .encodedValue("streamUrl", SPECIAL)
            .encodedValue("homepageUrl", SPECIAL)
    }

    // ---- deleteInternetRadioStation ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007", "SUB-RADIO-001")
    fun deleteInternetRadioStationSendsTheIdOnce() {
        val client = tokenClient()

        sent(client, "deleteInternetRadioStation", client.internetRadioClient.deleteInternetRadioStation(STATION_ID))
            .onlyParameters(*common(), "id")
            .parameterValues("id", STATION_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun deleteInternetRadioStationInLegacyModeSendsThePasswordAndTheId() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "deleteInternetRadioStation", client.internetRadioClient.deleteInternetRadioStation(STATION_ID), legacy = true)
            .onlyParameters(*common(legacy = true), "id")
            .parameterValues("id", STATION_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun deleteInternetRadioStationEncodesAnIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "deleteInternetRadioStation", client.internetRadioClient.deleteInternetRadioStation(SPECIAL))
            .encodedValue("id", SPECIAL)
    }

    private companion object {
        val OPERATIONS = listOf(
            "getInternetRadioStations", "createInternetRadioStation", "updateInternetRadioStation", "deleteInternetRadioStation",
        )

        /** `u`, `v`, `c`, `f` and the token pair. */
        val TOKEN_COMMON = arrayOf("u", "v", "c", "f", "t", "s")

        /** `u`, `v`, `c`, `f` and the password. */
        val LEGACY_COMMON = arrayOf("u", "v", "c", "f", "p")

        const val STATION_ID = "ir-123"
        const val STREAM_URL = "https://stream.example.org:8443/live/jazz.mp3"
        const val HOME_URL = "https://www.example.org/jazz"
        const val STREAM_URL_WITH_QUERY = "https://stream.example.org/live?mount=jazz&token=a+b%20c#x"
        const val HOME_URL_WITH_QUERY = "https://www.example.org/radio?id=7&lang=it#top"

        /** Unicode, an emoji, a space, a quote and the characters that break an unescaped query. */
        const val SPECIAL = "Zoë €5 😀 & #1 +%41 \"q\" 100%"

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
            origin = "RadioRequestTest",
        )
    }
}
