package com.gesaracino.cithara.subsonic.contract

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.AlbumInfo
import com.gesaracino.cithara.subsonic.models.AlbumList
import com.gesaracino.cithara.subsonic.models.AlbumList2
import com.gesaracino.cithara.subsonic.models.AlbumWithSongsID3
import com.gesaracino.cithara.subsonic.models.ArtistInfo
import com.gesaracino.cithara.subsonic.models.ArtistInfo2
import com.gesaracino.cithara.subsonic.models.ArtistWithAlbumsID3
import com.gesaracino.cithara.subsonic.models.ArtistsID3
import com.gesaracino.cithara.subsonic.models.Bookmarks
import com.gesaracino.cithara.subsonic.models.BookmarksDeserializer
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Directory
import com.gesaracino.cithara.subsonic.models.Genres
import com.gesaracino.cithara.subsonic.models.Indexes
import com.gesaracino.cithara.subsonic.models.InternetRadioStations
import com.gesaracino.cithara.subsonic.models.License
import com.gesaracino.cithara.subsonic.models.Lyrics
import com.gesaracino.cithara.subsonic.models.LyricsList
import com.gesaracino.cithara.subsonic.models.MusicFolders
import com.gesaracino.cithara.subsonic.models.NewestPodcasts
import com.gesaracino.cithara.subsonic.models.NowPlaying
import com.gesaracino.cithara.subsonic.models.OpenSubsonicExtension
import com.gesaracino.cithara.subsonic.models.PlayQueue
import com.gesaracino.cithara.subsonic.models.PlaylistWithSongs
import com.gesaracino.cithara.subsonic.models.Playlists
import com.gesaracino.cithara.subsonic.models.Podcasts
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.models.ScanStatus
import com.gesaracino.cithara.subsonic.models.SearchResult
import com.gesaracino.cithara.subsonic.models.SearchResult2
import com.gesaracino.cithara.subsonic.models.SearchResult3
import com.gesaracino.cithara.subsonic.models.Shares
import com.gesaracino.cithara.subsonic.models.SimilarSongs
import com.gesaracino.cithara.subsonic.models.SimilarSongs2
import com.gesaracino.cithara.subsonic.models.Songs
import com.gesaracino.cithara.subsonic.models.Starred
import com.gesaracino.cithara.subsonic.models.Starred2
import com.gesaracino.cithara.subsonic.models.SubsonicResponse
import com.gesaracino.cithara.subsonic.models.TopSongs
import com.gesaracino.cithara.subsonic.models.VideoInfo
import com.gesaracino.cithara.subsonic.models.Videos
import com.gesaracino.cithara.subsonic.utils.EmptyDateTypeAdapter
import com.gesaracino.cithara.subsonic.utils.JsonMembersAdapterFactory
import com.gesaracino.cithara.testutil.subsonic.Fixture
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.File
import java.util.Date

/** JUnit's `fail` returns Unit; this one returns Nothing, so it can end an `?:` branch. */
private fun fail(message: String): Nothing = throw AssertionError(message)

/**
 * TEST-013: every fixture under `app/src/test/resources/subsonic/` parses with the model of its
 * operation, or fails in the way the fixture declares. Adding a fixture file adds two test cases
 * (named by the fixture's path) without a code change; the format is in
 * `app/src/test/resources/subsonic/README.md`, section "The parse-all test".
 *
 * For each fixture [fixtureParsesWithTheModelOfItsOperation]:
 * - reads `response.body` through [ApiResponse] with the Gson of `RetrofitClient`;
 * - requires the `subsonic-response` wrapper and a `status` of `ok` or `failed`;
 * - for `ok`, requires the payload of the operation's model (see [OPERATIONS]), unless the
 *   operation has none or the servers may leave it out;
 * - for `failed`, requires the `error.code` to parse;
 * - skips a binary fixture (`response.binary`), with the reason;
 * - treats `metadata.expected` = `parse-failure, <id>` as a declared failure: the parse must fail,
 *   and the test fails when it no longer does (the cause is fixed: remove the declaration).
 *
 * An operation without an entry in [OPERATIONS] fails, so a new fixture forces a mapping.
 * [fixtureHoldsNoCredential] is the credential scan of AT-07.
 */
@RunWith(Parameterized::class)
class ParseAllFixturesTest(private val path: String) {

