@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 (RecordedRequest) is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.servertest.common

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.servers.AccountRole
import com.gesaracino.cithara.servertest.support.LiveRoute
import com.gesaracino.cithara.servertest.support.ServerUnderTest
import com.gesaracino.cithara.servertest.support.SkipCategory
import com.gesaracino.cithara.servertest.support.SkipLedger
import com.gesaracino.cithara.subsonic.RetrofitClient
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.gesaracino.cithara.subsonic.models.ResponseStatus
import com.gesaracino.cithara.subsonic.protocol.ApiOutcome
import com.gesaracino.cithara.subsonic.protocol.ApiOutcomeClassifier
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import okhttp3.ExperimentalOkHttpApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Call
import retrofit2.http.GET
import retrofit2.http.QueryMap
import retrofit2.http.Url
import java.util.UUID

/**
 * The way the production client sends an operation by name: the credentials of the client (`Subsonic.params`) as the
 * query, the operation as a path relative to the `/rest/` address. Production has no method for an operation that no
 * server has (`getNoSuchOperation`) or for a call without its required parameter, so [PROTO001UnsupportedSuite] sends
 * those through the production Retrofit instance and this one interface.
 */
interface PROTO001Wire {
    @GET
    fun call(@Url operation: String, @QueryMap params: Map<String, String>): Call<ApiResponse>
}

/**
 * PROTO-001: how each live server answers an operation it lacks, and what Cithara's classifier makes of the answer
 * (F-09, SUB-ERR-003). The classifier reads each as the failure of that one request and nothing is remembered. This
 * suite sends one request for each operation a server lacks and keeps the answer as a fixture
 * (`unsupported-<group>`), so that `UnsupportedOperationContractTest` can replay it without a server.
 *
 * What is sent, on every server (a case is skipped through the ledger, "not applicable", where the server has every
 * operation of its group):
 * - each operation of the radio, share, podcast and scan groups that the server lacks (`ServerExpectations`, which
 *   copies the matrix rows marked UNSUPPORTED), with values that look right and a name or id of this task
 *   (`it-p001-...`); Ampache's `startScan` is a stub and is asserted as such (it answers `ok`, so no answer can tell
 *   that it does nothing);
 * - `getVideos` and `getVideoInfo` (Cithara has the methods, nothing calls them) where the server does not have them:
 *   Navidrome answers HTTP 410 to them, a status the evidence note lists next to its own 501;
 * - an operation name that no server has (`getNoSuchOperation`);
 * - two controls on operations the server has: a required parameter missing (error 10) and an id of the right shape
 *   that no item has (error 70). Each reads as its own outcome.
 *
 * Each answer goes through `ApiOutcomeClassifier.DEFAULT.classify`, the call every production repository makes on a
 * Retrofit answer. Every request goes through [LiveRoute], so `-PserverRecord=true` records it and a run without the
 * switch only forwards. Only the cases named in `--tests` should be recorded.
 *
 * Not tested: Ampache's plain-text `Disabled` answer (Subsonic backend switched off) needs a change of the server's
 * configuration. An Ampache answer of "Error creating response." other than for an unknown operation name (an
 * uncaught PHP error inside a handler) cannot be made on purpose here.
 *
 * Writes: a radio station and a podcast channel are created only on a server that is expected to refuse them; if one
 * is created all the same, the case deletes it in `finally` and fails.
 */
@RunWith(AndroidJUnit4::class)
class PROTO001UnsupportedSuite {

    private val sut = ServerUnderTest.current()

    @get:Rule
    val live = LiveRoute(sut)

    private val expectations get() = sut.expectations

    private val classifier = ApiOutcomeClassifier.DEFAULT

    // ---- helpers ---------------------------------------------------------------------------------------------

    private fun measure(text: String) = println("PROTO-001 measure: ${sut.name} $text")

    private fun skip(category: SkipCategory, reason: String): Nothing = SkipLedger.skip(category, reason)

    private fun notApplicable(reason: String): Nothing = skip(SkipCategory.NOT_APPLICABLE, reason)

    private fun uniqueName(): String = "it-p001-" + UUID.randomUUID().toString().replace("-", "").take(10)

