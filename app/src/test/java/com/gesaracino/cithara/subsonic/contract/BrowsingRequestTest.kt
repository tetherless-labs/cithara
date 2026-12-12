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
 * TEST-005, browsing: what Cithara sends for the 17 operations of `BrowsingService`, through the
 * real client (`SubsonicClientRule`) and a mock server that answers with the in-memory fixtures of
 * `FixtureDispatcher`.
 *
 * Expected values come from the specification's parameter tables (`docs/api/evidence/spec-endpoints.md`,
 * commit dfbfccf), not from the client's code:
 *
 * | Operation | Required | Optional |
 * |---|---|---|
 * | getMusicFolders, getGenres, getVideos | none | none |
 * | getIndexes | none | `musicFolderId`, `ifModifiedSince` |
 * | getMusicDirectory, getArtist, getAlbum, getSong, getVideoInfo, getAlbumInfo, getAlbumInfo2 | `id` | none |
 * | getArtists | none | `musicFolderId` |
 * | getArtistInfo, getArtistInfo2 | `id` | `count` (default 20), `includeNotPresent` (default false) |
 * | getSimilarSongs, getSimilarSongs2 | `id` | `count` (default 50) |
 * | getTopSongs | `artist` (unless `id`) | `id`, `count` (default 50) |
 *
 * Cithara declares `count` as a primitive int on the three song lists, so it is always sent (the
 * zero value too); on the other operations it passes only the parameters of its declaration, and
 * the optionals it does not declare are absent. None of the 17 operations takes a list
 * parameter, so the repeated-key rule (SUB-REQ-006) is not exercised here: the tests check that
 * `id` is sent exactly once. Operations that Cithara declares but no code calls are marked
 * "NeverCalled" in the test name.
 *
 * Nothing here prints or asserts a credential value.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class BrowsingRequestTest {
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

    // ---- getMusicFolders ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-007")
    fun getMusicFoldersSendsOnlyTheCommonParameters() {
        val client = tokenClient()

        sent(client, "getMusicFolders", client.browsingClient.getMusicFolders())
            .onlyParameters(*common())
    }

    // ---- getIndexes ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-007")
    fun getIndexesSendsTheMusicFolderAndTheIfModifiedSinceTime() {
        val client = tokenClient()

        sent(client, "getIndexes", client.browsingClient.getIndexes("12", 1_700_000_000_000L))
            .onlyParameters(*common(), "musicFolderId", "ifModifiedSince")
            .parameter("musicFolderId", "12")
            .parameter("ifModifiedSince", "1700000000000")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getIndexesOmitsBothOptionalParametersWhenUnset() {
        val client = tokenClient()

        sent(client, "getIndexes", client.browsingClient.getIndexes(null, null))
            .onlyParameters(*common())
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getIndexesOmitsTheIfModifiedSinceTimeWhenOnlyTheFolderIsSet() {
        val client = tokenClient()

        sent(client, "getIndexes", client.browsingClient.getIndexes("12", null))
            .onlyParameters(*common(), "musicFolderId")
            .parameter("musicFolderId", "12")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getIndexesKeepsAZeroIfModifiedSinceTime() {
        val client = tokenClient()

        sent(client, "getIndexes", client.browsingClient.getIndexes(null, 0L))
            .onlyParameters(*common(), "ifModifiedSince")
            .parameter("ifModifiedSince", "0")
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun getIndexesEncodesAMusicFolderIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "getIndexes", client.browsingClient.getIndexes(SPECIAL, null))
            .encodedValue("musicFolderId", SPECIAL)
    }

    // ---- getMusicDirectory ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007")
    fun getMusicDirectorySendsTheIdOnce() {
        val client = tokenClient()

        sent(client, "getMusicDirectory", client.browsingClient.getMusicDirectory(ID))
            .onlyParameters(*common(), "id")
            .parameterValues("id", ID)
    }

    // ---- getGenres ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-007")
    fun getGenresSendsOnlyTheCommonParameters() {
        val client = tokenClient()

        sent(client, "getGenres", client.browsingClient.getGenres())
            .onlyParameters(*common())
    }

    // ---- getArtists ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-007")
    fun getArtistsSendsTheMusicFolderWhenGiven() {
        val client = tokenClient()

        sent(client, "getArtists", client.browsingClient.getArtists("5"))
            .onlyParameters(*common(), "musicFolderId")
            .parameter("musicFolderId", "5")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getArtistsOmitsTheMusicFolderWhenUnset() {
        val client = tokenClient()

        sent(client, "getArtists", client.browsingClient.getArtists(null))
            .onlyParameters(*common())
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getArtistsWithoutArgumentsOmitsTheMusicFolderWhenAllLibrariesAreActive() {
        val client = subsonic.signIn(lowSecurity = false)

        sent(client, "getArtists", client.browsingClient.getArtists())
            .onlyParameters(*common())
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getArtistsWithoutArgumentsSendsTheActiveMusicFolder() {
        val client = subsonic.signIn(lowSecurity = false)
        Preferences.setActiveMusicFolderId("7")
        try {
            sent(client, "getArtists", client.browsingClient.getArtists())
                .onlyParameters(*common(), "musicFolderId")
                .parameter("musicFolderId", "7")
        } finally {
            Preferences.setActiveMusicFolderId(null)
        }
    }

    // ---- getArtist, getAlbum, getSong ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-006", "SUB-REQ-007")
    fun getArtistSendsTheIdOnce() {
        val client = tokenClient()

        sent(client, "getArtist", client.browsingClient.getArtist(ID))
            .onlyParameters(*common(), "id")
            .parameterValues("id", ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-006", "SUB-REQ-007")
    fun getAlbumSendsTheIdOnce() {
        val client = tokenClient()

        sent(client, "getAlbum", client.browsingClient.getAlbum(ID))
            .onlyParameters(*common(), "id")
            .parameterValues("id", ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-006", "SUB-REQ-007")
    fun getSongSendsTheIdOnce() {
        val client = tokenClient()

        sent(client, "getSong", client.browsingClient.getSong(ID))
            .onlyParameters(*common(), "id")
            .parameterValues("id", ID)
    }

    // ---- getVideos, getVideoInfo (declared, never called by Cithara) ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-007")
    fun getVideosNeverCalledSendsOnlyTheCommonParameters() {
        val client = tokenClient()

        sent(client, "getVideos", client.browsingClient.getVideos())
            .onlyParameters(*common())
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-006", "SUB-REQ-007")
    fun getVideoInfoNeverCalledSendsTheIdOnce() {
        val client = tokenClient()

        sent(client, "getVideoInfo", client.browsingClient.getVideoInfo(ID))
            .onlyParameters(*common(), "id")
            .parameterValues("id", ID)
    }

    // ---- getArtistInfo (never called), getArtistInfo2 ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007")
    fun getArtistInfoNeverCalledSendsTheIdAndOmitsTheOptionals() {
        val client = tokenClient()

        sent(client, "getArtistInfo", client.browsingClient.getArtistInfo(ID))
            .onlyParameters(*common(), "id")
            .parameterValues("id", ID)
            .lacksParameters("count", "includeNotPresent")
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007")
    fun getArtistInfo2SendsTheIdAndOmitsTheOptionals() {
        val client = tokenClient()

        sent(client, "getArtistInfo2", client.browsingClient.getArtistInfo2(ID))
            .onlyParameters(*common(), "id")
            .parameterValues("id", ID)
            .lacksParameters("count", "includeNotPresent")
    }

    // ---- getAlbumInfo (never called), getAlbumInfo2 ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-006", "SUB-REQ-007")
    fun getAlbumInfoNeverCalledSendsTheIdOnce() {
        val client = tokenClient()

        sent(client, "getAlbumInfo", client.browsingClient.getAlbumInfo(ID))
            .onlyParameters(*common(), "id")
            .parameterValues("id", ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-006", "SUB-REQ-007")
    fun getAlbumInfo2SendsTheIdOnce() {
        val client = tokenClient()

        sent(client, "getAlbumInfo2", client.browsingClient.getAlbumInfo2(ID))
            .onlyParameters(*common(), "id")
            .parameterValues("id", ID)
    }

    // ---- getSimilarSongs, getSimilarSongs2, getTopSongs ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007")
    fun getSimilarSongsSendsTheIdAndTheCount() {
        val client = tokenClient()

        sent(client, "getSimilarSongs", client.browsingClient.getSimilarSongs(ID, 25))
            .onlyParameters(*common(), "id", "count")
            .parameterValues("id", ID)
            .parameter("count", "25")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getSimilarSongsKeepsAZeroCount() {
        val client = tokenClient()

        sent(client, "getSimilarSongs", client.browsingClient.getSimilarSongs(ID, 0))
            .onlyParameters(*common(), "id", "count")
            .parameter("count", "0")
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007")
    fun getSimilarSongs2SendsTheIdAndTheCount() {
        val client = tokenClient()

        sent(client, "getSimilarSongs2", client.browsingClient.getSimilarSongs2(ID, 40))
            .onlyParameters(*common(), "id", "count")
            .parameterValues("id", ID)
            .parameter("count", "40")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getSimilarSongs2KeepsAZeroCount() {
        val client = tokenClient()

        sent(client, "getSimilarSongs2", client.browsingClient.getSimilarSongs2(ID, 0))
            .onlyParameters(*common(), "id", "count")
            .parameter("count", "0")
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-007")
    fun getTopSongsSendsTheArtistNameAndTheCountAndNoId() {
        val client = tokenClient()

        sent(client, "getTopSongs", client.browsingClient.getTopSongs("Miles Davis", 10))
            .onlyParameters(*common(), "artist", "count")
            .parameter("artist", "Miles Davis")
            .parameter("count", "10")
            .lacksParameters("id")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getTopSongsKeepsAZeroCount() {
        val client = tokenClient()

        sent(client, "getTopSongs", client.browsingClient.getTopSongs("Miles Davis", 0))
            .onlyParameters(*common(), "artist", "count")
            .parameter("count", "0")
    }

    // ---- Encoding of string values (SUB-AUTH-005) ----

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun everyIdIsPercentEncodedWithUnicodeAndReservedCharacters() {
        val client = tokenClient()
        val browsing = client.browsingClient
        val calls: List<Pair<String, () -> Call<ApiResponse>>> = listOf(
            "getMusicDirectory" to { browsing.getMusicDirectory(SPECIAL) },
            "getArtist" to { browsing.getArtist(SPECIAL) },
            "getAlbum" to { browsing.getAlbum(SPECIAL) },
            "getSong" to { browsing.getSong(SPECIAL) },
            "getVideoInfo" to { browsing.getVideoInfo(SPECIAL) }, // never called
            "getArtistInfo" to { browsing.getArtistInfo(SPECIAL) }, // never called
            "getArtistInfo2" to { browsing.getArtistInfo2(SPECIAL) },
            "getAlbumInfo" to { browsing.getAlbumInfo(SPECIAL) }, // never called
            "getAlbumInfo2" to { browsing.getAlbumInfo2(SPECIAL) },
            "getSimilarSongs" to { browsing.getSimilarSongs(SPECIAL, 5) },
            "getSimilarSongs2" to { browsing.getSimilarSongs2(SPECIAL, 5) },
        )
        for ((operation, call) in calls) {
            try {
                sent(client, operation, call()).encodedValue("id", SPECIAL)
            } catch (e: AssertionError) {
                throw AssertionError("$operation: ${e.message}", e)
            }
        }
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun getTopSongsEncodesAnArtistNameWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "getTopSongs", client.browsingClient.getTopSongs(SPECIAL, 5))
            .encodedValue("artist", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun getArtistsEncodesAMusicFolderIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "getArtists", client.browsingClient.getArtists(SPECIAL))
            .encodedValue("musicFolderId", SPECIAL)
    }

    // ---- Legacy mode on every operation ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun everyBrowsingOperationInLegacyModeSendsThePasswordAndNoTokenOrSalt() {
        val client = subsonic.client(lowSecurity = true)
        val browsing = client.browsingClient
        val calls: List<Triple<String, () -> Call<ApiResponse>, List<String>>> = listOf(
            Triple("getMusicFolders", { browsing.getMusicFolders() }, emptyList()),
            Triple("getIndexes", { browsing.getIndexes("12", 5L) }, listOf("musicFolderId", "ifModifiedSince")),
            Triple("getMusicDirectory", { browsing.getMusicDirectory(ID) }, listOf("id")),
            Triple("getGenres", { browsing.getGenres() }, emptyList()),
            Triple("getArtists", { browsing.getArtists("5") }, listOf("musicFolderId")),
            Triple("getArtist", { browsing.getArtist(ID) }, listOf("id")),
            Triple("getAlbum", { browsing.getAlbum(ID) }, listOf("id")),
            Triple("getSong", { browsing.getSong(ID) }, listOf("id")),
            Triple("getVideos", { browsing.getVideos() }, emptyList()), // never called
            Triple("getVideoInfo", { browsing.getVideoInfo(ID) }, listOf("id")), // never called
            Triple("getArtistInfo", { browsing.getArtistInfo(ID) }, listOf("id")), // never called
            Triple("getArtistInfo2", { browsing.getArtistInfo2(ID) }, listOf("id")),
            Triple("getAlbumInfo", { browsing.getAlbumInfo(ID) }, listOf("id")), // never called
            Triple("getAlbumInfo2", { browsing.getAlbumInfo2(ID) }, listOf("id")),
            Triple("getSimilarSongs", { browsing.getSimilarSongs(ID, 5) }, listOf("id", "count")),
            Triple("getSimilarSongs2", { browsing.getSimilarSongs2(ID, 5) }, listOf("id", "count")),
            Triple("getTopSongs", { browsing.getTopSongs("Miles Davis", 5) }, listOf("artist", "count")),
        )
        assertEquals("the sweep must cover every declared operation", OPERATIONS.toSet(), calls.map { it.first }.toSet())
        for ((operation, call, extra) in calls) {
            try {
                sent(client, operation, call(), legacy = true).onlyParameters(*common(legacy = true), *extra.toTypedArray())
            } catch (e: AssertionError) {
                throw AssertionError("$operation: ${e.message}", e)
            }
        }
    }

    private companion object {
        /** The 17 operations of `BrowsingService`. */
        val OPERATIONS = listOf(
            "getMusicFolders", "getIndexes", "getMusicDirectory", "getGenres", "getArtists", "getArtist",
            "getAlbum", "getSong", "getVideos", "getVideoInfo", "getArtistInfo", "getArtistInfo2",
            "getAlbumInfo", "getAlbumInfo2", "getSimilarSongs", "getSimilarSongs2", "getTopSongs",
        )

        /** `u`, `v`, `c`, `f` and the token pair. */
        val TOKEN_COMMON = arrayOf("u", "v", "c", "f", "t", "s")

        /** `u`, `v`, `c`, `f` and the password. */
        val LEGACY_COMMON = arrayOf("u", "v", "c", "f", "p")

        const val ID = "al-123"

        /** Unicode, a space and the four characters that break an unescaped query. */
        const val SPECIAL = "Beyoncé & Jay-Z #1 100%+"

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
            origin = "BrowsingRequestTest",
        )
    }
}
