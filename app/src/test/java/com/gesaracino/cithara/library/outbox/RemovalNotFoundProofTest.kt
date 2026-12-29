@file:OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14

package com.gesaracino.cithara.library.outbox

import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.podcast.PodcastOutbox
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.shares.ShareRevocation
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A removal answered with error 70 ("not found") is done only when a complete, fresh list, read at once, no longer
 * holds the entry: a server can answer the same code for an operation it does not have (Gonic: "view not found").
 * The production outbox handlers, write client and reads run against a local mock server.
 */
@OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class RemovalNotFoundProofTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    /** The body served for each operation, and the operations asked, in order. */
    private val answers = ConcurrentHashMap<String, String>()
    private val asked = CopyOnWriteArrayList<String>()

    private lateinit var database: AppDatabase
    private val changes = ServerChangeCounter()

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val operation = request.requestUrl!!.pathSegments.last()
                asked += operation
                val body = answers[operation] ?: return MockResponse.Builder().code(500).build()
                return MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        database = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        database.serverDao().insertNew(
            Server(SERVER, SERVER, "synthetic", "synthetic", mock.url("/").toString().trimEnd('/'), 0, false, null))
    }

    @After
    fun tearDown() {
        mock.shutdown()
        database.close()
    }

    private fun ok(extra: String) = """{"subsonic-response":{"status":"ok","version":"1.16.1"$extra}}"""

    private fun failed(code: Int) =
        """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"Data not found"}}}"""

    /** Gonic's recorded answer to an operation it does not have. */
    private val gonicViewNotFound: String
        get() = FixtureLoader.load("gonic", "0.23.0", "getShares", "unsupported").response.body.utf8()

    /** How a removal ended: the state of its row (null once it is gone) and whether it was confirmed. */
    private data class End(val state: String?, val confirmed: Boolean)

    /** Queues the revoke of share "s" and runs the outbox [passes] times. */
    private fun revokeShare(passes: Int = 1): End = runBlocking {
        val store = OutboxStore(database, changes)
        val factory = LibraryRemoteDataSourceFactory(database.serverDao())
        val handler = ShareRevocation(database.outboxDao(), store, changes, factory, OutboxWriteClient(factory))
        val processor = OutboxProcessor(database.outboxDao(), store, changes, listOf(handler))
        check(handler.enqueue(SERVER, changes.current(SERVER), "s"))
        repeat(passes) { processor.run(SERVER) }
        End(
            database.outboxDao().get(SERVER, ShareRevocation.operationId("s"))?.state,
            database.outboxDao().get(SERVER, ShareRevocation.confirmedId("s")) != null,
        )
    }

    /** Queues one podcast removal with [enqueue] and runs the outbox [passes] times. */
    private fun removePodcast(passes: Int = 1, enqueue: suspend (PodcastOutbox) -> Boolean): End = runBlocking {
        val store = OutboxStore(database, changes)
        val factory = LibraryRemoteDataSourceFactory(database.serverDao())
        val handler = PodcastOutbox(database.outboxDao(), store, factory, OutboxWriteClient(factory))
        val processor = OutboxProcessor(database.outboxDao(), store, changes, listOf(handler))
        check(enqueue(handler))
        repeat(passes) { processor.run(SERVER) }
        val rows = database.outboxDao().forServer(SERVER)
        End(
            rows.singleOrNull { it.kind == PodcastOutbox.KIND }?.state,
            rows.any { it.kind == PodcastOutbox.CONFIRMED_KIND },
        )
    }

    private fun removeChannel(passes: Int = 1) =
        removePodcast(passes) { it.removeChannel(SERVER, changes.current(SERVER), "c") }

    private fun removeEpisode(passes: Int = 1) =
        removePodcast(passes) { it.removeEpisode(SERVER, changes.current(SERVER), "c", "e") }

    private fun clearRows() = runBlocking {
        database.outboxDao().forServer(SERVER).forEach { database.outboxDao().acknowledge(SERVER, it.operationId, it.revision) }
    }

    // ==== a server without the operation ====================================================================

    @Test
    fun gonicsViewNotFoundNeverConfirmsAShareRevoke() {
        answers["deleteShare"] = gonicViewNotFound
        answers["getShares"] = gonicViewNotFound

        val end = revokeShare()

        assertEquals(End("uncertain", false), end)
        assertEquals(listOf("deleteShare", "getShares"), asked.toList())
    }

    @Test
    fun gonicsViewNotFoundNeverConfirmsAPodcastRemoval() {
        for (remove in listOf(::removeChannel, ::removeEpisode)) {
            asked.clear()
            clearRows()
            answers["deletePodcastChannel"] = gonicViewNotFound
            answers["deletePodcastEpisode"] = gonicViewNotFound
            answers["getPodcasts"] = gonicViewNotFound

            assertEquals(End("uncertain", false), remove(1))
            assertEquals("the removal, then the list", 2, asked.size)
        }
    }

    // ==== the list decides ==================================================================================

    private data class ListCase(val label: String, val list: String, val end: End)

    private val confirmed = End(null, true)
    private val refused = End("refused", false)
    private val uncertain = End("uncertain", false)

    @Test
    fun aShareRevokeAnsweredNotFoundFollowsTheFreshShareList() {
        val cases = listOf(
            ListCase("the empty container", ok(""","shares":{}"""), confirmed),
            ListCase("an empty list", ok(""","shares":{"share":[]}"""), confirmed),
            ListCase("another share only", ok(""","shares":{"share":[{"id":"other"}]}"""), confirmed),
            ListCase("still listed", ok(""","shares":{"share":[{"id":"s"}]}"""), refused),
            ListCase("no container", ok(""), uncertain),
            ListCase("a null list", ok(""","shares":{"share":null}"""), uncertain),
            ListCase("an entry without an id", ok(""","shares":{"share":[{"url":"x"}]}"""), uncertain),
            ListCase("a failed read", failed(0), uncertain),
        )
        for (case in cases) {
            clearRows()
            answers["deleteShare"] = failed(70)
            answers["getShares"] = case.list
            assertEquals(case.label, case.end, revokeShare())
        }
    }

    @Test
    fun aChannelRemovalAnsweredNotFoundFollowsTheFreshChannelList() {
        val cases = listOf(
            ListCase("the empty container", ok(""","podcasts":{}"""), confirmed),
            ListCase("another channel only", ok(""","podcasts":{"channel":[{"id":"other"}]}"""), confirmed),
            ListCase("still listed", ok(""","podcasts":{"channel":[{"id":"c"}]}"""), refused),
            ListCase("no container", ok(""), uncertain),
            ListCase("a null list", ok(""","podcasts":{"channel":null}"""), uncertain),
            ListCase("an HTTP error", "not json", uncertain),
        )
        for (case in cases) {
            clearRows()
            answers["deletePodcastChannel"] = failed(70)
            answers["getPodcasts"] = case.list
            assertEquals(case.label, case.end, removeChannel())
        }
    }

    @Test
    fun anEpisodeRemovalAnsweredNotFoundFollowsTheFreshChannelList() {
        fun channel(episodes: String) = ok(""","podcasts":{"channel":[{"id":"c"$episodes}]}""")
        val cases = listOf(
            ListCase("the episode is not listed", channel(""","episode":[{"id":"other"}]"""), confirmed),
            ListCase("listed as deleted", channel(""","episode":[{"id":"e","status":"deleted"}]"""), confirmed),
            ListCase("the channel is gone", ok(""","podcasts":{}"""), confirmed),
            ListCase("still downloaded", channel(""","episode":[{"id":"e","status":"completed"}]"""), refused),
            ListCase("still listed without a status", channel(""","episode":[{"id":"e"}]"""), refused),
            ListCase("a channel without its episodes", channel(""), uncertain),
            ListCase("a null episode list", channel(""","episode":null"""), uncertain),
            ListCase("a null channel list", ok(""","podcasts":{"channel":null}"""), uncertain),
        )
        for (case in cases) {
            clearRows()
            answers["deletePodcastEpisode"] = failed(70)
            answers["getPodcasts"] = case.list
            assertEquals(case.label, case.end, removeEpisode())
        }
    }

    /** Gonic sends its empty channel list as `null`: from Gonic that proves the removal, from another server nothing. */
    @Test
    fun gonicsEmptyChannelListSentAsNullProvesTheRemoval() {
        val empty = FixtureLoader.load("gonic", "0.23.0", "getPodcasts", "after-delete").response.body.utf8()
        val another = empty.replace(""""type":"gonic"""", """"type":"another"""")
        assertNotEquals("the answer names its server", empty, another)
        val channelWithNullEpisodes = empty.replace("\"channel\":null", "\"channel\":[{\"id\":\"c\",\"episode\":null}]")
        answers["deletePodcastChannel"] = failed(70)
        answers["deletePodcastEpisode"] = failed(70)
        for ((label, list, end) in listOf(ListCase("Gonic", empty, confirmed), ListCase("another server", another, uncertain))) {
            answers["getPodcasts"] = list
            clearRows()
            assertEquals("$label, a channel", end, removeChannel())
            clearRows()
            assertEquals("$label, an episode", end, removeEpisode())
        }
        answers["getPodcasts"] = channelWithNullEpisodes
        clearRows()
        assertEquals("a null episode list of a channel", uncertain, removeEpisode())
    }

    /** The later read of an uncertain removal follows the same rule: a list sent as null proves no absence. */
    @Test
    fun aNullListNeverConfirmsAnUncertainRemovalLater() {
        answers["deleteShare"] = failed(70)
        answers["getShares"] = ok(""","shares":{"share":null}""")

        val end = revokeShare(passes = 2)

        assertEquals(uncertain, end)
        assertEquals(listOf("deleteShare", "getShares", "getShares"), asked.toList())
    }

    private companion object {
        const val SERVER = "a"
    }
}
