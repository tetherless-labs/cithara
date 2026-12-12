@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 (RecordedRequest) is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.ampache

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.interfaces.SystemCallback
import com.gesaracino.cithara.repository.SystemRepository
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.servertest.support.SkipCategory
import com.gesaracino.cithara.servertest.support.SkipLedger
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.SubsonicApiException
import com.gesaracino.cithara.subsonic.api.playlist.PlaylistClient
import com.gesaracino.cithara.subsonic.auth.SignInMethod
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.media.MediaUrlFactory
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.subsonic.protocol.WriteTransport
import com.gesaracino.cithara.testutil.subsonic.RequestAssertions
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.ui.server.ServerStatus
import com.gesaracino.cithara.ui.server.SignInHint
import mockwebserver3.RecordedRequest
import okhttp3.ConnectionPool
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * INTEG-033: what the assessment says about Ampache 8.4.0, confirmed or refuted on the live server and pinned as
 * regression cases. The class runs on every server; every case applies to Ampache only and is skipped elsewhere as
 * `not applicable`. Every request goes through [LiveRoute] (the real Cithara clients, the route records or forwards);
 * every scenario is named `quirk-<short-name>`.
 *
 * Each case prints one line `INTEG-033 verdict: <finding> <confirmed|refuted|not decided>: <what>` and then asserts
 * what the server really did, so the case passes while the quirk is there and fails the day the server (or its
 * configuration) changes. These cases are not `@OpenFinding`: a pass here means "the server still does this", which is
 * the regression pin; the cases that expect Cithara to cope with the quirk are the twins in INTEG-024, INTEG-025 and
 * INTEG-026, which carry the annotations.
 *
 * What is covered, by group:
 * - **F-06, sign-in.** A token (`t`, `s`) made with the Subsonic password is accepted; a token made with the account
 *   password is refused with error 40 (never 41), so Cithara, which falls back only on 41/42, never tries the password
 *   method and shows "wrong credentials" (the same account signs in with the password method); the user name is
 *   case-sensitive under token sign-in.
 * - **F-11, zero is dropped.** `songIndexToRemove=0` (GET and form POST, alone and among other indexes), `rating=0`,
 *   `createBookmark position=0`, `search3` counts of 0 and `getRandomSongs size=0`.
 * - **F-18, playlists.** `createPlaylist` with a name the account already has (a public playlist) reuses and refills
 *   that playlist, and does not reuse a private one; `updatePlaylist` without `public` makes the playlist private and
 *   `public` is honoured; a replace by `playlistId` publishes a private playlist and answers no playlist; the owner's
 *   own playlists are reported `readonly: true`.
 * - **F-19, radio.** A station created or updated without `homepageUrl` is refused with error 0 (what an empty or a
 *   blank `homepageUrl` does is measured, the workaround the finding proposes).
 * - **F-12, `format=raw`.** In the shared install (no transcoder, `AMPACHE_TRANSCODE` unset or 0) every `format` and
 *   `maxBitRate` gives the original file, so `raw` changes nothing; with the transcoder switched on
 *   (`AMPACHE_TRANSCODE=1`, the variant of MEDIA-005, which the orchestrator starts) a request with `format=raw` is
 *   transcoded exactly like one without it. The case of a configuration the run is not in is skipped as `needs
 *   configuration` (the environment variable of the Gradle caller says which one it is; in the first case the server's
 *   own `transcodedSuffix` must agree, in the second a request with no format that is not transcoded fails the case).
 *
 * The shared accounts: the USER token account (Subsonic password), the ADMIN account (Legacy, its secret is the account
 * password, level 100, which Ampache refuses a Subsonic password for) and the radio writes (level 75, ADMIN). Two failed
 * sign-ins per run, one request each ([theAccountPasswordIsRefusedByTokenSignInWithError40], [theUserNameIsCaseSensitiveUnderTokenSignIn]).
 * No case writes a rating (Ampache cannot clear one, F-11, and the USER account already holds two) or a bookmark.
 * Playlists are named `it-i033-<random> ...` and deleted in `@After` (a sweep for the prefix follows); radio stations
 * `it-i033-<random>` are deleted in `finally`. No case asserts on a count of the account's playlists or on the radio list
 * apart from its own names.
 *
 * Nothing prints a credential, a request line or an address.
 */
@RunWith(AndroidJUnit4::class)
class AmpacheSpecificSuite {

    private val sut = ServerUnderTest.current()

    @get:Rule
    val live = LiveRoute(sut)

    private val tag = "it-i033-" + UUID.randomUUID().toString().substring(0, 8)

    // ---- helpers: applicability and accounts -----------------------------------------------------------------

    private fun ampacheOnly() {
        if (sut.name != "ampache") {
            SkipLedger.skip(SkipCategory.NOT_APPLICABLE, "these cases are about Ampache's own behaviour; ${sut.expectations.displayName} is not Ampache")
        }
    }

    private fun user(): ServerUnderTest.Account = sut.assumeAccount(AccountRole.USER)

    private fun admin(): ServerUnderTest.Account = sut.assumeAccount(AccountRole.ADMIN)

    private fun measure(text: String) = println("INTEG-033 measure: ${sut.name} $text")

