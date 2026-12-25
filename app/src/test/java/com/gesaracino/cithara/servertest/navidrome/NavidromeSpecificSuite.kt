@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 (RecordedRequest) is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.navidrome

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSource
import com.gesaracino.cithara.library.remote.RemoteError
import com.gesaracino.cithara.library.remote.RemoteResult
import com.gesaracino.cithara.library.remote.SubsonicLibraryApi
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.servertest.support.SkipCategory
import com.gesaracino.cithara.servertest.support.SkipLedger
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.SubsonicApiException
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.media.MediaUrlFactory
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import com.gesaracino.cithara.subsonic.utils.EmptyDateTypeAdapter
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.ui.server.ServerStatus
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.runBlocking
import okhttp3.ConnectionPool
import okhttp3.ExperimentalOkHttpApi
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call
import retrofit2.Response
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * INTEG-031: what the assessment says of Navidrome, run against the live server and kept as regression tests (evidence
 * `docs/api/evidence/server-navidrome.md` sections 2 to 10; findings F-09, F-10, F-18 and F-21; requirements SUB-ERR-001,
 * SUB-ERR-003, SUB-BROWSE-003, SUB-RESP-003, OS-AUTH-002, OS-PLAYLIST-001 and OS-MEDIA-001). Every request goes through
 * [LiveRoute], so a `-PserverRecord=true` run records it; without the switch it only forwards. The scenarios are named
 * `quirk-<short-name>`, so the recordings land in the `quirks` of the Navidrome fixtures.
 *
 * The class runs on every server and its cases apply to Navidrome only: elsewhere each case is skipped as `not applicable`.
 * Each behaviour is **confirmed** (the case passes) or **refuted** (the case asserts what the server really does, and the
 * comment on the case says what the evidence said); the measured values are printed as `INTEG-031 measure:`.
 *
 * What is run, by group:
 * - **Sign-in limiter** (F-10, OS-AUTH-002): five failed sign-ins in 20 s make the server answer error 40 to a valid
 *   request, which the app cannot tell from a wrong password; the lock ends when the window ends. Exclusive (see below).
 * - **Podcasts** (F-09, SUB-ERR-003): the seven podcast operations answer HTTP 501 with a plain-text body, only after the
 *   credentials were accepted, and the app's production classifier reads each as "not supported".
 * - **Smart and file-synced playlists** (F-18, OS-PLAYLIST-001): listed with `readonly: true` and `validUntil` (smart),
 *   contents re-evaluated on every read. Read only: no write is sent to a dataset playlist, because the other agents of
 *   the shared server read them.
 * - **Transcoded stream** (OS-MEDIA-001, F-13, NV-04): the first answer to a transcode has no `Content-Length` and no
 *   ranges (`Transfer-Encoding: chunked`, `Accept-Ranges: none`), the same URL is served as a file once cached.
 * - **Empty library** (F-21, SUB-RESP-003): `getArtists` and `getIndexes` answer error 70 when the view has no artists,
 *   and the library sync reads it as an empty list.
 * - **Change token** (F-21, SUB-BROWSE-003): `getScanStatus.lastScan`, the `lastModified` of `getArtists` and
 *   `getIndexes` stay put while nothing scans; `getIndexes` with `ifModifiedSince` is answered without the list. A scan
 *   moves the token (exclusive).
 *
 * **Exclusive cases** run only when the environment variable `CITHARA_IT_EXCLUSIVE` is `true` and are skipped otherwise
 * as `needs configuration` ("runs only in an exclusive run"): the sign-in limiter (it locks the account's user name for
 * everybody on that address, so it would break every other agent's Navidrome runs; it must never run against the shared
 * server) and the scan that moves the change token (the other suites compare the token with itself).
 *
 * **Empty library.** The test server has one library and no account without access to it, so a truly empty library
 * cannot be had without changing the server. The same code path answers a view with no artists: the server turns an
 * empty `getArtists` list into error 70, and `musicFolderId` of a library that does not exist makes the list empty
 * (`S/browsing.go:53-56`, `P/artist_repository.go:329-331`). The case uses such a `musicFolderId`.
 *
 * Failed sign-ins: one wrong password (an unknown user name, whose limiter key is its own) in the podcast case; the
 * limiter case, exclusive, sends five. Every write is avoided except the podcast `create` and `delete` calls, which the
 * server refuses with 501 before they do anything.
 *
 * Nothing prints a credential, a request line or an address; messages name the answer's status and kind only.
 */
@RunWith(AndroidJUnit4::class)
class NavidromeSpecificSuite {

    private val sut = ServerUnderTest.current()

    @get:Rule
    val live = LiveRoute(sut)

    private val expectations get() = sut.expectations

    @Before
    fun onlyOnNavidrome() {
        if (sut.name != "navidrome") {
            SkipLedger.skip(SkipCategory.NOT_APPLICABLE, "these behaviours are Navidrome's own (${expectations.displayName} is not Navidrome)")
        }
    }

