package com.gesaracino.cithara.subsonic.contract

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.testutil.subsonic.Fixture
import com.gesaracino.cithara.testutil.subsonic.FixtureDispatcher
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.Preferences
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
 * TEST-006, searching: what Cithara sends for `search3`, through the real client
 * (`SubsonicClientRule`) and a mock server that answers with the in-memory fixture of
 * `FixtureDispatcher`.
 *
 * Expected values come from the specification's parameter table (`docs/api/evidence/spec-endpoints.md`,
 * commit dfbfccf), not from the client's code:
 *
 * | Operation | Required | Optional |
 * |---|---|---|
 * | search3 | `query` | `artistCount` (20), `artistOffset` (0), `albumCount` (20), `albumOffset` (0), `songCount` (20), `songOffset` (0), `musicFolderId` |
 *
 * Cithara declares the six counts and offsets as primitive ints, so they are always sent (the
 * zero value too: the song-only page sends `artistCount=0` and `albumCount=0`); `query` is a string
 * sent as given, including an empty one; `musicFolderId` is the active library of the preferences,
 * omitted when all libraries are active. The three ways the app searches (the results page, the
 * "Play all" songs page and the typed suggestions) are covered with the counts they use.
 *
 * `search3` takes no list parameter, so the repeated-key rule (SUB-REQ-006) is checked as "every
 * parameter is sent exactly once".
 *
 * Nothing here prints or asserts a credential value.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class SearchRequestTest {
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

    /** Executes [call], checks the mock served the fixture, and asserts the common parts. */
    private fun sent(
        client: Subsonic,
        call: Call<ApiResponse>,
        legacy: Boolean = false,
    ): RequestAssertions {
        val response = call.execute()
        assertTrue("the mock server answered HTTP ${response.code()}", response.isSuccessful)
        val request = takeRequest()
        assertTrue("an operation had no fixture: ${dispatcher.unmatched}", dispatcher.unmatched.isEmpty())
        assertEquals(listOf("spec-dfbfccf/search3/ok"), dispatcher.served.takeLast(1))
        return RequestAssertions.of(request)
            .method("GET")
            .path("/rest/search3")
            .operation("search3")
            .parameter("v", client.apiVersion.versionString)
            .parameter("c", "Cithara")
            .parameter("f", "json")
            .let { if (legacy) it.passwordCredentials(subsonic.user) else it.tokenCredentials(subsonic.user, subsonic.password) }
    }

    private fun common(legacy: Boolean = false) = if (legacy) LEGACY_COMMON else TOKEN_COMMON

    private fun tokenClient() = subsonic.client(lowSecurity = false)

    private fun Subsonic.search(
        query: String?,
        songCount: Int = 20,
        songOffset: Int = 0,
        albumCount: Int = 20,
        albumOffset: Int = 0,
        artistCount: Int = 20,
        artistOffset: Int = 0,
    ) = searchingClient.search3(query, songCount, songOffset, albumCount, albumOffset, artistCount, artistOffset)

    // ---- Common parameters and every declared parameter ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007", "SUB-SEARCH-001")
    fun search3SendsTheQueryAndTheSixCountsAndOffsetsOnce() {
        val client = tokenClient()

        sent(client, client.search("miles", songCount = 11, songOffset = 12, albumCount = 13, albumOffset = 14, artistCount = 15, artistOffset = 16))
            .onlyParameters(*common(), *PAGING)
            .parameterValues("query", "miles")
            .parameterValues("songCount", "11")
            .parameterValues("songOffset", "12")
            .parameterValues("albumCount", "13")
            .parameterValues("albumOffset", "14")
            .parameterValues("artistCount", "15")
            .parameterValues("artistOffset", "16")
            .lacksParameters("musicFolderId")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-SEARCH-001")
    fun search3KeepsEveryZeroCountAndOffset() {
        val client = tokenClient()

        sent(client, client.search("miles", 0, 0, 0, 0, 0, 0))
            .onlyParameters(*common(), *PAGING)
            .parameter("songCount", "0")
            .parameter("songOffset", "0")
            .parameter("albumCount", "0")
            .parameter("albumOffset", "0")
            .parameter("artistCount", "0")
            .parameter("artistOffset", "0")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun search3OmitsANullQuery() {
        val client = tokenClient()

        sent(client, client.search(null))
            .onlyParameters(*common(), "songCount", "songOffset", "albumCount", "albumOffset", "artistCount", "artistOffset")
    }

    // ---- The three searches of the app ----

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-SEARCH-001")
    fun theResultsPageSearchSendsTheCountsOfTheResultsPage() {
        val client = subsonic.signIn(lowSecurity = false)
        val repository = com.gesaracino.cithara.repository.SearchingRepository()

        sent(client, repository.resultsCall("coltrane"))
            .onlyParameters(*common(), *PAGING)
            .parameter("query", "coltrane")
            .parameter("songCount", "100")
            .parameter("albumCount", "50")
            .parameter("artistCount", "50")
            .parameter("songOffset", "0")
            .parameter("albumOffset", "0")
            .parameter("artistOffset", "0")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-SEARCH-001")
    fun thePlayAllSearchSendsOnlySongsWithZeroAlbumsAndArtistsAndThePageOffset() {
        val client = subsonic.signIn(lowSecurity = false)
        val repository = com.gesaracino.cithara.repository.SearchingRepository()

        sent(client, repository.songsPageCall("coltrane", 60, 30))
            .onlyParameters(*common(), *PAGING)
            .parameter("query", "coltrane")
            .parameter("songCount", "30")
            .parameter("songOffset", "60")
            .parameter("albumCount", "0")
            .parameter("albumOffset", "0")
            .parameter("artistCount", "0")
            .parameter("artistOffset", "0")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-SEARCH-001")
    fun theTypedSuggestionsSearchSendsFiveOfEachKindFromTheStart() {
        val client = subsonic.signIn(lowSecurity = false)
        val repository = com.gesaracino.cithara.repository.SearchingRepository()

        sent(client, repository.typedSuggestionsCall("col"))
            .onlyParameters(*common(), *PAGING)
            .parameter("query", "col")
            .parameter("songCount", "5")
            .parameter("albumCount", "5")
            .parameter("artistCount", "5")
            .parameter("songOffset", "0")
            .parameter("albumOffset", "0")
            .parameter("artistOffset", "0")
    }

    // ---- musicFolderId ----

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun search3SendsTheActiveLibrary() {
        val client = subsonic.signIn(lowSecurity = false)
        Preferences.setActiveMusicFolderId("7")
        try {
            sent(client, client.search("miles"))
                .onlyParameters(*common(), *PAGING, "musicFolderId")
                .parameter("musicFolderId", "7")
        } finally {
            Preferences.setActiveMusicFolderId(null)
        }
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun search3OmitsTheLibraryWhenAllLibrariesAreActive() {
        val client = subsonic.signIn(lowSecurity = false)

        sent(client, client.search("miles"))
            .lacksParameters("musicFolderId")
    }

    // ---- Empty and unusual queries ----

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-SEARCH-001")
    fun search3SendsAnEmptyQueryAsAnEmptyValue() {
        val client = tokenClient()

        // The app does not search for an empty text (SUB-SEARCH-001), but if a caller asks for it
        // the key is present with an empty value, which servers use to list everything.
        sent(client, client.search(""))
            .onlyParameters(*common(), *PAGING)
            .parameterValues("query", "")
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun search3SendsAQueryOfOnlySpacesEncoded() {
        val client = tokenClient()

        sent(client, client.search("   "))
            .encodedValue("query", "   ")
    }

    // ---- Encoding of the query (SUB-AUTH-005) ----

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun search3EncodesAQueryWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, client.search(SPECIAL))
            .onlyParameters(*common(), *PAGING)
            .encodedValue("query", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun search3EncodesEachReservedCharacterAndOtherScriptsOnItsOwn() {
        val client = tokenClient()

        for (query in listOf("&", "#", "+", "%", "%41", "a=b", "?q=1", "a b", "ジャズ", "Электроника", "Café", "emoji 🎵", "O'Brien \"live\"")) {
            try {
                sent(client, client.search(query)).encodedValue("query", query)
            } catch (e: AssertionError) {
                throw AssertionError("query of ${query.length} char(s): ${e.message}", e)
            }
        }
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun search3EncodesAMusicFolderIdWithUnicodeAndReservedCharacters() {
        val client = subsonic.signIn(lowSecurity = false)
        Preferences.setActiveMusicFolderId(SPECIAL)
        try {
            sent(client, client.search("miles"))
                .encodedValue("musicFolderId", SPECIAL)
        } finally {
            Preferences.setActiveMusicFolderId(null)
        }
    }

    // ---- Legacy mode ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun search3InLegacyModeSendsThePasswordAndNoTokenOrSalt() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, client.search("miles"), legacy = true)
            .onlyParameters(*common(legacy = true), *PAGING)
            .parameter("query", "miles")
    }

    private companion object {
        /** `u`, `v`, `c`, `f` and the token pair. */
        val TOKEN_COMMON = arrayOf("u", "v", "c", "f", "t", "s")

        /** `u`, `v`, `c`, `f` and the password. */
        val LEGACY_COMMON = arrayOf("u", "v", "c", "f", "p")

        /** The query and the six counts and offsets, all declared by Cithara and always sent. */
        val PAGING = arrayOf("query", "songCount", "songOffset", "albumCount", "albumOffset", "artistCount", "artistOffset")

        /** Unicode, a space and the four characters that break an unescaped query. */
        const val SPECIAL = "Beyoncé & Jay-Z #1 100%+"

        const val OK_BODY = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""

        /** A stand-in answer for `search3`: only the request is under test, not the answer. */
        fun okFixture() = Fixture(
            formatVersion = Fixture.FORMAT_VERSION,
            metadata = Fixture.Metadata(
                server = "spec",
                serverVersion = "dfbfccf",
                imageDigest = "n/a",
                operation = "search3",
                scenario = "ok",
                recordedAt = LocalDate.parse("2026-11-26"),
                expected = "Any well-formed ok answer: the test checks the request, not the parsing.",
                specRef = "Endpoints/search3.md",
                source = Fixture.Source.SPECIFICATION_EXAMPLE,
            ),
            request = Fixture.Request("GET", "/rest/search3", emptyMap(), emptyMap()),
            response = Fixture.Response(
                status = 200,
                headers = listOf("Content-Type" to "application/json"),
                body = OK_BODY.encodeUtf8(),
                binary = null,
            ),
            origin = "SearchRequestTest",
        )
    }
}