    @Test
    @SpecRequirement("SUB-RESP-001", "SUB-RESP-002")
    fun fixtureParsesWithTheModelOfItsOperation() {
        val fixture = FixtureLoader.load(path)
        val operation = fixture.metadata.operation
        val mapping = OPERATIONS[operation] ?: fail(
            "$path: operation '$operation' has no model in ParseAllFixturesTest.OPERATIONS; " +
                "add it with the model its answer is read into (known: ${OPERATIONS.keys.sorted().joinToString()})",
        )

        fixture.response.binary?.let {
            assumeTrue("$path: binary answer (first bytes and SHA-256 only), nothing to parse as JSON", false)
        }

        val declared = declaredFailure(fixture)
        val text = fixture.response.body.utf8()
        if (declared != null) {
            val failure = parseFailure(text)
            assertNotNull(
                "$path declares 'parse-failure, $declared' but now parses: the cause ($declared) is fixed, " +
                    "remove the declaration from metadata.expected",
                failure,
            )
            // JUnit keeps this in the test report; the message names a JSON path, never a value.
            println("$path: declared parse failure ($declared): ${failure!!.javaClass.simpleName}: ${failure.message}")
            return
        }

        if (mapping.presence == Presence.MEDIA && !looksLikeJson(text)) {
            assumeTrue("$path: media answer that is not JSON (an XML or text error), read by the media tests", false)
        }

        if (!looksLikeJson(text) && fixture.request.query["f"] != listOf("json")) {
            assumeTrue("$path: the answer to a request without f=json is XML, and Cithara always sends f=json", false)
        }
        if (!looksLikeJson(text) && fixture.response.status !in 200..299) {
            assumeTrue("$path: an HTTP ${fixture.response.status} refusal of the web server (HTML or text), not a Subsonic answer", false)
        }

        val response = try {
            GSON.fromJson(text, ApiResponse::class.java)
        } catch (e: JsonParseException) {
            fail("$path does not parse as ${mapping.describe()}: ${e.javaClass.simpleName}: ${e.message}")
        }
        assertNotNull("$path: the body is empty, not a subsonic-response", response)

        val wrapper = (JsonParser.parseString(text) as? JsonObject)?.get("subsonic-response")
        assertTrue("$path: the body has no 'subsonic-response' object", wrapper is JsonObject)
        val subsonic = response.subsonicResponse
        when (subsonic.status) {
            ResponseStatus.OK -> assertOk(path, mapping, subsonic)
            ResponseStatus.FAILED -> assertNotNull("$path: a failed answer without an error code", subsonic.error?.code)
            else -> fail("$path: status must be 'ok' or 'failed' (the wrapper's status is ${quote(subsonic.status)})")
        }
    }

    @Test
    fun fixtureHoldsNoCredential() {
        val fixture = FixtureLoader.load(path)
        val violations = CredentialScan.scan(fixture)
        assertTrue("$path holds what looks like a credential (values are never printed): $violations", violations.isEmpty())
    }

    private fun assertOk(path: String, mapping: OperationModel, subsonic: SubsonicResponse) {
        if (mapping.presence != Presence.REQUIRED) return
        assertNotNull("$path: an ok answer without its payload (${mapping.describe()})", mapping.payload(subsonic))
    }

    private fun quote(value: String?) = if (value == null) "missing" else "'$value'"

