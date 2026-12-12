package com.gesaracino.cithara.subsonic.contract

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.api.playlist.PlaylistClient
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.protocol.WriteTransport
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
 * TEST-007, playlists: what Cithara sends for the five operations of `PlaylistService`, through
 * the real client (`SubsonicClientRule`) and a mock server that answers with the in-memory
 * fixtures of `FixtureDispatcher`.
 *
 * Expected values come from the specification's parameter tables (`docs/api/evidence/spec-endpoints.md`,
 * commit dfbfccf), not from the client's code:
 *
 * | Operation | Required | Optional |
 * |---|---|---|
 * | getPlaylists | none | `username` |
 * | getPlaylist | `id` | none |
 * | createPlaylist | `playlistId` (if updating), `name` (if creating) | `songId` (repeated) |
 * | updatePlaylist | `playlistId` | `name`, `comment`, `public`, `songIdToAdd` (repeated), `songIndexToRemove` (repeated) |
 * | deletePlaylist | `id` | none |
 *
 * Cithara passes none of `username` and `comment`, so neither is tested here: the tests check that
 * the request carries only the parameters of its declaration. Each list parameter is a repeated
 * key whose order and duplicates are kept (SUB-REQ-006); a null optional is absent and a zero or
 * `false` is sent (SUB-REQ-005).
 *
 * Transport: every call is a GET, except the long writes (`createPlaylist`, `updatePlaylist`)
 * when the active server declares `formPost`: those are a form POST (PLAYLIST-001, F-07), so a
 * long list does not exceed a proxy's URL limit. The tests below make a client with the default
 * transport, which reads the active server's profile and so sends the GET (no profile in a test),
 * and the two `...IsSentAsAFormPost` tests make one whose transport is fixed to `formPost`
 * (`ActiveServer` stays bound to the first Robolectric test's preferences, FU-19).
 * `WriteTransportTest` checks the transport itself.
 *
 * Nothing here prints or asserts a credential value.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class PlaylistRequestTest {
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
     * parts: [method] (GET unless the test says POST), path, `v`, `c`, `f` and the credentials of the chosen mode.
     */
    private fun sent(
        client: Subsonic,
        operation: String,
        call: Call<ApiResponse>,
        legacy: Boolean = false,
        method: String = "GET",
    ): RequestAssertions {
        val response = call.execute()
        assertTrue("the mock server answered HTTP ${response.code()}", response.isSuccessful)
        val request = takeRequest()
        assertTrue("an operation had no fixture: ${dispatcher.unmatched}", dispatcher.unmatched.isEmpty())
        assertEquals(listOf("spec-dfbfccf/$operation/ok"), dispatcher.served.takeLast(1))
        return RequestAssertions.of(request)
            .method(method)
            .path("/rest/$operation")
            .operation(operation)
            .parameter("v", client.apiVersion.versionString)
            .parameter("c", "Cithara")
            .parameter("f", "json")
            .let { if (legacy) it.passwordCredentials(subsonic.user) else it.tokenCredentials(subsonic.user, subsonic.password) }
    }

    private fun common(legacy: Boolean = false) = if (legacy) LEGACY_COMMON else TOKEN_COMMON

    private fun tokenClient() = subsonic.client(lowSecurity = false)

    // ---- getPlaylists ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-007")
    fun getPlaylistsSendsOnlyTheCommonParameters() {
        val client = tokenClient()

        sent(client, "getPlaylists", client.playlistClient.getPlaylists())
            .onlyParameters(*common())
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun getPlaylistsInLegacyModeSendsThePassword() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "getPlaylists", client.playlistClient.getPlaylists(), legacy = true)
            .onlyParameters(*common(legacy = true))
    }

    // ---- getPlaylist ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007")
    fun getPlaylistSendsTheIdOnce() {
        val client = tokenClient()

        sent(client, "getPlaylist", client.playlistClient.getPlaylist(PLAYLIST_ID))
            .onlyParameters(*common(), "id")
            .parameterValues("id", PLAYLIST_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun getPlaylistInLegacyModeSendsThePasswordAndTheId() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "getPlaylist", client.playlistClient.getPlaylist(PLAYLIST_ID), legacy = true)
            .onlyParameters(*common(legacy = true), "id")
            .parameterValues("id", PLAYLIST_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun getPlaylistEncodesAnIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "getPlaylist", client.playlistClient.getPlaylist(SPECIAL))
            .encodedValue("id", SPECIAL)
    }

    // ---- createPlaylist ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007", "SUB-PLAYLIST-001")
    fun createPlaylistCreatesWithANameAndTheSongsAsRepeatedKeysInOrder() {
        val client = tokenClient()

        sent(client, "createPlaylist", client.playlistClient.createPlaylist(null, "Road trip", arrayListOf("s3", "s1", "s2")))
            .onlyParameters(*common(), "name", "songId")
            .parameter("name", "Road trip")
            .parameterValues("songId", "s3", "s1", "s2")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-PLAYLIST-001")
    fun createPlaylistWithAPlaylistIdReplacesTheSongsAndOmitsTheName() {
        val client = tokenClient()

        sent(client, "createPlaylist", client.playlistClient.createPlaylist(PLAYLIST_ID, null, arrayListOf("s2", "s1")))
            .onlyParameters(*common(), "playlistId", "songId")
            .parameter("playlistId", PLAYLIST_ID)
            .parameterValues("songId", "s2", "s1")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-PLAYLIST-001")
    fun createPlaylistWithAPlaylistIdAndNoSongsSendsNoSongId() {
        val client = tokenClient()

        sent(client, "createPlaylist", client.playlistClient.createPlaylist(PLAYLIST_ID, null, ArrayList()))
            .onlyParameters(*common(), "playlistId")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun createPlaylistOmitsTheSongIdWhenTheListIsNull() {
        val client = tokenClient()

        sent(client, "createPlaylist", client.playlistClient.createPlaylist(null, "Empty one", null))
            .onlyParameters(*common(), "name")
            .parameter("name", "Empty one")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-PLAYLIST-001")
    fun createPlaylistSendsBothPlaylistIdAndNameWhenBothAreGiven() {
        val client = tokenClient()

        sent(client, "createPlaylist", client.playlistClient.createPlaylist(PLAYLIST_ID, "Renamed", arrayListOf("s1")))
            .onlyParameters(*common(), "playlistId", "name", "songId")
            .parameter("playlistId", PLAYLIST_ID)
            .parameter("name", "Renamed")
            .parameterValues("songId", "s1")
    }

    @Test
    @SpecRequirement("SUB-REQ-006")
    fun createPlaylistKeepsDuplicateSongsAndTheOrderGiven() {
        val client = tokenClient()
        val songs = arrayListOf("s9", "s1", "s9", "s5", "s1", "s1")

        sent(client, "createPlaylist", client.playlistClient.createPlaylist(null, "Dupes", songs))
            .parameterValues("songId", *songs.toTypedArray())
    }

    @Test
    @SpecRequirement("SUB-REQ-006")
    fun createPlaylistWithAThousandSongsKeepsEveryIdInOrder() {
        val client = tokenClient()
        val songs = ArrayList(manyIds())

        // A GET: the default transport, and no profile here declares formPost (F-07). The form-POST test below is the other side.
        sent(client, "createPlaylist", client.playlistClient.createPlaylist(null, "Big", songs))
            .onlyParameters(*common(), "name", "songId")
            .parameterValues("songId", *songs.toTypedArray())
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun createPlaylistEncodesANameWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "createPlaylist", client.playlistClient.createPlaylist(null, SPECIAL, arrayListOf("s1")))
            .encodedValue("name", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005", "SUB-REQ-006")
    fun createPlaylistEncodesASongIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "createPlaylist", client.playlistClient.createPlaylist(null, "Plain", arrayListOf(SPECIAL)))
            .encodedValue("songId", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun createPlaylistInLegacyModeSendsThePasswordAndTheSongs() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "createPlaylist", client.playlistClient.createPlaylist(null, "Road trip", arrayListOf("s3", "s1")), legacy = true)
            .onlyParameters(*common(legacy = true), "name", "songId")
            .parameterValues("songId", "s3", "s1")
    }

    @Test
    @SpecRequirement("OS-REQ-001")
    fun createPlaylistWithAThousandSongsIsSentAsAFormPost() {
        val client = tokenClient()
        val songs = ArrayList(manyIds())

        // All five supported servers declare formPost; the long list must not travel in the URL.
        // The transport is fixed to what such a server gives (FU-19: the active server is not usable here).
        val playlistClient = PlaylistClient(client, WriteTransport.formPost())
        sent(client, "createPlaylist", playlistClient.createPlaylist(null, "Big", songs), method = "POST")
            .onlyParameters(*common(), "name", "songId")
            .parameterValues("songId", *songs.toTypedArray())
    }

    // ---- updatePlaylist ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007", "SUB-PLAYLIST-002")
    fun updatePlaylistSendsEveryParameterWithListsAsRepeatedKeysInOrder() {
        val client = tokenClient()

        sent(
            client, "updatePlaylist",
            client.playlistClient.updatePlaylist(PLAYLIST_ID, "New name", true, arrayListOf("s4", "s2"), arrayListOf(3, 1)),
        )
            .onlyParameters(*common(), "playlistId", "name", "public", "songIdToAdd", "songIndexToRemove")
            .parameter("playlistId", PLAYLIST_ID)
            .parameter("name", "New name")
            .parameter("public", "true")
            .parameterValues("songIdToAdd", "s4", "s2")
            .parameterValues("songIndexToRemove", "3", "1")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun updatePlaylistOmitsEveryNullOptional() {
        val client = tokenClient()

        sent(client, "updatePlaylist", client.playlistClient.updatePlaylist(PLAYLIST_ID, null, null, null, null))
            .onlyParameters(*common(), "playlistId")
            .parameter("playlistId", PLAYLIST_ID)
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun updatePlaylistOmitsEmptyLists() {
        val client = tokenClient()

        sent(client, "updatePlaylist", client.playlistClient.updatePlaylist(PLAYLIST_ID, null, null, ArrayList(), ArrayList()))
            .onlyParameters(*common(), "playlistId")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun updatePlaylistKeepsPublicFalse() {
        val client = tokenClient()

        sent(client, "updatePlaylist", client.playlistClient.updatePlaylist(PLAYLIST_ID, null, false, null, null))
            .onlyParameters(*common(), "playlistId", "public")
            .parameter("public", "false")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun updatePlaylistSendsOnlyTheNameWhenRenaming() {
        val client = tokenClient()

        sent(client, "updatePlaylist", client.playlistClient.updatePlaylist(PLAYLIST_ID, "Renamed", null, null, null))
            .onlyParameters(*common(), "playlistId", "name")
            .parameter("name", "Renamed")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-REQ-006", "SUB-PLAYLIST-002")
    fun updatePlaylistKeepsTheZeroIndexToRemove() {
        val client = tokenClient()

        sent(client, "updatePlaylist", client.playlistClient.updatePlaylist(PLAYLIST_ID, null, null, null, arrayListOf(0)))
            .onlyParameters(*common(), "playlistId", "songIndexToRemove")
            .parameterValues("songIndexToRemove", "0")
    }

    @Test
    @SpecRequirement("SUB-REQ-006", "SUB-PLAYLIST-002")
    fun updatePlaylistKeepsTheOrderAndDuplicatesOfTheIndexesToRemove() {
        val client = tokenClient()

        sent(client, "updatePlaylist", client.playlistClient.updatePlaylist(PLAYLIST_ID, null, null, null, arrayListOf(5, 0, 5, 2, 10)))
            .parameterValues("songIndexToRemove", "5", "0", "5", "2", "10")
    }

    @Test
    @SpecRequirement("SUB-REQ-006")
    fun updatePlaylistKeepsTheOrderAndDuplicatesOfTheSongsToAdd() {
        val client = tokenClient()
        val songs = arrayListOf("s7", "s2", "s7", "s9", "s2")

        sent(client, "updatePlaylist", client.playlistClient.updatePlaylist(PLAYLIST_ID, null, null, songs, null))
            .onlyParameters(*common(), "playlistId", "songIdToAdd")
            .parameterValues("songIdToAdd", *songs.toTypedArray())
    }

    @Test
    @SpecRequirement("SUB-REQ-006")
    fun updatePlaylistWithAThousandSongsToAddKeepsEveryIdInOrder() {
        val client = tokenClient()
        val songs = ArrayList(manyIds())

        // A GET: the default transport, and no profile here declares formPost (F-07). The form-POST test below is the other side.
        sent(client, "updatePlaylist", client.playlistClient.updatePlaylist(PLAYLIST_ID, null, null, songs, null))
            .parameterValues("songIdToAdd", *songs.toTypedArray())
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun updatePlaylistEncodesANameWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "updatePlaylist", client.playlistClient.updatePlaylist(PLAYLIST_ID, SPECIAL, null, null, null))
            .encodedValue("name", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005", "SUB-REQ-006")
    fun updatePlaylistEncodesIdsWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "updatePlaylist", client.playlistClient.updatePlaylist(SPECIAL, null, null, arrayListOf(SPECIAL), null))
            .encodedValue("playlistId", SPECIAL)
            .encodedValue("songIdToAdd", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun updatePlaylistInLegacyModeSendsThePasswordAndTheParameters() {
        val client = subsonic.client(lowSecurity = true)

        sent(
            client, "updatePlaylist",
            client.playlistClient.updatePlaylist(PLAYLIST_ID, "New name", false, arrayListOf("s4"), arrayListOf(0)),
            legacy = true,
        )
            .onlyParameters(*common(legacy = true), "playlistId", "name", "public", "songIdToAdd", "songIndexToRemove")
            .parameter("public", "false")
            .parameterValues("songIndexToRemove", "0")
    }

    @Test
    @SpecRequirement("OS-REQ-001")
    fun updatePlaylistWithAThousandSongsToAddIsSentAsAFormPost() {
        val client = tokenClient()
        val songs = ArrayList(manyIds())

        val playlistClient = PlaylistClient(client, WriteTransport.formPost())
        sent(client, "updatePlaylist", playlistClient.updatePlaylist(PLAYLIST_ID, null, null, songs, null), method = "POST")
            .onlyParameters(*common(), "playlistId", "songIdToAdd")
            .parameterValues("songIdToAdd", *songs.toTypedArray())
    }

    // ---- deletePlaylist ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007")
    fun deletePlaylistSendsTheIdOnce() {
        val client = tokenClient()

        sent(client, "deletePlaylist", client.playlistClient.deletePlaylist(PLAYLIST_ID))
            .onlyParameters(*common(), "id")
            .parameterValues("id", PLAYLIST_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun deletePlaylistInLegacyModeSendsThePasswordAndTheId() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "deletePlaylist", client.playlistClient.deletePlaylist(PLAYLIST_ID), legacy = true)
            .onlyParameters(*common(legacy = true), "id")
            .parameterValues("id", PLAYLIST_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun deletePlaylistEncodesAnIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "deletePlaylist", client.playlistClient.deletePlaylist(SPECIAL))
            .encodedValue("id", SPECIAL)
    }

    private companion object {
        val OPERATIONS = listOf("getPlaylists", "getPlaylist", "createPlaylist", "updatePlaylist", "deletePlaylist")

        /** `u`, `v`, `c`, `f` and the token pair. */
        val TOKEN_COMMON = arrayOf("u", "v", "c", "f", "t", "s")

        /** `u`, `v`, `c`, `f` and the password. */
        val LEGACY_COMMON = arrayOf("u", "v", "c", "f", "p")

        const val PLAYLIST_ID = "pl-123"

        /** Unicode, an emoji, a space, a quote and the characters that break an unescaped query. */
        const val SPECIAL = "Zoë €5 😀 & #1 +%41 \"q\" 100%"

        /** 1,000 ids of 32 characters, the size of a Navidrome id, each different and in no sorted order. */
        fun manyIds(): List<String> = (0 until 1000).map { "song-%04d-0123456789abcdefghijklm".format((it * 7919) % 10007) }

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
            origin = "PlaylistRequestTest",
        )
    }
}
