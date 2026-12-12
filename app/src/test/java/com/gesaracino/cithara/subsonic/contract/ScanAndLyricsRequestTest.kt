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
 * TEST-008, library scan, lyrics and the two unused media declarations: what Cithara sends for
 * `startScan` and `getScanStatus` (`MediaLibraryScanningService`), `getLyrics`, `stream` and
 * `download` (`MediaRetrievalService`) and `getLyricsBySongId` (`OpenService`), through the real
 * client (`SubsonicClientRule`) and a mock server that answers with the in-memory fixtures of
 * `FixtureDispatcher`.
 *
 * Expected values come from the specification's parameter tables (`docs/api/evidence/spec-endpoints.md`,
 * commit dfbfccf, and `docs/api/OPENSUBSONIC_EXTENSIONS.md` for songLyrics), not from the client's code:
 *
 * | Operation | Required | Optional |
 * |---|---|---|
 * | startScan | none | none |
 * | getScanStatus | none | none |
 * | getLyrics | none | `artist`, `title` |
 * | getLyricsBySongId | `id` | `enhanced` (default false; songLyrics version 2) |
 * | stream | `id` | `maxBitRate`, `format`, `timeOffset`, `size`, `estimateContentLength`, `converted` |
 * | download | `id` | none |
 *
 * `stream` and `download` are declared as Retrofit calls but never called through them: media
 * URLs are built by `MusicUtil` and tested by TEST-011. Their tests are named "NeverCalled".
 * Cithara passes only `id`, `maxBitRate` and `format` to `stream`, and no `enhanced` to
 * `getLyricsBySongId` (optional, default false), so the requests carry only those.
 *
 * Nothing here prints or asserts a credential value.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class ScanAndLyricsRequestTest {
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

    // ---- startScan ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-007")
    fun startScanSendsOnlyTheCommonParameters() {
        val client = tokenClient()

        sent(client, "startScan", client.mediaLibraryScanningClient.startScan())
            .onlyParameters(*common())
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun startScanInLegacyModeSendsThePassword() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "startScan", client.mediaLibraryScanningClient.startScan(), legacy = true)
            .onlyParameters(*common(legacy = true))
    }

    // ---- getScanStatus ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-007")
    fun getScanStatusSendsOnlyTheCommonParameters() {
        val client = tokenClient()

        sent(client, "getScanStatus", client.mediaLibraryScanningClient.getScanStatus())
            .onlyParameters(*common())
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun getScanStatusInLegacyModeSendsThePassword() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "getScanStatus", client.mediaLibraryScanningClient.getScanStatus(), legacy = true)
            .onlyParameters(*common(legacy = true))
    }

    // ---- getLyrics ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007")
    fun getLyricsSendsTheArtistAndTheTitle() {
        val client = tokenClient()

        sent(client, "getLyrics", client.mediaRetrievalClient.getLyrics("Miles Davis", "So What"))
            .onlyParameters(*common(), "artist", "title")
            .parameterValues("artist", "Miles Davis")
            .parameterValues("title", "So What")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getLyricsOmitsANullArtist() {
        val client = tokenClient()

        sent(client, "getLyrics", client.mediaRetrievalClient.getLyrics(null, "So What"))
            .onlyParameters(*common(), "title")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getLyricsOmitsANullTitle() {
        val client = tokenClient()

        sent(client, "getLyrics", client.mediaRetrievalClient.getLyrics("Miles Davis", null))
            .onlyParameters(*common(), "artist")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getLyricsWithNoArtistAndNoTitleSendsOnlyTheCommonParameters() {
        val client = tokenClient()

        sent(client, "getLyrics", client.mediaRetrievalClient.getLyrics(null, null))
            .onlyParameters(*common())
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun getLyricsInLegacyModeSendsThePasswordAndTheParameters() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "getLyrics", client.mediaRetrievalClient.getLyrics("Miles Davis", "So What"), legacy = true)
            .onlyParameters(*common(legacy = true), "artist", "title")
            .parameterValues("artist", "Miles Davis")
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun getLyricsEncodesTheArtistAndTheTitleWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "getLyrics", client.mediaRetrievalClient.getLyrics(SPECIAL, SPECIAL))
            .encodedValue("artist", SPECIAL)
            .encodedValue("title", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun getLyricsEncodesTheNamesOfARealisticTrack() {
        val client = tokenClient()

        sent(client, "getLyrics", client.mediaRetrievalClient.getLyrics("Beyoncé & Jay-Z", "Drunk in Love #1 (100% + more)"))
            .encodedValue("artist", "Beyoncé & Jay-Z")
            .encodedValue("title", "Drunk in Love #1 (100% + more)")
    }

    // ---- getLyricsBySongId (OpenSubsonic songLyrics) ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007", "OS-LYRICS-001")
    fun getLyricsBySongIdSendsTheIdOnceAndNoEnhanced() {
        val client = tokenClient()

        sent(client, "getLyricsBySongId", client.openClient.getLyricsBySongId(SONG_ID))
            .onlyParameters(*common(), "id")
            .parameterValues("id", SONG_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007", "OS-LYRICS-001")
    fun getLyricsBySongIdInLegacyModeSendsThePasswordAndTheId() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "getLyricsBySongId", client.openClient.getLyricsBySongId(SONG_ID), legacy = true)
            .onlyParameters(*common(legacy = true), "id")
            .parameterValues("id", SONG_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun getLyricsBySongIdEncodesAnIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "getLyricsBySongId", client.openClient.getLyricsBySongId(SPECIAL))
            .encodedValue("id", SPECIAL)
    }

    // ---- stream (declared, never called through Retrofit: media URLs are built by MusicUtil, TEST-011) ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-007", "SUB-MEDIA-001")
    fun streamNeverCalledSendsTheIdTheBitRateAndTheFormat() {
        val client = tokenClient()

        sent(client, "stream", client.mediaRetrievalClient.stream(SONG_ID, 192, "mp3"))
            .onlyParameters(*common(), "id", "maxBitRate", "format")
            .parameterValues("id", SONG_ID)
            .parameterValues("maxBitRate", "192")
            .parameterValues("format", "mp3")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-MEDIA-001")
    fun streamNeverCalledOmitsANullBitRateAndANullFormat() {
        val client = tokenClient()

        sent(client, "stream", client.mediaRetrievalClient.stream(SONG_ID, null, null))
            .onlyParameters(*common(), "id")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-MEDIA-001")
    fun streamNeverCalledKeepsAMaxBitRateOfZero() {
        val client = tokenClient()

        // maxBitRate 0 means "no limit": the zero must reach the server.
        sent(client, "stream", client.mediaRetrievalClient.stream(SONG_ID, 0, null))
            .onlyParameters(*common(), "id", "maxBitRate")
            .parameterValues("maxBitRate", "0")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-MEDIA-001")
    fun streamNeverCalledKeepsTheRawFormat() {
        val client = tokenClient()

        sent(client, "stream", client.mediaRetrievalClient.stream(SONG_ID, null, "raw"))
            .onlyParameters(*common(), "id", "format")
            .parameterValues("format", "raw")
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun streamNeverCalledInLegacyModeSendsThePasswordAndTheParameters() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "stream", client.mediaRetrievalClient.stream(SONG_ID, 128, "opus"), legacy = true)
            .onlyParameters(*common(legacy = true), "id", "maxBitRate", "format")
            .parameterValues("maxBitRate", "128")
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun streamNeverCalledEncodesAnIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "stream", client.mediaRetrievalClient.stream(SPECIAL, null, null))
            .encodedValue("id", SPECIAL)
    }

    // ---- download (declared, never called through Retrofit) ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007", "SUB-MEDIA-002")
    fun downloadNeverCalledSendsTheIdOnce() {
        val client = tokenClient()

        sent(client, "download", client.mediaRetrievalClient.download(SONG_ID))
            .onlyParameters(*common(), "id")
            .parameterValues("id", SONG_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun downloadNeverCalledInLegacyModeSendsThePasswordAndTheId() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "download", client.mediaRetrievalClient.download(SONG_ID), legacy = true)
            .onlyParameters(*common(legacy = true), "id")
            .parameterValues("id", SONG_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun downloadNeverCalledEncodesAnIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "download", client.mediaRetrievalClient.download(SPECIAL))
            .encodedValue("id", SPECIAL)
    }

    private companion object {
        val OPERATIONS = listOf("startScan", "getScanStatus", "getLyrics", "getLyricsBySongId", "stream", "download")

        /** `u`, `v`, `c`, `f` and the token pair. */
        val TOKEN_COMMON = arrayOf("u", "v", "c", "f", "t", "s")

        /** `u`, `v`, `c`, `f` and the password. */
        val LEGACY_COMMON = arrayOf("u", "v", "c", "f", "p")

        const val SONG_ID = "so-123"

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
            origin = "ScanAndLyricsRequestTest",
        )
    }
}