    companion object {
        /** The parse failure a fixture declares: `parse-failure, <id>` (or `parse-failure, finding F-xx`). */
        private val DECLARATION = Regex("^parse-failure,\\s+(?:finding\\s+)?([A-Z]{1,3}-[0-9]+)\\b.*", RegexOption.DOT_MATCHES_ALL)

        /** The same type adapters and leniency as the init block of `RetrofitClient` (which needs an App). */
        private val GSON: Gson = GsonBuilder()
            .registerTypeAdapter(Date::class.java, EmptyDateTypeAdapter())
            .registerTypeAdapter(Bookmarks::class.java, BookmarksDeserializer())
            .registerTypeAdapterFactory(JsonMembersAdapterFactory())
            .setLenient()
            .create()

        /** The fixture's declared failure id, null when it declares none; a malformed declaration fails. */
        private fun declaredFailure(fixture: Fixture): String? {
            val expected = fixture.metadata.expected.trim()
            if (!expected.startsWith("parse-failure")) return null
            return DECLARATION.matchEntire(expected)?.groupValues?.get(1)
                ?: fail(
                    "${fixture.origin}: metadata.expected starts with 'parse-failure' but is not " +
                        "'parse-failure, <finding or follow-up id>' (for example 'parse-failure, FU-35')",
                )
        }

        private fun parseFailure(text: String): JsonParseException? = try {
            val parsed = GSON.fromJson(text, ApiResponse::class.java)
            if (parsed == null) JsonParseException("empty body") else null
        } catch (e: JsonParseException) {
            e
        }

        private fun looksLikeJson(text: String) = text.trimStart().startsWith("{")

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun fixtures(): List<Array<Any>> = FixtureTree.paths().map { arrayOf<Any>(it) }

        /** How an `ok` answer carries the payload of its operation. */
        enum class Presence {
            /** The element is always there (it may be empty). */
            REQUIRED,

            /** Servers differ: it may be absent; when present it is read into the model. */
            OPTIONAL,

            /** The answer carries no payload: `status` is all there is. */
            NONE,

            /** A stream, download or cover: the answer is binary; only an error answer is JSON. */
            MEDIA,
        }

        /** The model an operation is answered with: its name, the payload it is read from and whether it must be there. */
        class OperationModel(val model: Class<*>?, val presence: Presence, val payload: (SubsonicResponse) -> Any? = { null }) {
            fun describe(): String = model?.simpleName ?: "no payload"
        }

        private fun required(model: Class<*>, payload: (SubsonicResponse) -> Any?) = OperationModel(model, Presence.REQUIRED, payload)
        private fun optional(model: Class<*>, payload: (SubsonicResponse) -> Any?) = OperationModel(model, Presence.OPTIONAL, payload)
        private val NO_PAYLOAD = OperationModel(null, Presence.NONE)
        private val MEDIA = OperationModel(null, Presence.MEDIA)

        /**
         * Operation to model: every operation the app's API interfaces declare (`subsonic/api/`),
         * plus the cover, avatar and HLS media operations. Keyed by `metadata.operation`; the
         * payload is the property of `SubsonicResponse` that the operation fills. A new
         * operation (an extension, a new endpoint) needs its entry here before its fixture passes.
         */
        val OPERATIONS: Map<String, OperationModel> = mapOf(
            // System
            "ping" to NO_PAYLOAD,
            // PROTO-001: an operation name that no server has; every answer is an error (the fixtures `unsupported-unknown-operation`)
            "getNoSuchOperation" to NO_PAYLOAD,
            // EXT-008: the transcoding extension is not used by the app; its measured answers (`ext008-*`) are read as an envelope only
            "getTranscodeDecision" to NO_PAYLOAD,
            "getTranscodeStream" to MEDIA,
            "getLicense" to required(License::class.java) { it.license },
            "getOpenSubsonicExtensions" to required(OpenSubsonicExtension::class.java) { it.openSubsonicExtensions },
            // Browsing
            "getMusicFolders" to required(MusicFolders::class.java) { it.musicFolders },
            "getIndexes" to required(Indexes::class.java) { it.indexes },
            "getMusicDirectory" to required(Directory::class.java) { it.directory },
            "getGenres" to required(Genres::class.java) { it.genres },
            "getArtists" to required(ArtistsID3::class.java) { it.artists },
            "getArtist" to required(ArtistWithAlbumsID3::class.java) { it.artist },
            "getAlbum" to required(AlbumWithSongsID3::class.java) { it.album },
            "getSong" to required(Child::class.java) { it.song },
            "getVideos" to required(Videos::class.java) { it.videos },
            "getVideoInfo" to required(VideoInfo::class.java) { it.videoInfo },
            "getArtistInfo" to required(ArtistInfo::class.java) { it.artistInfo },
            "getArtistInfo2" to required(ArtistInfo2::class.java) { it.artistInfo2 },
            "getAlbumInfo" to required(AlbumInfo::class.java) { it.albumInfo },
            "getAlbumInfo2" to required(AlbumInfo::class.java) { it.albumInfo },
            // Gonic answers ok with no payload when it has no similar-songs source (no Last.fm key)
            "getSimilarSongs" to optional(SimilarSongs::class.java) { it.similarSongs },
            "getSimilarSongs2" to optional(SimilarSongs2::class.java) { it.similarSongs2 },
            "getTopSongs" to required(TopSongs::class.java) { it.topSongs },
            // Album and song lists
            "getAlbumList" to required(AlbumList::class.java) { it.albumList },
            "getAlbumList2" to required(AlbumList2::class.java) { it.albumList2 },
            "getRandomSongs" to required(Songs::class.java) { it.randomSongs },
            "getSongsByGenre" to required(Songs::class.java) { it.songsByGenre },
            "getNowPlaying" to required(NowPlaying::class.java) { it.nowPlaying },
            "getStarred" to required(Starred::class.java) { it.starred },
            "getStarred2" to required(Starred2::class.java) { it.starred2 },
            // Searching
            "search" to required(SearchResult::class.java) { it.searchResult },
            "search2" to required(SearchResult2::class.java) { it.searchResult2 },
            "search3" to required(SearchResult3::class.java) { it.searchResult3 },
            // Playlists (createPlaylist answers with the playlist from Subsonic 1.14, with nothing before)
            "getPlaylists" to required(Playlists::class.java) { it.playlists },
            "getPlaylist" to required(PlaylistWithSongs::class.java) { it.playlist },
            "createPlaylist" to optional(PlaylistWithSongs::class.java) { it.playlist },
            "updatePlaylist" to NO_PAYLOAD,
            "deletePlaylist" to NO_PAYLOAD,
            // Annotation
            "star" to NO_PAYLOAD,
            "unstar" to NO_PAYLOAD,
            "setRating" to NO_PAYLOAD,
            "scrobble" to NO_PAYLOAD,
            // Bookmarks and play queue (getPlayQueue: a queue that was never saved has no element)
            "getBookmarks" to required(Bookmarks::class.java) { it.bookmarks },
            "createBookmark" to NO_PAYLOAD,
            "deleteBookmark" to NO_PAYLOAD,
            "getPlayQueue" to optional(PlayQueue::class.java) { it.playQueue },
            "savePlayQueue" to NO_PAYLOAD,
            // Sharing (createShare answers with the shares from Subsonic 1.6, not every server does)
            "getShares" to required(Shares::class.java) { it.shares },
            "createShare" to optional(Shares::class.java) { it.shares },
            "updateShare" to NO_PAYLOAD,
            "deleteShare" to NO_PAYLOAD,
            // Internet radio
            "getInternetRadioStations" to required(InternetRadioStations::class.java) { it.internetRadioStations },
            "createInternetRadioStation" to NO_PAYLOAD,
            "updateInternetRadioStation" to NO_PAYLOAD,
            "deleteInternetRadioStation" to NO_PAYLOAD,
            // Podcasts
            "getPodcasts" to required(Podcasts::class.java) { it.podcasts },
            "getNewestPodcasts" to required(NewestPodcasts::class.java) { it.newestPodcasts },
            "refreshPodcasts" to NO_PAYLOAD,
            "createPodcastChannel" to NO_PAYLOAD,
            "deletePodcastChannel" to NO_PAYLOAD,
            "deletePodcastEpisode" to NO_PAYLOAD,
            "downloadPodcastEpisode" to NO_PAYLOAD,
            // Library scanning
            "startScan" to required(ScanStatus::class.java) { it.scanStatus },
            "getScanStatus" to required(ScanStatus::class.java) { it.scanStatus },
            // Lyrics
            // LMS and Ampache answer ok with no `lyrics` element when the song has none (Ampache: for every song)
            "getLyrics" to optional(Lyrics::class.java) { it.lyrics },
            "getLyricsBySongId" to required(LyricsList::class.java) { it.lyricsList },
            // Media: binary answers are skipped, an error answer is checked
            "stream" to MEDIA,
            "download" to MEDIA,
            "getCoverArt" to MEDIA,
            "getAvatar" to MEDIA,
            "hls" to MEDIA,
            // The probe of the "unknown operation" case (INTEG-032): the answer is an error envelope
            "itI032NoSuchOperation" to NO_PAYLOAD,
        )
    }
}

