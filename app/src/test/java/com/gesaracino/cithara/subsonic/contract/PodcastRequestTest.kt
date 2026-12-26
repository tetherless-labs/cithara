package com.gesaracino.cithara.subsonic.contract

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.base.ApiResponse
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
 * TEST-008, podcasts: what Cithara sends for the seven operations of `PodcastService`, through the
 * real client (`SubsonicClientRule`) and a mock server that answers with the in-memory fixtures of
 * `FixtureDispatcher`.
 *
 * Expected values come from the specification's parameter tables (`docs/api/evidence/spec-endpoints.md`,
 * commit dfbfccf), not from the client's code:
 *
 * | Operation | Required | Optional |
 * |---|---|---|
 * | getPodcasts | none | `includeEpisodes` (default true), `id` |
 * | getNewestPodcasts | none | `count` |
 * | refreshPodcasts | none | none |
 * | createPodcastChannel | `url` | none |
 * | deletePodcastChannel | `id` | none |
 * | deletePodcastEpisode | `id` | none |
 * | downloadPodcastEpisode | `id` | none |
 *
 * `includeEpisodes` and `count` are primitives in the declaration, so they are always sent, `false`
 * and `0` included (SUB-REQ-005); the channel `id` of `getPodcasts` is optional and absent when
 * null. Every parameter is one value: no podcast operation takes a list.
 *
 * Nothing here prints or asserts a credential value.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class PodcastRequestTest {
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
     * parts: GET, path, `v`, `c`, `f` and the credentials of the chosen mode.
     */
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

    // ---- getPodcasts ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-007")
    fun getPodcastsWithEpisodesSendsIncludeEpisodesAndNoChannelId() {
        val client = tokenClient()

        sent(client, "getPodcasts", client.podcastClient.getPodcasts(true, null))
            .onlyParameters(*common(), "includeEpisodes")
            .parameter("includeEpisodes", "true")
    }

    @Test
    fun freshPodcastReadBypassesCachedResponses() {
        val response = tokenClient().podcastClient.getPodcastsFresh(true, null).execute()
        assertTrue(response.isSuccessful)
        assertTrue(takeRequest().headers["Cache-Control"].orEmpty().contains("no-store"))
    }

    @Test
    fun refreshingNewestReadAsksTheServerAndKeepsTheAnswer() {
        val response = tokenClient().podcastClient.getNewestPodcastsForRefresh(20).execute()
        assertTrue(response.isSuccessful)
        assertEquals("no-cache", takeRequest().headers["Cache-Control"])
    }

    @Test
    fun refreshingPodcastReadAsksTheServerAndKeepsTheAnswer() {
        val response = tokenClient().podcastClient.getPodcastsForRefresh(true, null).execute()
        assertTrue(response.isSuccessful)
        assertEquals("no-cache", takeRequest().headers["Cache-Control"])
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getPodcastsKeepsIncludeEpisodesFalse() {
        val client = tokenClient()

        sent(client, "getPodcasts", client.podcastClient.getPodcasts(false, null))
            .onlyParameters(*common(), "includeEpisodes")
            .parameter("includeEpisodes", "false")
    }

    @Test
    @SpecRequirement("SUB-REQ-005", "SUB-REQ-006")
    fun getPodcastsSendsTheChannelIdOnceWhenGiven() {
        val client = tokenClient()

        sent(client, "getPodcasts", client.podcastClient.getPodcasts(true, CHANNEL_ID))
            .onlyParameters(*common(), "includeEpisodes", "id")
            .parameter("includeEpisodes", "true")
            .parameterValues("id", CHANNEL_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun getPodcastsInLegacyModeSendsThePasswordAndTheParameters() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "getPodcasts", client.podcastClient.getPodcasts(true, CHANNEL_ID), legacy = true)
            .onlyParameters(*common(legacy = true), "includeEpisodes", "id")
            .parameterValues("id", CHANNEL_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun getPodcastsEncodesAChannelIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "getPodcasts", client.podcastClient.getPodcasts(true, SPECIAL))
            .encodedValue("id", SPECIAL)
    }

    // ---- getNewestPodcasts ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-007")
    fun getNewestPodcastsSendsTheCount() {
        val client = tokenClient()

        sent(client, "getNewestPodcasts", client.podcastClient.getNewestPodcasts(20))
            .onlyParameters(*common(), "count")
            .parameter("count", "20")
    }

    @Test
    @SpecRequirement("SUB-REQ-005")
    fun getNewestPodcastsKeepsACountOfZero() {
        val client = tokenClient()

        sent(client, "getNewestPodcasts", client.podcastClient.getNewestPodcasts(0))
            .onlyParameters(*common(), "count")
            .parameter("count", "0")
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun getNewestPodcastsInLegacyModeSendsThePasswordAndTheCount() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "getNewestPodcasts", client.podcastClient.getNewestPodcasts(5), legacy = true)
            .onlyParameters(*common(legacy = true), "count")
            .parameter("count", "5")
    }

    // ---- refreshPodcasts ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-004", "SUB-REQ-005", "SUB-REQ-007")
    fun refreshPodcastsSendsOnlyTheCommonParameters() {
        val client = tokenClient()

        sent(client, "refreshPodcasts", client.podcastClient.refreshPodcasts())
            .onlyParameters(*common())
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun refreshPodcastsInLegacyModeSendsThePassword() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "refreshPodcasts", client.podcastClient.refreshPodcasts(), legacy = true)
            .onlyParameters(*common(legacy = true))
    }

    // ---- createPodcastChannel ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007")
    fun createPodcastChannelSendsTheFeedUrlOnce() {
        val client = tokenClient()

        sent(client, "createPodcastChannel", client.podcastClient.createPodcastChannel(FEED_URL))
            .onlyParameters(*common(), "url")
            .parameterValues("url", FEED_URL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun createPodcastChannelInLegacyModeSendsThePasswordAndTheFeedUrl() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "createPodcastChannel", client.podcastClient.createPodcastChannel(FEED_URL), legacy = true)
            .onlyParameters(*common(legacy = true), "url")
            .parameterValues("url", FEED_URL)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun createPodcastChannelEncodesAFeedUrlThatHasItsOwnQueryAndFragment() {
        val client = tokenClient()

        // A feed address with its own `?a=1&b=2#frag`, a plus and a percent sign must travel as one value.
        sent(client, "createPodcastChannel", client.podcastClient.createPodcastChannel(FEED_URL_WITH_QUERY))
            .onlyParameters(*common(), "url")
            .encodedValue("url", FEED_URL_WITH_QUERY)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun createPodcastChannelEncodesAFeedUrlWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "createPodcastChannel", client.podcastClient.createPodcastChannel(SPECIAL))
            .encodedValue("url", SPECIAL)
    }

    // ---- deletePodcastChannel ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007")
    fun deletePodcastChannelSendsTheChannelIdOnce() {
        val client = tokenClient()

        sent(client, "deletePodcastChannel", client.podcastClient.deletePodcastChannel(CHANNEL_ID))
            .onlyParameters(*common(), "id")
            .parameterValues("id", CHANNEL_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun deletePodcastChannelInLegacyModeSendsThePasswordAndTheId() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "deletePodcastChannel", client.podcastClient.deletePodcastChannel(CHANNEL_ID), legacy = true)
            .onlyParameters(*common(legacy = true), "id")
            .parameterValues("id", CHANNEL_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun deletePodcastChannelEncodesAnIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "deletePodcastChannel", client.podcastClient.deletePodcastChannel(SPECIAL))
            .encodedValue("id", SPECIAL)
    }

    // ---- deletePodcastEpisode ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007")
    fun deletePodcastEpisodeSendsTheEpisodeIdOnce() {
        val client = tokenClient()

        sent(client, "deletePodcastEpisode", client.podcastClient.deletePodcastEpisode(EPISODE_ID))
            .onlyParameters(*common(), "id")
            .parameterValues("id", EPISODE_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun deletePodcastEpisodeInLegacyModeSendsThePasswordAndTheId() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "deletePodcastEpisode", client.podcastClient.deletePodcastEpisode(EPISODE_ID), legacy = true)
            .onlyParameters(*common(legacy = true), "id")
            .parameterValues("id", EPISODE_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun deletePodcastEpisodeEncodesAnIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "deletePodcastEpisode", client.podcastClient.deletePodcastEpisode(SPECIAL))
            .encodedValue("id", SPECIAL)
    }

    // ---- downloadPodcastEpisode ----

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-005", "SUB-REQ-006", "SUB-REQ-007")
    fun downloadPodcastEpisodeSendsTheEpisodeIdOnce() {
        val client = tokenClient()

        sent(client, "downloadPodcastEpisode", client.podcastClient.downloadPodcastEpisode(EPISODE_ID))
            .onlyParameters(*common(), "id")
            .parameterValues("id", EPISODE_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-001", "SUB-REQ-001", "SUB-REQ-007")
    fun downloadPodcastEpisodeInLegacyModeSendsThePasswordAndTheId() {
        val client = subsonic.client(lowSecurity = true)

        sent(client, "downloadPodcastEpisode", client.podcastClient.downloadPodcastEpisode(EPISODE_ID), legacy = true)
            .onlyParameters(*common(legacy = true), "id")
            .parameterValues("id", EPISODE_ID)
    }

    @Test
    @SpecRequirement("SUB-AUTH-005")
    fun downloadPodcastEpisodeEncodesAnIdWithUnicodeAndReservedCharacters() {
        val client = tokenClient()

        sent(client, "downloadPodcastEpisode", client.podcastClient.downloadPodcastEpisode(SPECIAL))
            .encodedValue("id", SPECIAL)
    }

    private companion object {
        val OPERATIONS = listOf(
            "getPodcasts", "getNewestPodcasts", "refreshPodcasts", "createPodcastChannel",
            "deletePodcastChannel", "deletePodcastEpisode", "downloadPodcastEpisode",
        )

        /** `u`, `v`, `c`, `f` and the token pair. */
        val TOKEN_COMMON = arrayOf("u", "v", "c", "f", "t", "s")

        /** `u`, `v`, `c`, `f` and the password. */
        val LEGACY_COMMON = arrayOf("u", "v", "c", "f", "p")

        const val CHANNEL_ID = "pc-123"
        const val EPISODE_ID = "ep-456"
        const val FEED_URL = "https://podcasts.example.org/show/feed.xml"
        const val FEED_URL_WITH_QUERY = "https://podcasts.example.org/feed?show=1&lang=it#top+x%20y"

        /** Unicode, an emoji, a space, a quote and the characters that break an unescaped query. */
        const val SPECIAL = "Zoë €5 😀 & #1 +%41 \"q\" 100%"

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
            origin = "PodcastRequestTest",
        )
    }
}
