package com.gesaracino.cithara.repository

import android.os.Looper
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.lifecycle.MutableLiveData
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.repository.PodcastRepository.Result.Kind
import com.gesaracino.cithara.subsonic.capability.ServerOperations
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import com.gesaracino.cithara.testutil.network.OfflineModeState
import com.gesaracino.cithara.testutil.subsonic.SpecRequirement
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.function.Consumer

/**
 * APP-CAP-001. [PodcastRepository] stops asking a server only where its API version or documentation says it has no
 * such operation: the lists are then empty and the actions report NOT_SUPPORTED. No answer is remembered. Runs the real
 * Subsonic client against a local mock server, so the assertions are on the request count of the server, over the real
 * capabilities with an in-memory profile store. Every call is awaited by the end it reports.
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

    private lateinit var store: ServerProfileStore
    private lateinit var repository: PodcastRepository

    @Before
    fun setUp() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        store = ServerProfileStore(FakeSharedPreferences())
        repository = PodcastRepository(ServerOperations.forServer("srv-a", store))
    }

    @After
    fun tearDown() {
        mock.shutdown()
    }

    // --- the mock server and the main looper ---

    private fun enqueueNotImplemented() {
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
            Thread.sleep(5)
        }
    }

    // --- the six operations as the repository sends them ---

    /** What a call gave: whether a list failed or the kind of an action, and the list of a read. */
    private class End(val failed: Boolean, val kind: Kind?, val list: MutableLiveData<*>?, val result: PodcastRepository.Result?)

    private class Op(val name: String, val run: (PodcastRepository, (End) -> Unit) -> Unit)

    private fun read(name: String, call: (PodcastRepository, Consumer<Boolean>) -> MutableLiveData<*>) = Op(name) { repo, end ->
        var list: MutableLiveData<*>? = null
        var outcome: Boolean? = null
        list = call(repo, Consumer { failed -> outcome = failed; list?.let { end(End(failed, null, it, null)) } })
        // A gated list reports before the call returns.
        outcome?.let { end(End(it, null, list, null)) }
    }

    private fun action(name: String, call: (PodcastRepository, PodcastRepository.ResultListener) -> Unit) = Op(name) { repo, end ->
        call(repo, PodcastRepository.ResultListener { end(End(it.kind != Kind.OK, it.kind, null, it)) })
    }

    private val reads = listOf(
        read("getPodcasts") { repo, done -> repo.getPodcastChannels(done) },
        read("getNewestPodcasts") { repo, done -> repo.getNewestPodcastEpisodes(20, done) },
    )

    private val actions = listOf(
        action("createPodcastChannel") { repo, out -> repo.createPodcastChannel("https://feed.example/rss", out) },
        action("deletePodcastChannel") { repo, out -> repo.deletePodcastChannel("c1", out) },
        action("deletePodcastEpisode") { repo, out -> repo.deletePodcastEpisode("e1", out) },
        action("downloadPodcastEpisode") { repo, out -> repo.downloadPodcastEpisode("e1", out) },
    )

    private fun end(op: Op): End {
        var seen: End? = null
        op.run(repository) { seen = it }
        waitFor(op.name) { seen != null }
        return seen!!
    }

    private fun nothingRecorded() {
        val profile = store.get("srv-a")
        assertTrue(profile.unsupportedOperations.isEmpty())
        assertTrue(profile.supportedOperations.isEmpty())
    }

    // --- an answer is never "not supported" ---

    @SpecRequirement("APP-CAP-001")
    @Test
    fun aListThatGotA501IsRequestedAgainEveryTimeAndFails() {
        for (op in reads) {
            val before = mock.requestCount
            repeat(3) {
                enqueueNotImplemented()
                val end = end(op)
                assertEquals(op.name, true, end.failed)
                assertEquals("${op.name}: a failure delivers no list", null, end.list!!.value)
            }
            assertEquals(op.name, before + 3, mock.requestCount)
        }
        nothingRecorded()
    }

    @SpecRequirement("APP-CAP-001")
    @Test
    fun anActionThatGotA501IsSentAgainAndReportsTheHttpError() {
        for (op in actions) {
            val before = mock.requestCount
            repeat(2) {
                enqueueNotImplemented()
                val result = end(op).result!!
                assertEquals(op.name, Kind.HTTP_ERROR, result.kind)
                assertEquals(op.name, 501, result.httpCode)
                assertEquals(op.name, "Not Implemented", result.serverMessage)
            }
            assertEquals(op.name, before + 2, mock.requestCount)
        }
        nothingRecorded()
    }

    // --- only the server's version or documentation stops a request ---

    @SpecRequirement("APP-CAP-001")
    @Test
    fun aServerWhoseApiVersionPredatesPodcastsIsNotAsked() {
        store.put("srv-a", ServerProfile(apiVersion = "1.5.0"))
        for (op in reads) {
            val end = end(op)
            assertEquals(op.name, false, end.failed)
            assertEquals(op.name, emptyList<Any>(), end.list!!.value)
        }
        for (op in actions) assertEquals(op.name, Kind.NOT_SUPPORTED, end(op).kind)
        assertEquals(0, mock.requestCount)
    }

    @Test
    fun theAnswerOfASkippedActionComesAfterTheCallerReturnedAsARealAnswerDoes() {
        store.put("srv-a", ServerProfile(apiVersion = "1.5.0"))

        val out = mutableListOf<PodcastRepository.Result>()
        repository.deletePodcastChannel("c1") { out += it }

        assertTrue("delivered later, on the main thread", out.isEmpty())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Kind.NOT_SUPPORTED, out.single().kind)
        assertEquals(null, out.single().serverMessage)
        assertEquals(null, out.single().error)
    }

    // --- what records nothing ---

    @Test
    fun aPlainSubsonicError0RecordsNothingAndTheNextCallIsSent() {
        for (op in reads + actions) {
            val before = mock.requestCount
            repeat(2) {
                enqueueFailed(0, "A generic error")
                assertTrue(op.name, end(op).failed)
            }
            assertEquals(op.name, before + 2, mock.requestCount)
        }
        nothingRecorded()
    }

    @Test
    fun otherHttpErrorsRecordNothing() {
        for (status in listOf(400, 403, 404, 500, 503)) {
            mock.enqueue(MockResponse.Builder().code(status).body("nope").build())
            assertEquals("$status", Kind.HTTP_ERROR, end(actions[2]).kind)
        }
        assertEquals(5, mock.requestCount)
        nothingRecorded()
    }

    @Test
    fun aNetworkFailureRecordsNothing() {
        val offline = OfflineModeState()
        // Nor may the ping of an earlier cut connection count here.
        offline.awaitConfirmingProbe()
        offline.forgetServer()
        for (op in reads + actions) {
            val before = mock.requestCount
            // OkHttp may retry a connection that failed, so more than one disconnect is queued.
            repeat(4) { mock.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()) }
            assertTrue(op.name, end(op).failed)
            assertTrue("${op.name} reached the server", mock.requestCount > before)
            // The failed connection marks the server unreachable for the process: the next operation starts afresh.
            offline.awaitConfirmingProbe()
            offline.forgetServer()
        }
        nothingRecorded()
    }

    // --- servers that support podcasts: nothing changes ---

    @Test
    fun aSupportingServerIsAskedEveryTime() {
        repeat(3) { i ->
            enqueueOk(""","podcasts":{"channel":[{"id":"c$i","title":"Daily","status":"completed"}]}""")
            val channels = end(reads[0])
            assertEquals(listOf("c$i"), (channels.list!!.value as List<*>).map { (it as com.gesaracino.cithara.subsonic.models.PodcastChannel).id })
        }
        repeat(2) { i ->
            enqueueOk(""","newestPodcasts":{"episode":[{"id":"e$i","title":"Ep","status":"completed"}]}""")
            val episodes = end(reads[1])
            assertEquals(listOf("e$i"), (episodes.list!!.value as List<*>).map { (it as com.gesaracino.cithara.subsonic.models.PodcastEpisode).id })
        }
        repeat(2) {
            enqueueOk()
            assertEquals(Kind.OK, end(actions[3]).kind)
        }

        assertEquals(7, mock.requestCount)
        nothingRecorded()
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