/**
 * The checks over the whole tree that no single fixture can make: that there are fixtures, that
 * every operation with a fixture has a model, that a recording replaced its source-derived
 * stand-in, and that the credential scan itself detects what it should.
 */
class ParseAllFixturesTreeTest {

    @Test
    fun theTreeHoldsFixtures() {
        val paths = FixtureTree.paths()
        assertTrue("no fixture found under the classpath folder '${FixtureLoader.ROOT}'", paths.isNotEmpty())
        assertTrue("loader-test-* folders must be skipped", paths.none { it.startsWith("loader-test-") })
        println("ParseAllFixturesTest found ${paths.size} fixtures")
    }

    @Test
    fun everyOperationWithAFixtureHasAModel() {
        val unmapped = FixtureTree.paths()
            .mapNotNull { path -> runCatching { FixtureLoader.load(path).metadata.operation }.getOrNull() }
            .filter { it !in ParseAllFixturesTest.OPERATIONS }
            .toSortedSet()
        assertTrue("operations with a fixture and no model in ParseAllFixturesTest.OPERATIONS: $unmapped", unmapped.isEmpty())
    }

    /** `API_TEST_COVERAGE_PLAN.md` section 11: a source-derived fixture never stays once a recording exists. */
    @Test
    fun noSourceDerivedFixtureStaysOnceARecordingExists() {
        val fixtures = FixtureTree.paths().mapNotNull { runCatching { FixtureLoader.load(it) }.getOrNull() }
        fun key(f: Fixture) = Triple(f.metadata.server, f.metadata.operation, f.metadata.scenario)
        val recorded = fixtures.filter { it.metadata.source == Fixture.Source.RECORDED }.map(::key).toSet()
        val stale = fixtures.filter { it.metadata.source == Fixture.Source.SOURCE_DERIVED && key(it) in recorded }.map { it.origin }
        assertTrue("source-derived fixtures replaced by a recording of the same scenario, delete them: $stale", stale.isEmpty())
    }

