package com.gesaracino.cithara.subsonic.protocol

import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.contract.FixtureTree
import com.gesaracino.cithara.subsonic.models.Bookmarks
import com.gesaracino.cithara.subsonic.models.BookmarksDeserializer
import com.gesaracino.cithara.subsonic.utils.EmptyDateTypeAdapter
import com.gesaracino.cithara.testutil.subsonic.Fixture
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.google.gson.GsonBuilder
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.Date

/**
 * PROTO-001: the answers that the five live servers gave to an operation they lack (and to the two controls) are
 * replayed through [ApiOutcomeClassifier], so the classes are tested against what the servers said, not against what
 * the source reading expected. The fixtures are the `unsupported*.json` of every `<server>-<version>` folder, those of
 * PROTO-001 (`unsupported-<group>`, `unsupported-unknown-operation`, `unsupported-control-*`) and the earlier ones
 * (`unsupported`, `quirk-unsupported-share`, and the specification's `error-mechanism-unsupported`).
 *
 * The expected class of each fixture is the table [EXPECTED] below, written from the matrix and the evidence notes, never
 * read from the fixture's own metadata (its `expected` text is a hand-written note and says nothing the test could
 * check). Two tests keep the table and the folders in step: a new `unsupported*` fixture without a row fails, and so does
 * a row without a fixture.
 *
 * No answer says "not supported": each is the ordinary failure its status or code gives.
 * - HTTP 501, 410 or 404 without a Subsonic answer: that status;
 * - error 0 "Not implemented", "Unknown API method", "Requested action X is not supported", "Error creating
 *   response.": a server error 0;
 * - Gonic's error 70 "view not found": not found, as an unknown id is;
 * - Ampache's `startScan` is a stub: it answers `ok`;
 * - the controls: a missing required parameter is error 10 and an unknown but well-formed id is error 70;
 * - the specification's `error-mechanism-unsupported` is about an unsupported sign-in mechanism (error 42).
 */
class UnsupportedOperationContractTest {

    private val classifier = ApiOutcomeClassifier.DEFAULT

