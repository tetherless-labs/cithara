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
 * TEST-006, album and song lists: what Cithara sends for the eight operations of
 * `AlbumSongListService` (getAlbumList, getAlbumList2, getRandomSongs with its two declarations,
 * getSongsByGenre, getNowPlaying, getStarred, getStarred2), through the real client
 * (`SubsonicClientRule`) and a mock server that answers with the in-memory fixtures of
 * `FixtureDispatcher`. `search3` is in `SearchRequestTest`.
 *
 * Expected values come from the specification's parameter tables (`docs/api/evidence/spec-endpoints.md`,
 * commit dfbfccf), not from the client's code:
 *
 * | Operation | Required | Optional |
 * |---|---|---|
 * | getAlbumList, getAlbumList2 | `type`; `fromYear` and `toYear` (type `byYear`); `genre` (type `byGenre`) | `size` (10), `offset` (0), `musicFolderId` |
 * | getRandomSongs | none | `size` (10), `genre`, `fromYear`, `toYear`, `musicFolderId` |
 * | getSongsByGenre | `genre` | `count` (10), `offset` (0), `musicFolderId` |
 * | getNowPlaying | none | none |
 * | getStarred, getStarred2 | none | `musicFolderId` |
 *
 * What Cithara declares (and so what these tests pin):
 * - `size`, `count` and `offset` are primitive ints: always sent, the zero value too.
 * - `fromYear`, `toYear`, `genre` and `musicFolderId` are nullable: omitted when null, a zero year is kept.
 * - `musicFolderId` of the client methods is the active library of the preferences (null for all
 *   libraries); library sync passes one explicitly to the six-argument getAlbumList2.
 * - getAlbumList (declared, never called) has no `fromYear`, `toYear`, `genre` or `musicFolderId`.
 *   getAlbumList2 has no `genre`. So the list types `byGenre` (and, on getAlbumList, `byYear`) cannot
 *   be completed; Cithara never sends them (it uses `newest`, `recent`, `frequent`, `byYear`,
 *   `alphabeticalByName`, `alphabeticalByArtist`), so no finding applies and no test is ignored.
 * - getStarred, getStarred2 and getNowPlaying send only the common parameters; the optional
 *   `musicFolderId` of the two starred lists is not declared.
 *
 * None of the operations takes a list parameter, so the repeated-key rule (SUB-REQ-006) is checked
 * as "every parameter is sent exactly once". Operations that Cithara declares but no code calls are
 * marked "NeverCalled" in the test name.
 *
 * Nothing here prints or asserts a credential value.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class ListsRequestTest {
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

    /** Runs [block] with the active library of the preferences set to [folder], and resets it. */
    private fun withActiveFolder(folder: String?, block: () -> Unit) {
        Preferences.setActiveMusicFolderId(folder)
        try {
            block()
        } finally {
            Preferences.setActiveMusicFolderId(null)
        }
    }

    // ---- getAlbumList (declared, never called) ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007")
    fun getAlbumListNeverCalledSendsTheTypeTheSizeAndTheOffset() {
        val client = tokenClient()

        sent(client, "getAlbumList", client.albumSongListClient.getAlbumList("newest", 20, 40))
            .onlyParameters(*common(), "type", "size", "offset")
            .parameterValues("type", "newest")
            .parameterValues("size", "20")
            .parameterValues("offset", "40")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getAlbumListNeverCalledKeepsAZeroSizeAndAZeroOffset() {
        val client = tokenClient()

        sent(client, "getAlbumList", client.albumSongListClient.getAlbumList("random", 0, 0))
            .onlyParameters(*common(), "type", "size", "offset")
            .parameter("type", "random")
            .parameter("size", "0")
            .parameter("offset", "0")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getAlbumListNeverCalledSendsNoYearGenreOrFolderParameter() {
        val client = tokenClient()

        withActiveFolder("7") {
            sent(client, "getAlbumList", client.albumSongListClient.getAlbumList("byYear", 10, 0))
                .lacksParameters("fromYear", "toYear", "genre", "musicFolderId")
        }
    }

    // ---- getAlbumList2 ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007")
    fun getAlbumList2SendsTheTypeTheSizeAndTheOffsetAndOmitsTheNullOptionals() {
        val client = tokenClient()

        sent(client, "getAlbumList2", client.albumSongListClient.getAlbumList2("recent", 12, 24, null, null))
            .onlyParameters(*common(), "type", "size", "offset")
            .parameterValues("type", "recent")
            .parameterValues("size", "12")
            .parameterValues("offset", "24")
            .lacksParameters("fromYear", "toYear", "genre", "musicFolderId")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getAlbumList2KeepsAZeroSizeAndAZeroOffset() {
        val client = tokenClient()

        sent(client, "getAlbumList2", client.albumSongListClient.getAlbumList2("frequent", 0, 0, null, null))
            .onlyParameters(*common(), "type", "size", "offset")
            .parameter("size", "0")
            .parameter("offset", "0")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-LIST-001")
    fun getAlbumList2SendsTheLargestSizeOfTheSpecificationAndPagesByOffset() {
        val client = tokenClient()

        sent(client, "getAlbumList2", client.albumSongListClient.getAlbumList2("alphabeticalByName", 500, 1500, null, null))
            .onlyParameters(*common(), "type", "size", "offset")
            .parameter("type", "alphabeticalByName")
            .parameter("size", "500")
            .parameter("offset", "1500")
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-LIST-001")
    fun getAlbumList2ByYearSendsBothYears() {
        val client = tokenClient()

        sent(client, "getAlbumList2", client.albumSongListClient.getAlbumList2("byYear", 500, 0, 1990, 1999))
            .onlyParameters(*common(), "type", "size", "offset", "fromYear", "toYear")
            .parameterValues("type", "byYear")
            .parameterValues("fromYear", "1990")
            .parameterValues("toYear", "1999")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-LIST-001")
    fun getAlbumList2ByYearKeepsTheOrderOfTheYearsForAReverseChronologicalList() {
        val client = tokenClient()

        // The specification: "If fromYear > toYear a reverse chronological list is returned".
        // The client must send the two years as given, not sort them.
        sent(client, "getAlbumList2", client.albumSongListClient.getAlbumList2("byYear", 1, 0, 2026, 1900))
            .onlyParameters(*common(), "type", "size", "offset", "fromYear", "toYear")
            .parameter("fromYear", "2026")
            .parameter("toYear", "1900")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getAlbumList2KeepsAZeroYear() {
        val client = tokenClient()

        sent(client, "getAlbumList2", client.albumSongListClient.getAlbumList2("byYear", 10, 0, 0, 0))
            .onlyParameters(*common(), "type", "size", "offset", "fromYear", "toYear")
            .parameter("fromYear", "0")
            .parameter("toYear", "0")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getAlbumList2SendsOneYearOnlyWhenTheOtherIsNull() {
        val client = tokenClient()

        sent(client, "getAlbumList2", client.albumSongListClient.getAlbumList2("byYear", 10, 0, 1980, null))
            .onlyParameters(*common(), "type", "size", "offset", "fromYear")
            .parameter("fromYear", "1980")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getAlbumList2SendsNoGenreParameterSoTheByGenreTypeCannotBeCompleted() {
        val client = tokenClient()

        // Declared without `genre`; Cithara never sends the type byGenre (see the class comment).
        sent(client, "getAlbumList2", client.albumSongListClient.getAlbumList2("byGenre", 10, 0, null, null))
            .onlyParameters(*common(), "type", "size", "offset")
            .parameter("type", "byGenre")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getAlbumList2WithTheFiveArgumentOverloadSendsTheActiveLibrary() {
        val client = subsonic.signIn(lowSecurity = false)

        withActiveFolder("7") {
            sent(client, "getAlbumList2", client.albumSongListClient.getAlbumList2("newest", 10, 0, null, null))
                .onlyParameters(*common(), "type", "size", "offset", "musicFolderId")
                .parameter("musicFolderId", "7")
        }
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getAlbumList2WithTheFiveArgumentOverloadOmitsTheLibraryWhenAllLibrariesAreActive() {
        val client = subsonic.signIn(lowSecurity = false)

        sent(client, "getAlbumList2", client.albumSongListClient.getAlbumList2("newest", 10, 0, null, null))
            .lacksParameters("musicFolderId")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getAlbumList2WithAnExplicitLibraryIgnoresTheActiveLibrary() {
        val client = subsonic.signIn(lowSecurity = false)

        withActiveFolder("7") {
            sent(client, "getAlbumList2", client.albumSongListClient.getAlbumList2("alphabeticalByName", 500, 0, null, null, "3"))
                .onlyParameters(*common(), "type", "size", "offset", "musicFolderId")
                .parameterValues("musicFolderId", "3")
        }
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getAlbumList2WithAnExplicitNullLibraryOmitsTheLibraryEvenWhenOneIsActive() {
        val client = subsonic.signIn(lowSecurity = false)

        withActiveFolder("7") {
            sent(client, "getAlbumList2", client.albumSongListClient.getAlbumList2("alphabeticalByName", 500, 0, null, null, null))
                .onlyParameters(*common(), "type", "size", "offset")
        }
    }

    // ---- getRandomSongs, declaration without genre ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007", "SUB-LIST-002")
    fun getRandomSongsWithoutGenreSendsTheSizeAndTheYears() {
        val client = tokenClient()

        sent(client, "getRandomSongs", client.albumSongListClient.getRandomSongs(30, 1970, 1979))
            .onlyParameters(*common(), "size", "fromYear", "toYear")
            .parameterValues("size", "30")
            .parameterValues("fromYear", "1970")
            .parameterValues("toYear", "1979")
            .lacksParameters("genre", "musicFolderId")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getRandomSongsWithoutGenreOmitsNullYearsAndKeepsAZeroSize() {
        val client = tokenClient()

        sent(client, "getRandomSongs", client.albumSongListClient.getRandomSongs(0, null, null))
            .onlyParameters(*common(), "size")
            .parameter("size", "0")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getRandomSongsWithoutGenreKeepsAZeroYear() {
        val client = tokenClient()

        sent(client, "getRandomSongs", client.albumSongListClient.getRandomSongs(10, 0, 0))
            .onlyParameters(*common(), "size", "fromYear", "toYear")
            .parameter("fromYear", "0")
            .parameter("toYear", "0")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getRandomSongsWithoutGenreSendsTheActiveLibrary() {
        val client = subsonic.signIn(lowSecurity = false)

        withActiveFolder("7") {
            sent(client, "getRandomSongs", client.albumSongListClient.getRandomSongs(10, null, null))
                .onlyParameters(*common(), "size", "musicFolderId")
                .parameter("musicFolderId", "7")
        }
    }

    // ---- getRandomSongs, declaration with genre ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-LIST-002")
    fun getRandomSongsWithGenreSendsTheGenreTheSizeAndTheYears() {
        val client = tokenClient()

        sent(client, "getRandomSongs", client.albumSongListClient.getRandomSongs(50, 1980, 1989, "Rock"))
            .onlyParameters(*common(), "size", "fromYear", "toYear", "genre")
            .parameterValues("size", "50")
            .parameterValues("fromYear", "1980")
            .parameterValues("toYear", "1989")
            .parameterValues("genre", "Rock")
            .lacksParameters("musicFolderId")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-LIST-002")
    fun getRandomSongsWithGenreOmitsNullYearsAndKeepsAZeroSize() {
        val client = tokenClient()

        sent(client, "getRandomSongs", client.albumSongListClient.getRandomSongs(0, null, null, "Jazz"))
            .onlyParameters(*common(), "size", "genre")
            .parameter("size", "0")
            .parameter("genre", "Jazz")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getRandomSongsWithANullGenreOmitsTheGenre() {
        val client = tokenClient()

        sent(client, "getRandomSongs", client.albumSongListClient.getRandomSongs(10, null, null, null as String?))
            .onlyParameters(*common(), "size")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getRandomSongsWithGenreSendsTheActiveLibrary() {
        val client = subsonic.signIn(lowSecurity = false)

        withActiveFolder("7") {
            sent(client, "getRandomSongs", client.albumSongListClient.getRandomSongs(10, null, null, "Rock"))
                .onlyParameters(*common(), "size", "genre", "musicFolderId")
                .parameter("musicFolderId", "7")
        }
    }

    // ---- getSongsByGenre ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007")
    fun getSongsByGenreSendsTheGenreTheCountAndTheOffset() {
        val client = tokenClient()

        sent(client, "getSongsByGenre", client.albumSongListClient.getSongsByGenre("Hip-Hop", 100, 300))
            .onlyParameters(*common(), "genre", "count", "offset")
            .parameterValues("genre", "Hip-Hop")
            .parameterValues("count", "100")
            .parameterValues("offset", "300")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getSongsByGenreKeepsAZeroCountAndAZeroOffset() {
        val client = tokenClient()

        sent(client, "getSongsByGenre", client.albumSongListClient.getSongsByGenre("Rock", 0, 0))
            .onlyParameters(*common(), "genre", "count", "offset")
            .parameter("count", "0")
            .parameter("offset", "0")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getSongsByGenreSendsTheActiveLibraryAndOmitsItWhenAllLibrariesAreActive() {
        val client = subsonic.signIn(lowSecurity = false)

        sent(client, "getSongsByGenre", client.albumSongListClient.getSongsByGenre("Rock", 10, 0))
            .lacksParameters("musicFolderId")
        withActiveFolder("7") {
            sent(client, "getSongsByGenre", client.albumSongListClient.getSongsByGenre("Rock", 10, 0))
                .onlyParameters(*common(), "genre", "count", "offset", "musicFolderId")
                .parameter("musicFolderId", "7")
        }
    }

    // ---- getNowPlaying, getStarred (declared, never called), getStarred2 ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-007")
    fun getNowPlayingNeverCalledSendsOnlyTheCommonParameters() {
        val client = tokenClient()

        sent(client, "getNowPlaying", client.albumSongListClient.getNowPlaying())
            .onlyParameters(*common())
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-007")
    fun getStarredNeverCalledSendsOnlyTheCommonParameters() {
        val client = tokenClient()

        sent(client, "getStarred", client.albumSongListClient.getStarred())
            .onlyParameters(*common())
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-007")
    fun getStarred2SendsOnlyTheCommonParameters() {
        val client = tokenClient()

        sent(client, "getStarred2", client.albumSongListClient.getStarred2())
            .onlyParameters(*common())
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getStarredAndGetStarred2DoNotSendTheActiveLibrary() {
        val client = subsonic.signIn(lowSecurity = false)

        withActiveFolder("7") {
            sent(client, "getStarred", client.albumSongListClient.getStarred()).onlyParameters(*common())
            sent(client, "getStarred2", client.albumSongListClient.getStarred2()).onlyParameters(*common())
        }
    }

    // ---- Encoding of string values (SUB-AUTH-005) ----

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun getRandomSongsEncodesAGenreWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "getRandomSongs", client.albumSongListClient.getRandomSongs(10, null, null, SPECIAL))
            .encodedValue("genre", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun getSongsByGenreEncodesAGenreWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "getSongsByGenre", client.albumSongListClient.getSongsByGenre(SPECIAL, 10, 0))
            .encodedValue("genre", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun getSongsByGenreEncodesAGenreInOtherScripts() {
        val client = tokenClient()

        for (genre in listOf("ジャズ", "Электроника", "Café & Bar", "R&B/Soul", "50% off+more", "emoji 🎵")) {
            sent(client, "getSongsByGenre", client.albumSongListClient.getSongsByGenre(genre, 10, 0))
                .encodedValue("genre", genre)
        }
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun everyListOperationEncodesAMusicFolderIdWithUnicodeAndReservedCharacters() {
        val client = subsonic.signIn(lowSecurity = false)
        val lists = client.albumSongListClient

        withActiveFolder(SPECIAL) {
            val calls: List<Pair<String, () -> Call<ApiResponse>>> = listOf(
                "getAlbumList2" to { lists.getAlbumList2("newest", 10, 0, null, null) },
                "getRandomSongs" to { lists.getRandomSongs(10, null, null) },
                "getSongsByGenre" to { lists.getSongsByGenre("Rock", 10, 0) },
            )
            for ((operation, call) in calls) {
                try {
                    sent(client, operation, call()).encodedValue("musicFolderId", SPECIAL)
                } catch (e: AssertionError) {
                    throw AssertionError("$operation: ${e.message}", e)
                }
            }
        }
        sent(client, "getAlbumList2", lists.getAlbumList2("newest", 10, 0, null, null, SPECIAL))
            .encodedValue("musicFolderId", SPECIAL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun getAlbumList2EncodesAListTypeWithReservedCharacters() {
        val client = tokenClient()

        sent(client, "getAlbumList2", client.albumSongListClient.getAlbumList2(SPECIAL, 10, 0, null, null))
            .encodedValue("type", SPECIAL)
    }

    // ---- Legacy mode on every operation ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun everyListOperationInLegacyModeSendsThePasswordAndNoTokenOrSalt() {
        val client = subsonic.client(lowSecurity = true)
        val lists = client.albumSongListClient
        val calls: List<Triple<String, () -> Call<ApiResponse>, List<String>>> = listOf(
            Triple("getAlbumList", { lists.getAlbumList("newest", 5, 0) }, listOf("type", "size", "offset")), // never called
            Triple("getAlbumList2", { lists.getAlbumList2("byYear", 5, 0, 1990, 1999) }, listOf("type", "size", "offset", "fromYear", "toYear")),
            Triple("getRandomSongs", { lists.getRandomSongs(5, 1990, 1999) }, listOf("size", "fromYear", "toYear")),
            Triple("getRandomSongs", { lists.getRandomSongs(5, 1990, 1999, "Rock") }, listOf("size", "fromYear", "toYear", "genre")),
            Triple("getSongsByGenre", { lists.getSongsByGenre("Rock", 5, 0) }, listOf("genre", "count", "offset")),
            Triple("getNowPlaying", { lists.getNowPlaying() }, emptyList()), // never called
            Triple("getStarred", { lists.getStarred() }, emptyList()), // never called
            Triple("getStarred2", { lists.getStarred2() }, emptyList()),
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
        /** The operations of `AlbumSongListService` (getRandomSongs has two declarations). */
        val OPERATIONS = listOf(
            "getAlbumList", "getAlbumList2", "getRandomSongs", "getSongsByGenre", "getNowPlaying",
            "getStarred", "getStarred2",
        )

        /** `u`, `v`, `c`, `f` and the token pair. */
        val TOKEN_COMMON = arrayOf("u", "v", "c", "f", "t", "s")

        /** `u`, `v`, `c`, `f` and the password. */
        val LEGACY_COMMON = arrayOf("u", "v", "c", "f", "p")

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
            origin = "ListsRequestTest",
        )
    }
}
