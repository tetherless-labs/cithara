@file:kotlin.OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@file:OptIn(markerClass = [UnstableApi::class])

package com.gesaracino.cithara.library.radio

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
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

/**
 * BS-003-001 (003-1), for a new radio station: an answer 303, 502, 503 or 504 without a Subsonic answer does not say
 * what was done with the request, so the same station is not sent again by itself and stays listed as "Not confirmed".
 * The production handler, write client, processor, list of waiting changes and database run against a local server,
 * which counts the requests it gets.
 */
@RunWith(AndroidJUnit4::class)
class RadioStationAddAnswerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    /** The status of the answer to every write; the body is not a Subsonic answer. */
    @Volatile private var writeStatus = 200
    private val written = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        context.deleteDatabase(DATABASE)
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val operation = request.requestUrl!!.pathSegments.last()
                // The list does not have the new station: it proves nothing about the request.
                if (operation == "getInternetRadioStations") return MockResponse.Builder().code(200)
                    .addHeader("Content-Type", "application/json").body(
                        """{"subsonic-response":{"status":"ok","version":"1.16.1","internetRadioStations":""" +
                            """{"internetRadioStation":[{"id":"r1","name":"other","streamUrl":"https://other.test"}]}}}""",
                    ).build()
                if (operation == "ping") return MockResponse.Builder().code(200).addHeader("Content-Type", "application/json")
                    .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""").build()
                written += operation
                val answer = MockResponse.Builder().code(writeStatus).addHeader("Content-Type", "text/plain").body("error page")
                if (writeStatus == 303) answer.addHeader("Location", "/rest/getInternetRadioStations")
                return answer.build()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
    }

    @After
    fun tearDown() {
        mock.shutdown()
        context.deleteDatabase(DATABASE)
    }

    @Test
    fun aNewStationAnswered303IsNotSentAgain() = assertNotSentAgain(303)

    @Test
    fun aNewStationAnswered502IsNotSentAgain() = assertNotSentAgain(502)

    @Test
    fun aNewStationAnswered503IsNotSentAgain() = assertNotSentAgain(503)

    @Test
    fun aNewStationAnswered504IsNotSentAgain() = assertNotSentAgain(504)

    /**
     * The user adds a station and the server answers the request with [status] alone. The app then tries again, as after
     * a reconnect; it ends, starts again on the same database, and tries twice more.
     */
    private fun assertNotSentAgain(status: Int) {
        writeStatus = status
        var database = open()
        try {
            val first = Delivery(database)
            io {
                first.handler.create(SERVER, first.changes.current(SERVER), "new", "https://new.test", null)!!
                first.processor.run(SERVER)
            }
            assertEquals("set-up: the new station reached the server", listOf("createInternetRadioStation"), written.toList())
            io { first.tryAgain() }
            database.close()
            database = open()
            io {
                val second = Delivery(database)
                second.tryAgain()
                second.tryAgain()
            }

            assertEquals("answered $status: the requests that change something", listOf("createInternetRadioStation"), written.toList())
            val change = listed(database).single()
            assertEquals("answered $status", PendingChangeState.UNCERTAIN, change.state)
            assertEquals("listed as \"Not confirmed\"", R.string.pending_change_state_uncertain, change.stateLabel())
            assertFalse("no Retry that would send it again", change.canRetry)
        } finally {
            database.close()
        }
    }

    /** What the app builds for the delivery of station changes; a new one is what a new process has. */
    private class Delivery(database: AppDatabase) {
        val changes = ServerChangeCounter()
        private val store = OutboxStore(database, changes)
        private val factory = LibraryRemoteDataSourceFactory(database.serverDao())
        val handler = RadioOutbox(database, changes, RadioSnapshotReader(factory), OutboxWriteClient(factory))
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

    private fun <T> io(body: suspend () -> T): T = runBlocking { withTimeout(20_000) { body() } }

    private companion object {
        const val SERVER = "station-add-server"
        const val DATABASE = "radio-station-add-answer-test"
    }
}
