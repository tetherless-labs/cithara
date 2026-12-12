package com.gesaracino.cithara.subsonic.contract

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.repository.ArtistRepository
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
 * EXT-007 (OS-EXT-004). `getTopSongs` goes by artist id when the server declares the OpenSubsonic
 * extension `topSongsByArtistId` v1 (the specification: `id` takes precedence over `artist`, and
 * `artist` is not required when `id` is given), by name otherwise. Two artists with the same name
 * are told apart only by the id.
 *
 * Runs the real client against a mock server and checks the request. The choice rule is
 * [ArtistRepository.topSongsCall], with the server's declaration as a parameter (the real answer
 * comes from the active server's profile, covered by `OpenSubsonicExtensionsUtilTest`).
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class TopSongsByArtistIdRequestTest {
    private val mock = MockWebServer()
    private val dispatcher = FixtureDispatcher(listOf(okFixture()))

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

    private fun sent(client: Subsonic, call: Call<ApiResponse>): RequestAssertions {
        val response = call.execute()
        assertTrue("the mock server answered HTTP ${response.code()}", response.isSuccessful)
        val request = takeRequest()
        assertTrue("an operation had no fixture: ${dispatcher.unmatched}", dispatcher.unmatched.isEmpty())
        return RequestAssertions.of(request)
            .method("GET")
            .path("/rest/getTopSongs")
            .operation("getTopSongs")
            .parameter("v", client.apiVersion.versionString)
            .parameter("c", "Cithara")
            .parameter("f", "json")
            .tokenCredentials(subsonic.user, subsonic.password)
    }

    private fun tokenClient() = subsonic.client(lowSecurity = false)

    @Test
    @SpecRequirement("OS-EXT-004", "SUB-REQ-005")
    fun theIdVariantSendsTheArtistIdAndTheCountAndNoName() {
        val client = tokenClient()

        sent(client, client.browsingClient.getTopSongsByArtistId(ARTIST_ID, 20))
            .onlyParameters(*COMMON, "id", "count")
            .parameter("id", ARTIST_ID)
            .parameter("count", "20")
            .lacksParameters("artist")
    }

    @Test
    @SpecRequirement("OS-EXT-004", "SUB-AUTH-005")
    fun theIdVariantEncodesAnIdWithReservedCharacters() {
        val client = tokenClient()

        sent(client, client.browsingClient.getTopSongsByArtistId(SPECIAL, 5))
            .encodedValue("id", SPECIAL)
    }

    @Test
    @SpecRequirement("OS-EXT-004")
    fun theIdIsSentWhenTheServerDeclaresTheExtension() {
        val client = tokenClient()

        sent(client, ArtistRepository.topSongsCall(client.browsingClient, ARTIST_ID, "Miles Davis", 10, true))
            .onlyParameters(*COMMON, "id", "count")
            .parameter("id", ARTIST_ID)
            .parameter("count", "10")
            .lacksParameters("artist")
    }

    @Test
    @SpecRequirement("OS-EXT-004")
    fun theNameIsSentWhenTheServerDoesNotDeclareTheExtension() {
        val client = tokenClient()

        sent(client, ArtistRepository.topSongsCall(client.browsingClient, ARTIST_ID, "Miles Davis", 10, false))
            .onlyParameters(*COMMON, "artist", "count")
            .parameter("artist", "Miles Davis")
            .parameter("count", "10")
            .lacksParameters("id")
    }

    @Test
    @SpecRequirement("OS-EXT-004")
    fun theNameIsSentWhenTheCallerKnowsNoArtistIdEvenIfTheServerDeclaresTheExtension() {
        val client = tokenClient()

        for (noId in listOf(null, "", "  ")) {
            sent(client, ArtistRepository.topSongsCall(client.browsingClient, noId, "Miles Davis", 10, true))
                .onlyParameters(*COMMON, "artist", "count")
                .parameter("artist", "Miles Davis")
                .lacksParameters("id")
        }
    }

    @Test
    @SpecRequirement("OS-EXT-004")
    fun twoArtistsWithTheSameNameGiveTwoDifferentRequestsByIdAndTheSameOneByName() {
        val client = tokenClient()

        sent(client, ArtistRepository.topSongsCall(client.browsingClient, "ar-1", "Nirvana", 10, true))
            .parameter("id", "ar-1")
        sent(client, ArtistRepository.topSongsCall(client.browsingClient, "ar-2", "Nirvana", 10, true))
            .parameter("id", "ar-2")
        sent(client, ArtistRepository.topSongsCall(client.browsingClient, "ar-1", "Nirvana", 10, false))
            .parameter("artist", "Nirvana")
        sent(client, ArtistRepository.topSongsCall(client.browsingClient, "ar-2", "Nirvana", 10, false))
            .parameter("artist", "Nirvana")
    }

    private companion object {
        /** `u`, `v`, `c`, `f` and the token pair. */
        val COMMON = arrayOf("u", "v", "c", "f", "t", "s")

        const val ARTIST_ID = "ar-123"

        /** Unicode, a space and the four characters that break an unescaped query. */
        const val SPECIAL = "Beyoncé & Jay-Z #1 100%+"

        const val OK_BODY = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""

        fun okFixture() = Fixture(
            formatVersion = Fixture.FORMAT_VERSION,
            metadata = Fixture.Metadata(
                server = "spec",
                serverVersion = "dfbfccf",
                imageDigest = "n/a",
                operation = "getTopSongs",
                scenario = "ok",
                recordedAt = LocalDate.parse("2026-11-26"),
                expected = "Any well-formed ok answer: the test checks the request, not the parsing.",
                specRef = "Endpoints/getTopSongs.md",
                source = Fixture.Source.SPECIFICATION_EXAMPLE,
            ),
            request = Fixture.Request("GET", "/rest/getTopSongs", emptyMap(), emptyMap()),
            response = Fixture.Response(
                status = 200,
                headers = listOf("Content-Type" to "application/json"),
                body = OK_BODY.encodeUtf8(),
                binary = null,
            ),
            origin = "TopSongsByArtistIdRequestTest",
        )
    }
}
