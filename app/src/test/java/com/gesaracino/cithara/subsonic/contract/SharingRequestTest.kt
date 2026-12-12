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
 * TEST-008, shares: what Cithara sends for the four operations of `SharingService`, through the
 * real client (`SubsonicClientRule`) and a mock server that answers with the in-memory fixtures of
 * `FixtureDispatcher`.
 *
 * Expected values come from the specification's parameter tables (`docs/api/evidence/spec-endpoints.md`,
 * commit dfbfccf), not from the client's code:
 *
 * | Operation | Required | Optional |
 * |---|---|---|
 * | getShares | none | none |
 * | createShare | `id` (song, album or video) | `description`, `expires` |
 * | updateShare | `id` (the share) | `description`, `expires` |
 * | deleteShare | `id` (the share) | none |
 *
 * `description` and `expires` are boxed in the declaration, so a null one is omitted and a zero
 * `expires` is sent (SUB-REQ-005); `expires` is a time in milliseconds since 1970, sent whole.
 * Each declaration takes one `id`: no share operation of Cithara sends a list, so there is no
 * repeated key to check (SUB-REQ-006 is covered as "the id is sent once").
 *
 * Nothing here prints or asserts a credential value.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class SharingRequestTest {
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

    // ---- getShares ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-007")
    fun getSharesSendsOnlyTheCommonParameters() {
        val client = tokenClient()

        sent(client, "getShares", client.sharingClient.getShares())
            .onlyParameters(*common())
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun getSharesInLegacyModeSendsThePassword() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "getShares", client.sharingClient.getShares(), legacy = true)
            .onlyParameters(*common(legacy = true))
    }

    // ---- createShare ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007", "SUB-SHARE-001")
    fun createShareSendsTheIdTheDescriptionAndTheExpiry() {
        val client = tokenClient()

        sent(client, "createShare", client.sharingClient.createShare(ITEM_ID, "For Anna", EXPIRES))
            .onlyParameters(*common(), "id", "description", "expires")
            .parameterValues("id", ITEM_ID)
            .parameterValues("description", "For Anna")
            .parameterValues("expires", EXPIRES.toString())
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-SHARE-001")
    fun createShareOmitsANullDescriptionAndANullExpiry() {
        val client = tokenClient()

        sent(client, "createShare", client.sharingClient.createShare(ITEM_ID, null, null))
            .onlyParameters(*common(), "id")
            .parameterValues("id", ITEM_ID)
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-SHARE-001")
    fun createShareSendsTheDescriptionWithoutAnExpiry() {
        val client = tokenClient()

        sent(client, "createShare", client.sharingClient.createShare(ITEM_ID, "No end", null))
            .onlyParameters(*common(), "id", "description")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-SHARE-001")
    fun createShareSendsTheExpiryWithoutADescription() {
        val client = tokenClient()

        sent(client, "createShare", client.sharingClient.createShare(ITEM_ID, null, EXPIRES))
            .onlyParameters(*common(), "id", "expires")
            .parameterValues("expires", EXPIRES.toString())
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun createShareKeepsAnExpiryOfZero() {
        val client = tokenClient()

        sent(client, "createShare", client.sharingClient.createShare(ITEM_ID, null, 0L))
            .onlyParameters(*common(), "id", "expires")
            .parameterValues("expires", "0")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun createShareKeepsAnEmptyDescription() {
        val client = tokenClient()

        sent(client, "createShare", client.sharingClient.createShare(ITEM_ID, "", null))
            .onlyParameters(*common(), "id", "description")
            .parameterValues("description", "")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun createShareSendsAnExpiryBeyondTheIntRangeWhole() {
        val client = tokenClient()

        // Milliseconds since 1970 in the year 2100: more than 32 bits.
        sent(client, "createShare", client.sharingClient.createShare(ITEM_ID, null, 4_102_444_800_000L))
            .parameterValues("expires", "4102444800000")
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun createShareInLegacyModeSendsThePasswordAndTheParameters() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "createShare", client.sharingClient.createShare(ITEM_ID, "For Anna", EXPIRES), legacy = true)
            .onlyParameters(*common(legacy = true), "id", "description", "expires")
            .parameterValues("id", ITEM_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun createShareEncodesADescriptionWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "createShare", client.sharingClient.createShare(ITEM_ID, SPECIAL, null))
            .encodedValue("description", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun createShareEncodesAnIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "createShare", client.sharingClient.createShare(SPECIAL, null, null))
            .encodedValue("id", SPECIAL)
    }

    // ---- updateShare ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007", "SUB-SHARE-001")
    fun updateShareSendsTheIdTheDescriptionAndTheExpiry() {
        val client = tokenClient()

        sent(client, "updateShare", client.sharingClient.updateShare(SHARE_ID, "New text", EXPIRES))
            .onlyParameters(*common(), "id", "description", "expires")
            .parameterValues("id", SHARE_ID)
            .parameterValues("description", "New text")
            .parameterValues("expires", EXPIRES.toString())
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-SHARE-001")
    fun updateShareOmitsANullDescriptionAndANullExpiry() {
        val client = tokenClient()

        sent(client, "updateShare", client.sharingClient.updateShare(SHARE_ID, null, null))
            .onlyParameters(*common(), "id")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-SHARE-001")
    fun updateShareSendsOnlyTheDescriptionWhenTheExpiryIsNull() {
        val client = tokenClient()

        sent(client, "updateShare", client.sharingClient.updateShare(SHARE_ID, "Only text", null))
            .onlyParameters(*common(), "id", "description")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-SHARE-001")
    fun updateShareSendsOnlyTheExpiryWhenTheDescriptionIsNull() {
        val client = tokenClient()

        sent(client, "updateShare", client.sharingClient.updateShare(SHARE_ID, null, EXPIRES))
            .onlyParameters(*common(), "id", "expires")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun updateShareKeepsAnExpiryOfZero() {
        val client = tokenClient()

        // Zero is a value, not an absent one: it is sent as `expires=0`.
        sent(client, "updateShare", client.sharingClient.updateShare(SHARE_ID, null, 0L))
            .onlyParameters(*common(), "id", "expires")
            .parameterValues("expires", "0")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun updateShareKeepsAnEmptyDescription() {
        val client = tokenClient()

        sent(client, "updateShare", client.sharingClient.updateShare(SHARE_ID, "", null))
            .onlyParameters(*common(), "id", "description")
            .parameterValues("description", "")
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun updateShareInLegacyModeSendsThePasswordAndTheParameters() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "updateShare", client.sharingClient.updateShare(SHARE_ID, "New text", EXPIRES), legacy = true)
            .onlyParameters(*common(legacy = true), "id", "description", "expires")
            .parameterValues("id", SHARE_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun updateShareEncodesADescriptionWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "updateShare", client.sharingClient.updateShare(SHARE_ID, SPECIAL, null))
            .encodedValue("description", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun updateShareEncodesAnIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "updateShare", client.sharingClient.updateShare(SPECIAL, null, null))
            .encodedValue("id", SPECIAL)
    }

    // ---- deleteShare ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007")
    fun deleteShareSendsTheIdOnce() {
        val client = tokenClient()

        sent(client, "deleteShare", client.sharingClient.deleteShare(SHARE_ID))
            .onlyParameters(*common(), "id")
            .parameterValues("id", SHARE_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun deleteShareInLegacyModeSendsThePasswordAndTheId() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "deleteShare", client.sharingClient.deleteShare(SHARE_ID), legacy = true)
            .onlyParameters(*common(legacy = true), "id")
            .parameterValues("id", SHARE_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun deleteShareEncodesAnIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "deleteShare", client.sharingClient.deleteShare(SPECIAL))
            .encodedValue("id", SPECIAL)
    }

    private companion object {
        val OPERATIONS = listOf("getShares", "createShare", "updateShare", "deleteShare")

        /** `u`, `v`, `c`, `f` and the token pair. */
        val TOKEN_COMMON = arrayOf("u", "v", "c", "f", "t", "s")

        /** `u`, `v`, `c`, `f` and the password. */
        val LEGACY_COMMON = arrayOf("u", "v", "c", "f", "p")

        const val ITEM_ID = "al-789"
        const val SHARE_ID = "sh-123"

        /** 2033-05-18T03:33:20Z in milliseconds since 1970. */
        const val EXPIRES = 2_000_000_000_000L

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
            origin = "SharingRequestTest",
        )
    }
}