    /** One line per behaviour of the task: [verdict] is `confirmed`, `refuted` or `not decided`. */
    private fun verdict(finding: String, verdict: String, what: String) = println("INTEG-033 verdict: $finding $verdict: $what")

    // ---- helpers: answers ------------------------------------------------------------------------------------

    /** The answer of a call that must reach the server: HTTP 200 and an envelope (a failed one included). */
    private fun envelopeOf(call: Call<ApiResponse>): SubsonicResponse {
        val response = call.execute()
        assertTrue("the server answered HTTP ${response.code()}", response.isSuccessful)
        return response.body()!!.subsonicResponse
    }

    private fun ok(call: Call<ApiResponse>): SubsonicResponse {
        val answer = envelopeOf(call)
        assertEquals("status (error code ${answer.error?.code})", ResponseStatus.OK, answer.status)
        return answer
    }

    /** A failed envelope; its error code. */
    private fun failureCode(call: Call<ApiResponse>): Int {
        val answer = envelopeOf(call)
        assertEquals("status", ResponseStatus.FAILED, answer.status)
        assertNotNull("a failed answer has no error", answer.error)
        assertFalse("the error has no message", answer.error!!.message.isNullOrBlank())
        return answer.error!!.code!!
    }

    private fun taken(operation: String): List<RecordedRequest> =
        live.takeRequests().filter { it.requestUrl!!.pathSegments.last() == operation }

    // ---- helpers: playlists ----------------------------------------------------------------------------------

    private var userClient: Subsonic? = null
    private val created = ArrayList<String>()

    private val client: Subsonic
        get() = userClient ?: live.client(user()).also { userClient = it }

    /** The transport the app uses on this server: a form POST where `formPost` is declared, else the GET. */
    private val appTransport: WriteTransport
        get() = if (sut.expectations.declaresExtension("formPost")) WriteTransport.formPost() else WriteTransport.get()

    private fun playlistClient(transport: WriteTransport = appTransport) = PlaylistClient(client, transport)

    private fun name(label: String) = "$tag $label"

    private fun scenario(operation: String, name: String, expected: String) {
        live.scenario(operation, "quirk-$name", expected = expected)
    }

    private fun listed(scenarioName: String = "list"): List<Playlist> {
        scenario("getPlaylists", scenarioName, "the account's playlists, read to find the case's own")
        return ok(playlistClient().getPlaylists()).playlists?.playlists.orEmpty()
    }

    private fun entryIds(id: String): List<String> {
        scenario("getPlaylist", "playlist-entries", "the entries of the case's playlist, read back")
        return ok(playlistClient().getPlaylist(id)).playlist?.entries.orEmpty().map { it.id }
    }

    /** Creates a playlist named [name] with [songs]; deleted at the end of the case. Its id is read from the answer or the list. */
    private fun create(name: String, songs: List<String>): String {
        scenario("createPlaylist", "playlist-setup", "a playlist of the case, created with songs")
        val answer = ok(playlistClient().createPlaylist(null, name, ArrayList(songs)))
        val id = answer.playlist?.id?.takeIf { it.isNotBlank() } ?: listed("lookup").first { it.name == name }.id
        created += id
        return id
    }

    @After
    fun removeWhatTheCaseCreated() {
        val own = userClient ?: return
        val playlists = PlaylistClient(own, WriteTransport.get())
        scenario("deletePlaylist", "cleanup", "the end of the case: the playlists it made are removed")
        created.toList().forEach { id -> runCatching { playlists.deletePlaylist(id).execute() } }
        created.clear()
        scenario("getPlaylists", "cleanup", "the end of the case: a sweep for the case's own playlists")
        runCatching {
            playlists.getPlaylists().execute().body()?.subsonicResponse?.playlists?.playlists.orEmpty()
                .filter { it.name?.startsWith(tag) == true }
                .forEach { runCatching { playlists.deletePlaylist(it.id).execute() } }
        }
        // Nothing of the case may stay on the shared server: a list that cannot be read is not a failure of the case.
        scenario("getPlaylists", "cleanup-check", "the end of the case: none of the case's playlists is left")
        val left = runCatching {
            playlists.getPlaylists().execute().body()?.subsonicResponse?.playlists?.playlists.orEmpty().count { it.name?.startsWith(tag) == true }
        }.getOrDefault(0)
        assertEquals("playlists of the case left on the server after the clean-up", 0, left)
    }

    // ---- helpers: songs ---------------------------------------------------------------------------------------

    /** The song of the dataset called [title] (an exact title match of `search3`). */
    private fun song(title: String): Child {
        scenario("search3", "song-lookup", "the dataset song by its title")
        val found = envelopeOf(client.searchingClient.search3(title, 20, 0, 0, 0, 0, 0))
        return found.searchResult3?.songs.orEmpty().firstOrNull { it.title == title }
            ?: SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset song '$title' is not on Ampache: load the dataset (tools/api-compat)")
    }