    @Test
    fun theCredentialScanFlagsCredentialShapes() {
        // Made-up values; each sample must be flagged, and its value must not be echoed.
        val jwtLike = listOf("eyJ" + "hbGciOiJIUzI1NiJ9", "eyJ" + "zdWIiOiJ0ZXN0In0", "c2lnbmF0dXJlLXNhbXBsZQ").joinToString(".")
        val samples = mapOf(
            "json password" to """{"subsonic-response":{"user":{"password":"hunter2"}}}""",
            "json token" to """{"token":"0123456789abcdef0123456789abcdef"}""",
            "json api key" to """{"apiKey":"abcdef"}""",
            "xml salt" to """<user salt="abcdef"/>""",
            "token in a url" to """{"url":"https://host.invalid/rest/stream?id=1&u=x&t=0123456789abcdef0123456789abcdef&s=abc"}""",
            "password in a url" to """{"url":"https://host.invalid/rest/stream?id=1&p=hunter2"}""",
            "jwt" to """{"note":"$jwtLike"}""",
            "bearer" to """{"note":"Authorization: Bearer abcdefghijklmnopqrstuvwxyz"}""",
            "test password" to """{"note":"sesame"}""",
        )
        for ((name, body) in samples) {
            val violations = CredentialScan.scanText(body)
            assertTrue("the scan did not flag a sample: $name", violations.isNotEmpty())
            for (v in violations) assertTrue("a violation echoes a value ($name)", "hunter2" !in v && "abcdef0123" !in v)
        }
        val clean = listOf(
            """{"password":"{{password}}","token":"","salt":null,"tokenInfo":{},"title":"Salt: the token"}""",
            """{"url":"https://host.invalid/rest/stream?id=1&u={{u}}&t={{t}}&s={{s}}"}""",
            """{"note":"a password-protected share"}""",
        )
        for (body in clean) assertEquals("a clean sample was flagged: $body", emptyList<String>(), CredentialScan.scanText(body))
    }
}

/** The fixture files of the classpath folder `subsonic/`, as paths relative to it. */
internal object FixtureTree {
    private const val LOADER_TEST_PREFIX = "loader-test-"

    fun paths(): List<String> {
        val roots = FixtureLoader::class.java.classLoader!!.getResources(FixtureLoader.ROOT).toList()
        check(roots.isNotEmpty()) { "the classpath has no '${FixtureLoader.ROOT}' folder" }
        return roots.flatMap { url ->
            check(url.protocol == "file") { "the fixture folder is not a directory on disk: ${url.protocol}" }
            fixturePaths(File(url.toURI()))
        }.distinct().sorted()
    }

    private fun fixturePaths(root: File): List<String> {
        val jsonFiles = root.walkTopDown()
            .filter { it.isFile && it.extension == "json" }
            .filterNot { it.relativeTo(root).invariantSeparatorsPath.startsWith(LOADER_TEST_PREFIX) }
            .toList()
        // A long answer lives in a body file next to its fixture: it is not a fixture itself.
        val bodyFiles = jsonFiles.mapNotNull { file ->
            val name = runCatching {
                (JsonParser.parseString(file.readText()) as? JsonObject)
                    ?.getAsJsonObject("response")?.get("bodyFile")?.takeIf(JsonElement::isJsonPrimitive)?.asString
            }.getOrNull()
            name?.let { File(file.parentFile, it).canonicalFile }
        }.toSet()
        return jsonFiles
            .filterNot { it.canonicalFile in bodyFiles }
            .map { it.relativeTo(root).invariantSeparatorsPath }
    }
}