    /** The shape of an outcome for a printed measure: the class and the code, never the server's message. */
    private fun shapeOf(outcome: ApiOutcome): String = when (outcome) {
        is ApiOutcome.ServerError -> "ServerError(code ${outcome.code})"
        is ApiOutcome.Http -> "Http(${outcome.status})"
        else -> outcome.toString()
    }

    /** The ways a server answers an operation it lacks: error 0, error 70 "view not found", HTTP 404, 410 or 501. */
    private fun isAnswerOfALackedOperation(outcome: ApiOutcome): Boolean = when (outcome) {
        is ApiOutcome.ServerError -> outcome.code == 0
        ApiOutcome.NotFound -> true
        is ApiOutcome.Http -> outcome.status in setOf(404, 410, 501)
        else -> false
    }

    private fun wire(client: Subsonic): PROTO001Wire = RetrofitClient(client).retrofit.create(PROTO001Wire::class.java)

    /** What the production classifier makes of the answer to [call]. */
    private fun outcomeOf(call: Call<ApiResponse>): ApiOutcome = classifier.classify(call.execute())

    private fun drain() {
        live.takeRequests()
    }

    /** One operation of a group: what it sends, and the account that may send it. */
    private class Op(
        val name: String,
        val role: AccountRole,
        val send: (Subsonic) -> Call<ApiResponse>,
    )

    // ---- the operations Cithara calls that some server lacks -------------------------------------------------

    private val radioOps = listOf(
        Op("getInternetRadioStations", AccountRole.USER) { it.internetRadioClient.getInternetRadioStations() },
        Op("createInternetRadioStation", AccountRole.ADMIN) { it.internetRadioClient.createInternetRadioStation(RADIO_STREAM, createdName, null) },
        Op("updateInternetRadioStation", AccountRole.ADMIN) { it.internetRadioClient.updateInternetRadioStation(MISSING_ID, RADIO_STREAM, createdName, null) },
        Op("deleteInternetRadioStation", AccountRole.ADMIN) { it.internetRadioClient.deleteInternetRadioStation(MISSING_ID) },
    )

    private val shareOps = listOf(
        Op("getShares", AccountRole.USER) { it.sharingClient.getShares() },
        Op("createShare", AccountRole.USER) { it.sharingClient.createShare(MISSING_ID, createdName, null) },
        Op("updateShare", AccountRole.USER) { it.sharingClient.updateShare(MISSING_ID, createdName, null) },
        Op("deleteShare", AccountRole.USER) { it.sharingClient.deleteShare(MISSING_ID) },
    )

    private val podcastOps = listOf(
        Op("getPodcasts", AccountRole.USER) { it.podcastClient.getPodcasts(false, null) },
        Op("getNewestPodcasts", AccountRole.USER) { it.podcastClient.getNewestPodcasts(20) },
        Op("refreshPodcasts", AccountRole.ADMIN) { it.podcastClient.refreshPodcasts() },
        Op("createPodcastChannel", AccountRole.ADMIN) { it.podcastClient.createPodcastChannel("$FEED_URL?run=$createdName") },
        Op("deletePodcastChannel", AccountRole.ADMIN) { it.podcastClient.deletePodcastChannel(MISSING_ID) },
        Op("deletePodcastEpisode", AccountRole.ADMIN) { it.podcastClient.deletePodcastEpisode(MISSING_ID) },
        Op("downloadPodcastEpisode", AccountRole.ADMIN) { it.podcastClient.downloadPodcastEpisode(MISSING_ID) },
    )

    private val scanOps = listOf(
        Op("startScan", AccountRole.ADMIN) { it.mediaLibraryScanningClient.startScan() },
    )

    private val videoOps = listOf(
        Op("getVideos", AccountRole.USER) { it.browsingClient.getVideos() },
        Op("getVideoInfo", AccountRole.USER) { it.browsingClient.getVideoInfo(MISSING_ID) },
    )

    /** The name this run gives to anything it asks a server to make (station, share description, feed address). */
    private val createdName: String = uniqueName()

    /**
     * Operations a server answers with an `ok` that does nothing: the answer does not tell that the operation does
     * nothing. `server-ampache.md` line 205: `startScan` "does not start anything; returns the same
     * `scanStatus` as `getScanStatus`"; the live run on 2026-11-26 (`ampache-8.4.0/startScan/unsupported.json`) shows it.
     */
    private val stubs: Set<String> get() = if (sut.name == "ampache") setOf("startScan") else emptySet()