    // ---- what the dataset holds (tools/api-compat/dataset/spec.yaml and expected.yaml) -----------------------------

    private val smartPlaylist = "Recent Releases" // pl-smart-recent: the rule picks the 2010s, 14 tracks
    private val smartPlaylistSongs = 14
    private val fileSyncedPlaylist = "Twice Told" // pl-twice-told: Playlists/Twice Told.m3u8, 4 lines
    private val fileSyncedPlaylistEntries = 4 // lines in the file, not what the import resolves (see the case)
    private val flacTitle = "Sine in FLAC" // t-formats-01, the lossless source of the transcode

    // ---- helpers --------------------------------------------------------------------------------------------------

    private fun measure(text: String) = println("INTEG-031 measure: ${sut.name} $text")

    private fun skip(category: SkipCategory, reason: String): Nothing = SkipLedger.skip(category, reason)

    private fun exclusiveOnly() {
        if (System.getenv("CITHARA_IT_EXCLUSIVE") != "true") skip(SkipCategory.NEEDS_CONFIGURATION, "runs only in an exclusive run")
    }

    private fun account(role: AccountRole = AccountRole.USER): ServerUnderTest.Account = sut.assumeAccount(role)

    private fun scenario(operation: String, name: String, expected: String) {
        live.scenario(operation, "quirk-$name", expected = expected, specRef = "Endpoints/$operation.md")
    }

    /** Setup reads: named `lookup`, so that the exchange of the case keeps its own scenario. */
    private fun lookup(operation: String) {
        live.scenario(operation, "lookup", expected = "a read that finds a dataset item")
    }

    private fun envelopeOf(call: Call<ApiResponse>): SubsonicResponse {
        val response = call.execute()
        assertTrue("the server answered HTTP ${response.code()}", response.isSuccessful)
        return response.body()!!.subsonicResponse
    }

    private fun ok(call: Call<ApiResponse>): SubsonicResponse {
        val envelope = envelopeOf(call)
        assertEquals("status (error code ${envelope.error?.code})", ResponseStatus.OK, envelope.status)
        return envelope
    }

    private fun <T> remote(source: LibraryRemoteDataSource, block: suspend (LibraryRemoteDataSource) -> RemoteResult<T>): T =
        when (val result = runBlocking { block(source) }) {
            is RemoteResult.Success -> result.value
            is RemoteResult.Failure -> throw AssertionError("the library request failed: ${result.error.code}")
        }

    private fun md5Hex(text: String): String =
        MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    /** The parameters of a raw request, with the token credentials of [account]. */
    private fun rawParams(account: ServerUnderTest.Account, vararg extra: Pair<String, String>): List<Pair<String, String>> {
        val salt = UUID.randomUUID().toString().replace("-", "").take(12)
        return listOf(
            "u" to account.user, "t" to md5Hex(account.secret + salt), "s" to salt,
            "v" to "1.16.1", "c" to "Cithara", "f" to "json",
        ) + extra
    }

    /** The `subsonic-response` object of a raw JSON answer. */
    private fun envelopeJson(answer: LiveRoute.RawAnswer): JsonObject {
        assertEquals("HTTP status of the answer", 200, answer.status)
        return JsonParser.parseString(answer.body).asJsonObject.getAsJsonObject("subsonic-response")
    }

    private fun errorCode(envelope: JsonObject): Int? =
        envelope.getAsJsonObject("error")?.get("code")?.asInt

    /** The song of the dataset called [title] (an exact title match of `search3`), or null. */
    private fun findSong(client: Subsonic, title: String): Child? {
        lookup("search3")
        val result = envelopeOf(client.searchingClient.search3(title, 20, 0, 0, 0, 0, 0))
        return result.searchResult3?.songs.orEmpty().firstOrNull { it.title == title }
    }

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .followRedirects(false)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    // ==== Sign-in limiter (F-10, OS-AUTH-002) =================================================================