    @Test
    @SpecRequirement("SUB-ERR-003")
    fun everyRecordedAnswerGivesTheClassTheTableSays() {
        val wrong = ArrayList<String>()
        for ((path, expected) in EXPECTED) {
            val outcome = classify(FixtureLoader.load(path), classifier)
            if (classOf(outcome) != expected) wrong += "$path: $outcome, expected $expected"
        }
        assertTrue("answers classified otherwise than the table says:\n" + wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test
    @SpecRequirement("SUB-ERR-003")
    fun everyUnsupportedFixtureHasARowInTheTable() {
        val missing = unsupportedFixturePaths() - EXPECTED.keys
        assertTrue(
            "unsupported fixtures with no row in EXPECTED (add the class the answer must have):\n" + missing.sorted().joinToString("\n"),
            missing.isEmpty(),
        )
    }

    @Test
    @SpecRequirement("SUB-ERR-003")
    fun everyRowOfTheTableHasAFixture() {
        val stale = EXPECTED.keys - unsupportedFixturePaths()
        assertTrue("rows of EXPECTED without a fixture:\n" + stale.sorted().joinToString("\n"), stale.isEmpty())
    }

    @Test
    @SpecRequirement("SUB-ERR-003")
    fun everyServerIsCoveredByEveryKindOfAnswer() {
        val servers = listOf("navidrome-0.64.2", "gonic-0.23.0", "lms-3.82.0", "ampache-8.4.0", "nextcloud-music-3.3.1")
        for (server in servers) {
            val rows = EXPECTED.filterKeys { it.startsWith("$server/") }
            assertTrue("$server: an unknown operation name", rows.keys.any { it.contains("/getNoSuchOperation/") })
            assertTrue("$server: the missing-parameter control", rows.any { it.key.endsWith("/unsupported-control-missing-parameter.json") && it.value == Class.MISSING_PARAMETER })
            assertTrue("$server: the unknown-id control", rows.any { it.key.endsWith("/unsupported-control-unknown-id.json") && it.value == Class.NOT_FOUND })
            assertTrue("$server: an operation it lacks", rows.any { "control" !in it.key })
        }
    }

    /** Each fixture asked for the operation of its folder (the loader checks the metadata; the request path is checked here). */
    @Test
    @SpecRequirement("SUB-ERR-003")
    fun everyFixtureIsTheAnswerToTheOperationOfItsFolder() {
        for (path in EXPECTED.keys) {
            val fixture = FixtureLoader.load(path)
            // Nextcloud Music's address has a path of its own in front of /rest/.
            assertTrue("$path: ${fixture.request.path}", fixture.request.path.endsWith("/rest/${fixture.metadata.operation}"))
            assertEquals(path, fixture.metadata.operation, path.split('/')[1])
        }
    }

    private fun classOf(outcome: ApiOutcome): Class? = when {
        outcome == ApiOutcome.Ok -> Class.OK
        outcome == ApiOutcome.MissingParameter -> Class.MISSING_PARAMETER
        outcome == ApiOutcome.NotFound -> Class.NOT_FOUND
        outcome == ApiOutcome.MethodRefused(42) -> Class.METHOD_REFUSED
        outcome == ApiOutcome.Http(404) -> Class.HTTP_404
        outcome == ApiOutcome.Http(410) -> Class.HTTP_410
        outcome == ApiOutcome.Http(501) -> Class.HTTP_501
        outcome is ApiOutcome.ServerError && outcome.code == 0 -> Class.ERROR_0
        else -> null
    }

    private enum class Class { OK, MISSING_PARAMETER, NOT_FOUND, METHOD_REFUSED, HTTP_404, HTTP_410, HTTP_501, ERROR_0 }

    // ---- replay ----------------------------------------------------------------------------------------------

    /**
     * The outcome Cithara gives the recorded answer: a Retrofit answer built the way Retrofit builds it (the production
     * Gson settings for a 2xx body, the error body for any other status) and handed to [classifier], the call that every
     * production repository makes. A 2xx body that the converter cannot read (a text answer) is the exception the
     * classifier is given instead, as in production.
     */
    private fun classify(fixture: Fixture, classifier: ApiOutcomeClassifier): ApiOutcome {
        val status = fixture.response.status
        val type = fixture.response.headers.firstOrNull { it.first.equals("Content-Type", ignoreCase = true) }?.second?.toMediaTypeOrNull()
        val body = fixture.response.body.toByteArray().toResponseBody(type)
        if (status !in 200..299) return classifier.classify(Response.error<ApiResponse>(status, body))
        return try {
            classifier.classify(Response.success(converter.convert(body)!!))
        } catch (e: Exception) {
            classifier.classify(e)
        }
    }

    private fun unsupportedFixturePaths(): Set<String> = FixtureTree.paths()
        .filter { it.substringAfterLast('/').contains("unsupported") }
        .toSet()

    companion object {
        /** The converter of `RetrofitClient`: its Gson settings (lenient, the empty-date adapter, the bookmarks reader). */
        private val converter = Retrofit.Builder()
            .baseUrl("http://localhost/")
            .addConverterFactory(
                GsonConverterFactory.create(
                    GsonBuilder()
                        .registerTypeAdapter(Date::class.java, EmptyDateTypeAdapter())
                        .registerTypeAdapter(Bookmarks::class.java, BookmarksDeserializer())
                        .setLenient()
                        .create(),
                ),
            )
            .build()
            .responseBodyConverter<ApiResponse>(ApiResponse::class.java, emptyArray())

        private const val NAVIDROME = "navidrome-0.64.2"
        private const val GONIC = "gonic-0.23.0"
        private const val LMS = "lms-3.82.0"
        private const val AMPACHE = "ampache-8.4.0"
        private const val NEXTCLOUD = "nextcloud-music-3.3.1"

        private val RADIO = listOf("getInternetRadioStations", "createInternetRadioStation", "updateInternetRadioStation", "deleteInternetRadioStation")
        private val SHARES = listOf("getShares", "createShare", "updateShare", "deleteShare")
        private val VIDEOS = listOf("getVideos", "getVideoInfo")

        /**
         * The class of each answer, by fixture path under `app/src/test/resources/subsonic/`. Written from the matrix
         * (`SERVER_COMPATIBILITY_MATRIX.md`, rows marked UNSUPPORTED), the evidence notes and the INTEG-020 to INTEG-026
         * measurements, not from the fixtures' metadata.
         */
        private val EXPECTED: Map<String, Class> = buildMap {
            fun put(server: String, operations: List<String>, scenario: String, outcome: Class) {
                for (operation in operations) {
                    val path = "$server/$operation/$scenario.json"
                    check(this@buildMap.put(path, outcome) == null) { "the row $path is written twice" }
                }
            }
            val missingParameter = Class.MISSING_PARAMETER
            val unknownId = Class.NOT_FOUND

            // Navidrome: HTTP 501 text/plain for the podcast operations (after authentication); HTTP 410 text/plain for
            // the operations it will never implement; HTTP 404 text/plain for a name it has no route for.
            val navidromePodcasts = listOf(
                "getPodcasts", "getNewestPodcasts", "createPodcastChannel", "deletePodcastChannel",
                "deletePodcastEpisode", "downloadPodcastEpisode",
            )
            put(NAVIDROME, navidromePodcasts, "unsupported", Class.HTTP_501)
            put(NAVIDROME, navidromePodcasts + "refreshPodcasts", "unsupported-podcast", Class.HTTP_501)
            put(NAVIDROME, VIDEOS, "unsupported-video", Class.HTTP_410)
            put(NAVIDROME, listOf("getNoSuchOperation"), "unsupported-unknown-operation", Class.HTTP_404)

            // Gonic: no shares; HTTP 200, error 70 "view not found", also for videos and for a name it does not know.
            put(GONIC, SHARES, "unsupported", Class.NOT_FOUND)
            put(GONIC, SHARES, "quirk-unsupported-share", Class.NOT_FOUND)
            put(GONIC, SHARES, "unsupported-share", Class.NOT_FOUND)
            put(GONIC, VIDEOS, "unsupported-video", Class.NOT_FOUND)
            put(GONIC, listOf("getNoSuchOperation"), "unsupported-unknown-operation", Class.NOT_FOUND)

            // LMS: no radio, no shares, no videos; HTTP 200, error 0 "Not implemented" or "Unknown API method".
            put(LMS, RADIO + SHARES, "unsupported", Class.ERROR_0)
            put(LMS, RADIO, "unsupported-radio", Class.ERROR_0)
            put(LMS, SHARES, "unsupported-share", Class.ERROR_0)
            put(LMS, VIDEOS, "unsupported-video", Class.ERROR_0)
            put(LMS, listOf("getNoSuchOperation"), "unsupported-unknown-operation", Class.ERROR_0)

            // Ampache: startScan is a stub (ok, nothing started); an unknown name is error 0 "Error creating response.",
            // and so is getSimilarSongs2 of a real song while `show_similar` is off.
            put(AMPACHE, listOf("startScan"), "unsupported", Class.OK)
            put(AMPACHE, listOf("startScan"), "unsupported-scan", Class.OK)
            put(AMPACHE, listOf("getNoSuchOperation"), "unsupported-unknown-operation", Class.ERROR_0)
            put(AMPACHE, listOf("getSimilarSongs2"), "unsupported-similar-songs-off", Class.ERROR_0)

            // Nextcloud Music: no shares, no episode delete or download, no scan, no getVideoInfo; HTTP 200, error 0
            // "Requested action X is not supported".
            val nextcloudPodcasts = listOf("deletePodcastEpisode", "downloadPodcastEpisode")
            put(NEXTCLOUD, SHARES, "unsupported", Class.ERROR_0)
            put(NEXTCLOUD, SHARES, "unsupported-share", Class.ERROR_0)
            put(NEXTCLOUD, nextcloudPodcasts, "unsupported", Class.ERROR_0)
            put(NEXTCLOUD, nextcloudPodcasts, "unsupported-podcast", Class.ERROR_0)
            put(NEXTCLOUD, listOf("startScan"), "unsupported", Class.ERROR_0)
            put(NEXTCLOUD, listOf("startScan"), "unsupported-scan", Class.ERROR_0)
            put(NEXTCLOUD, listOf("getVideoInfo"), "unsupported-video", Class.ERROR_0)
            put(NEXTCLOUD, listOf("getNoSuchOperation"), "unsupported-unknown-operation", Class.ERROR_0)

            // The controls, on every server: an operation the server has, without its parameter (error 10) and with
            // an id of the right shape that no album has (error 70).
            for (server in listOf(NAVIDROME, GONIC, LMS, AMPACHE, NEXTCLOUD)) {
                put(server, listOf("getPlaylist"), "unsupported-control-missing-parameter", missingParameter)
                put(server, listOf("getAlbum"), "unsupported-control-unknown-id", unknownId)
            }

            // The specification's example of an error about an unsupported sign-in mechanism: not an operation.
            put("spec-dfbfccf", listOf("ping"), "error-mechanism-unsupported", Class.METHOD_REFUSED)
        }
    }
}
