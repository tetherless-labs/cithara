@file:kotlin.OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@file:OptIn(markerClass = [UnstableApi::class])

package com.gesaracino.cithara.library.podcast

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.PendingChange
import com.gesaracino.cithara.library.outbox.PendingChangeState
import com.gesaracino.cithara.library.outbox.UnsentChangesList
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.offline.stateLabel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

/**
 * BS-003-001 (003-1), for a new podcast channel: an answer without a Subsonic answer does not say whether a gateway or
 * the server handled the request, so the same add is not sent again by itself and stays listed as "Not confirmed". The
 * production handler, write client, processor, list of waiting changes and database run against a local server, which
 * counts the requests it gets.
 */
@RunWith(AndroidJUnit4::class)
class PodcastChannelAddAnswerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val specification = SpecificationRule()

    /** The status of the answer to every write; the body is not a Subsonic answer. */
    @Volatile private var writeStatus = 200
    private val written = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        context.deleteDatabase(DATABASE)
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val operation = request.requestUrl!!.pathSegments.last()
                if (operation !in WRITES) return channels()
                written += operation
                val answer = MockResponse.Builder().code(writeStatus).addHeader("Content-Type", "text/plain").body("error page")
                if (writeStatus == 303) answer.addHeader("Location", "/rest/getPodcasts")
                return answer.build()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    @After
    fun tearDown() {
        mock.shutdown()
        context.deleteDatabase(DATABASE)
    }

    @Test
    fun aNewChannelAnswered502Or504IsNotSentAgain() {
        for (status in listOf(502, 504)) {
            context.deleteDatabase(DATABASE)
            written.clear()
            assertNotSentAgain(status)
        }
    }

    @Test
    @KnownDeviation("BS-003-001", "a new podcast channel answered 503: 3 requests, listed as WAITING")
    fun aNewChannelAnswered503IsNotSentAgain() = assertNotSentAgain(503)

    @Test
    @KnownDeviation("BS-003-001", "a new podcast channel answered 303: 3 requests, listed as WAITING")
    fun aNewChannelAnswered303IsNotSentAgain() = assertNotSentAgain(303)

    /** A removal sets a state: the same answers leave it waiting, and it is sent again. */
    @Test
    fun aRemovalAnsweredByAGatewayKeepsItsRetry() {
        val removals: List<Pair<String, suspend (PodcastOutbox) -> Boolean>> = listOf(
            "deletePodcastChannel" to { it.removeChannel(SERVER, 0, "c1") },
            "deletePodcastEpisode" to { it.removeEpisode(SERVER, 0, "c1", "e1") },
        )
        for (status in listOf(502, 503, 504)) for ((operation, remove) in removals) {
            context.deleteDatabase(DATABASE)
            written.clear()
            writeStatus = status
            val database = open()
            try {
                val delivery = Delivery(database)
                io {
                    assertTrue(remove(delivery.handler))
                    delivery.processor.run(SERVER)
                }
                assertEquals("$operation $status", PendingChangeState.WAITING, listed(database).single().state)
                io { delivery.tryAgain() }
                assertEquals("$operation $status", listOf(operation, operation), written.toList())
            } finally {
                database.close()
            }
        }
    }

    // ---- the add ------------------------------------------------------------------------------------------------------------

    /**
     * The user adds a channel and the server answers the request with [status] alone. The app then tries again, as after
     * a reconnect; it ends, starts again on the same database, and tries once more.
     */
    private fun assertNotSentAgain(status: Int) {
        writeStatus = status
        var database = open()
        try {
            val first = Delivery(database)
            io {
                assertTrue(first.handler.add(SERVER, first.changes.current(SERVER), FEED))
                first.processor.run(SERVER)
            }
            assertEquals("set-up: the add reached the server", listOf("createPodcastChannel"), written.toList())
            io { first.tryAgain() }
            database.close()
            database = open()
            io { Delivery(database).tryAgain() }

            val changes = listed(database)
            assertEquals("set-up: the change is still listed", 1, changes.size)
            val change = changes.single()
            assertTrue(
                "a new podcast channel answered $status: ${written.size} requests, listed as ${change.state}",
                written.size == 1 && change.state == PendingChangeState.UNCERTAIN,
            )
            assertEquals("listed as \"Not confirmed\"", R.string.pending_change_state_uncertain, change.stateLabel())
            assertFalse("no Retry that would send it again", change.canRetry)
        } finally {
            database.close()
        }
    }

    /** What the app builds for the delivery of podcast changes; a new one is what a new process has. */
    private class Delivery(database: AppDatabase) {
        val changes = ServerChangeCounter()
        private val store = OutboxStore(database, changes)
        private val factory = LibraryRemoteDataSourceFactory(database.serverDao())
        val handler = PodcastOutbox(database.outboxDao(), store, factory, OutboxWriteClient(factory))
        val processor = OutboxProcessor(database.outboxDao(), store, changes, listOf(handler))

        /** What a reconnect does: the waiting changes are due now, and a pass runs. */
        suspend fun tryAgain() {
            store.makeRetryDue(SERVER, System.currentTimeMillis())
            processor.run(SERVER)
        }
    }

    private fun open(): AppDatabase = TestDatabases.buildProduction(context, DATABASE).also { database ->
        io {
            if (database.serverDao().getById(SERVER) == null) {
                database.serverDao().insertNew(
                    Server(SERVER, SERVER, "synthetic", "synthetic", mock.url("/").toString().trimEnd('/'), 0, false, null),
                )
            }
        }
    }

    private fun listed(database: AppDatabase): List<PendingChange> = io { UnsentChangesList(db = { database }).list(SERVER) }

    /** A list that does not have the added feed: it proves nothing about the add. */
    private fun channels() = MockResponse.Builder().code(200).addHeader("Content-Type", "application/json").body(
        """{"subsonic-response":{"status":"ok","version":"1.16.1","podcasts":{"channel":[""" +
            """{"id":"c1","url":"https://other.test/feed","episode":[{"id":"e1","status":"completed"}]}]}}}""",
    ).build()

    private fun <T> io(body: suspend () -> T): T = runBlocking { withTimeout(20_000) { body() } }

    private companion object {
        const val SERVER = "podcast-add-server"
        const val DATABASE = "podcast-channel-add-answer-test"
        const val FEED = "https://feed.test/new"
        val WRITES = setOf("createPodcastChannel", "deletePodcastChannel", "deletePodcastEpisode")
    }
}
