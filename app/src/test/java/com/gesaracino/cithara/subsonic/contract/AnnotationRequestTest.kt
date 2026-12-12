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
 * TEST-007, media annotation: what Cithara sends for the four operations of `MediaAnnotationService`,
 * through the real client (`SubsonicClientRule`) and a mock server that answers with the in-memory
 * fixtures of `FixtureDispatcher`.
 *
 * Expected values come from the specification's parameter tables (`docs/api/evidence/spec-endpoints.md`,
 * commit dfbfccf), not from the client's code:
 *
 * | Operation | Required | Optional |
 * |---|---|---|
 * | star, unstar | none | `id`, `albumId`, `artistId` |
 * | setRating | `id`, `rating` (1 to 5, 0 removes the rating) | none |
 * | scrobble | `id` | `time` (milliseconds), `submission` (default true; false is "now playing") |
 *
 * `star` and `unstar` accept `id`, `albumId` and `artistId` as repeated keys, but Cithara passes one
 * string for each, so a request carries each key at most once: the tests check that, and that an
 * unset key is absent. `rating` is a primitive int and `submission` is always given, so both are
 * always sent, the zero and `false` too (SUB-REQ-005). `scrobble`'s `time` is sent only when the
 * caller gives one (SYNC-003, F-26): the play path of the app does, "now playing" and the
 * two-argument client call never do, and `onlyParameters` pins its absence there.
 *
 * Nothing here prints or asserts a credential value.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class AnnotationRequestTest {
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

    /** Executes [call], checks the mock served the fixture of [operation], and asserts the common parts. */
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

    // ---- star ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007", "SUB-ANNOT-001")
    fun starSendsTheSongIdAlone() {
        val client = tokenClient()

        sent(client, "star", client.mediaAnnotationClient.star(SONG_ID, null, null))
            .onlyParameters(*common(), "id")
            .parameterValues("id", SONG_ID)
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-ANNOT-001")
    fun starSendsTheAlbumIdAlone() {
        val client = tokenClient()

        sent(client, "star", client.mediaAnnotationClient.star(null, ALBUM_ID, null))
            .onlyParameters(*common(), "albumId")
            .parameterValues("albumId", ALBUM_ID)
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-ANNOT-001")
    fun starSendsTheArtistIdAlone() {
        val client = tokenClient()

        sent(client, "star", client.mediaAnnotationClient.star(null, null, ARTIST_ID))
            .onlyParameters(*common(), "artistId")
            .parameterValues("artistId", ARTIST_ID)
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-REQ-006", "SUB-ANNOT-001")
    fun starSendsAllThreeIdsEachOnce() {
        val client = tokenClient()

        sent(client, "star", client.mediaAnnotationClient.star(SONG_ID, ALBUM_ID, ARTIST_ID))
            .onlyParameters(*common(), "id", "albumId", "artistId")
            .parameterValues("id", SONG_ID)
            .parameterValues("albumId", ALBUM_ID)
            .parameterValues("artistId", ARTIST_ID)
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-ANNOT-001")
    fun starWithNoIdSendsOnlyTheCommonParameters() {
        val client = tokenClient()

        // Every parameter of star is optional in the specification: a null is absent, never "null".
        sent(client, "star", client.mediaAnnotationClient.star(null, null, null))
            .onlyParameters(*common())
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun starEncodesIdsWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "star", client.mediaAnnotationClient.star(SPECIAL, SPECIAL, SPECIAL))
            .encodedValue("id", SPECIAL)
            .encodedValue("albumId", SPECIAL)
            .encodedValue("artistId", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun starInLegacyModeSendsThePasswordAndTheId() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "star", client.mediaAnnotationClient.star(SONG_ID, null, null), legacy = true)
            .onlyParameters(*common(legacy = true), "id")
            .parameterValues("id", SONG_ID)
    }

    // ---- unstar ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007", "SUB-ANNOT-001")
    fun unstarSendsTheSongIdAlone() {
        val client = tokenClient()

        sent(client, "unstar", client.mediaAnnotationClient.unstar(SONG_ID, null, null))
            .onlyParameters(*common(), "id")
            .parameterValues("id", SONG_ID)
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-ANNOT-001")
    fun unstarSendsTheAlbumIdAlone() {
        val client = tokenClient()

        sent(client, "unstar", client.mediaAnnotationClient.unstar(null, ALBUM_ID, null))
            .onlyParameters(*common(), "albumId")
            .parameterValues("albumId", ALBUM_ID)
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-ANNOT-001")
    fun unstarSendsTheArtistIdAlone() {
        val client = tokenClient()

        sent(client, "unstar", client.mediaAnnotationClient.unstar(null, null, ARTIST_ID))
            .onlyParameters(*common(), "artistId")
            .parameterValues("artistId", ARTIST_ID)
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-REQ-006", "SUB-ANNOT-001")
    fun unstarSendsAllThreeIdsEachOnce() {
        val client = tokenClient()

        sent(client, "unstar", client.mediaAnnotationClient.unstar(SONG_ID, ALBUM_ID, ARTIST_ID))
            .onlyParameters(*common(), "id", "albumId", "artistId")
            .parameterValues("id", SONG_ID)
            .parameterValues("albumId", ALBUM_ID)
            .parameterValues("artistId", ARTIST_ID)
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-ANNOT-001")
    fun unstarWithNoIdSendsOnlyTheCommonParameters() {
        val client = tokenClient()

        sent(client, "unstar", client.mediaAnnotationClient.unstar(null, null, null))
            .onlyParameters(*common())
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun unstarEncodesIdsWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "unstar", client.mediaAnnotationClient.unstar(SPECIAL, SPECIAL, SPECIAL))
            .encodedValue("id", SPECIAL)
            .encodedValue("albumId", SPECIAL)
            .encodedValue("artistId", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun unstarInLegacyModeSendsThePasswordAndTheId() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "unstar", client.mediaAnnotationClient.unstar(SONG_ID, null, null), legacy = true)
            .onlyParameters(*common(legacy = true), "id")
            .parameterValues("id", SONG_ID)
    }

    // ---- setRating ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007", "SUB-ANNOT-002")
    fun setRatingSendsTheIdAndTheRating() {
        val client = tokenClient()

        sent(client, "setRating", client.mediaAnnotationClient.setRating(SONG_ID, 4))
            .onlyParameters(*common(), "id", "rating")
            .parameterValues("id", SONG_ID)
            .parameter("rating", "4")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-ANNOT-002")
    fun setRatingKeepsTheZeroThatRemovesTheRating() {
        val client = tokenClient()

        sent(client, "setRating", client.mediaAnnotationClient.setRating(SONG_ID, 0))
            .onlyParameters(*common(), "id", "rating")
            .parameter("rating", "0")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-ANNOT-002")
    fun setRatingSendsTheBoundariesOneAndFive() {
        val client = tokenClient()

        sent(client, "setRating", client.mediaAnnotationClient.setRating(SONG_ID, 1))
            .parameter("rating", "1")
        sent(client, "setRating", client.mediaAnnotationClient.setRating(SONG_ID, 5))
            .parameter("rating", "5")
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun setRatingEncodesAnIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "setRating", client.mediaAnnotationClient.setRating(SPECIAL, 3))
            .encodedValue("id", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun setRatingInLegacyModeSendsThePasswordAndTheRating() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "setRating", client.mediaAnnotationClient.setRating(SONG_ID, 0), legacy = true)
            .onlyParameters(*common(legacy = true), "id", "rating")
            .parameter("rating", "0")
    }

    // ---- scrobble ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007", "SUB-ANNOT-003")
    fun scrobbleSubmissionSendsTheIdAndSubmissionTrueWithoutTime() {
        val client = tokenClient()

        sent(client, "scrobble", client.mediaAnnotationClient.scrobble(SONG_ID, true))
            .onlyParameters(*common(), "id", "submission")
            .parameterValues("id", SONG_ID)
            .parameter("submission", "true")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-ANNOT-003")
    fun scrobbleNowPlayingKeepsSubmissionFalse() {
        val client = tokenClient()

        sent(client, "scrobble", client.mediaAnnotationClient.scrobble(SONG_ID, false))
            .onlyParameters(*common(), "id", "submission")
            .parameter("submission", "false")
    }

    @Test
    @SpecRequirement("SUB-ANNOT-003")
    fun scrobbleWithATimeSendsItInMillisecondsAndNothingElseIsAdded() {
        val client = tokenClient()

        sent(client, "scrobble", client.mediaAnnotationClient.scrobble(SONG_ID, true, PLAYED_AT))
            .onlyParameters(*common(), "id", "submission", "time")
            .parameter("submission", "true")
            .parameter("time", PLAYED_AT.toString())
    }

    @Test
    @SpecRequirement("SUB-ANNOT-003")
    fun scrobbleWithANullTimeLeavesTheParameterOut() {
        val client = tokenClient()

        sent(client, "scrobble", client.mediaAnnotationClient.scrobble(SONG_ID, true, null))
            .onlyParameters(*common(), "id", "submission")
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun scrobbleEncodesAnIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "scrobble", client.mediaAnnotationClient.scrobble(SPECIAL, true))
            .encodedValue("id", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun scrobbleInLegacyModeSendsThePasswordAndTheSubmissionFlag() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "scrobble", client.mediaAnnotationClient.scrobble(SONG_ID, false), legacy = true)
            .onlyParameters(*common(legacy = true), "id", "submission")
            .parameter("submission", "false")
    }

    private companion object {
        val OPERATIONS = listOf("star", "unstar", "setRating", "scrobble")

        /** `u`, `v`, `c`, `f` and the token pair. */
        val TOKEN_COMMON = arrayOf("u", "v", "c", "f", "t", "s")

        /** `u`, `v`, `c`, `f` and the password. */
        val LEGACY_COMMON = arrayOf("u", "v", "c", "f", "p")

        const val SONG_ID = "so-123"

        /** A play time in milliseconds since 1970, beyond what an `Int` holds. */
        const val PLAYED_AT = 1_795_675_543_059L
        const val ALBUM_ID = "al-456"
        const val ARTIST_ID = "ar-789"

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
            origin = "AnnotationRequestTest",
        )
    }
}