    /** [count] distinct song ids of the dataset's album "Harbour Lights" (six songs). */
    private fun songs(count: Int): List<String> {
        scenario("getAlbumList2", "song-lookup", "the album catalogue, to find a dataset album by name")
        val albums = ok(client.albumSongListClient.getAlbumList2("alphabeticalByName", 500, 0, null, null)).albumList2?.albums.orEmpty()
            .filter { it.name == "Harbour Lights" }
        if (albums.isEmpty()) SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "the dataset album 'Harbour Lights' is not on Ampache: load the dataset")
        scenario("getAlbum", "song-lookup", "the songs of the dataset album")
        val ids = albums.flatMap { ok(client.browsingClient.getAlbum(it.id!!)).album?.songs.orEmpty() }.map { it.id }
        assertTrue("the album 'Harbour Lights' has ${ids.size} songs, the case needs $count", ids.size >= count)
        return ids.take(count)
    }

    // ==== F-06: sign-in ==========================================================================================

    /**
     * F-06: a token made with the Subsonic password (the USER account's secret) is accepted (`hash_equals(md5(secret .
     * salt), t)`, `AuthenticationManager.php:152-169`), with the type and version of the server in the answer.
     */
    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-AUTH-002")
    fun aTokenMadeWithTheSubsonicPasswordIsAccepted() {
        ampacheOnly()
        val account = user()
        scenario("ping", "token-subsonic-password", "ping answers ok to t and s made with the Subsonic password")

        val answer = ok(live.client(account, legacy = false).systemClient.ping())

        RequestAssertions.of(live.takeRequests().single()).operation("ping").tokenCredentials(account.user, account.secret)
        assertEquals("type", "ampache", answer.type?.lowercase())
        verdict("F-06", "confirmed", "a token made with the Subsonic password signs in (type ${answer.type}, version ${answer.serverVersion})")
    }

    /**
     * F-06: a token made with the account password is refused with error 40, never 41 ("token not supported"), so
     * Cithara's fallback to the password method (on 41 and 42 only) is not reached: the sign-in ends as "wrong
     * credentials" after one request. The ADMIN account's secret is its account password and it is not a Subsonic
     * password (a level-100 account cannot have one), so it is the account for this; the same account signs in with the
     * password method (`p=enc:`), which proves that the password is right and the token is what the server refuses.
     * The first failed sign-in of the run (one request).
     */
    @Test
    @SpecRequirement("OS-AUTH-001", "OS-AUTH-002", "SUB-AUTH-002")
    fun theAccountPasswordIsRefusedByTokenSignInWithError40() {
        ampacheOnly()
        val account = admin()

        scenario("ping", "password-method-account-password", "ping answers ok to p=enc: made with the account password")
        val byPassword = ok(live.client(account, legacy = true).systemClient.ping())
        assertEquals("ping status", ResponseStatus.OK, byPassword.status)
        live.takeRequests()

        // Cithara's sign-in with the default token method: one request, no fallback.
        scenario("ping", "token-account-password", "ping answers error 40 to t and s made with the account password")
        val callback = Recorder()
        SystemRepository({ true }, { }).checkUserCredential(
            { method -> live.client(live.server(account, legacy = false).copy(isLowSecurity = method == SignInMethod.PASSWORD)) },
            live.server(account, legacy = false).address,
            SignInMethod.TOKEN,
            callback,
        )

        assertEquals(listOf("error"), callback.await())
        val sent = live.takeRequests()
        assertEquals("a refused token must end the sign-in (error 40 is not 41): one request", 1, sent.size)
        RequestAssertions.of(sent.single()).operation("ping").tokenCredentials(account.user, account.secret)
        val failure = callback.failure as SubsonicApiException
        assertEquals("error code of a token made with the account password", SubsonicApiException.WRONG_CREDENTIALS, failure.code)
        assertFalse("40 must not read as a refused method", failure.isMethodRefused)
        // The answer's own type (ampache) reaches the status, so the wrong secret gets its hint (AUTH-006).
        assertEquals(ServerStatus.WrongCredentials(SignInHint.AMPACHE_SUBSONIC_PASSWORD), ServerStatus.fromError(failure))
        verdict("F-06", "confirmed", "token with the account password: error ${failure.code}, no 41, Cithara tries no other method; the password method signs in")
    }

    /**
     * F-06: the user name is compared exactly under token sign-in (`$row['username'] !== $username`,
     * `AuthenticationManager.php:146`): the same name with its case swapped is a wrong user. The second failed sign-in
     * of the run (one request); the exact name is accepted by [aTokenMadeWithTheSubsonicPasswordIsAccepted].
     */
    @Test
    @SpecRequirement("OS-AUTH-002", "SUB-AUTH-001")
    fun theUserNameIsCaseSensitiveUnderTokenSignIn() {
        ampacheOnly()
        val account = user()
        val swapped = account.user.map { if (it.isUpperCase()) it.lowercaseChar() else if (it.isLowerCase()) it.uppercaseChar() else it }.joinToString("")
        if (swapped == account.user) {
            SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "the USER account's name has no letter whose case can be swapped")
        }
        val wrong = live.server(account, legacy = false).copy(username = swapped)
        scenario("ping", "token-user-case", "ping answers error 40 to a token for the user name in the wrong case")

        val answer = envelopeOf(live.client(wrong).systemClient.ping())

        assertEquals("ping status", ResponseStatus.FAILED, answer.status)
        assertEquals("error code for a user name in the wrong case", SubsonicApiException.WRONG_CREDENTIALS, answer.error?.code)
        verdict("F-06", "confirmed", "the user name is case-sensitive under token sign-in: error ${answer.error?.code}")
    }

    /** A callback that records what a screen would get, and lets the case wait for it. */
    private class Recorder : SystemCallback {
        var failure: Exception? = null
        private val events = java.util.concurrent.CopyOnWriteArrayList<String>()
        private val done = CountDownLatch(1)

        override fun onSuccess(password: String?, token: String?, salt: String?, serverType: String?, serverVersion: String?) {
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

    // ==== F-11: a parameter whose value is 0 is dropped =========================================================

    /**
     * F-11, SUB-REQ-005, SUB-PLAYLIST-002: `songIndexToRemove=0` is dropped by the parser (`App:451`), the answer is ok
     * and the first song stays, as a GET and as a form POST (the app sends the POST here). Among other indexes only the
     * others are removed: Cithara's removal of several selected songs loses the first one without a sign. Index 1 alone
     * is the control (only a value of 0 is dropped).
     */
    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-PLAYLIST-002")
    fun aSongIndexOfZeroIsDroppedAndTheFirstSongStays() {
        ampacheOnly()
        val s = songs(4)
        val id = create(name("zero-index"), s)
        live.takeRequests()

        for ((label, transport) in listOf("get" to WriteTransport.get(), "form-post" to WriteTransport.formPost())) {
            scenario("updatePlaylist", "index-zero-$label", "updatePlaylist with songIndexToRemove=0: ok, nothing removed")
            ok(playlistClient(transport).updatePlaylist(id, null, null, null, arrayListOf(0)))
            RequestAssertions.of(taken("updatePlaylist").single()).operation("updatePlaylist").parameter("playlistId", id).parameterValues("songIndexToRemove", "0")
            assertEquals("songs after removing index 0 ($label)", s, entryIds(id))
        }

        scenario("updatePlaylist", "index-zero-and-two", "updatePlaylist with songIndexToRemove=0 and 2: only index 2 goes")
        ok(playlistClient().updatePlaylist(id, null, null, null, arrayListOf(0, 2)))
        RequestAssertions.of(taken("updatePlaylist").single()).operation("updatePlaylist").parameterValues("songIndexToRemove", "0", "2")
        assertEquals("songs after removing indexes 0 and 2", listOf(s[0], s[1], s[3]), entryIds(id))

        scenario("updatePlaylist", "index-one", "updatePlaylist with songIndexToRemove=1: the second song goes (the control)")
        ok(playlistClient().updatePlaylist(id, null, null, null, arrayListOf(1)))
        assertEquals("songs after removing index 1", listOf(s[0], s[3]), entryIds(id))
        verdict("F-11", "confirmed", "songIndexToRemove=0 answers ok and removes nothing (GET and form POST); {0,2} removes index 2 only; index 1 works")
    }

    /**
     * F-11, SUB-ANNOT-002: `rating=0` (remove the rating) is dropped and `setRating` answers error 10, so a rating can
     * never be cleared. The call fails, so it changes nothing on the shared account (no rating is written by this suite).
     */
    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-ANNOT-002")
    fun aRatingOfZeroIsRefusedWithError10() {
        ampacheOnly()
        val id = song("Sine in MP3").id
        scenario("setRating", "rating-zero", "setRating with rating=0: error 10, nothing changes")

        val code = failureCode(client.mediaAnnotationClient.setRating(id, 0))

        RequestAssertions.of(taken("setRating").single()).operation("setRating").parameter("id", id).parameter("rating", "0")
        assertEquals("error code of rating=0", 10, code)
        verdict("F-11", "confirmed", "setRating rating=0: error $code (a rating cannot be cleared)")
    }

    /** F-11, SUB-QUEUE-002: `createBookmark` with `position=0` is answered error 10 and no bookmark is made. */
    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-QUEUE-002")
    fun aBookmarkPositionOfZeroIsRefusedWithError10() {
        ampacheOnly()
        val id = song("Sine in MP3").id
        scenario("createBookmark", "position-zero", "createBookmark with position=0: error 10")

        val code = failureCode(client.bookmarksClient.createBookmark(id, 0L))

        RequestAssertions.of(taken("createBookmark").single()).operation("createBookmark").parameter("id", id).parameter("position", "0")
        assertEquals("error code of position=0", 10, code)
        verdict("F-11", "confirmed", "createBookmark position=0: error $code")
    }

    /**
     * F-11: a count of 0 in `search3` is dropped and becomes the server's default of 20 (the song titles of the dataset
     * that start with "Sine" are seven: a server that honoured 0 would answer none); `getRandomSongs size=0` becomes the
     * default of 10. Read-only.
     */
    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-SEARCH-001")
    fun aCountOfZeroBecomesTheServersDefault() {
        ampacheOnly()
        scenario("search3", "count-zero", "search3 with songCount=0: the default number of songs, not none")
        val zero = envelopeOf(client.searchingClient.search3("Sine", 0, 0, 0, 0, 0, 0))
        assertEquals("status", ResponseStatus.OK, zero.status)
        val songs = zero.searchResult3?.songs.orEmpty().size
        RequestAssertions.of(taken("search3").single()).operation("search3").parameter("songCount", "0")

        scenario("search3", "count-three", "search3 with songCount=3: three songs (the control)")
        val three = ok(client.searchingClient.search3("Sine", 3, 0, 0, 0, 0, 0)).searchResult3?.songs.orEmpty().size

        scenario("getRandomSongs", "size-zero", "getRandomSongs with size=0: the default number of songs")
        val random = ok(client.albumSongListClient.getRandomSongs(0, null, null)).randomSongs?.songs.orEmpty().size
        measure("search3 songCount=0: $songs songs; songCount=3: $three songs; getRandomSongs size=0: $random songs")

        assertEquals("songCount=3 is honoured", 3, three)
        assertTrue("songCount=0 gave $songs songs: it was honoured (the server would give none)", songs > 3)
        assertTrue("songCount=0 gave $songs songs, more than the default of 20", songs <= 20)
        assertTrue("size=0 gave $random songs: it was honoured", random in 1..10)
        verdict("F-11", "confirmed", "search3 songCount=0 gives $songs songs (up to the default of 20), not none; getRandomSongs size=0 gives $random (the default of 10)")
    }

    // ==== F-18: playlists =======================================================================================

    /**
     * F-18: `createPlaylist` with the name of a (public) playlist the account already has returns that playlist and,
     * because songs are sent, clears and refills it (`Playlist.php:142-157`): the first playlist now holds the second
     * list's songs and no second playlist exists. A private playlist of that name is not reused (a new playlist is made).
     * A create with the name and no songs reuses the playlist and keeps its songs.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "OS-PLAYLIST-001")
    fun createPlaylistWithAnExistingNameRefillsTheExistingPlaylist() {
        ampacheOnly()
        val s = songs(6)
        val name = name("same-name")
        val first = create(name, listOf(s[0], s[1]))
        live.takeRequests()

        scenario("createPlaylist", "same-name-refill", "createPlaylist with the name of an existing public playlist and other songs")
        val answer = ok(playlistClient().createPlaylist(null, name, ArrayList(listOf(s[2], s[3]))))
        val second = answer.playlist?.id?.takeIf { it.isNotBlank() } ?: listed("lookup").first { it.name == name }.id
        created += second
        assertEquals("the create reused the existing playlist", first, second)
        assertEquals("the existing playlist was refilled with the new songs", listOf(s[2], s[3]), entryIds(first))
        assertEquals("playlists of that name", 1, listed("same-name-count").count { it.name == name })

        scenario("createPlaylist", "same-name-no-songs", "createPlaylist with the name of an existing playlist and no songs")
        val empty = ok(playlistClient().createPlaylist(null, name, ArrayList()))
        val third = empty.playlist?.id?.takeIf { it.isNotBlank() } ?: listed("lookup").first { it.name == name }.id
        assertEquals("a create without songs reused the playlist", first, third)
        assertEquals("a create without songs left the songs alone", listOf(s[2], s[3]), entryIds(first))

        scenario("updatePlaylist", "make-private", "updatePlaylist with public=false")
        ok(playlistClient().updatePlaylist(first, null, false, null, null))
        scenario("createPlaylist", "same-name-private", "createPlaylist with the name of a private playlist of the account")
        val other = ok(playlistClient().createPlaylist(null, name, ArrayList(listOf(s[4], s[5]))))
        val fourth = other.playlist?.id?.takeIf { it.isNotBlank() } ?: listed("lookup").last { it.name == name }.id
        created += fourth
        measure("same name: reused ${first == second}; no songs reused ${first == third}; private reused ${first == fourth}")
        assertTrue("a private playlist of the name was reused", fourth != first)
        assertEquals("the private playlist was left alone", listOf(s[2], s[3]), entryIds(first))
        assertEquals("the new playlist holds its own songs", listOf(s[4], s[5]), entryIds(fourth))
        verdict("F-18", "confirmed", "same name: the public playlist is reused and refilled (same id); a private one is not reused")
    }

    /**
     * F-18: `updatePlaylist` without `public` makes the playlist private on every call, whatever it changes (a rename, an
     * added song); `public=true` and `public=false` are honoured. A new playlist is public.
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "OS-PLAYLIST-001")
    fun updatePlaylistWithoutPublicMakesThePlaylistPrivate() {
        ampacheOnly()
        val s = songs(3)
        val id = create(name("visibility"), listOf(s[0]))

        fun isPublic(label: String): Boolean? {
            val value = listed("visibility-$label").first { it.id == id }.isUniversal
            measure("playlist visibility $label: public=$value")
            return value
        }
        assertEquals("a new playlist is public", true, isPublic("after-create"))

        scenario("updatePlaylist", "visibility-rename", "updatePlaylist with a new name and no public")
        ok(playlistClient().updatePlaylist(id, name("visibility renamed"), null, null, null))
        RequestAssertions.of(taken("updatePlaylist").single()).operation("updatePlaylist").lacksParameters("public")
        assertEquals("a rename without public makes the playlist private", false, isPublic("after-rename"))

        scenario("updatePlaylist", "visibility-public-true", "updatePlaylist with public=true")
        ok(playlistClient().updatePlaylist(id, null, true, null, null))
        assertEquals("public=true is honoured", true, isPublic("after-public-true"))

        scenario("updatePlaylist", "visibility-add", "updatePlaylist adding a song and no public")
        ok(playlistClient().updatePlaylist(id, null, null, arrayListOf(s[1]), null))
        assertEquals("adding a song without public makes the playlist private", false, isPublic("after-add"))

        scenario("updatePlaylist", "visibility-public-false", "updatePlaylist with public=false")
        ok(playlistClient().updatePlaylist(id, null, false, null, null))
        assertEquals("public=false is honoured", false, isPublic("after-public-false"))
        verdict("F-18", "confirmed", "an update without public makes the playlist private (rename and add alike); public true and false are honoured")
    }

    /**
     * F-18: a replace by `playlistId` (`createPlaylist` with `playlistId`, what Edit songs and Undo send) forces the
     * playlist public, so a private playlist is published; the answer holds no playlist (an empty ok).
     */
    @Test
    @SpecRequirement("SUB-PLAYLIST-001", "OS-PLAYLIST-001")
    fun aReplaceByPlaylistIdPublishesAPrivatePlaylistAndAnswersNoPlaylist() {
        ampacheOnly()
        val s = songs(4)
        val id = create(name("replace"), listOf(s[0], s[1]))
        scenario("updatePlaylist", "replace-make-private", "updatePlaylist with public=false")
        ok(playlistClient().updatePlaylist(id, null, false, null, null))
        assertEquals("the playlist is private before the replace", false, listed("replace-before").first { it.id == id }.isUniversal)

        scenario("createPlaylist", "replace-by-id", "createPlaylist with playlistId and songs: the songs are replaced, the playlist is made public")
        val answer = ok(playlistClient().createPlaylist(id, null, ArrayList(listOf(s[3], s[2]))))

        assertNull("a replace answers no playlist", answer.playlist)
        assertEquals("songs after the replace", listOf(s[3], s[2]), entryIds(id))
        assertEquals("a replace makes the playlist public", true, listed("replace-after").first { it.id == id }.isUniversal)
        verdict("F-18", "confirmed", "a replace by playlistId makes a private playlist public and answers an empty ok")
    }

    /**
     * F-18: `readonly` is true for the playlists of their owner, public or private (a flag that should say "the user may
     * not change it"). Cithara reads it since ARCH-005, so PLAYLIST-004 cannot hide the write actions by it on Ampache.
     */
    @Test
    @SpecRequirement("OS-PLAYLIST-001")
    fun theOwnersPlaylistsAreReportedReadOnly() {
        ampacheOnly()
        val s = songs(2)
        val id = create(name("readonly"), s)
        val publicOne = listed("readonly-public").first { it.id == id }
        scenario("updatePlaylist", "readonly-make-private", "updatePlaylist with public=false")
        ok(playlistClient().updatePlaylist(id, null, false, null, null))
        val privateOne = listed("readonly-private").first { it.id == id }
        measure("own playlist readonly: public ${publicOne.readonly}, private ${privateOne.readonly}; owner ${publicOne.owner != null}")

        assertEquals("readonly of the owner's public playlist", true, publicOne.readonly)
        assertEquals("readonly of the owner's private playlist", true, privateOne.readonly)
        verdict("F-18", "confirmed", "readonly is true for the owner's own playlists, public and private")
    }

    // ==== F-19: radio ===========================================================================================

    private val stationPrefix get() = tag

    private fun stations(client: Subsonic, scenarioName: String): List<InternetRadioStation> {
        scenario("getInternetRadioStations", scenarioName, "the stations of the server, to find the case's own")
        return ok(client.internetRadioClient.getInternetRadioStations()).internetRadioStations?.internetRadioStations.orEmpty()
    }

    /** Deletes every station of the case; returns how many are still listed afterwards (-1 when that could not be read). */
    private fun deleteStations(client: Subsonic): Int {
        try {
            for (station in stations(client, "cleanup").filter { it.name.orEmpty().startsWith(stationPrefix) }) {
                scenario("deleteInternetRadioStation", "cleanup", "removes the station this case made")
                envelopeOf(client.internetRadioClient.deleteInternetRadioStation(station.id!!))
            }
            return stations(client, "cleanup-check").count { it.name.orEmpty().startsWith(stationPrefix) }
        } catch (e: Exception) {
            measure("cleanup of the stations named $stationPrefix failed: ${e.javaClass.simpleName}")
            return -1
        }
    }

    /**
     * F-19, SUB-RADIO-001: `homepageUrl` is optional in the specification, but Ampache reads it without a default and
     * answers error 0 (a PHP type error) to a create and to an update that do not send it; nothing is created or changed.
     * What the workaround proposed by the finding does is measured: an empty `homepageUrl` is dropped by the parser like
     * a 0, so it fails the same way; a blank one (a space) reaches the handler. The control (a create with a home page,
     * an update with one) works. The station is `it-i033-<random>`, deleted in `finally`.
     */
    @Test
    @SpecRequirement("SUB-RADIO-001")
    fun aRadioStationWithoutAHomePageIsRefusedWithError0() {
        ampacheOnly()
        sut.assumeOperationSupported("createInternetRadioStation")
        val admin = live.client(admin())
        val name = stationPrefix
        var left = -1
        try {
            scenario("createInternetRadioStation", "no-homepage", "createInternetRadioStation with a name and a stream address: error 0")
            val refused = failureCode(admin.internetRadioClient.createInternetRadioStation(RADIO_STREAM, "$name a", null))
            RequestAssertions.of(taken("createInternetRadioStation").single()).operation("createInternetRadioStation").lacksParameters("homepageUrl")
            assertEquals("error code of a create without a home page", 0, refused)
            assertFalse("a refused create left a station", stations(admin, "after-refused-create").any { it.name == "$name a" })

            scenario("createInternetRadioStation", "empty-homepage", "createInternetRadioStation with an empty homepageUrl (the finding's workaround)")
            val empty = envelopeOf(admin.internetRadioClient.createInternetRadioStation(RADIO_STREAM, "$name b", ""))
            measure("create with an empty homepageUrl: ${empty.status} ${empty.error?.code}")
            assertEquals("an empty homepageUrl is dropped like a missing one", ResponseStatus.FAILED, empty.status)
            assertEquals("error code of a create with an empty home page", 0, empty.error?.code)

            scenario("createInternetRadioStation", "blank-homepage", "createInternetRadioStation with a blank homepageUrl")
            val blank = envelopeOf(admin.internetRadioClient.createInternetRadioStation(RADIO_STREAM, "$name c", " "))
            measure("create with a blank homepageUrl: ${blank.status} ${blank.error?.code}")

            scenario("createInternetRadioStation", "with-homepage", "createInternetRadioStation with a name, a stream address and a home page: ok")
            ok(admin.internetRadioClient.createInternetRadioStation(RADIO_STREAM, "$name d", RADIO_HOME))
            val station = stations(admin, "after-create").first { it.name == "$name d" }

            scenario("updateInternetRadioStation", "no-homepage", "updateInternetRadioStation without homepageUrl: error 0, nothing changes")
            val update = failureCode(admin.internetRadioClient.updateInternetRadioStation(station.id!!, RADIO_STREAM, "$name e", null))
            RequestAssertions.of(taken("updateInternetRadioStation").single()).operation("updateInternetRadioStation").lacksParameters("homepageUrl")
            assertEquals("error code of an update without a home page", 0, update)
            assertTrue("a refused update renamed the station", stations(admin, "after-refused-update").any { it.id == station.id && it.name == "$name d" })

            scenario("updateInternetRadioStation", "with-homepage", "updateInternetRadioStation with a home page: ok")
            ok(admin.internetRadioClient.updateInternetRadioStation(station.id!!, RADIO_STREAM, "$name e", RADIO_HOME))
            assertTrue("the update with a home page did not rename the station", stations(admin, "after-update").any { it.id == station.id && it.name == "$name e" })
            verdict(
                "F-19", "confirmed",
                "create and update without homepageUrl: error 0, nothing changes; an empty homepageUrl fails the same way; a blank one: ${blank.status}${blank.error?.code?.let { " error $it" }.orEmpty()}",
            )
        } finally {
            left = deleteStations(admin)
        }
        assertEquals("stations of the case left on the server after the clean-up", 0, left)
    }

    // ==== F-12: format=raw ======================================================================================

    private class Fetched(val status: Int, val contentType: String?, val bytes: ByteArray) {
        val kind: String get() = kindOf(bytes)

        fun describe() = "HTTP $status, $kind, ${bytes.size} bytes, ${contentType ?: "no content type"}"
    }

    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    private fun fetch(operation: String, scenarioName: String, expected: String, url: String): Fetched {
        scenario(operation, scenarioName, expected)
        http.newCall(Request.Builder().url(url).build()).execute().use { response ->
            return Fetched(response.code, response.header("Content-Type"), response.body.bytes())
        }
    }

    private fun urls() = MediaUrlFactory(client.url, client.params)

    /** `AMPACHE_TRANSCODE` of the caller's environment (what `tools/api-compat/servers/ampache/init.sh` applied), `0` when unset. */
    private val transcodeSetting: String get() = System.getenv("AMPACHE_TRANSCODE")?.trim().orEmpty().ifEmpty { "0" }

    /**
     * F-12, SUB-MEDIA-001, configuration `AMPACHE_TRANSCODE` unset or 0 (the shared install: no `transcode_cmd`): the
     * original FLAC file is sent whatever the request says, `format=raw` included (the format and the bitrate are
     * ignored, `Stream.php:568-595`), so `raw` has no visible effect and the answer is byte for byte the file. Whether
     * `raw` is forwarded cannot be told here: nothing is converted either way (the other configuration decides it).
     */
    @Test
    @SpecRequirement("SUB-MEDIA-001")
    fun withoutATranscoderEveryFormatRequestGivesTheOriginalFile() {
        ampacheOnly()
        if (transcodeSetting != "0") {
            SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "runs only with AMPACHE_TRANSCODE unset or 0 (the server without a transcoder); the environment says $transcodeSetting")
        }
        val song = song("Sine in FLAC")
        scenario("getSong", "raw-song", "the FLAC song: its size, type and whether the server would transcode it")
        val described = ok(client.browsingClient.getSong(song.id)).song!!
        if (!described.transcodedSuffix.isNullOrBlank()) {
            SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "AMPACHE_TRANSCODE says 0 but the server would transcode the FLAC to ${described.transcodedSuffix}: the server runs with the transcoder")
        }
        val factory = urls()
        val plain = fetch("stream", "raw-none", "the original file: no format, no bitrate", factory.stream(song.id, 0, null))
        val kinds = linkedMapOf<String, Fetched>()
        for ((label, transcoding) in listOf(
            "raw" to MediaUrlFactory.Transcoding("0", "raw"),
            "raw-128" to MediaUrlFactory.Transcoding("128", "raw"),
            "mp3" to MediaUrlFactory.Transcoding("0", "mp3"),
            "mp3-64" to MediaUrlFactory.Transcoding("64", "mp3"),
            "bitrate-64" to MediaUrlFactory.Transcoding("64", null),
        )) {
            kinds[label] = fetch("stream", "raw-$label", "the original file whatever the format and bitrate asked for", factory.stream(song.id, 0, transcoding))
        }

        assertEquals("the plain stream is the FLAC file", "flac", plain.kind)
        assertEquals("the plain stream is the whole file", described.size!!, plain.bytes.size.toLong())
        for ((label, got) in kinds) {
            measure("stream $label: ${got.describe()}; identical to the plain stream: ${got.bytes.contentEquals(plain.bytes)}")
            assertEquals("$label: HTTP status", 200, got.status)
            assertTrue("$label: the bytes differ from the original file (${got.describe()})", got.bytes.contentEquals(plain.bytes))
        }
        assertEquals("content type of the original", plain.contentType, kinds.getValue("raw").contentType)
        verdict("F-12", "confirmed", "no transcoder: raw, mp3 and bitrate limits all give the original file (${plain.describe()}); raw has no effect, whether it is forwarded is decided by the transcoding configuration")
    }

    /**
     * F-12, SUB-MEDIA-001, configuration `AMPACHE_TRANSCODE=1` (the installer's ffmpeg template: FLAC is `allowed`, the
     * target is MP3 at the user's 128 kbps): a request with no format already gets a transcode ("original" is not
     * guaranteed), and `format=raw` is not passed on (`H/Streaming:524-526`), so it gets the same transcode, not the
     * file. Runs only against a server started in that configuration (the orchestrator's variant run); skipped as `needs
     * configuration` otherwise. Not run in the shared install, where the variant is off.
     */
    @Test
    @SpecRequirement("SUB-MEDIA-001")
    fun withATranscoderFormatRawIsNotPassedOnAndTheOriginalIsNotGuaranteed() {
        ampacheOnly()
        if (transcodeSetting != "1") {
            SkipLedger.skip(SkipCategory.NEEDS_CONFIGURATION, "runs only with AMPACHE_TRANSCODE=1 (the server with ffmpeg transcoding, MEDIA-005); the environment says $transcodeSetting")
        }
        val song = song("Sine in FLAC")
        scenario("getSong", "raw-song-transcoded", "the FLAC song: its size, type and the transcode the server would apply")
        val described = ok(client.browsingClient.getSong(song.id)).song!!
        val factory = urls()
        val plain = fetch("stream", "raw-transcoded-none", "the transcode of the server's own target: no format, no bitrate", factory.stream(song.id, 0, null))
        val raw = fetch("stream", "raw-transcoded-raw", "format=raw: the same transcode, raw is not passed on", factory.stream(song.id, 0, MediaUrlFactory.Transcoding("0", "raw")))
        val download = fetch("download", "raw-transcoded-download", "download: the same stream action, so the same transcode", factory.download(song.id))
        measure("transcodedSuffix ${described.transcodedSuffix}; plain ${plain.describe()}; raw ${raw.describe()}; download ${download.describe()}; original ${described.size} bytes")

        assertEquals("the plain stream", 200, plain.status)
        assertTrue("AMPACHE_TRANSCODE says 1 but the request without a format was not transcoded: the server sent ${plain.kind} (is the server in the transcoding variant?)", plain.kind != "flac")
        assertEquals("format=raw: HTTP status", 200, raw.status)
        assertEquals("format=raw gave the original file: it was passed on", plain.kind, raw.kind)
        assertTrue("format=raw gave the original size, ${raw.bytes.size} bytes", raw.bytes.size.toLong() != described.size)
        verdict("F-12", "confirmed", "with the transcoder: no format gives ${plain.kind}, format=raw gives ${raw.kind} too (not passed on); download ${download.kind}")
    }

    private companion object {
        /** The radio stream and home page of the `aux` services as the host reaches them (aux/README.md). */
        const val RADIO_STREAM = "http://127.0.0.1:4632/test.ogg"
        const val RADIO_HOME = "http://127.0.0.1:4632/"

        /** The container of the first bytes of an answer: audio, or what an error answer looks like. */
        fun kindOf(b: ByteArray): String {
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
                at(0) == '<'.code -> "xml"
                at(0) == '{'.code -> "json"
                else -> "unknown"
            }
        }
    }
}
