@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 (RecordedRequest) is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.lms

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.interfaces.SystemCallback
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.repository.SystemRepository
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.servertest.support.SkipCategory
import com.gesaracino.cithara.servertest.support.SkipLedger
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.SubsonicApiException
import com.gesaracino.cithara.subsonic.auth.SignInMethod
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumID3
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.ui.server.ServerStatus
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * INTEG-030: what the assessment attributes to LMS (epoupon/lms, 3.82.0; `docs/api/evidence/server-lms.md` sections 2
 * to 10), confirmed or refuted against the live server and pinned as regression tests. Every request goes through
 * [LiveRoute], so a `-PserverRecord=true` run records it; without the switch it only forwards. The scenarios are named
 * `quirk-<short-name>`: the recording run of the orchestrator writes them under
 * `app/src/test/resources/subsonic/lms-<version>/quirks/`, this class never records on its own.
 *
 * The class runs on every server, but its cases are about LMS: on another server each case is skipped through the
 * ledger as `not applicable` (one row per case).
 *
 * What is run, by group (the group titles are the comments in the body). Each case ends with a line
 * `INTEG-030 verdict <id>: confirmed|refuted - <what>` in its output (the JUnit XML), which is the record of the
 * behaviour; the assertions pin what the live server does today, so a case fails the day LMS changes:
 * - **The API key is the password** (evidence section 2, F-06): `ping` with the key in token mode (`t` and `s`), in
 *   Legacy mode (`p=enc:<hex>`) and with a plain `p`; the production sign-in (`SystemRepository.checkUserCredential`) in
 *   both modes; the key as `apiKey` alone, and the answers to `u` with `apiKey` (error 10), `apiKey` with `p` and no
 *   `u` (error 10) and `u`, `apiKey` and `p` (error 43); the account password refused with error 40 in both modes; a key with another user's login name (40).
 * - **Lists** (section 7, F-15, F-05): `getRandomSongs` ignores `genre`, `fromYear` and `toYear` while `getSongsByGenre`
 *   honours the genre (and answers error 70 for an unknown one); `getScanStatus` of an idle server has no `count` and
 *   Cithara's model reads it (F-05), and `startScan` of a non-admin account answers error 50 without scanning.
 * - **Browsing** (section 7): albums by several album artists, and compilations with no album artist, carry no
 *   `artistId` (the artist is a display string or the literal "Various Artists"); so does a song of several artists.
 * - **Media** (section 6, F-12): `aac` and `ogg` are not format names of LMS (ignored, as if `format` were absent) and
 *   `vorbis`, `opus`, `mp3` and `flac` are; `flac` with a bitrate limit answers a bare HTTP 400.
 * - **Errors** (section 2, 5, 6): media operations answer a bare HTTP 404 (an id that does not exist) or 400 (a
 *   malformed id, an id of another type, a missing id, wrong credentials), empty body; the JSON operations answer HTTP
 *   200 with error 70 (does not exist) or 10 (malformed, or of another type).
 * - **Throttling** (section 2, C-08): five failed sign-ins block the address for three seconds, during which a valid
 *   request fails with error 0. Exclusive: it blocks every other suite on the server, so it runs only when the
 *   environment variable `CITHARA_IT_EXCLUSIVE` is `true`.
 *
 * What a server is expected to do comes from `ServerExpectations` where it says (the extensions, the account roles);
 * the rest is the evidence of LMS 3.82.0, pinned here. The dataset (`tools/api-compat/dataset/spec.yaml`) is the source
 * of the names the cases look for (Sine in MP3 and FLAC, Two Windows, Midnight Mixtape, Rainy Day Sampler, Summer Tape).
 *
 * Failed sign-ins: five per run outside the exclusive case (the account password in token mode and in Legacy mode, a
 * key with another login name, a stream with the account password; each is followed by a valid request, which resets
 * LMS's counter of consecutive failures). The throttle needs five in a row from one address; the shared server also
 * gets valid requests from the other suites in between. No case writes to the server: the only operation that
 * changes state, `startScan`, is sent by an account that is not an administrator and is refused.
 *
 * Nothing prints a credential, a request line or an address; messages name statuses and parameters only.
 */
@RunWith(AndroidJUnit4::class)
class LMSSpecificSuite {

    private val sut = ServerUnderTest.current()

    @get:Rule
    val live = LiveRoute(sut)

    private val expectations get() = sut.expectations

    // ---- helpers -------------------------------------------------------------------------------------------------

    /** Every case starts here: the cases are about LMS only. */
    private fun lmsOnly() {
        if (sut.name != "lms") {
            SkipLedger.skip(SkipCategory.NOT_APPLICABLE, "${sut.name} is not LMS: this suite pins behaviour of LMS 3.82.0 only")
        }
    }

    /** The USER account of LMS, whose secret is its Subsonic API key. */
    private fun user(): ServerUnderTest.Account {
        lmsOnly()
        return sut.assumeAccount(AccountRole.USER)
    }

    private fun verdict(id: String, confirmed: Boolean, what: String) =
        println("INTEG-030 verdict $id: ${if (confirmed) "confirmed" else "refuted"} - $what")

    private fun measure(text: String) = println("INTEG-030 measure: $text")

    private fun md5Hex(text: String): String =
        MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun encoded(secret: String): String = "enc:" + secret.toByteArray().joinToString("") { "%02x".format(it) }

    private fun unique(): String = "it-i030-" + UUID.randomUUID().toString().take(8)

    /** The answer of a call that must reach the server: HTTP 200 and an envelope. */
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

    /** What a raw answer says, read from JSON. */
    private class Reading(val status: String?, val code: Int?, val message: String?, val body: String) {
        override fun toString(): String = "Reading($status, $code)"
    }

    private fun read(answer: LiveRoute.RawAnswer): Reading {
        assertEquals("HTTP status of the answer", 200, answer.status)
        val body = answer.body
        val status = Regex("\"status\"\\s*:\\s*\"(\\w+)\"").find(body)?.groupValues?.get(1)
            ?: Regex("status=\"(\\w+)\"").find(body)?.groupValues?.get(1)
        val code = Regex("\"error\"\\s*:\\s*\\{[^}]*?\"code\"\\s*:\\s*(\\d+)").find(body)?.groupValues?.get(1)?.toInt()
            ?: Regex("<error\\s[^>]*?code=\"(\\d+)\"").find(body)?.groupValues?.get(1)?.toInt()
        val message = Regex("\"message\"\\s*:\\s*\"([^\"]*)\"").find(body)?.groupValues?.get(1)
        return Reading(status, code, message, body)
    }

    /** `u`, the credentials of [account] in its own sign-in method, `v`, `c` and `f=json`, as the client sends them. */
    private fun jsonQuery(client: Subsonic, vararg extra: Pair<String, String>): List<Pair<String, String>> =
        client.params.map { it.key to it.value } + extra

    /** The same without `f`, as the media URLs of the app carry them. */
    private fun mediaQuery(client: Subsonic, vararg extra: Pair<String, String>): List<Pair<String, String>> =
        client.params.filterKeys { it != "f" }.map { it.key to it.value } + extra

    private fun commonQuery(user: String): List<Pair<String, String>> =
        listOf("u" to user, "v" to "1.16.1", "c" to "Cithara", "f" to "json")

    /** A request the server accepts, to end a run of failed sign-ins (LMS counts consecutive failures). */
    private fun validRequestAfterFailure(account: ServerUnderTest.Account) {
        live.scenario("ping", "quirk-valid-after-failure", expected = "ping ok: a success resets the counter of failed sign-ins")
        assertEquals("ping status", ResponseStatus.OK, ok(live.client(account).systemClient.ping()).status)
    }

    /** The container of the first bytes of a media answer. */
    private fun kindOf(b: ByteArray): String {
        fun at(i: Int) = if (i < b.size) b[i].toInt() and 0xff else -1
        fun text(from: Int, s: String) = s.indices.all { at(from + it) == s[it].code }
        return when {
            b.isEmpty() -> "empty"
            text(0, "fLaC") -> "flac"
            text(0, "OggS") -> if (String(b, 0, minOf(b.size, 200), Charsets.ISO_8859_1).contains("OpusHead")) "ogg-opus" else "ogg-vorbis"
            text(0, "ID3") -> "mp3"
            at(0) == 0xff && (at(1) and 0xf0) == 0xf0 -> if ((at(1) and 0x06) == 0) "aac-adts" else "mp3"
            text(0, "RIFF") && text(8, "WAVE") -> "wav"
            text(4, "ftyp") -> "mp4"
            at(0) == 0xff && at(1) == 0xd8 -> "jpeg"
            at(0) == 0x89 && text(1, "PNG") -> "png"
            at(0) == '<'.code -> "xml"
            at(0) == '{'.code -> "json"
            else -> "unknown"
        }
    }

    private fun describe(answer: LiveRoute.RawAnswer): String = "HTTP ${answer.status}, ${kindOf(answer.bytes)}, ${answer.bytes.size} bytes"

    /** The songs of the dataset by exact title (an exact match of `search3`, which matches songs on the title only). */
    private val songs = HashMap<String, Child>()

    private fun songTitled(client: Subsonic, title: String): Child {
        songs[title]?.let { return it }
        live.scenario("search3", "quirk-song-lookup", expected = "the dataset song by title")
        val found = ok(client.searchingClient.search3(title, 20, 0, 0, 0, 0, 0)).searchResult3?.songs.orEmpty().firstOrNull { it.title == title }
            ?: SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset song '$title' is not on LMS: load the dataset (tools/api-compat)")
        songs[title] = found
        return found
    }

    private fun albumsNamed(client: Subsonic, name: String): List<AlbumID3> {
        live.scenario("getAlbumList2", "quirk-album-lookup", expected = "the albums by name")
        val albums = ok(client.albumSongListClient.getAlbumList2("alphabeticalByName", 500, 0, null, null)).albumList2?.albums.orEmpty()
        return albums.filter { it.name == name }
    }

    private fun albumNamed(client: Subsonic, name: String): AlbumID3 =
        albumsNamed(client, name).firstOrNull()
            ?: SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset album '$name' is not on LMS: load the dataset (tools/api-compat)")

    /** A track id of the right shape that no track has: the digits of a real id replaced. */
    private fun unknownLike(real: String): String = real.substringBeforeLast('-') + "-987654"

    // ---- production sign-in (nothing saved) -----------------------------------------------------------------------

    private open class Recorder : SystemCallback {
        val events = CopyOnWriteArrayList<String>()
        var password: String? = null
        var token: String? = null
        var type: String? = null
        var version: String? = null
        var failure: Exception? = null
        private val done = CountDownLatch(1)

        override fun onSuccess(password: String?, token: String?, salt: String?, serverType: String?, serverVersion: String?) {
            this.password = password
            this.token = token
            type = serverType
            version = serverVersion
            events += "success"
            done.countDown()
        }

        override fun onNetworkFailure(exception: Exception) {
            failure = exception
            events += "network"
            done.countDown()
        }

        override fun onError(exception: Exception) {
            failure = exception
            events += "error"
            done.countDown()
        }

        fun await(): List<String> {
            assertTrue("no answer reached the callback", done.await(30, TimeUnit.SECONDS))
            return events.toList()
        }
    }

    /** The production sign-in with the clients of the route, over "HTTPS" (the mock server has no TLS). */
    private fun signIn(server: Server, saved: SignInMethod, callback: SystemCallback) {
        SystemRepository({ true }, { }).checkUserCredential(
            { method -> live.client(server.copy(isLowSecurity = method == SignInMethod.PASSWORD)) },
            server.address,
            saved,
            callback,
        )
    }

    // ==== The API key is the password (section 2; F-06) ==========================================================

    /** The API key as the password in token mode: `t` = md5(key + `s`), the way Cithara's default sign-in sends it. */
    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-AUTH-002", "APP-CAP-002")
    fun theApiKeyAsThePasswordIsAcceptedInTokenMode() {
        val account = user()
        live.scenario("ping", "quirk-api-key-token", expected = "ping ok to t and s computed from the API key")

        val answer = ok(live.client(account, legacy = false).systemClient.ping())

        assertEquals("type", "lms", answer.type)
        RequestAssertions.of(live.takeRequests().single()).method("GET").operation("ping").tokenCredentials(account.user, account.secret)
        verdict("api-key-token", true, "the API key is accepted as the password in token mode")
    }

    /** The API key as the password in Legacy mode (`p=enc:<hex>`) and as a plain `p`. */
    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-AUTH-004", "APP-CAP-002")
    fun theApiKeyAsThePasswordIsAcceptedInLegacyMode() {
        val account = user()
        live.scenario("ping", "quirk-api-key-legacy", expected = "ping ok to p=enc:<hex of the API key>")

        val answer = ok(live.client(account, legacy = true).systemClient.ping())

        assertEquals("type", "lms", answer.type)
        val request = live.takeRequests().single()
        RequestAssertions.of(request).method("GET").operation("ping").passwordCredentials(account.user)
        assertEquals("p is not enc: and the hex of the key", encoded(account.secret), request.requestUrl!!.queryParameter("p"))

        live.scenario("ping", "quirk-api-key-plain", expected = "ping ok to a plain p that is the API key")
        val plain = read(live.get("ping", commonQuery(account.user) + ("p" to account.secret)))
        assertEquals("a plain p", ResponseStatus.OK, plain.status)
        verdict("api-key-legacy", true, "the API key is accepted as the password in Legacy mode (enc: and plain)")
    }

    /** Cithara's production sign-in with the API key: one token request, or one request with the encoded password. */
    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-AUTH-004", "OS-AUTH-001", "APP-CAP-002")
    fun theProductionSignInWithTheApiKeyEndsSignedInInBothModes() {
        val account = user()

        live.scenario("ping", "quirk-signin-token", expected = "one token ping; the key is accepted, type lms")
        val byToken = Recorder()
        signIn(live.server(account, legacy = false), SignInMethod.TOKEN, byToken)
        assertEquals(listOf("success"), byToken.await())
        RequestAssertions.of(live.takeRequests().single()).operation("ping").tokenCredentials(account.user, account.secret)
        assertNotNull("the token method is what was accepted", byToken.token)
        assertNull(byToken.password)
        assertEquals("lms", byToken.type?.lowercase())
        assertTrue("version '${byToken.version}'", byToken.version.orEmpty().contains(expectations.version))

        live.scenario("ping", "quirk-signin-legacy", expected = "one ping with p=enc:<hex of the key>")
        val byPassword = Recorder()
        signIn(live.server(account, legacy = true), SignInMethod.PASSWORD, byPassword)
        assertEquals(listOf("success"), byPassword.await())
        RequestAssertions.of(live.takeRequests().single()).operation("ping").passwordCredentials(account.user)
        assertNotNull("the password method is what was accepted", byPassword.password)
        assertNull(byPassword.token)
        verdict("api-key-signin", true, "Cithara signs in with the API key in token mode and in Legacy mode, one request each")
    }

    /**
     * `apiKey` alone, without `u`, is accepted (measured by INTEG-020 too); `u` with `apiKey` and no `p` is error 10
     * ("Required parameter 'p' is missing", not 43); `apiKey` with `p` and no `u` is error 10 ("Required parameter 'u'
     * is missing": the evidence says 43, which LMS answers only for `u`, `apiKey` and `p` together). None is a failed
     * sign-in (the answers are produced before the key is looked up).
     */
    @Test
    @SpecRequirement("OS-AUTH-002", "OS-AUTH-003", "APP-CAP-002")
    fun theApiKeyAloneIsAcceptedAndTheOtherCombinationsAreRefused() {
        val account = user()
        val base = listOf("v" to "1.16.1", "c" to "Cithara", "f" to "json")

        live.scenario("ping", "quirk-apikey-alone", expected = "ping ok to apiKey alone")
        val alone = read(live.get("ping", listOf("apiKey" to account.secret) + base))
        assertEquals("apiKey alone", ResponseStatus.OK, alone.status)

        live.scenario("ping", "quirk-apikey-with-user", expected = "error 10: u with apiKey and no p")
        val withUser = read(live.get("ping", listOf("u" to account.user, "apiKey" to account.secret) + base))
        assertEquals("u with apiKey", ResponseStatus.FAILED, withUser.status)
        assertEquals("error code of u with apiKey", 10, withUser.code)

        live.scenario("ping", "quirk-apikey-with-password", expected = "error 10: apiKey with p and no u")
        val withPassword = read(live.get("ping", listOf("apiKey" to account.secret, "p" to encoded(account.secret)) + base))
        measure("apiKey with p and no u: ${withPassword.status}, code ${withPassword.code}, message '${withPassword.message}'")
        assertEquals("apiKey with p and no u", ResponseStatus.FAILED, withPassword.status)
        assertEquals("error code of apiKey with p and no u", 10, withPassword.code)
        live.scenario("ping", "quirk-apikey-user-and-password", expected = "error 43: u, apiKey and p together")
        val withBoth = read(live.get("ping", listOf("u" to account.user, "apiKey" to account.secret, "p" to encoded(account.secret)) + base))
        measure("u, apiKey and p: ${withBoth.status}, code ${withBoth.code}, message '${withBoth.message}'")
        assertEquals("u, apiKey and p", ResponseStatus.FAILED, withBoth.status)
        assertEquals("error code of u, apiKey and p", SubsonicApiException.MULTIPLE_METHODS, withBoth.code)
        assertTrue("43 must read as an authentication conflict", SubsonicApiException(withBoth.code, withBoth.message).isAuthConflict)

        verdict("api-key-alone", true, "apiKey alone is accepted; u with apiKey and no p answers 10; u, apiKey and p answers 43")
        // The evidence says "apiKey together with p gives error 43": it does only when u is sent too; with no u it is error 10.
        verdict("api-key-with-p-without-u", false, "apiKey with p and no u answers error 10 ('u' is missing), not 43")
    }

    /**
     * The account password is never accepted (error 40): a value that is not the key gives 40 in token mode and in
     * Legacy mode. The test accounts of LMS have no web password at all (the server uses the http-headers backend), so a
     * fixed text stands for what a user who types the web password sends. Two failed sign-ins, each followed by a valid
     * request. A refused sign-in is [ServerStatus.WrongCredentials], which is what a user with the wrong secret sees.
     */
    @Test
    @SpecRequirement("OS-AUTH-002", "SUB-ERR-001", "APP-CAP-002")
    fun theAccountPasswordIsRefusedWithError40InBothModes() {
        val account = user()
        val webPassword = "it-i030-web-password"
        for (legacy in listOf(false, true)) {
            val mode = if (legacy) "legacy" else "token"
            val wrong = live.server(account, legacy).copy(password = webPassword)
            live.scenario("ping", "quirk-account-password-$mode", expected = "error 40: a password that is not the API key, $mode mode")

            val answer = envelopeOf(live.client(wrong).systemClient.ping())

            assertEquals("ping status in $mode mode", ResponseStatus.FAILED, answer.status)
            assertEquals("error code in $mode mode", SubsonicApiException.WRONG_CREDENTIALS, answer.error?.code)
            val exception = SubsonicApiException(answer.error!!.code, answer.error!!.message)
            assertTrue(exception.isWrongCredentials)
            assertEquals(ServerStatus.WrongCredentials(), ServerStatus.fromError(exception))
            validRequestAfterFailure(account)
        }
        verdict("account-password-40", true, "a password that is not the API key is refused with error 40, in both modes")
    }

    /** The key of an account with the login name of another user: `p` matches a key, then the name must match too (error 40). */
    @Test
    @SpecRequirement("OS-AUTH-002", "APP-CAP-002")
    fun theKeyWithAnotherUsersLoginNameIsRefused() {
        val account = user()
        live.scenario("ping", "quirk-key-other-login", expected = "error 40: the key of one user with the login name of another")

        val reading = read(live.get("ping", commonQuery("it-i030-not-the-owner") + ("p" to encoded(account.secret))))

        assertEquals("status", ResponseStatus.FAILED, reading.status)
        assertEquals("error code", SubsonicApiException.WRONG_CREDENTIALS, reading.code)
        validRequestAfterFailure(account)
        verdict("key-other-login", true, "a key sent with a login name that is not its owner's is refused with error 40")
    }

    // ==== Lists (section 7; F-15, F-05) ===========================================================================

    /**
     * F-15: `getRandomSongs` reads neither `genre` nor `fromYear` and `toYear`. A genre that does not exist and a range
     * of years in which no song was recorded still give a full answer of random songs. A server that filtered would
     * answer an empty list (or fewer songs than the genre has). `getSongsByGenre` is the working alternative: it honours
     * the genre and answers error 70 for one that does not exist.
     */
    @Test
    @SpecRequirement("SUB-LIST-002", "APP-CAP-002")
    fun getRandomSongsIgnoresGenreAndYearsWhileGetSongsByGenreHonoursTheGenre() {
        val account = user()
        val client = live.client(account)

        live.scenario("getGenres", "quirk-genres", expected = "the genres with their song counts")
        val genres = ok(client.browsingClient.getGenres()).genres?.genres.orEmpty().filter { (it.genre != null) && it.songCount > 0 }
        val small = genres.filter { it.songCount in 1..40 }.minByOrNull { it.songCount }
            ?: SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "LMS has no genre of 1 to 40 songs: load the dataset (tools/api-compat)")

        live.scenario("getRandomSongs", "quirk-random-genre", expected = "100 random songs although the genre has fewer: genre is ignored")
        val byGenre = ok(client.albumSongListClient.getRandomSongs(100, null, null, small.genre)).randomSongs?.songs.orEmpty()
        measure("getRandomSongs genre of ${small.songCount} songs, size 100: ${byGenre.size} songs")
        assertTrue("a filter on a genre of ${small.songCount} songs gave ${byGenre.size} songs", byGenre.size > small.songCount)

        live.scenario("getRandomSongs", "quirk-random-unknown-genre", expected = "random songs for a genre that does not exist: genre is ignored")
        val byUnknownGenre = ok(client.albumSongListClient.getRandomSongs(20, null, null, unique())).randomSongs?.songs.orEmpty()
        assertTrue("a genre that does not exist gave no song: the genre is read", byUnknownGenre.isNotEmpty())

        live.scenario("getRandomSongs", "quirk-random-years", expected = "random songs for the years 1900 to 1900: the years are ignored")
        val byYears = ok(client.albumSongListClient.getRandomSongs(20, 1900, 1900)).randomSongs?.songs.orEmpty()
        assertTrue("the years 1900 to 1900 gave no song: the years are read", byYears.isNotEmpty())
        assertTrue("a song of 1900 in a library that has none", byYears.none { it.year == 1900 })
        val requests = live.takeRequests().filter { it.requestUrl!!.pathSegments.last() == "getRandomSongs" }
        assertEquals(3, requests.size)
        RequestAssertions.of(requests[0]).parameter("genre", small.genre!!).parameter("size", "100")
        RequestAssertions.of(requests[2]).parameter("fromYear", "1900").parameter("toYear", "1900")

        live.scenario("getSongsByGenre", "quirk-songs-by-genre", expected = "exactly the songs of the genre")
        val inGenre = ok(client.albumSongListClient.getSongsByGenre(small.genre, 500, 0)).songsByGenre?.songs.orEmpty()
        assertEquals("getSongsByGenre of '${small.genre}' against the count of getGenres", small.songCount, inGenre.size)

        live.scenario("getSongsByGenre", "quirk-songs-by-unknown-genre", expected = "error 70 for a genre that does not exist")
        val unknown = envelopeOf(client.albumSongListClient.getSongsByGenre(unique(), 10, 0))
        assertEquals("getSongsByGenre of a genre that does not exist", ResponseStatus.FAILED, unknown.status)
        assertEquals("error code", 70, unknown.error?.code)

        verdict("random-songs-filters", true, "getRandomSongs ignores genre, fromYear and toYear (F-15); getSongsByGenre honours the genre and answers 70 for an unknown one")
    }

    /**
     * F-05: `getScanStatus` of a server that is not scanning has `scanning: false` and no `count`; Cithara's model
     * reads it (`count` is nullable, no exception). A scan started by someone else makes the answer carry a count: the
     * case is then skipped as `needs configuration`. `startScan` of an account that is not an administrator is error 50
     * and starts nothing.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-003", "SUB-RESP-002", "APP-CAP-002")
    fun anIdleScanStatusHasNoCountAndTheModelReadsIt() {
        val account = user()
        live.scenario("getScanStatus", "quirk-scan-idle", expected = "scanning false and no count while no scan runs")

        val answer = live.client(account).mediaLibraryScanningClient.getScanStatus().execute()
        assertTrue("HTTP ${answer.code()}", answer.isSuccessful)
        val status = answer.body()!!.subsonicResponse
        assertEquals("status", ResponseStatus.OK, status.status)
        val scan = status.scanStatus
        assertNotNull("no scanStatus in the answer", scan)
        if (scan!!.isScanning) {
            SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "a scan is running on LMS: an idle status cannot be read now")
        }
        assertNull("an idle LMS sends no count (F-05), the model must read it as unknown", scan.count)
        assertNull("an idle LMS sends no lastScan", scan.lastScan)

        live.scenario("getScanStatus", "quirk-scan-idle-raw", expected = "the raw answer has no count key")
        val raw = live.get("getScanStatus", jsonQuery(live.client(account)))
        assertFalse("the raw answer has a count: ${raw.status}", Regex("\"count\"").containsMatchIn(raw.body))

        live.scenario("startScan", "quirk-start-scan-not-admin", expected = "error 50: only an administrator may start a scan")
        val refused = envelopeOf(live.client(account).mediaLibraryScanningClient.startScan())
        assertEquals("startScan by a user", ResponseStatus.FAILED, refused.status)
        assertEquals("error code", 50, refused.error?.code)

        verdict("scan-status-no-count", true, "an idle getScanStatus has no count (F-05); the model reads it; startScan of a user is error 50")
    }

    // ==== Browsing (section 7): several artists, no artistId =====================================================

    /**
     * An album with two album artists ("Two Windows") has the artists as a display string and no `artistId`; its
     * `artists` list carries both. A compilation without an album artist ("Midnight Mixtape", "Rainy Day Sampler") is
     * attributed to the literal "Various Artists" and also has no `artistId`; with an album-artist tag ("Summer Tape")
     * it has one. A song of two track artists has no `artistId`, a song of one has. Cithara must read an album and a
     * song without an artist id (it navigates by name or not at all): printed for the record.
     */
    @Test
    @SpecRequirement("SUB-BROWSE-001", "SUB-RESP-002", "APP-CAP-002")
    fun albumsAndSongsOfSeveralArtistsCarryNoArtistId() {
        val account = user()
        val client = live.client(account)

        val duo = albumNamed(client, "Two Windows")
        measure("Two Windows: artist '${duo.artist}', artistId ${if (duo.artistId == null) "absent" else "given"}, artists ${duo.artists?.size}")
        assertNull("an album by two artists has an artistId", duo.artistId)
        assertFalse("the artist of an album by two artists is empty", duo.artist.isNullOrBlank())
        assertEquals("artists[] of Two Windows", 2, duo.artists.orEmpty().size)
        assertTrue("an entry of artists[] has no id", duo.artists.orEmpty().all { !it.id.isNullOrBlank() })

        for (name in listOf("Midnight Mixtape", "Rainy Day Sampler")) {
            val compilation = albumNamed(client, name)
            measure("$name: artist '${compilation.artist}', artistId ${if (compilation.artistId == null) "absent" else "given"}")
            assertEquals("the artist of '$name'", "Various Artists", compilation.artist)
            assertNull("a compilation without an album artist has an artistId", compilation.artistId)
        }

        val tagged = albumNamed(client, "Summer Tape")
        assertEquals("the artist of 'Summer Tape'", "Various Artists", tagged.artist)
        assertFalse("a compilation with an album-artist tag has no artistId", tagged.artistId.isNullOrBlank())

        live.scenario("getAlbum", "quirk-album-two-artists", expected = "the songs of Two Windows: artistId only on the songs of one artist")
        val songsOfDuo = ok(client.browsingClient.getAlbum(duo.id!!)).album?.songs.orEmpty()
        val both = songsOfDuo.first { it.title == "Open Shutters" }
        val single = songsOfDuo.first { it.title == "Her Side of the Glass" }
        assertNull("a song of two track artists has an artistId", both.artistId)
        assertFalse("a song of one track artist has no artistId", single.artistId.isNullOrBlank())
        measure("Two Windows songs: 'Open Shutters' artistId ${if (both.artistId == null) "absent" else "given"}, 'Her Side of the Glass' artistId ${if (single.artistId == null) "absent" else "given"}")

        verdict("multi-artist-no-artist-id", true, "albums by several album artists, compilations without an album artist and songs of several artists carry no artistId")
    }

    // ==== Media (section 6; F-12) ==================================================================================

    /**
     * F-12: `aac` is not a format of LMS and neither is `ogg` (its name is `vorbis`): both are ignored, as if `format`
     * were absent. With no limit the original file comes back; with a limit that forces a transcode the answer is in the
     * user's default format (Ogg Opus), the same as with no `format`. A request for `vorbis` gives Ogg Vorbis.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-001", "APP-CAP-002")
    fun aacAndOggAreNotRecognisedAndAreIgnored() {
        val account = user()
        val client = live.client(account)
        val mp3 = songTitled(client, "Sine in MP3")
        val flac = songTitled(client, "Sine in FLAC")

        fun stream(song: Child, scenario: String, vararg extra: Pair<String, String>): LiveRoute.RawAnswer {
            live.scenario("stream", scenario, expected = "audio; the format name is ignored when LMS does not know it")
            return live.get("stream", mediaQuery(client, "id" to song.id!!, *extra))
        }

        val original = stream(mp3, "quirk-stream-plain-mp3")
        assertEquals("the original mp3 (${describe(original)})", "mp3", kindOf(original.bytes))
        val aac = stream(mp3, "quirk-stream-aac-unlimited", "format" to "aac", "maxBitRate" to "0")
        measure("mp3 with format=aac: ${describe(aac)}")
        assertEquals("aac with no limit is ${describe(aac)}", 200, aac.status)
        assertTrue("format=aac did not give the original file", aac.bytes.contentEquals(original.bytes))

        val flacOriginal = stream(flac, "quirk-stream-plain-flac")
        assertEquals("the original flac (${describe(flacOriginal)})", "flac", kindOf(flacOriginal.bytes))
        val ogg = stream(flac, "quirk-stream-ogg-unlimited", "format" to "ogg", "maxBitRate" to "0")
        assertEquals("ogg with no limit is ${describe(ogg)}", 200, ogg.status)
        assertTrue("format=ogg did not give the original file", ogg.bytes.contentEquals(flacOriginal.bytes))

        val limited = stream(flac, "quirk-stream-limit-only", "maxBitRate" to "64")
        val aacLimited = stream(flac, "quirk-stream-aac-limited", "format" to "aac", "maxBitRate" to "64")
        measure("flac at 64 kbps with no format: ${describe(limited)}; with format=aac: ${describe(aacLimited)}")
        assertEquals("a limit alone transcodes to the user's default format (${describe(limited)})", "ogg-opus", kindOf(limited.bytes))
        assertEquals("format=aac with a limit is the default format, not aac (${describe(aacLimited)})", "ogg-opus", kindOf(aacLimited.bytes))

        val vorbis = stream(flac, "quirk-stream-vorbis", "format" to "vorbis", "maxBitRate" to "128")
        assertEquals("format=vorbis gives (${describe(vorbis)})", "ogg-vorbis", kindOf(vorbis.bytes))

        verdict("aac-not-recognised", true, "aac and ogg are ignored as format names (the default or the original is served); vorbis is the name of Ogg Vorbis")
    }

    /**
     * F-12: `flac` together with a bitrate limit is a bare HTTP 400 for a lossy source and for a lossless one over the
     * limit; without a limit a FLAC source is served as it is. The target formats the install can encode (`mp3`, `opus`,
     * `vorbis`) answer audio of that container. HTTP 400 is not audio: the player's guard refuses it.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-001", "SUB-ERR-002", "APP-CAP-002")
    fun flacWithABitrateLimitAnswersABareHttp400() {
        val account = user()
        val client = live.client(account)
        val mp3 = songTitled(client, "Sine in MP3")
        val flac = songTitled(client, "Sine in FLAC")

        fun stream(song: Child, scenario: String, format: String, bitrate: String): LiveRoute.RawAnswer {
            live.scenario("stream", scenario, expected = "audio, or a bare HTTP 400 for flac with a limit")
            return live.get("stream", mediaQuery(client, "id" to song.id!!, "format" to format, "maxBitRate" to bitrate))
        }

        val lossy = stream(mp3, "quirk-stream-flac-limit-lossy", "flac", "128")
        measure("mp3 source, format=flac maxBitRate=128: ${describe(lossy)}")
        assertEquals("a lossy source with flac and a limit", 400, lossy.status)
        assertEquals("the body of the refusal", 0, lossy.bytes.size)

        val lossless = stream(flac, "quirk-stream-flac-limit-lossless", "flac", "64")
        measure("flac source, format=flac maxBitRate=64: ${describe(lossless)}")
        assertEquals("a lossless source over the limit with flac", 400, lossless.status)
        assertEquals("the body of the refusal", 0, lossless.bytes.size)

        val unlimited = stream(flac, "quirk-stream-flac-unlimited", "flac", "0")
        assertEquals("a flac source with flac and no limit (${describe(unlimited)})", "flac", kindOf(unlimited.bytes))
        assertEquals(200, unlimited.status)

        for ((format, kind) in listOf("mp3" to "mp3", "opus" to "ogg-opus", "vorbis" to "ogg-vorbis")) {
            val encoded = stream(flac, "quirk-stream-$format-128", format, "128")
            measure("flac source, format=$format maxBitRate=128: ${describe(encoded)}")
            assertEquals("format=$format (${describe(encoded)})", kind, kindOf(encoded.bytes))
        }

        verdict("flac-with-bitrate-400", true, "flac with a bitrate limit answers a bare HTTP 400 (lossy source, and lossless over the limit); flac without a limit and mp3, opus and vorbis transcodes are audio")
    }

    // ==== Errors (section 2, 5, 6) ===================================================================================

    /**
     * Media errors are bare HTTP statuses with an empty body, never a Subsonic document: 404 for an id of the right
     * kind that does not exist; 400 for an id that is malformed, for an id of another type (an album id on `stream`, a
     * track id on `getCoverArt`) and for a missing `id`. The same holds for `download` and `getCoverArt`.
     */
    @Test
    @SpecRequirement("SUB-ERR-002", "SUB-ERR-004", "SUB-MEDIA-003", "APP-CAP-002")
    fun mediaErrorsAreBareHttp404And400() {
        val account = user()
        val client = live.client(account)
        val song = songTitled(client, "Sine in MP3")
        val album = albumNamed(client, "Orchard Suite")

        fun media(operation: String, scenario: String, vararg extra: Pair<String, String>): LiveRoute.RawAnswer {
            live.scenario(operation, scenario, expected = "a bare HTTP 4xx with an empty body")
            return live.get(operation, mediaQuery(client, *extra))
        }

        fun expect(label: String, answer: LiveRoute.RawAnswer, status: Int) {
            measure("$label: ${describe(answer)}")
            assertEquals("$label: HTTP status", status, answer.status)
            assertEquals("$label: the body is not empty", 0, answer.bytes.size)
        }

        val missing = unknownLike(song.id!!)
        val malformed = unique()
        for (operation in listOf("stream", "download")) {
            expect("$operation of an id that does not exist", media(operation, "quirk-$operation-unknown-id", "id" to missing), 404)
            expect("$operation of a malformed id", media(operation, "quirk-$operation-malformed-id", "id" to malformed), 400)
            expect("$operation of an album id", media(operation, "quirk-$operation-wrong-type", "id" to album.id!!), 400)
            expect("$operation with no id", media(operation, "quirk-$operation-no-id"), 400)
        }

        expect("getCoverArt of an art id that does not exist", media("getCoverArt", "quirk-cover-unknown-id", "id" to "art-987654"), 404)
        expect("getCoverArt of a malformed id", media("getCoverArt", "quirk-cover-malformed-id", "id" to malformed), 400)
        expect("getCoverArt of a track id", media("getCoverArt", "quirk-cover-track-id", "id" to song.id!!), 400)
        expect("getCoverArt of an album id", media("getCoverArt", "quirk-cover-album-id", "id" to album.id!!), 400)

        verdict("media-errors-bare-4xx", true, "stream, download and getCoverArt answer a bare HTTP 404 (does not exist) or 400 (malformed, wrong type, missing) with an empty body")
    }

    /**
     * Wrong credentials on a media request are a bare HTTP 400, not an error 40 in a document and not 401 (the account
     * password, as a user who typed it would send). One failed sign-in, followed by a valid request.
     */
    @Test
    @SpecRequirement("SUB-ERR-002", "OS-AUTH-002", "APP-CAP-002")
    fun wrongCredentialsOnAMediaRequestAreABareHttp400() {
        val account = user()
        val client = live.client(account)
        val song = songTitled(client, "Sine in MP3")
        val wrong = live.client(live.server(account).copy(password = "it-i030-web-password"))
        live.scenario("stream", "quirk-stream-wrong-password", expected = "a bare HTTP 400 for wrong credentials")

        val answer = live.get("stream", mediaQuery(wrong, "id" to song.id!!))

        measure("stream with the account password: ${describe(answer)}")
        assertEquals("HTTP status of a stream with wrong credentials", 400, answer.status)
        assertEquals("the body", 0, answer.bytes.size)
        validRequestAfterFailure(account)
        verdict("media-wrong-credentials-400", true, "a media request with wrong credentials is a bare HTTP 400 (not 401, not error 40)")
    }

    /**
     * JSON operations answer HTTP 200 with a Subsonic error: 70 for an id of the right type that does not exist; error
     * 10 ("Required parameter 'id' is missing") for a malformed id and for an id of another type: the server says
     * "missing parameter", not "not found".
     */
    @Test
    @SpecRequirement("SUB-ERR-001", "SUB-ID-001", "APP-CAP-002")
    fun jsonOperationsAnswerError70ForAnUnknownIdAndError10ForAMalformedOrWrongTypeId() {
        val account = user()
        val client = live.client(account)
        val song = songTitled(client, "Sine in MP3")
        val album = albumNamed(client, "Orchard Suite")

        fun getAlbum(scenario: String, id: String): Reading {
            live.scenario("getAlbum", scenario, expected = "HTTP 200 with a failed status and an error code")
            return read(live.get("getAlbum", jsonQuery(client, "id" to id)))
        }

        val unknown = getAlbum("quirk-album-unknown-id", unknownLike(album.id!!))
        assertEquals("status", ResponseStatus.FAILED, unknown.status)
        assertEquals("getAlbum of an album that does not exist", 70, unknown.code)

        val malformed = getAlbum("quirk-album-malformed-id", unique())
        assertEquals("getAlbum of a malformed id", 10, malformed.code)

        val wrongType = getAlbum("quirk-album-wrong-type", song.id!!)
        assertEquals("getAlbum of a track id", 10, wrongType.code)
        measure("getAlbum: unknown ${unknown.code}, malformed ${malformed.code}, wrong type ${wrongType.code} ('${wrongType.message}')")

        verdict("json-id-errors", true, "HTTP 200 with error 70 for an album that does not exist and error 10 for a malformed id or an id of another type")
    }

    // ==== Throttling (section 2; C-08) - exclusive ==================================================================

    /**
     * C-08: five failed sign-ins in a row block the client address for three seconds; during the block every request,
     * a valid one included, fails with error 0 ("Login throttled"), and afterwards a valid request is accepted again.
     * The failures are wrong passwords on `ping`; a success resets the counter, so no other case of the class runs five
     * in a row. Exclusive: while it runs, every other suite on the server is throttled, so it runs only when
     * `CITHARA_IT_EXCLUSIVE` is `true`.
     */
    @Test
    @SpecRequirement("OS-AUTH-002", "SUB-ERR-001", "APP-CAP-002")
    fun fiveFailedSignInsThrottleTheAddressForAFewSeconds() {
        val account = user()
        if (System.getenv("CITHARA_IT_EXCLUSIVE") != "true") {
            SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "runs only in an exclusive run")
        }
        val wrong = commonQuery(account.user) + ("p" to encoded("it-i030-web-password"))

        live.scenario("ping", "quirk-throttle-failures", expected = "error 40 for each of the first failures")
        val failures = List(5) { read(live.get("ping", wrong)) }
        failures.forEachIndexed { index, reading ->
            assertEquals("failure ${index + 1}: status", ResponseStatus.FAILED, reading.status)
        }
        assertEquals("the first failure is a wrong password", SubsonicApiException.WRONG_CREDENTIALS, failures.first().code)

        live.scenario("ping", "quirk-throttle-blocked", expected = "error 0 (login throttled) for a valid request during the block")
        val blocked = read(live.get("ping", commonQuery(account.user) + ("p" to encoded(account.secret))))
        measure("a valid ping right after five failures: ${blocked.status}, code ${blocked.code}, message '${blocked.message}'")
        assertEquals("a valid request during the block", ResponseStatus.FAILED, blocked.status)
        assertEquals("error code during the block", 0, blocked.code)
        assertTrue("the message does not say it is throttled: '${blocked.message}'", blocked.message.orEmpty().contains("throttl", ignoreCase = true))
        val exception = SubsonicApiException(blocked.code, blocked.message)
        assertFalse("a throttled request must not read as a wrong password", exception.isWrongCredentials)
        assertTrue("a throttled request reads as a failure the screens can show", ServerStatus.fromError(exception) is ServerStatus.Failed)

        Thread.sleep(4_000)
        live.scenario("ping", "quirk-throttle-released", expected = "ping ok after the block")
        val released = read(live.get("ping", commonQuery(account.user) + ("p" to encoded(account.secret))))
        assertEquals("a valid request after the block (error ${released.code})", ResponseStatus.OK, released.status)

        verdict("throttle-five-failures", true, "five failed sign-ins block the address: a valid request fails with error 0 (throttled) until the block ends")
    }
}
