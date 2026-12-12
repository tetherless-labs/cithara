package com.gesaracino.cithara.subsonic.contract

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.api.bookmarks.BookmarksClient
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
 * TEST-007, bookmarks and play queue: what Cithara sends for the five operations of
 * `BookmarksService`, through the real client (`SubsonicClientRule`) and a mock server that answers
 * with the in-memory fixtures of `FixtureDispatcher`.
 *
 * Expected values come from the specification's parameter tables (`docs/api/evidence/spec-endpoints.md`,
 * commit dfbfccf), not from the client's code:
 *
 * | Operation | Required | Optional |
 * |---|---|---|
 * | getBookmarks, getPlayQueue | none | none |
 * | createBookmark | `id`, `position` (milliseconds) | `comment` |
 * | deleteBookmark | `id` | none |
 * | savePlayQueue | `current` (Subsonic; optional in OpenSubsonic) | `id` (repeated), `position` |
 *
 * Cithara passes no `comment` to `createBookmark`, so it is not tested: `onlyParameters` pins its
 * absence. `position` is a primitive long on both writes, so it is always sent, the zero too and a
 * value above the int range unchanged (SUB-REQ-005). The `id` of `savePlayQueue` is a repeated key
 * whose order and duplicates are kept (SUB-REQ-006); a null or empty list sends no `id`.
 *
 * Transport: `savePlayQueue` is a GET, except when the active server declares `formPost`: then it
 * is a form POST (PLAYLIST-001, F-07). The tests below make a client with the default transport,
 * which reads the active server's profile and so sends the GET (no profile in a test), and
 * `savePlayQueueWithAThousandSongsIsSentAsAFormPost` makes one whose transport is fixed to
 * `formPost` (`ActiveServer` stays bound to the first Robolectric test's preferences, FU-19).
 * `WriteTransportTest` checks the transport itself. The id kind (media file, not podcast episode) is the caller's
 * business (F-14, SYNC-004), not the request's, and is not tested here.
 *
 * Nothing here prints or asserts a credential value.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class BookmarksRequestTest {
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

    // ---- getBookmarks ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-007")
    fun getBookmarksSendsOnlyTheCommonParameters() {
        val client = tokenClient()

        sent(client, "getBookmarks", client.bookmarksClient.getBookmarks())
            .onlyParameters(*common())
    }

    @Test
    fun getBookmarksBypassesHttpCache() {
        val response = tokenClient().bookmarksClient.getBookmarks().execute()
        assertTrue(response.isSuccessful)
        val cacheControl = takeRequest().headers["Cache-Control"].orEmpty()
        assertTrue(cacheControl.contains("no-cache"))
        assertTrue(cacheControl.contains("no-store"))
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun getBookmarksInLegacyModeSendsThePassword() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "getBookmarks", client.bookmarksClient.getBookmarks(), legacy = true)
            .onlyParameters(*common(legacy = true))
    }

    // ---- createBookmark ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007", "SUB-QUEUE-002")
    fun createBookmarkSendsTheIdAndThePositionInMillisecondsWithoutComment() {
        val client = tokenClient()

        sent(client, "createBookmark", client.bookmarksClient.createBookmark(SONG_ID, 93_500L))
            .onlyParameters(*common(), "id", "position")
            .parameterValues("id", SONG_ID)
            .parameter("position", "93500")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-QUEUE-002")
    fun createBookmarkKeepsAZeroPosition() {
        val client = tokenClient()

        sent(client, "createBookmark", client.bookmarksClient.createBookmark(SONG_ID, 0L))
            .onlyParameters(*common(), "id", "position")
            .parameter("position", "0")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-QUEUE-002")
    fun createBookmarkSendsAPositionAboveTheIntRangeUnchanged() {
        val client = tokenClient()

        sent(client, "createBookmark", client.bookmarksClient.createBookmark(SONG_ID, 5_000_000_000L))
            .parameter("position", "5000000000")
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun createBookmarkEncodesAnIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "createBookmark", client.bookmarksClient.createBookmark(SPECIAL, 1L))
            .encodedValue("id", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun createBookmarkInLegacyModeSendsThePasswordAndThePosition() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "createBookmark", client.bookmarksClient.createBookmark(SONG_ID, 0L), legacy = true)
            .onlyParameters(*common(legacy = true), "id", "position")
            .parameter("position", "0")
    }

    // ---- deleteBookmark ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007")
    fun deleteBookmarkSendsTheIdOnce() {
        val client = tokenClient()

        sent(client, "deleteBookmark", client.bookmarksClient.deleteBookmark(SONG_ID))
            .onlyParameters(*common(), "id")
            .parameterValues("id", SONG_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun deleteBookmarkEncodesAnIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "deleteBookmark", client.bookmarksClient.deleteBookmark(SPECIAL))
            .encodedValue("id", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun deleteBookmarkInLegacyModeSendsThePasswordAndTheId() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "deleteBookmark", client.bookmarksClient.deleteBookmark(SONG_ID), legacy = true)
            .onlyParameters(*common(legacy = true), "id")
            .parameterValues("id", SONG_ID)
    }

    // ---- getPlayQueue ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-007", "SUB-QUEUE-001")
    fun getPlayQueueSendsOnlyTheCommonParameters() {
        val client = tokenClient()

        sent(client, "getPlayQueue", client.bookmarksClient.getPlayQueue())
            .onlyParameters(*common())
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun getPlayQueueInLegacyModeSendsThePassword() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "getPlayQueue", client.bookmarksClient.getPlayQueue(), legacy = true)
            .onlyParameters(*common(legacy = true))
    }

    // ---- savePlayQueue ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007", "SUB-QUEUE-001")
    fun savePlayQueueSendsTheIdsAsRepeatedKeysInOrderWithTheCurrentSongAndPosition() {
        val client = tokenClient()

        sent(client, "savePlayQueue", client.bookmarksClient.savePlayQueue(listOf("s3", "s1", "s2"), "s1", 42_000L))
            .onlyParameters(*common(), "id", "current", "position")
            .parameterValues("id", "s3", "s1", "s2")
            .parameter("current", "s1")
            .parameter("position", "42000")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-QUEUE-001")
    fun savePlayQueueKeepsAZeroPosition() {
        val client = tokenClient()

        sent(client, "savePlayQueue", client.bookmarksClient.savePlayQueue(listOf("s1"), "s1", 0L))
            .onlyParameters(*common(), "id", "current", "position")
            .parameter("position", "0")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun savePlayQueueSendsAPositionAboveTheIntRangeUnchanged() {
        val client = tokenClient()

        sent(client, "savePlayQueue", client.bookmarksClient.savePlayQueue(listOf("s1"), "s1", 5_000_000_000L))
            .parameter("position", "5000000000")
    }

    @Test
    @SpecRequirement("SUB-REQ-006")
    fun savePlayQueueKeepsDuplicateSongsAndTheOrderGiven() {
        val client = tokenClient()
        val ids = listOf("s9", "s1", "s9", "s5", "s1", "s1")

        sent(client, "savePlayQueue", client.bookmarksClient.savePlayQueue(ids, "s5", 1L))
            .parameterValues("id", *ids.toTypedArray())
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-QUEUE-001")
    fun savePlayQueueOmitsTheCurrentSongWhenItIsNull() {
        val client = tokenClient()

        // Required by the Subsonic specification, optional in OpenSubsonic: a null is absent.
        sent(client, "savePlayQueue", client.bookmarksClient.savePlayQueue(listOf("s1", "s2"), null, 5L))
            .onlyParameters(*common(), "id", "position")
            .parameterValues("id", "s1", "s2")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-QUEUE-001")
    fun savePlayQueueOfAnEmptyListSendsNoIdAndKeepsThePosition() {
        val client = tokenClient()

        sent(client, "savePlayQueue", client.bookmarksClient.savePlayQueue(emptyList(), null, 0L))
            .onlyParameters(*common(), "position")
            .parameter("position", "0")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun savePlayQueueOmitsTheIdsWhenTheListIsNull() {
        val client = tokenClient()

        sent(client, "savePlayQueue", client.bookmarksClient.savePlayQueue(null, "s1", 7L))
            .onlyParameters(*common(), "current", "position")
    }

    @Test
    @SpecRequirement("SUB-REQ-006")
    fun savePlayQueueWithAThousandSongsKeepsEveryIdInOrder() {
        val client = tokenClient()
        val ids = manyIds()

        // A GET: the default transport, and no profile here declares formPost (F-07). The form-POST test below is the other side.
        sent(client, "savePlayQueue", client.bookmarksClient.savePlayQueue(ids, ids[500], 1L))
            .onlyParameters(*common(), "id", "current", "position")
            .parameterValues("id", *ids.toTypedArray())
            .parameter("current", ids[500])
    }

    @Test
    @SpecRequirement("SUB-AUTH-005", "SUB-REQ-006")
    fun savePlayQueueEncodesIdsAndTheCurrentSongWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "savePlayQueue", client.bookmarksClient.savePlayQueue(listOf(SPECIAL), SPECIAL, 1L))
            .encodedValue("id", SPECIAL)
            .encodedValue("current", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun savePlayQueueInLegacyModeSendsThePasswordAndTheQueue() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "savePlayQueue", client.bookmarksClient.savePlayQueue(listOf("s3", "s1"), "s3", 0L), legacy = true)
            .onlyParameters(*common(legacy = true), "id", "current", "position")
            .parameterValues("id", "s3", "s1")
            .parameter("position", "0")
    }

    @Test
    @SpecRequirement("OS-REQ-001")
    fun savePlayQueueWithAThousandSongsIsSentAsAFormPost() {
        val client = tokenClient()
        val ids = manyIds()

        // All five supported servers declare formPost; the long queue must not travel in the URL.
        // The transport is fixed to what such a server gives (FU-19: the active server is not usable here).
        val bookmarksClient = BookmarksClient(client, WriteTransport.formPost())
        sent(client, "savePlayQueue", bookmarksClient.savePlayQueue(ids, ids[500], 1L), method = "POST")
            .onlyParameters(*common(), "id", "current", "position")
            .parameterValues("id", *ids.toTypedArray())
            .parameter("current", ids[500])
    }

    private companion object {
        val OPERATIONS = listOf("getBookmarks", "createBookmark", "deleteBookmark", "getPlayQueue", "savePlayQueue")

        /** `u`, `v`, `c`, `f` and the token pair. */
        val TOKEN_COMMON = arrayOf("u", "v", "c", "f", "t", "s")

        /** `u`, `v`, `c`, `f` and the password. */
        val LEGACY_COMMON = arrayOf("u", "v", "c", "f", "p")

        const val SONG_ID = "so-123"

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
            origin = "BookmarksRequestTest",
        )
    }
}
