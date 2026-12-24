package com.gesaracino.cithara.library.plays

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.SubsonicPreferences
import com.google.gson.JsonParser
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** Synthetic evidence for the real B02 network interceptor and Room delivery state. */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
@kotlin.OptIn(ExperimentalOkHttpApi::class)
class PlayDeliveryEvidenceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "play-delivery-evidence"
    private val servers = mutableListOf<MockWebServer>()
    private val io = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.IO
        override val io: CoroutineDispatcher = Dispatchers.IO
    }
    @After fun cleanup() { servers.forEach { it.shutdown() }; context.deleteDatabase(name) }
    private fun server(id: String) = Server(id, id, "synthetic-user", "", "https://example.test", 0, false, null)
    private fun client(port: Int): Subsonic = Subsonic(SubsonicPreferences().apply {
        serverUrl = "http://127.0.0.1:$port"
        username = "synthetic-user"
    })
    private fun writer(client: Subsonic): OutboxWriteClient {
        val http = OkHttpClient.Builder().connectTimeout(2, TimeUnit.SECONDS).readTimeout(2, TimeUnit.SECONDS).build()
        val retrofit = Retrofit.Builder().baseUrl(client.url).client(http)
            .addConverterFactory(GsonConverterFactory.create()).build()
        return OutboxWriteClient({ client }, { false }, { retrofit }, io)
    }
    private fun server(port: Int? = null): MockWebServer = MockWebServer().also {
        if (port == null) it.start(InetAddress.getByName("127.0.0.1"), 0)
        else it.start(InetAddress.getByName("127.0.0.1"), port)
        servers += it
    }

    private fun ok() = MockResponse.Builder().addHeader("Content-Type", "application/json")
        .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""").build()

    @Test fun appliedPlayWithLostResponseAndProcessDeathIsNeverReplayed() = runBlocking {
        val synthetic = server()
        val applied = AtomicInteger()
        val capturedTime = AtomicReference<String>()
        synthetic.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.requestUrl!!.pathSegments.last() != "scrobble") return ok() // The check before the report.
                capturedTime.set(request.requestUrl!!.queryParameter("time"))
                applied.incrementAndGet() // The synthetic server applies the play before losing its reply.
                return MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()
            }
        }
        val network = writer(client(synthetic.port))
        var db = TestDatabases.buildProduction(context, name)
        db.serverDao().insertNew(server("a"))
        var changes = ServerChangeCounter(); var store = OutboxStore(db, changes)
        val answered = CompletableDeferred<WriteResult>()
        var plays = PlayReportOutbox(db, store, changes, { serverId, revision, operation, parameters ->
            val result = network.send(serverId, revision, operation, parameters)
            if (operation != WriteOperation.SCROBBLE) return@PlayReportOutbox result
            answered.complete(result)
            awaitCancellation() // Simulate process death before the uncertain result is stored.
        }, { true }, {})
        assertTrue(plays.enqueue("a", 0, "synthetic-song", 1700000123456L))
        val running = async { OutboxProcessor(db.outboxDao(), store, changes, listOf(plays)).run("a") }
        assertTrue(answered.await() is WriteResult.Uncertain)
        assertEquals(1, applied.get()); assertEquals("1700000123456", capturedTime.get())
        running.cancelAndJoin()
        assertEquals(OutboxProcessor.SENDING, db.outboxDao().forServer("a").single().state)
        db.close()

        db = TestDatabases.buildProduction(context, name)
        changes = ServerChangeCounter(); store = OutboxStore(db, changes)
        plays = PlayReportOutbox(db, store, changes, network::send, { true }, {})
        var now = 1700000123456L
        val recovered = OutboxProcessor(db.outboxDao(), store, changes, listOf(plays), { now })
        // The dead process had already noted the report as sent: the play stays uncertain, however late a pass comes.
        repeat(4) {
            assertFalse(recovered.run("a"))
            assertEquals(OutboxProcessor.UNCERTAIN, db.outboxDao().forServer("a").single().state)
            now += 3_700_000L
        }
        assertEquals(1, applied.get()); assertEquals("1700000123456", capturedTime.get())
        assertEquals("one check and one report", 2, synthetic.requestCount)
        db.close()
    }

    @Test fun connectionRefusedBeforeDispatchRetriesWithOriginalTime() = runBlocking {
        val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val network = writer(client(port))
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val plays = PlayReportOutbox(db, store, changes, network::send, { true }, {})
        var now = 1000L
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(plays), { now })
        plays.enqueue("a", 0, "synthetic-song", 555)
        assertTrue(processor.run("a"))
        val retry = db.outboxDao().forServer("a").single()
        assertEquals(OutboxProcessor.RETRY, retry.state)
        assertEquals(1, retry.attempts)
        // Nothing reached a server, and the saved play says that it was not sent.
        assertFalse(JsonParser.parseString(retry.payload).asJsonObject.get("sent").asBoolean)
        val synthetic = server(port)
        synthetic.enqueue(ok())
        synthetic.enqueue(ok())
        now = retry.nextAttemptAt
        assertFalse(processor.run("a"))
        val check = synthetic.takeRequest(5, TimeUnit.SECONDS)!!.requestUrl!!
        assertEquals("ping", check.pathSegments.last())
        assertNull(check.queryParameter("time"))
        assertNull(check.queryParameter("id"))
        val report = synthetic.takeRequest(5, TimeUnit.SECONDS)!!.requestUrl!!
        assertEquals("scrobble", report.pathSegments.last())
        assertEquals("synthetic-song", report.queryParameter("id"))
        assertEquals("555", report.queryParameter("time"))
        assertEquals(2, synthetic.requestCount)
        assertTrue(db.outboxDao().forServer("a").isEmpty())
        db.close()
    }
}