    /**
     * F-10, OS-AUTH-002 (NV-01), evidence section 2 "Rate limiting": after five failed sign-ins in 20 s for one address
     * and user name, every request for that name, one with correct credentials too, is answered with error 40 (HTTP 200)
     * without the credentials being checked, until the window ends. Another user name is not affected, and the blocked
     * requests do not extend the lock. Cithara cannot tell such an answer from a wrong password (it is error 40 either
     * way), which is what F-10 and the sign-in handling have to live with.
     *
     * Exclusive: the lock is on the account's name for every client on this address. It uses the `SPECIAL` account (the
     * one the fewest cases use), waits for the window to end and ends with a valid request accepted again.
     */
    @Test
    @SpecRequirement("OS-AUTH-002", "SUB-ERR-001")
    fun fiveFailedSignInsInTwentySecondsLockEvenValidRequests() {
        exclusiveOnly()
        val locked = sut.account(AccountRole.SPECIAL) ?: account(AccountRole.USER)
        val other = listOf(AccountRole.USER, AccountRole.ADMIN, AccountRole.SPECIAL).mapNotNull { sut.account(it) }.firstOrNull { it.user != locked.user }
        val valid = live.client(locked)
        val wrong = live.client(live.server(locked).copy(password = locked.secret + "-wrong"))

        // The server's window belongs to the key (address and user name) and opens with the first request it sees after
        // the previous window expired, not only with the first failure (the 2026-11-26 run saw the lock end 13 s after
        // the first failure: requests of this account earlier in the run had opened the window ~7 s before). Leave the
        // account idle for longer than one window so that the valid ping below opens a fresh one, a few milliseconds
        // before the first failure, and the 20 s the case measures are the whole window.
        val idleMs = 21_000L
        measure("sign-in limiter: ${idleMs / 1000} s without a request of the account, so that the previous window has expired")
        Thread.sleep(idleMs)

        scenario("ping", "limiter-before", "a valid ping is answered ok before any failure")
        assertEquals("a valid request before the failures", ResponseStatus.OK, ok(valid.systemClient.ping()).status)

        val firstFailure = System.nanoTime()
        scenario("ping", "limiter-failure", "ping answers error 40 to a wrong password, HTTP 200")
        repeat(5) { n ->
            val answer = envelopeOf(wrong.systemClient.ping())
            assertEquals("failure ${n + 1}: status", ResponseStatus.FAILED, answer.status)
            assertEquals("failure ${n + 1}: error code", SubsonicApiException.WRONG_CREDENTIALS, answer.error?.code)
        }

        scenario("ping", "limiter-locked", "after five failures a valid ping is answered error 40, HTTP 200, as a wrong password")
        val lockedAnswer = envelopeOf(valid.systemClient.ping())
        assertEquals("a valid request after five failures", ResponseStatus.FAILED, lockedAnswer.status)
        assertEquals("error code of the locked request", SubsonicApiException.WRONG_CREDENTIALS, lockedAnswer.error?.code)
        val exception = SubsonicApiException(lockedAnswer.error!!.code, lockedAnswer.error!!.message)
        assertTrue("the lock reads as a wrong password", exception.isWrongCredentials)
        assertEquals("what the app shows for the lock", ServerStatus.WrongCredentials(), ServerStatus.fromError(exception))
        assertEquals(
            "the classifier cannot tell the lock from a wrong password",
            ApiOutcome.WrongCredentials,
            ApiOutcomeClassifier.DEFAULT.forSubsonicError(lockedAnswer.error!!.code, lockedAnswer.error!!.message),
        )

        if (other != null) {
            scenario("ping", "limiter-other-user", "a valid ping of another user name is answered ok during the lock")
            assertEquals("another user name during the lock", ResponseStatus.OK, ok(live.client(other).systemClient.ping()).status)
        }

        // The lock ends with the window (20 s after the first failure); blocked requests do not add failures or extend it.
        scenario("ping", "limiter-released", "a valid ping is answered ok once the 20 s window has ended")
        var recovered = false
        var waited = 0L
        while (!recovered && waited <= 45_000L) {
            Thread.sleep(1_000)
            waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - firstFailure)
            recovered = envelopeOf(valid.systemClient.ping()).status == ResponseStatus.OK
        }
        measure("sign-in limiter: a valid request was accepted again ${waited / 1000} s after the first failure")
        assertTrue("the account is still locked 45 s after the first failure", recovered)
        assertTrue("the lock ended after only ${waited / 1000} s (the window is 20 s)", waited >= 15_000L)
    }

    // ==== Podcasts (F-09, SUB-ERR-003) ========================================================================

    /**
     * F-09, SUB-ERR-003, evidence section 2 (d): the seven podcast operations are not implemented and answer HTTP 501,
     * a plain-text body and no Subsonic envelope, and only once the credentials were accepted (a wrong password still gets
     * HTTP 200 and error 40). The production classifier reads each as [ApiOutcome.NotSupported], which is what the
     * record of unsupported operations is made from. `expectations.unsupportedOperations` lists the same seven.
     *
     * The `create` and `delete` calls are refused before they do anything.
     */
    @Test
    @SpecRequirement("SUB-ERR-003", "SUB-ERR-001")
    fun everyPodcastOperationAnswersHttp501() {
        val account = account()
        val client = live.client(account)
        val podcasts = client.podcastClient
        val calls: Map<String, () -> Call<ApiResponse>> = linkedMapOf(
            "getPodcasts" to { podcasts.getPodcasts(true, null) },
            "getNewestPodcasts" to { podcasts.getNewestPodcasts(5) },
            "refreshPodcasts" to { podcasts.refreshPodcasts() },
            "createPodcastChannel" to { podcasts.createPodcastChannel("http://127.0.0.1:9/it-i031-feed.xml") },
            "deletePodcastChannel" to { podcasts.deletePodcastChannel("it-i031-no-channel") },
            "deletePodcastEpisode" to { podcasts.deletePodcastEpisode("it-i031-no-episode") },
            "downloadPodcastEpisode" to { podcasts.downloadPodcastEpisode("it-i031-no-episode") },
        )
        val expected = expectations.unsupportedOperations.filter { it.contains("odcast") }.toSet()
        assertEquals("the podcast operations the expectations list and the ones this case sends", expected, calls.keys)

        for ((operation, call) in calls) {
            scenario(operation, "podcast-501", "$operation is not implemented: HTTP 501, a plain-text body")
            val response: Response<ApiResponse> = call().execute()
            val type = response.raw().header("Content-Type").orEmpty()
            val text = response.errorBody()?.string().orEmpty()
            measure("$operation: HTTP ${response.code()}, ${type.substringBefore(';')}, ${text.length} chars, cache-control ${response.raw().header("Cache-Control")}")
            assertEquals("$operation: HTTP status", 501, response.code())
            assertTrue("$operation: the body is not plain text ($type)", type.startsWith("text/plain"))
            assertFalse("$operation: the body is a Subsonic answer", text.contains("subsonic-response"))
            assertTrue("$operation: the body does not say it is not implemented", text.contains("not implemented", ignoreCase = true))
            assertEquals("$operation: what the production classifier reads", ApiOutcome.NotSupported, ApiOutcomeClassifier.DEFAULT.classify(response))
            RequestAssertions.of(live.takeRequests().single()).method("GET").operation(operation)
        }

        // Sent only after the credentials were accepted: a wrong password still gets HTTP 200 and error 40. An unknown
        // user name has a limiter key of its own, so no account is put near the lock.
        val stranger = live.server(account).copy(username = "it-i031-" + UUID.randomUUID().toString().take(8), password = "it-i031-wrong")
        scenario("getPodcasts", "podcast-wrong-password", "getPodcasts answers error 40 with HTTP 200 to wrong credentials, not 501")
        val refused = live.client(stranger).podcastClient.getPodcasts(true, null).execute()
        assertEquals("a wrong password on a podcast operation: HTTP status", 200, refused.code())
        assertEquals("a wrong password on a podcast operation: error code", SubsonicApiException.WRONG_CREDENTIALS, refused.body()!!.subsonicResponse.error?.code)
        live.takeRequests()
    }

    // ==== Smart and file-synced playlists (F-18, OS-PLAYLIST-001) ============================================

    /** The playlists as the account lists them, and the raw JSON object of the one called [name] (for the fields the model lacks). */
    private fun listed(account: ServerUnderTest.Account, scenarioName: String): List<Playlist> {
        scenario("getPlaylists", scenarioName, "the account's playlists, with readonly where the server sends it")
        return ok(live.client(account).playlistClient.getPlaylists()).playlists?.playlists.orEmpty()
    }

    private fun rawPlaylist(account: ServerUnderTest.Account, name: String): JsonObject? {
        scenario("getPlaylists", "lookup-raw", "the raw playlist list, for validUntil")
        val envelope = envelopeJson(live.get("getPlaylists", rawParams(account)))
        val array = envelope.getAsJsonObject("playlists")?.getAsJsonArray("playlist") ?: return null
        return array.map { it.asJsonObject }.firstOrNull { it.get("name")?.asString == name }
    }

    /**
     * The playlist called [name] and the account whose list holds it (user, then admin). The playlists of the dataset
     * are read-only, so a read-only one is preferred over a same-named playlist that an API test made for itself.
     */
    private fun findPlaylist(name: String): Pair<ServerUnderTest.Account, Playlist>? {
        val found = ArrayList<Pair<ServerUnderTest.Account, Playlist>>()
        for (role in listOf(AccountRole.USER, AccountRole.ADMIN)) {
            val account = sut.account(role) ?: continue
            listed(account, "playlists-of-${role.name.lowercase()}").filter { it.name == name }.forEach { found += account to it }
        }
        return found.firstOrNull { it.second.readonly == true } ?: found.firstOrNull()
    }

    /**
     * F-18, OS-PLAYLIST-001 (NV-02), evidence section 8: the dataset's smart playlist (a `.nsp` file) is listed like any
     * playlist with `readonly: true` and a `validUntil`, and `getPlaylist` returns the result of its rule, evaluated on
     * each read (the same songs twice, all inside the rule). Read only: nothing is written to it. The refusal of a track
     * change (error 50) is not sent here, because a server that accepted it would change a playlist the other agents
     * read; INTEG-024 measured that another user's write is refused with 50.
     */
    @Test
    @SpecRequirement("OS-PLAYLIST-001", "SUB-PLAYLIST-001")
    fun theSmartPlaylistIsListedReadOnlyWithAValidityAndReEvaluated() {
        val found = findPlaylist(smartPlaylist)
            ?: skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset's smart playlist '$smartPlaylist' is not on ${expectations.displayName}: the .nsp file was not imported")
        val (account, imported) = found
        // A smart playlist is evaluated when it is read, not when the scan imports it: until the first read it has no
        // `validUntil` (the case failed on a just-reset server that no suite had read it on, 2026-11-26, and passed in
        // a full run where earlier suites had). So the first read happens here, before the list is looked at again.
        scenario("getPlaylist", "smart-playlist-first-read", "the first read evaluates the smart playlist")
        ok(live.client(account).playlistClient.getPlaylist(imported.id))
        val smart = listed(account, "playlists-after-evaluation").firstOrNull { it.id == imported.id }
            ?: throw AssertionError("the smart playlist is not in the list after it was read")
        val raw = rawPlaylist(account, smartPlaylist)
        assertNotNull("the raw list does not hold the playlist", raw)
        measure("smart playlist: readonly=${smart.readonly} songCount=${smart.songCount} owner=${smart.owner != null} validUntil=${raw!!.get("validUntil") != null} public=${smart.isUniversal}")

        assertEquals("readonly of the smart playlist", true, smart.readonly)
        assertNotNull("the smart playlist has no validUntil", raw.get("validUntil"))
        assertNotNull("validUntil is not a date the client can read", EmptyDateTypeAdapter.parse(raw.get("validUntil").asString))
        assertEquals("songCount of the smart playlist", smartPlaylistSongs, smart.songCount)

        scenario("getPlaylist", "smart-playlist", "the smart playlist's songs are the result of its rule")
        val first = ok(live.client(account).playlistClient.getPlaylist(smart.id)).playlist!!
        val second = ok(live.client(account).playlistClient.getPlaylist(smart.id)).playlist!!
        assertEquals("songs of the smart playlist", smartPlaylistSongs, first.entries.orEmpty().size)
        assertEquals("the same songs on the second read", first.entries.orEmpty().map { it.id }, second.entries.orEmpty().map { it.id })
        assertTrue("a song outside the rule (the 2010s)", first.entries.orEmpty().all { (it.year ?: 0) in 2010..2019 })
        assertEquals("readonly in getPlaylist", true, first.readonly)
    }

    /**
     * F-18, evidence section 8 (`expected.yaml` `nav-m3u-import`, which was `unknown`): the `.m3u8` file of the dataset
     * (`pl-twice-told`) is imported by the scan as a playlist, and a file-synced playlist is read-only: `readonly: true`
     * in the list and in `getPlaylist`. **Refuted in part**: the import holds **no songs** (4 expected, repeated entry
     * included), because the file's paths (`Lumen Fields/Harbour Lights/...`) are relative to the library root and
     * Navidrome resolves a relative path against the folder of the playlist file (`Playlists/`), so none matches (the
     * cause is inferred from the file and from the count, not from the server's log). The repeated entry therefore cannot
     * be observed on Navidrome through the import; the API-built twin (INTEG-024) covers it. What is asserted is what the
     * server does with the file today: listed, read-only, and the entries and `songCount` agree. Read only.
     * Skipped as `needs configuration` when the playlist is not imported at all.
     */
    @Test
    @SpecRequirement("OS-PLAYLIST-001")
    fun theFileSyncedPlaylistIsReadOnlyToo() {
        val found = findPlaylist(fileSyncedPlaylist)
            ?: skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset's m3u8 playlist '$fileSyncedPlaylist' was not imported by ${expectations.displayName}")
        val (account, synced) = found
        measure("file-synced playlist: readonly=${synced.readonly} songCount=${synced.songCount} owner=${synced.owner != null} public=${synced.isUniversal}")

        scenario("getPlaylist", "file-synced-playlist", "the imported playlist: read-only, with the entries the import resolved")
        val playlist = ok(live.client(account).playlistClient.getPlaylist(synced.id)).playlist!!
        measure("file-synced playlist: ${playlist.entries.orEmpty().size} entries (the file has $fileSyncedPlaylistEntries lines), readonly in getPlaylist=${playlist.readonly}")
        assertEquals("readonly of the file-synced playlist", true, synced.readonly)
        assertEquals("readonly in getPlaylist", true, playlist.readonly)
        assertEquals("songCount and entries of the imported playlist", synced.songCount, playlist.entries.orEmpty().size)
    }

    // ==== Transcoded stream (OS-MEDIA-001, F-13, NV-04) =======================================================

    /** What a direct request to the server got: the framing the route cannot show (it re-serves each answer with a length). */
    private class Framing(val status: Int, val headers: Headers, val bytes: ByteArray, val contentLength: Long) {
        val chunked: Boolean get() = headers["Transfer-Encoding"].orEmpty().contains("chunked", ignoreCase = true)
        override fun toString(): String = "Framing($status, ${bytes.size} bytes)"
    }

    private fun fetchDirect(url: String, range: String? = null): Framing {
        val request = Request.Builder().url(url).apply { range?.let { header("Range", it) } }.build()
        http.newCall(request).execute().use { response ->
            val out = ByteArrayOutputStream()
            val source = response.body.source()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = source.read(buffer, 0, buffer.size)
                if (read < 0) break
                out.write(buffer, 0, read)
            }
            return Framing(response.code, response.headers, out.toByteArray(), response.body.contentLength())
        }
    }

    /** [url] (an address of the route) pointed at the live server itself; credentials and query are kept. */
    private fun direct(url: String): String {
        val live = sut.baseUrl.toHttpUrl()
        return url.toHttpUrl().newBuilder().scheme(live.scheme).host(live.host).port(live.port).build().toString()
    }

    /**
     * OS-MEDIA-001, F-13, NV-04, evidence section 6 "Response headers": a transcode (here the FLAC of the dataset as MP3
     * at a bitrate no other run asks for, so the transcoding cache has no entry for it) is sent while ffmpeg produces it: no
     * `Content-Length` (`Transfer-Encoding: chunked`) and `Accept-Ranges: none`. Once the whole answer was read and cached,
     * the same URL is a file: a `Content-Length`, `Accept-Ranges: bytes`, and a range is answered 206.
     *
     * The framing is read with a plain OkHttp client straight to the live server (`sut.baseUrl`, nothing recorded), because
     * the route re-serves every answer with the mock server's own framing and a length, and so cannot show a chunked answer.
     * The same two answers are also fetched through the route, for the recordings.
     */
    @Test
    @SpecRequirement("OS-MEDIA-001", "SUB-MEDIA-004")
    fun aTranscodedStreamHasNoLengthUntilItIsCached() {
        val client = live.client(account())
        val song = findSong(client, flacTitle)
            ?: skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset song '$flacTitle' is not on ${expectations.displayName}: load the dataset")
        val factory = MediaUrlFactory(client.url, client.params)
        // A bitrate that no other suite asks for (the offered ones are 32 to 320): its own entry in the transcoding cache.
        val bitrate = (100 + (UUID.randomUUID().leastSignificantBits.toInt() and 0x3f)).toString()
        val url = factory.stream(song.id, 0, MediaUrlFactory.Transcoding(bitrate, "mp3"))

        val first = fetchDirect(direct(url))
        measure("transcode, first answer: HTTP ${first.status}, ${first.bytes.size} bytes, chunked=${first.chunked}, content-length=${first.contentLength}, accept-ranges=${first.headers["Accept-Ranges"]}, type=${first.headers["Content-Type"]}")
        assertEquals("first answer: HTTP status", 200, first.status)
        assertTrue("first answer: not an MP3 (${first.headers["Content-Type"]})", first.headers["Content-Type"].orEmpty().startsWith("audio/mpeg"))
        assertTrue("first answer: no bytes", first.bytes.isNotEmpty())
        assertEquals("first answer: it has a length", -1L, first.contentLength)
        assertTrue("first answer: not chunked", first.chunked)
        assertEquals("first answer: Accept-Ranges", "none", first.headers["Accept-Ranges"])

        // The cache entry is finished a moment after the last byte: ask again until the answer is a file.
        var cached = fetchDirect(direct(url))
        var tries = 0
        while (cached.contentLength < 0 && tries++ < 20) {
            Thread.sleep(500)
            cached = fetchDirect(direct(url))
        }
        measure("transcode, cached answer after $tries more tries: HTTP ${cached.status}, ${cached.bytes.size} bytes, content-length=${cached.contentLength}, accept-ranges=${cached.headers["Accept-Ranges"]}")
        assertEquals("cached answer: HTTP status", 200, cached.status)
        assertEquals("cached answer: Content-Length is the size of the body", cached.bytes.size.toLong(), cached.contentLength)
        assertEquals("cached answer: Accept-Ranges", "bytes", cached.headers["Accept-Ranges"])
        assertEquals("the cached copy is the stream that was sent", first.bytes.size, cached.bytes.size)

        val range = fetchDirect(direct(url), range = "bytes=0-99")
        measure("transcode, cached range: HTTP ${range.status}, ${range.bytes.size} bytes, content-range=${range.headers["Content-Range"] != null}")
        assertEquals("range on the cached copy: HTTP status", 206, range.status)
        assertEquals("range on the cached copy: bytes", 100, range.bytes.size)
        assertNotNull("range on the cached copy: no Content-Range", range.headers["Content-Range"])

        // The recordings: a fresh transcode (its own bitrate), then the cached one, through the route.
        val freshBitrate = (170 + (UUID.randomUUID().leastSignificantBits.toInt() and 0x3f)).toString()
        val freshUrl = factory.stream(song.id, 0, MediaUrlFactory.Transcoding(freshBitrate, "mp3"))
        scenario("stream", "transcode-no-length", "the first answer to a transcode: audio/mpeg, no length when read from the server directly")
        val viaRoute = fetchDirect(freshUrl)
        assertEquals("through the route: HTTP status", 200, viaRoute.status)
        assertTrue("through the route: no bytes", viaRoute.bytes.isNotEmpty())
        scenario("stream", "transcode-cached", "the same URL once the transcode is cached: served as a file")
        val viaRouteAgain = fetchDirect(url)
        assertEquals("through the route, cached: HTTP status", 200, viaRouteAgain.status)
        assertEquals("through the route, cached: bytes", cached.bytes.size, viaRouteAgain.bytes.size)
        live.takeRequests()
    }

    // ==== Empty library (F-21, SUB-RESP-003) ==================================================================

    private val missingLibrary = "9999" // a library id the server does not have: the view has no artists

    /**
     * F-21, SUB-RESP-003, evidence section 7 "getArtists / getIndexes": a library with no artists is not an empty list
     * but error 70 (HTTP 200), for `getArtists` and for `getIndexes`. Here the view is empty because `musicFolderId` names a
     * library that does not exist (see the class comment). Read as raw answers, as the server sends them.
     */
    @Test
    @SpecRequirement("SUB-RESP-003", "SUB-ERR-001")
    fun aViewWithNoArtistsAnswersError70OnGetArtistsAndGetIndexes() {
        val account = account()
        for (operation in listOf("getArtists", "getIndexes")) {
            scenario(operation, "empty-library", "$operation answers error 70 when the library has no artists, HTTP 200")
            val envelope = envelopeJson(live.get(operation, rawParams(account, "musicFolderId" to missingLibrary)))
            measure("$operation of a view with no artists: status ${envelope.get("status")?.asString}, error ${errorCode(envelope)}")
            assertEquals("$operation: status", "failed", envelope.get("status").asString)
            assertEquals("$operation: error code", 70, errorCode(envelope))
        }
        // For contrast, the same request without the filter is a full list: the error is the empty view's, not the operation's.
        scenario("getArtists", "empty-library-control", "getArtists without a filter answers ok with the artists")
        val control = envelopeJson(live.get("getArtists", rawParams(account)))
        assertEquals("getArtists without a filter", "ok", control.get("status").asString)
        live.takeRequests()
    }

    /**
     * F-21, SUB-RESP-003, LIB-007: error 70 on `getArtists` alone does not empty the saved index, because Navidrome
     * answers it for a library that does not exist as well as for one with no artists. `LibraryRemoteDataSource.getArtistIndex`
     * asks the scan status and then the album list of the same library, and only an explicitly empty list makes it an
     * empty index; for a library the server does not have, the answer stays error 70. Error 70 also stays an error on
     * every other request (`getArtist` of an unknown id).
     */
    @Test
    @SpecRequirement("SUB-RESP-003")
    fun theLibrarySyncKeepsItsArtistsForAnUnknownLibrary() {
        val client = live.client(account())
        val source = LibraryRemoteDataSource(SubsonicLibraryApi(client))

        scenario("getArtists", "unknown-library-sync", "getArtists of a library the server does not have: error 70, not read as an empty index")
        val index = runBlocking { source.getArtistIndex(missingLibrary) }
        measure("library sync of a library the server does not have: $index")
        assertEquals("the index of an unknown library", RemoteResult.Failure(RemoteError.Subsonic(70)), index)
        val requests = live.takeRequests()
        assertEquals("the requests of the sync: ${requests.size}", 3, requests.size)
        val (artists, status, albums) = requests
        RequestAssertions.of(artists).operation("getArtists").parameter("musicFolderId", missingLibrary)
        RequestAssertions.of(status).operation("getScanStatus")
        RequestAssertions.of(albums).operation("getAlbumList2")
            .parameter("type", "alphabeticalByName")
            .parameter("size", "1")
            .parameter("offset", "0")
            .parameter("musicFolderId", missingLibrary)
            .lacksParameters("fromYear", "toYear", "genre")

        scenario("getArtist", "unknown-artist", "error 70 for an artist that does not exist stays an error")
        val unknown = runBlocking { source.getArtist("it-i031-no-artist") }
        assertTrue("getArtist of an unknown id is not a failure: $unknown", unknown is RemoteResult.Failure)
        live.takeRequests()
    }

    // ==== Change token (F-21, SUB-BROWSE-003) =================================================================

    /**
     * F-21, SUB-BROWSE-003, evidence sections 7 and 9: Navidrome sends `lastScan` in `getScanStatus` and `lastModified` in
     * `getArtists` and `getIndexes`, the change tokens the sync reads. While nothing scans they do not move between reads;
     * `lastScan` is a date the client reads. `getIndexes` with `ifModifiedSince` equal to the token is answered without
     * the list (nothing changed) and with the token, and with an older `ifModifiedSince` it carries the list.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-003", "SUB-RESP-003")
    fun theChangeTokensAreSentAndStayPutWhileNothingScans() {
        val client = live.client(account())
        val source = LibraryRemoteDataSource(SubsonicLibraryApi(client))

        scenario("getScanStatus", "change-token", "getScanStatus with scanning, count and lastScan")
        val status = remote(source) { it.getScanStatus() }
        val statusAgain = remote(source) { it.getScanStatus() }
        val index = remote(source) { it.getArtistIndex(null) }
        val indexAgain = remote(source) { it.getArtistIndex(null) }
        measure("change token: lastScan ${if (status.lastScan != null) "sent" else "not sent"}, count ${status.count}, folderCount ${status.folderCount}, scanning ${status.isScanning}; artists lastModified ${index.lastModified}")

        assertNotNull("getScanStatus sends no lastScan", status.lastScan)
        assertNotNull("lastScan '${status.lastScan}' is not a date the client can read", EmptyDateTypeAdapter.parse(status.lastScan!!))
        assertNotNull("getArtists sends no lastModified", index.lastModified)
        assertTrue("lastModified is not a time in milliseconds", index.lastModified!! > 1_000_000_000_000L)
        if (!status.isScanning && !statusAgain.isScanning) {
            assertEquals("lastScan between two reads", status.lastScan, statusAgain.lastScan)
            assertEquals("getArtists lastModified between two reads", index.lastModified, indexAgain.lastModified)
        }
        val lastScanMillis = EmptyDateTypeAdapter.parse(status.lastScan!!)!!.time
        measure("change token: lastScan - lastModified = ${lastScanMillis - index.lastModified} ms")

        val token: Long = index.lastModified
        val account = account()
        scenario("getIndexes", "change-token-unchanged", "getIndexes with ifModifiedSince equal to the token: no list")
        val unchanged = envelopeJson(live.get("getIndexes", rawParams(account, "ifModifiedSince" to token.toString()))).getAsJsonObject("indexes")
        scenario("getIndexes", "change-token-older", "getIndexes with an older ifModifiedSince: the list and the token")
        val older = envelopeJson(live.get("getIndexes", rawParams(account, "ifModifiedSince" to (token - 1).toString()))).getAsJsonObject("indexes")
        measure("getIndexes: lastModified ${unchanged?.get("lastModified")?.asLong}, index groups unchanged=${unchanged?.getAsJsonArray("index")?.size() ?: 0} older=${older?.getAsJsonArray("index")?.size() ?: 0}")
        assertEquals("getIndexes lastModified is the token of getArtists", token, older!!.get("lastModified").asLong)
        assertTrue("getIndexes with an older ifModifiedSince has no list", (older.getAsJsonArray("index")?.size() ?: 0) > 0)
        assertEquals("getIndexes with the token itself has a list", 0, unchanged?.getAsJsonArray("index")?.size() ?: 0)
        live.takeRequests()
    }

    /**
     * F-21, SUB-BROWSE-003: a scan moves the change token. Exclusive: a scan started on the shared server would move the
     * token under the cases of the other suites, and an unchanged library is rescanned in a few seconds. The admin
     * starts the scan (`startScan` is admin only), the case waits for `scanning` to end and compares `lastScan` and the
     * artist index `lastModified` with what they were. A server whose scan found nothing may keep them; that is printed.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-003")
    fun aScanMovesTheChangeToken() {
        exclusiveOnly()
        val admin = account(AccountRole.ADMIN)
        val client = live.client(admin)
        val source = LibraryRemoteDataSource(SubsonicLibraryApi(client))

        scenario("getScanStatus", "scan-before", "the change token before a scan")
        val before = remote(source) { it.getScanStatus() }
        val indexBefore = remote(source) { it.getArtistIndex(null) }
        scenario("startScan", "scan-start", "startScan by the admin answers the scan status, scanning")
        val started = ok(client.mediaLibraryScanningClient.startScan())
        measure("startScan: scanning=${started.scanStatus?.isScanning}")

        scenario("getScanStatus", "scan-after", "the change token after the scan")
        var after = remote(source) { it.getScanStatus() }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120)
        while (after.isScanning && System.nanoTime() < deadline) {
            Thread.sleep(1_000)
            after = remote(source) { it.getScanStatus() }
        }
        assertFalse("the scan did not end in 120 s", after.isScanning)
        val indexAfter = remote(source) { it.getArtistIndex(null) }
        val moved = after.lastScan != before.lastScan
        measure("a scan ${if (moved) "moved" else "did not move"} lastScan; artists lastModified ${if (indexAfter.lastModified != indexBefore.lastModified) "moved" else "did not move"}")
        val beforeTime = EmptyDateTypeAdapter.parse(before.lastScan!!)!!.time
        val afterTime = EmptyDateTypeAdapter.parse(after.lastScan!!)!!.time
        assertTrue("lastScan went back in time", afterTime >= beforeTime)
        assertTrue("lastModified went back in time", indexAfter.lastModified!! >= indexBefore.lastModified!!)
        live.takeRequests()
    }
}