/**
 * AT-07: no value that looks like a real token or password outside the placeholders (`{{name}}`).
 * The loader already refuses a credential in the request and in the credential headers; this scan
 * adds the answer's body, the other headers, and credential-shaped text anywhere. A violation names
 * where it is and which rule it broke, never the value.
 */
internal object CredentialScan {
    private val PLACEHOLDER = Regex("\\{\\{[A-Za-z0-9_-]+}}")
    private const val NAMES = "password|passwd|pwd|token|secret|salt|api_?key|access_?token|authorization|jwt|session_?id"
    private val CREDENTIAL_NAMES = Regex("(?i)^($NAMES)$")
    private val HEADER_NAMES = Regex("(?i)authorization|cookie|token|api-?key|secret|password")

    /** `"password": "value"` in JSON. */
    private val JSON_PAIR = Regex("(?i)\"($NAMES)\"\\s*:\\s*\"([^\"]*)\"")

    /** `password="value"` in XML. */
    private val XML_ATTRIBUTE = Regex("(?i)\\b($NAMES)=\"([^\"]*)\"")

    /** A token (32 hex digits), a password, an API key or a secret in the query of a URL. */
    private val URL_TOKEN = Regex("(?i)(?:[?&;]|&amp;)(t)=([0-9a-f]{32})(?![0-9a-f])")
    private val URL_PARAMETER = Regex("(?i)(?:[?&;]|&amp;)(p|apiKey|password|token|secret)=([^&\"'\\s<]+)")

    private val JWT = Regex("eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]*")
    private val AUTH_SCHEME = Regex("(?i)\\b(?:bearer|basic)\\s+[A-Za-z0-9+/=._-]{16,}")

    /** The password the tests sign in with (`SubsonicClientRule.DEFAULT_PASSWORD`). */
    private val TEST_PASSWORDS = listOf("sesame")

    fun scan(fixture: Fixture): List<String> {
        val violations = ArrayList<String>()
        for ((where, parameters) in listOf("request.query" to fixture.request.query, "request.form" to fixture.request.form)) {
            for ((name, values) in parameters) {
                if (!CREDENTIAL_NAMES.matches(name) && !Fixture.isCredentialParameter(name)) continue
                if (values.any { !isPlaceholder(it) }) violations += "$where.$name is not a placeholder"
                if (Fixture.isCredentialParameter(name) && values.any { !Fixture.isPlaceholder(name, it) }) {
                    violations += "$where.$name is not its own placeholder {{$name}}"
                }
            }
            violations += scanText(parameters.values.flatten().joinToString("\n"), where)
        }
        for ((name, value) in fixture.response.headers) {
            if (HEADER_NAMES.containsMatchIn(name) && !isPlaceholder(value)) violations += "response.headers.$name is not a placeholder"
            violations += scanText(value, "response.headers.$name")
        }
        violations += scanText(fixture.response.body.utf8(), "response.body")
        return violations
    }

    fun scanText(text: String, where: String = "text"): List<String> {
        val violations = ArrayList<String>()
        for (regex in listOf(JSON_PAIR, XML_ATTRIBUTE)) {
            for (match in regex.findAll(text)) {
                val value = match.groupValues[2]
                if (value.isNotEmpty() && !isPlaceholder(value)) violations += "$where: a '${match.groupValues[1].lowercase()}' field holds a value"
            }
        }
        for (regex in listOf(URL_TOKEN, URL_PARAMETER)) {
            for (match in regex.findAll(text)) {
                if (!isPlaceholder(match.groupValues[2])) violations += "$where: a URL carries a '${match.groupValues[1]}' parameter value"
            }
        }
        if (JWT.containsMatchIn(text)) violations += "$where: holds a JSON web token"
        if (AUTH_SCHEME.containsMatchIn(text)) violations += "$where: holds a Bearer or Basic credential"
        for (password in TEST_PASSWORDS) {
            if (Regex("(?i)\\b${Regex.escape(password)}\\b").containsMatchIn(text)) violations += "$where: holds the test password"
        }
        return violations
    }

    private fun isPlaceholder(value: String) = PLACEHOLDER.matches(value)
}
