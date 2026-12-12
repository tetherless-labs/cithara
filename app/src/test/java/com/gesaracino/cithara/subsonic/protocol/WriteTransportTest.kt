package com.gesaracino.cithara.subsonic.protocol

import android.content.Context
import android.net.ConnectivityManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.api.bookmarks.BookmarksClient
import com.gesaracino.cithara.subsonic.api.playlist.PlaylistClient
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import retrofit2.Call
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * PLAYLIST-001 (OS-REQ-001, F-07, FU-37): `createPlaylist`, `updatePlaylist` and `savePlayQueue` are
 * a form POST when the server declares `formPost`, and the GET of before otherwise.
 *
 * The real client (`SubsonicClientRule`) talks to a mock server. The transport of each client is
 * fixed by the test (`WriteTransport.formPost()` or `get()`), because the real choice reads the
 * active server's profile and `ActiveServer` stays bound to the first Robolectric test's
 * preferences (FU-19); the choice itself is tested on its own below, with a fake check.
 *
 * Nothing here prints or asserts a credential value: only that a credential name is, or is not,
 * in the URL.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class WriteTransportTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @Before
    fun startServer() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun stopServer() {
        mock.shutdown()
    }

    private fun ok() = MockResponse.Builder()
        .addHeader("Content-Type", "application/json")
        .body(OK_BODY)
        .build()

    /** Executes [call] against the mock and returns the request the client sent. */
    private fun send(call: Call<ApiResponse>): RecordedRequest {
        mock.enqueue(ok())
        val response = call.execute()
        assertTrue("the mock server answered HTTP ${response.code()}", response.isSuccessful)
        val request = mock.takeRequest(5, TimeUnit.SECONDS)
        assertNotNull("the client sent no request", request)
        return request!!
    }

    private fun client(lowSecurity: Boolean = false): Subsonic = subsonic.client(lowSecurity)

    private fun playlists(client: Subsonic, transport: WriteTransport) = PlaylistClient(client, transport)

    private fun bookmarks(client: Subsonic, transport: WriteTransport) = BookmarksClient(client, transport)

    private fun body(request: RecordedRequest): String = request.body.snapshot().utf8()

    /** The raw `name=value` pairs of [raw] (a query or a form body) in order, for [name]. */
    private fun rawValues(raw: String?, name: String): List<String> =
        raw.orEmpty().split('&').filter { it.startsWith("$name=") }.map { it.substringAfter('=') }

    private fun assertFormPost(request: RecordedRequest, operation: String) {
        assertEquals("POST", request.method)
        assertEquals("/rest/$operation", request.requestUrl!!.encodedPath)
        assertTrue(
            "the body is not form-encoded",
            request.headers["Content-Type"]?.startsWith("application/x-www-form-urlencoded") == true,
        )
    }

    /** No URL longer than 2 KB, no query at all: neither the ids nor the credentials are in the URL. */
    private fun assertShortUrlWithNoQuery(request: RecordedRequest) {
        val url = request.requestUrl!!
        assertNull("the URL carries a query", url.encodedQuery)
        assertTrue("the URL is ${url.toString().length} characters", url.toString().length < 2048)
    }

    // ---- form POST when declared

    @Test
    @SpecRequirement("OS-REQ-001", "SUB-REQ-006", "SUB-PLAYLIST-001")
    fun createPlaylistWithAThousandIdsIsAFormPostWithEveryIdInOrder() {
        val c = client()
        val songs = ArrayList(manyIds())

        val request = send(playlists(c, WriteTransport.formPost()).createPlaylist(null, "Big", songs))

        assertFormPost(request, "createPlaylist")
        assertShortUrlWithNoQuery(request)
        assertEquals(songs, rawValues(body(request), "songId"))
        RequestAssertions.of(request)
            .onlyParameters("u", "t", "s", "v", "c", "f", "name", "songId")
            .parameter("name", "Big")
            .parameterValues("songId", *songs.toTypedArray())
    }

    @Test
    @SpecRequirement("OS-REQ-001", "SUB-REQ-006", "SUB-PLAYLIST-002")
    fun updatePlaylistWithAThousandIdsIsAFormPostWithEveryIdInOrder() {
        val c = client()
        val songs = ArrayList(manyIds())
        val indexes = arrayListOf(900, 3, 3, 0, 512)

        val request = send(playlists(c, WriteTransport.formPost()).updatePlaylist("pl-1", null, false, songs, indexes))

        assertFormPost(request, "updatePlaylist")
        assertShortUrlWithNoQuery(request)
        assertEquals(songs, rawValues(body(request), "songIdToAdd"))
        assertEquals(indexes.map { it.toString() }, rawValues(body(request), "songIndexToRemove"))
        RequestAssertions.of(request)
            .onlyParameters("u", "t", "s", "v", "c", "f", "playlistId", "public", "songIdToAdd", "songIndexToRemove")
            .parameter("playlistId", "pl-1")
            .parameter("public", "false")
            .parameterValues("songIdToAdd", *songs.toTypedArray())
    }

    @Test
    @SpecRequirement("OS-REQ-001", "SUB-REQ-006")
    fun savePlayQueueWithAThousandIdsIsAFormPostWithEveryIdInOrder() {
        val c = client()
        val ids = manyIds()

        val request = send(bookmarks(c, WriteTransport.formPost()).savePlayQueue(ids, ids[500], 12_345L))

        assertFormPost(request, "savePlayQueue")
        assertShortUrlWithNoQuery(request)
        assertEquals(ids, rawValues(body(request), "id"))
        RequestAssertions.of(request)
            .onlyParameters("u", "t", "s", "v", "c", "f", "id", "current", "position")
            .parameter("current", ids[500])
            .parameter("position", "12345")
            .parameterValues("id", *ids.toTypedArray())
    }

    @Test
    @SpecRequirement("OS-REQ-001", "SUB-REQ-006")
    fun repeatedKeysKeepTheirOrderAndTheirDuplicatesInTheBody() {
        val c = client()
        val songs = arrayListOf("s9", "s1", "s9", "s5", "s1", "s1")

        val request = send(playlists(c, WriteTransport.formPost()).createPlaylist("pl-1", null, songs))

        assertEquals(songs, rawValues(body(request), "songId"))
    }

    @Test
    @SpecRequirement("OS-REQ-001", "SUB-REQ-005")
    fun aFormPostOmitsWhatIsNullOrEmptyLikeTheGetDoes() {
        val c = client()

        val create = send(playlists(c, WriteTransport.formPost()).createPlaylist(null, "Empty one", null))
        val update = send(playlists(c, WriteTransport.formPost()).updatePlaylist("pl-1", null, null, ArrayList(), ArrayList()))
        val queue = send(bookmarks(c, WriteTransport.formPost()).savePlayQueue(null, null, 0L))

        RequestAssertions.of(create).onlyParameters("u", "t", "s", "v", "c", "f", "name")
        RequestAssertions.of(update).onlyParameters("u", "t", "s", "v", "c", "f", "playlistId")
        RequestAssertions.of(queue).onlyParameters("u", "t", "s", "v", "c", "f", "position").parameter("position", "0")
    }

    @Test
    @SpecRequirement("OS-REQ-001", "SUB-AUTH-005")
    fun aFormPostEncodesUnicodeAndReservedCharacters() {
        val c = client()

        val request = send(playlists(c, WriteTransport.formPost()).createPlaylist(null, SPECIAL, arrayListOf(SPECIAL)))

        RequestAssertions.of(request)
            .encodedValue("name", SPECIAL)
            .encodedValue("songId", SPECIAL)
    }

    @Test
    @SpecRequirement("OS-REQ-001", "SUB-AUTH-001", "SUB-REQ-007")
    fun theTokenCredentialsAreInTheBodyAndNotInTheUrl() {
        val c = client(lowSecurity = false)

        val request = send(playlists(c, WriteTransport.formPost()).createPlaylist(null, "N", arrayListOf("s1")))

        assertShortUrlWithNoQuery(request)
        RequestAssertions.of(request).tokenCredentials(subsonic.user, subsonic.password)
        val names = body(request).split('&').map { it.substringBefore('=') }
        assertTrue(names.containsAll(listOf("u", "t", "s", "v", "c", "f")))
        assertFalse("p" in names)
    }

    @Test
    @SpecRequirement("OS-REQ-001", "SUB-AUTH-001", "SUB-REQ-007")
    fun theLegacyPasswordIsInTheBodyAndNotInTheUrl() {
        val c = client(lowSecurity = true)

        val request = send(bookmarks(c, WriteTransport.formPost()).savePlayQueue(listOf("s1"), "s1", 0L))

        assertShortUrlWithNoQuery(request)
        RequestAssertions.of(request).passwordCredentials(subsonic.user)
        // Hex-encoded since AUTH-004: "enc:" and the hex digits, the colon percent-encoded in a form.
        assertEquals(1, rawValues(body(request), "p").count { it.startsWith("enc%3A") })
    }

    // ---- GET when not declared

    @Test
    @SpecRequirement("OS-REQ-001")
    fun withoutFormPostTheThreeOperationsAreTheGetOfBefore() {
        val c = client()
        val songs = arrayListOf("s3", "s1", "s2")
        val get = WriteTransport.get()

        val create = send(playlists(c, get).createPlaylist(null, "Road trip", songs))
        val update = send(playlists(c, get).updatePlaylist("pl-1", null, null, songs, arrayListOf(2, 0)))
        val queue = send(bookmarks(c, get).savePlayQueue(songs, "s1", 7L))

        for (request in listOf(create, update, queue)) {
            assertEquals("GET", request.method)
            assertEquals(0L, request.body.size)
            assertNull(request.headers["Content-Type"])
        }
        assertEquals(songs, rawValues(create.requestUrl!!.encodedQuery, "songId"))
        assertEquals(songs, rawValues(update.requestUrl!!.encodedQuery, "songIdToAdd"))
        assertEquals(listOf("2", "0"), rawValues(update.requestUrl!!.encodedQuery, "songIndexToRemove"))
        assertEquals(songs, rawValues(queue.requestUrl!!.encodedQuery, "id"))
        RequestAssertions.of(create).onlyParameters("u", "t", "s", "v", "c", "f", "name", "songId")
        RequestAssertions.of(queue).onlyParameters("u", "t", "s", "v", "c", "f", "id", "current", "position")
    }

    @Test
    @SpecRequirement("OS-REQ-001")
    fun theOtherOperationsOfTheClientsStayAGetWhateverTheTransport() {
        val c = client()
        val transport = WriteTransport.formPost()

        val delete = send(playlists(c, transport).deletePlaylist("pl-1"))
        val read = send(playlists(c, transport).getPlaylist("pl-1"))
        val bookmark = send(bookmarks(c, transport).createBookmark("s1", 5L))
        val queue = send(bookmarks(c, transport).getPlayQueue())

        for (request in listOf(delete, read, bookmark, queue)) assertEquals("GET", request.method)
    }

    // ---- the choice

    @Test
    @SpecRequirement("OS-REQ-001")
    fun chooseRunsOnlyTheVariantOfTheAnswer() {
        val ran = mutableListOf<String>()

        val post = WriteTransport { true }.choose({ ran += "post"; "P" }, { ran += "get"; "G" })
        val get = WriteTransport { false }.choose({ ran += "post"; "P" }, { ran += "get"; "G" })

        assertEquals("P", post)
        assertEquals("G", get)
        assertEquals(listOf("post", "get"), ran)
    }

    @Test
    @SpecRequirement("OS-REQ-001")
    fun theAnswerIsAskedForOnEveryCallSoAChangedServerIsFollowed() {
        var declared = false
        val transport = WriteTransport { declared }

        assertFalse(transport.usesFormPost())
        declared = true
        assertTrue(transport.usesFormPost())
        declared = false
        assertFalse(transport.usesFormPost())
    }

    @Test
    @SpecRequirement("OS-REQ-001")
    fun aFailingCheckMeansTheGet() {
        val transport = WriteTransport { throw IllegalStateException("profile unreadable") }

        assertFalse(transport.usesFormPost())
        assertEquals("G", transport.choose({ "P" }, { "G" }))
    }

    @Test
    @SpecRequirement("OS-REQ-001")
    fun theFixedTransportsAnswerAsTheirNamesSay() {
        assertTrue(WriteTransport.formPost().usesFormPost())
        assertFalse(WriteTransport.get().usesFormPost())
    }

    @Test
    @SpecRequirement("OS-REQ-001", "OS-EXT-001")
    fun withNoProfileForTheActiveServerTheDefaultTransportIsTheGet() {
        // Default constructor: asks OpenSubsonicExtensionsUtil about the active server. A test app has
        // no stored profile, so formPost is not declared (the unit tests of that util cover a declared one).
        assertFalse(WriteTransport().usesFormPost())

        val c = client()
        val request = send(PlaylistClient(c).createPlaylist(null, "N", arrayListOf("s1")))
        assertEquals("GET", request.method)
    }

    // ---- the HTTP cache and the offline interceptor

    @Test
    @SpecRequirement("OS-REQ-001")
    fun aFormPostIsNeverServedFromTheHttpCache() {
        val c = client()
        val transport = WriteTransport.formPost()
        // An answer a cache would keep for an hour, were it allowed to: the second identical write must still be sent.
        repeat(2) {
            mock.enqueue(
                MockResponse.Builder()
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cache-Control", "public, max-age=3600")
                    .body(OK_BODY)
                    .build(),
            )
            assertTrue(bookmarks(c, transport).savePlayQueue(listOf("s1"), "s1", 1L).execute().isSuccessful)
        }

        assertEquals(2, mock.requestCount)
    }

    @Test
    @SpecRequirement("OS-REQ-001")
    fun aFormPostIsSentEvenWhenTheOfflineInterceptorThinksThePhoneHasNoNetwork() {
        // CacheUtil.offlineInterceptor asks for only-if-cached when the phone looks offline. A POST is
        // not in the cache, so that would answer a synthetic 504 and never send the write. It must be sent.
        val manager = App.getContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, null)
        val c = client()

        val request = send(bookmarks(c, WriteTransport.formPost()).savePlayQueue(listOf("s1"), "s1", 1L))

        assertEquals("POST", request.method)
        assertFalse(request.headers.names().any { it.equals("Cache-Control", ignoreCase = true) && request.headers[it]!!.contains("only-if-cached") })
    }

    @Test
    @SpecRequirement("OS-REQ-001")
    fun aGetWriteOfBeforeKeepsTheOfflineBehaviour() {
        // The GET is unchanged: offline it is still answered by OkHttp's synthetic 504, without reaching the server.
        val manager = App.getContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        shadowOf(manager).setNetworkCapabilities(manager.activeNetwork, null)
        val c = client()

        val response = bookmarks(c, WriteTransport.get()).savePlayQueue(listOf("s1"), "s1", 1L).execute()

        assertEquals(504, response.code())
        assertEquals(0, mock.requestCount)
    }

    private companion object {
        const val OK_BODY = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""

        /** Unicode, an emoji, a space, a quote and the characters that break an unescaped body. */
        const val SPECIAL = "Zoë €5 😀 & #1 +%41 \"q\" 100%"

        /** 1,000 ids of 32 characters, the size of a Navidrome id, each different and in no sorted order. */
        fun manyIds(): List<String> = (0 until 1000).map { "song-%04d-0123456789abcdefghijklm".format((it * 7919) % 10007) }
    }
}