    /**
     * The operations of the video group that the server lacks. Not from the matrix (it has no row for them) but from the
     * first live run of this suite (2026-11-27): Navidrome answers HTTP 410 to both (`server-navidrome.md` section 3,
     * "Operations answered with HTTP 410"), Gonic and LMS answer their own "not supported" shape to both, Nextcloud Music
     * to `getVideoInfo` only; Ampache has both. The suite asserts the classification of what a server lacks, so a server
     * that starts to answer one fails here and the table is corrected with the new answer.
     */
    private val lackingVideoOps: Set<String> get() = LACKING_VIDEO_OPERATIONS[sut.name].orEmpty()

    private fun lacks(operation: String): Boolean =
        !expectations.supportsOperation(operation) || operation in stubs || operation in lackingVideoOps

    // ---- the cases -------------------------------------------------------------------------------------------

    /**
     * One request for each operation of [ops] that the server lacks, scenario `unsupported-<group>`: the answer must be
     * one of the ways a server answers what it lacks (an `ok` for a stub), and an operation that is not lacking is not
     * sent. Cithara remembers nothing from such an answer (ADR-007).
     * Whatever the server unexpectedly made is deleted at the end.
     */
    private fun lackedOperationsAreRecognised(group: String, ops: List<Op>) {
        val lacking = ops.filter { lacks(it.name) }
        if (lacking.isEmpty()) notApplicable("${expectations.displayName} has every $group operation Cithara calls")
        drain()
        val unexpected = ArrayList<Pair<Op, ApiOutcome>>()
        var sent = 0
        try {
            for (op in lacking) {
                val client = live.client(sut.assumeAccount(op.role))
                live.scenario(op.name, "unsupported-$group", expected = "the server's own way of saying it does not have the operation")
                val outcome = outcomeOf(op.send(client))
                measure("${op.name}: ${shapeOf(outcome)}")
                val expected = if (op.name in stubs) outcome == ApiOutcome.Ok else isAnswerOfALackedOperation(outcome)
                if (!expected) unexpected += op to outcome
            }
            sent = live.takeRequests().size
        } finally {
            // Only after an unexpected answer: the cleanup's own requests would otherwise be
            // recorded under the scenario of the operation they use (the last scenario named wins).
            removeWhatWasMade(unexpected.map { it.first })
        }
        assertEquals("one request for each operation", lacking.size, sent)
        assertTrue(
            "answers that are not what a lacking operation gives: " + unexpected.joinToString { "${it.first.name} -> ${shapeOf(it.second)}" },
            unexpected.isEmpty(),
        )
    }

    /** SUB-ERR-003, F-09: the radio operations of a server without internet radio. */
    @Test
    @SpecRequirement("SUB-ERR-003")
    fun everyRadioOperationAServerLacksIsNotSupported() = lackedOperationsAreRecognised("radio", radioOps)

    /** SUB-ERR-003, F-09: the share operations of a server without shares. */
    @Test
    @SpecRequirement("SUB-ERR-003")
    fun everyShareOperationAServerLacksIsNotSupported() = lackedOperationsAreRecognised("share", shareOps)

    /** SUB-ERR-003, F-09: the podcast operations of a server without podcasts, or without some of them. */
    @Test
    @SpecRequirement("SUB-ERR-003")
    fun everyPodcastOperationAServerLacksIsNotSupported() = lackedOperationsAreRecognised("podcast", podcastOps)

    /** SUB-ERR-003, F-09: `startScan` where the server has no handler (Nextcloud Music) or a stub that says `ok` (Ampache). */
    @Test
    @SpecRequirement("SUB-ERR-003")
    fun startScanWhereTheServerHasNoneIsNotSupportedOrAStub() = lackedOperationsAreRecognised("scan", scanOps)

    /** SUB-ERR-003: the video operations where the server lacks them (Navidrome: HTTP 410, "will not be implemented"). */
    @Test
    @SpecRequirement("SUB-ERR-003")
    fun everyVideoOperationAServerLacksIsNotSupported() = lackedOperationsAreRecognised("video", videoOps)

