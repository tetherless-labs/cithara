package com.gesaracino.cithara.repository

import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.repository.PodcastRepository.Result.Kind
import com.gesaracino.cithara.subsonic.models.PodcastChannel
import com.gesaracino.cithara.subsonic.profile.Capabilities
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * EXT-003 (APP-CAP-001, F-09). After a server answered a podcast operation with "not supported"
 * (Navidrome: HTTP 501), [PodcastRepository] sends no more requests for it until the record expires
 * (7 days), the lists stay empty and the actions report NOT_SUPPORTED, as a 501 does. Runs the real
 * Subsonic client against a local mock server, so the assertions are on the request count of the
 * server, over a real [Capabilities] with an in-memory profile store.
 */
@OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@RunWith(AndroidJUnit4::class)
class PodcastCapabilityTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    // On the JVM Retrofit calls back on the client's thread, not the main one as on Android: the
    // lists are set from that thread.
    @get:Rule
    val instantTaskExecutor = InstantTaskExecutorRule()

    private var now = 1_700_000_000_000L
    private var active: String? = "srv-a"
    private lateinit var store: ServerProfileStore
    private lateinit var capabilities: Capabilities
    private lateinit var repository: PodcastRepository

    private val day = TimeUnit.DAYS.toMillis(1)

    @Before
    fun setUp() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        store = ServerProfileStore(FakeSharedPreferences())
        capabilities = Capabilities(store, { active }, { now })
        repository = PodcastRepository(capabilities)
    }

    @After
    fun tearDown() {
        mock.shutdown()
    }

    // --- the mock server and the main looper ---

    private fun enqueueNotImplemented(times: Int = 1) = repeat(times) {
        mock.enqueue(MockResponse.Builder().code(501).addHeader("Content-Type", "text/plain").body("Not Implemented").build())
    }

    private fun enqueueJson(body: String) {
        mock.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build())
    }

    private fun enqueueOk(extra: String = "") =
        enqueueJson("""{"subsonic-response":{"status":"ok","version":"1.16.1"$extra}}""")

    private fun enqueueFailed(code: Int, message: String) =
        enqueueJson("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"$message"}}}""")

    /** Lets the client's thread and the main looper (where Retrofit delivers its answers) run until [condition] holds. */
    private fun waitFor(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            check(System.nanoTime() < deadline) { "Timed out waiting for $what" }
            Thread.sleep(10)
        }
    }

    /** Lets everything that is pending finish, then checks that the server saw [expected] requests in all. */
    private fun assertRequests(expected: Int) {
        // A request that should not have been sent would arrive within this time.
        repeat(5) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
        assertEquals(expected, mock.requestCount)
    }

    // --- the seven operations as the repository sends them ---

    private class Op(
        val name: String,
        /** Runs the operation and returns how to read what it gave once an answer is in: null for a list that is still empty, a Kind for an action. */
        val run: (PodcastRepository, MutableList<PodcastRepository.Result>) -> MutableLiveData<*>?,
    )

    private val reads = listOf(
        Op("getPodcasts") { repo, _ -> repo.getPodcastChannels(false, null) },
        Op("getNewestPodcasts") { repo, _ -> repo.getNewestPodcastEpisodes(20) },
    )

    private val actions = listOf(
        Op("createPodcastChannel") { repo, out -> repo.createPodcastChannel("https://feed.example/rss") { out += it }; null },
        Op("deletePodcastChannel") { repo, out -> repo.deletePodcastChannel("c1") { out += it }; null },
        Op("deletePodcastEpisode") { repo, out -> repo.deletePodcastEpisode("e1") { out += it }; null },
        Op("downloadPodcastEpisode") { repo, out -> repo.downloadPodcastEpisode("e1") { out += it }; null },
    )

    // --- 501 is recorded and the next call sends nothing ---

    @SpecRequirement("APP-CAP-001")
    @Test
    fun aListThatGotA501IsNotRequestedAgainAndStaysEmpty() {
        for (op in reads) {
            val before = mock.requestCount
            enqueueNotImplemented()
            val first = op.run(repository, mutableListOf())!!
            waitFor("${op.name} recorded") { !capabilities.shouldCall(op.name) }
            assertEquals(op.name, before + 1, mock.requestCount)
            assertEquals(op.name, emptyList<Any>(), first.value)

            val second = op.run(repository, mutableListOf())!!
            val third = op.run(repository, mutableListOf())!!

            assertRequests(before + 1)
            assertEquals("${op.name}: the same empty list a failure gives", emptyList<Any>(), second.value)
            assertEquals(op.name, emptyList<Any>(), third.value)
        }
    }

    @SpecRequirement("APP-CAP-001")
    @Test
    fun anActionThatGotA501IsNotSentAgainAndReportsNotSupportedAsBefore() {
        for (op in actions) {
            val before = mock.requestCount
            enqueueNotImplemented()
            val first = mutableListOf<PodcastRepository.Result>()
            op.run(repository, first)
            waitFor("${op.name} answered") { first.isNotEmpty() && !capabilities.shouldCall(op.name) }
            assertEquals(op.name, Kind.NOT_SUPPORTED, first.single().kind)
            assertEquals(op.name, before + 1, mock.requestCount)

            val second = mutableListOf<PodcastRepository.Result>()
            op.run(repository, second)
            waitFor("${op.name} answered without a request") { second.isNotEmpty() }

            assertEquals(op.name, Kind.NOT_SUPPORTED, second.single().kind)
            assertEquals(op.name, 501, second.single().httpCode)
            assertEquals(op.name, null, second.single().serverMessage)
            assertEquals(op.name, null, second.single().error)
            assertRequests(before + 1)
        }
    }

    @Test
    fun theAnswerOfASkippedActionComesAfterTheCallerReturnedAsARealAnswerDoes() {
        enqueueNotImplemented()
        val first = mutableListOf<PodcastRepository.Result>()
        repository.deletePodcastChannel("c1") { first += it }
        waitFor("recorded") { first.isNotEmpty() && !capabilities.shouldCall("deletePodcastChannel") }

        val second = mutableListOf<PodcastRepository.Result>()
        repository.deletePodcastChannel("c1") { second += it }

        assertTrue("delivered later, on the main thread", second.isEmpty())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Kind.NOT_SUPPORTED, second.single().kind)
    }

    @Test
    fun theOperationsAreRecordedOneByOne() {
        enqueueNotImplemented()
        repository.getPodcastChannels(false, null)
        waitFor("getPodcasts recorded") { !capabilities.shouldCall("getPodcasts") }

        // The other six operations are still sent: each learns from its own answer.
        for (name in listOf("getNewestPodcasts", "createPodcastChannel", "deletePodcastChannel", "deletePodcastEpisode", "downloadPodcastEpisode")) {
            assertTrue(name, capabilities.shouldCall(name))
        }
        enqueueOk()
        repository.getNewestPodcastEpisodes(20)
        assertRequests(2)
    }

    // --- another server is unaffected ---

    @Test
    fun aRecordOfOneServerDoesNotStopTheOtherServer() {
        enqueueNotImplemented()
        repository.getPodcastChannels(false, null)
        waitFor("recorded for srv-a") { !capabilities.shouldCall("getPodcasts") }
        assertRequests(1)

        active = "srv-b"
        enqueueOk(""","podcasts":{"channel":[{"id":"c1","title":"Daily","status":"completed"}]}""")
        val channels = repository.getPodcastChannels(false, null)
        waitFor("a request for srv-b") { channels.value?.isNotEmpty() == true }

        assertEquals(2, mock.requestCount)
        assertEquals(listOf("c1"), channels.value!!.map { it.id })
        // srv-a still waits for its record to expire.
        active = "srv-a"
        assertFalse(capabilities.shouldCall("getPodcasts"))
    }

    // --- what records nothing ---

    @Test
    fun aPlainSubsonicError0RecordsNothingAndTheNextCallIsSent() {
        for (op in reads + actions) {
            val before = mock.requestCount
            enqueueFailed(0, "A generic error")
            enqueueOk()
            val out = mutableListOf<PodcastRepository.Result>()
            op.run(repository, out)
            waitFor("${op.name} answered") { mock.requestCount == before + 1 }
            assertRequests(before + 1)

            assertTrue("${op.name} stays enabled", capabilities.shouldCall(op.name))
            op.run(repository, mutableListOf())
            waitFor("${op.name} sent again") { mock.requestCount == before + 2 }
        }
        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
    }

    @Test
    fun otherHttpErrorsRecordNothing() {
        // Not 404: the classifier reads a 404 without a Subsonic body as "no such operation" (its own rule).
        for (status in listOf(400, 403, 500, 503)) {
            mock.enqueue(MockResponse.Builder().code(status).body("nope").build())
            val out = mutableListOf<PodcastRepository.Result>()
            repository.deletePodcastEpisode("e1") { out += it }
            waitFor("answer $status") { out.isNotEmpty() }
            assertEquals(Kind.HTTP_ERROR, out.single().kind)
            assertTrue("$status", capabilities.shouldCall("deletePodcastEpisode"))
        }
        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
    }

    @Test
    fun aNetworkFailureRecordsNothing() {
        // OkHttp retries a connection that failed once, so more than one disconnect is queued.
        repeat(4) { mock.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build()) }
        val out = mutableListOf<PodcastRepository.Result>()
        repository.createPodcastChannel("https://feed.example/rss") { out += it }
        val list = repository.getPodcastChannels(false, null)
        waitFor("the failures") { out.isNotEmpty() }

        assertEquals(Kind.NETWORK_ERROR, out.single().kind)
        assertEquals(emptyList<PodcastChannel>(), list.value)
        assertTrue(capabilities.shouldCall("createPodcastChannel"))
        assertTrue(capabilities.shouldCall("getPodcasts"))
        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
    }

    // --- servers that support podcasts: nothing changes ---

    @Test
    fun aSupportingServerIsAskedEveryTime() {
        repeat(3) { i ->
            enqueueOk(""","podcasts":{"channel":[{"id":"c$i","title":"Daily","status":"completed"}]}""")
            val channels = repository.getPodcastChannels(false, null)
            waitFor("answer $i") { channels.value?.isNotEmpty() == true }
            assertEquals(listOf("c$i"), channels.value!!.map { it.id })
        }
        repeat(2) { i ->
            enqueueOk(""","newestPodcasts":{"episode":[{"id":"e$i","title":"Ep","status":"completed"}]}""")
            val episodes = repository.getNewestPodcastEpisodes(20)
            waitFor("episodes $i") { episodes.value?.isNotEmpty() == true }
            assertEquals(listOf("e$i"), episodes.value!!.map { it.id })
        }
        repeat(2) {
            enqueueOk()
            val out = mutableListOf<PodcastRepository.Result>()
            repository.downloadPodcastEpisode("e1") { out += it }
            waitFor("download answer") { out.isNotEmpty() }
            assertEquals(Kind.OK, out.single().kind)
        }

        assertEquals(7, mock.requestCount)
        assertTrue(store.get("srv-a").unsupportedOperations.isEmpty())
    }

    // --- the record ends ---

    @Test
    fun theOperationIsSentAgainAfterSevenDays() {
        enqueueNotImplemented()
        repository.getPodcastChannels(false, null)
        waitFor("recorded") { !capabilities.shouldCall("getPodcasts") }

        now += 7 * day - 1
        repository.getPodcastChannels(false, null)
        assertRequests(1)

        now += 1
        enqueueOk()
        repository.getPodcastChannels(false, null)
        waitFor("sent again") { mock.requestCount == 2 }
    }

    @Test
    fun aRefreshAskedByTheUserTriesAgainAndRecordsAgainIfTheServerStillLacksIt() {
        enqueueNotImplemented(2)
        repository.getPodcastChannels(false, null)
        repository.getNewestPodcastEpisodes(20)
        waitFor("both recorded") { !capabilities.shouldCall("getPodcasts") && !capabilities.shouldCall("getNewestPodcasts") }
        assertRequests(2)
        now += day

        // Pull to refresh: both lists are asked once more.
        enqueueNotImplemented(2)
        repository.getPodcastChannels(false, null, true)
        repository.getNewestPodcastEpisodes(20, true)
        waitFor("both sent") { mock.requestCount == 4 }
        waitFor("recorded again") { !capabilities.shouldCall("getPodcasts") && !capabilities.shouldCall("getNewestPodcasts") }

        // The record is new: it holds for 7 days from the refresh.
        assertEquals(now, store.get("srv-a").unsupportedOperations.getValue("getPodcasts").learntAt)
        repository.getPodcastChannels(false, null)
        assertRequests(4)
    }

    @Test
    fun aRefreshAskedByTheUserBringsTheListBackWhenTheServerNowAnswers() {
        enqueueNotImplemented()
        repository.getPodcastChannels(false, null)
        waitFor("recorded") { !capabilities.shouldCall("getPodcasts") }

        enqueueOk(""","podcasts":{"channel":[{"id":"c1","title":"Daily","status":"completed"}]}""")
        val channels = repository.getPodcastChannels(false, null, true)
        waitFor("the list") { channels.value?.isNotEmpty() == true }

        assertTrue(capabilities.shouldCall("getPodcasts"))
        assertEquals(2, mock.requestCount)
    }

    // --- Home asks for the channels once ---

    @Test
    fun homeAsksTheViewModelForTheChannelsOnce() {
        // The view model asks for both lists in one call (loadPodcasts) and sends a request on every call
        // until the server answered: the fragment must make that call once, and never ask for a list itself.
        // The fragment cannot be driven on the JVM (it needs MainActivity), so the source is checked, as the
        // other boundary tests do.
        val root = listOf(".", "app").map { File(it) }.first { File(it, "src/main/java").isDirectory }
        val fragment = File(root, "src/main/java/com/gesaracino/cithara/ui/fragment/HomeTabPodcastFragment.java").readText()
        val code = fragment.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "").replace(Regex("//.*"), "")

        assertEquals(1, Regex("""\.loadPodcasts\(""").findAll(code).count())
        assertEquals(0, Regex("""\.getPodcastChannels\(\s*\w""").findAll(code).count())
        assertEquals(0, Regex("""\.getNewestPodcastEpisodes\(\s*\w""").findAll(code).count())
    }
}