    /**
     * SUB-ERR-003: an operation name that no server has. Sent with the credentials of the client, through the production
     * Retrofit instance. Navidrome (HTTP 404, no Subsonic answer, `INFER` in the note), Gonic (error 70 "view not
     * found"), LMS (error 0 "Unknown API method"), Nextcloud Music (error 0 "Requested action X is not supported")
     * and Ampache (error 0 "Error creating response.") each have their own shape.
     */
    @Test
    @SpecRequirement("SUB-ERR-003")
    fun anOperationNoServerHasIsNotSupported() {
        val client = live.client(AccountRole.USER)
        drain()
        live.scenario(
            NO_SUCH_OPERATION, "unsupported-unknown-operation",
            expected = "the server's own way of saying that it has no operation of this name",
            specRef = "Responses/error.md",
        )
        val outcome = outcomeOf(wire(client).call(NO_SUCH_OPERATION, client.params))
        measure("$NO_SUCH_OPERATION: ${shapeOf(outcome)}")
        assertEquals("one request", 1, live.takeRequests().size)
        assertTrue("$NO_SUCH_OPERATION outcome: ${shapeOf(outcome)}", isAnswerOfALackedOperation(outcome))
    }

    /**
     * Control: an operation the server has, sent without its required parameter. A missing parameter is error 10 and
     * must not read as "not supported", whatever the server says in the message.
     */
    @Test
    @SpecRequirement("SUB-ERR-003")
    fun aMissingParameterIsNotAnUnsupportedOperation() {
        val client = live.client(AccountRole.USER)
        val operation = MISSING_PARAMETER_OPERATION
        drain()
        live.scenario(
            operation, "unsupported-control-missing-parameter",
            expected = "error 10: the required parameter is missing; not read as an unsupported operation",
        )
        val outcome = outcomeOf(wire(client).call(operation, client.params))
        measure("$operation without its parameter: ${shapeOf(outcome)}")
        assertEquals("one request", 1, live.takeRequests().size)
        assertEquals("$operation without its parameter", ApiOutcome.MissingParameter, outcome)
    }

    /**
     * Control: an id of the right shape that no item has (a real album id with its digits replaced). It is error 70 and
     * must not read as "not supported", although Gonic says "view not found" for an operation it lacks under the same code.
     */
    @Test
    @SpecRequirement("SUB-ERR-003")
    fun anUnknownIdIsNotAnUnsupportedOperation() {
        val client = live.client(AccountRole.USER)
        val real = client.albumSongListClient.getAlbumList2("alphabeticalByName", 1, 0, null, null).execute()
            .body()?.subsonicResponse?.takeIf { it.status == ResponseStatus.OK }?.albumList2?.albums?.firstOrNull()?.id
            ?: skip(SkipCategory.NEEDS_CONFIGURATION, "${expectations.displayName} lists no album: load the dataset (tools/api-compat)")
        val missing = missingIdLike(real)
        drain()
        live.scenario("getAlbum", "unsupported-control-unknown-id", expected = "error 70: no album has this id; not read as an unsupported operation")
        val outcome = outcomeOf(client.browsingClient.getAlbum(missing))
        measure("getAlbum with an unknown id: ${shapeOf(outcome)}")
        assertEquals("one request", 1, live.takeRequests().size)
        assertEquals("getAlbum with an unknown id", ApiOutcome.NotFound, outcome)
    }

    /** An id of the right shape for this server that no item has: a real id with its digits replaced. */
    private fun missingIdLike(realId: String): String {
        val digits = Regex("\\d+$").find(realId) ?: return "zz-it-p001-missing"
        return realId.substring(0, digits.range.first) + "987654"
    }

    /**
     * SUB-ERR-003 (the open row "Error creating response."): Ampache gives error 0 "Error creating response." for an
     * unknown operation name and also for an operation it has but whose feature is off. `getSimilarSongs` and
     * `getSimilarSongs2` are that second case with the server's default settings: they answer it for a real song, a real
     * artist and an unknown id alike (`server-ampache.md` section 11: error 0 unless `show_similar` is set). The
     * classifier reads it as a server error 0 like any other: the operation is not remembered as missing. Other servers
     * answer these operations normally.
     */
    @Test
    @SpecRequirement("SUB-ERR-003")
    fun ampacheErrorCreatingResponseAlsoAnswersASimilarSongsRequestWhileItsSettingIsOff() {
        if (sut.name != "ampache") notApplicable("only Ampache answers an operation it has with \"Error creating response.\"")
        val client = live.client(AccountRole.USER)
        val albumId = client.albumSongListClient.getAlbumList2("alphabeticalByName", 1, 0, null, null).execute()
            .body()?.subsonicResponse?.takeIf { it.status == ResponseStatus.OK }?.albumList2?.albums?.firstOrNull()?.id
            ?: skip(SkipCategory.NEEDS_CONFIGURATION, "${expectations.displayName} lists no album: load the dataset (tools/api-compat)")
        val songId = client.browsingClient.getAlbum(albumId).execute()
            .body()?.subsonicResponse?.takeIf { it.status == ResponseStatus.OK }?.album?.songs?.firstOrNull()?.id
            ?: skip(SkipCategory.NEEDS_CONFIGURATION, "${expectations.displayName} has no song on its first album: load the dataset (tools/api-compat)")
        drain()
        live.scenario("getSimilarSongs2", "unsupported-similar-songs-off", expected = "error 0 \"Error creating response.\" for a song that exists: the feature is off")
        val outcome = outcomeOf(client.browsingClient.getSimilarSongs2(songId, 5))
        measure("getSimilarSongs2 of a real song: ${shapeOf(outcome)}")
        assertEquals("one request", 1, live.takeRequests().size)
        assertTrue("getSimilarSongs2 of a real song: ${shapeOf(outcome)}", outcome is ApiOutcome.ServerError && outcome.code == 0)
    }

    // ---- cleanup of anything a lacking operation made ---------------------------------------------------------

    /**
     * A server that is expected to lack an operation should not make anything. If one answered a create with something
     * other than "not supported", the station or the channel may carry this run's name: it is deleted here, whatever
     * the case goes on to assert. Best effort: a failure is only printed (the cleanup must not hide the case's own
     * failure). [sent] are the operations whose answer was not the expected one.
     */
    private fun removeWhatWasMade(sent: List<Op>) {
        if (sent.isEmpty()) return
        val names = sent.map { it.name }.toSet()
        try {
            if ("createInternetRadioStation" in names) {
                val admin = live.client(sut.assumeAccount(AccountRole.ADMIN))
                val stations = admin.internetRadioClient.getInternetRadioStations().execute()
                    .body()?.subsonicResponse?.internetRadioStations?.internetRadioStations.orEmpty()
                for (made in stations.filter { it.name == createdName }) {
                    measure("a station was made by createInternetRadioStation: deleting it")
                    admin.internetRadioClient.deleteInternetRadioStation(made.id!!).execute()
                }
            }
            if ("createPodcastChannel" in names) {
                val admin = live.client(sut.assumeAccount(AccountRole.ADMIN))
                val channels = admin.podcastClient.getPodcasts(false, null).execute()
                    .body()?.subsonicResponse?.podcasts?.channels.orEmpty()
                for (made in channels.filter { it.url?.contains(createdName) == true }) {
                    measure("a channel was made by createPodcastChannel: deleting it")
                    admin.podcastClient.deletePodcastChannel(made.id!!).execute()
                }
            }
        } catch (e: Exception) {
            measure("cleanup failed: ${e.javaClass.simpleName}")
        }
    }

    companion object {
        /** An id of the right shape for every server that no item has. */
        private const val MISSING_ID = "it-p001-missing-987654"

        /** The radio stream of the `aux` services as the host reaches it (the client does not play it): aux/README.md. */
        private const val RADIO_STREAM = "http://127.0.0.1:4632/test.ogg"

        /** The podcast feed as the servers reach it, inside the Docker network (aux/README.md). */
        private const val FEED_URL = "http://feed/feed.xml"

        /** An operation name that no Subsonic server has. */
        private const val NO_SUCH_OPERATION = "getNoSuchOperation"

        /** Per server (the gate's name): the video operations it lacks (see [lackingVideoOps]). */
        private val LACKING_VIDEO_OPERATIONS: Map<String, Set<String>> = mapOf(
            "navidrome" to setOf("getVideos", "getVideoInfo"),
            "gonic" to setOf("getVideos", "getVideoInfo"),
            "lms" to setOf("getVideos", "getVideoInfo"),
            "nextcloud" to setOf("getVideoInfo"),
        )

        /** The operation of the missing-parameter control: every server has it and answers error 10 without `id`. */
        private const val MISSING_PARAMETER_OPERATION = "getPlaylist"
    }
}
