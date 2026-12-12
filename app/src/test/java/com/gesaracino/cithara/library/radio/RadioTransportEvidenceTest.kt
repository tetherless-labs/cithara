package com.gesaracino.cithara.library.radio

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.SubsonicPreferences
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
@kotlin.OptIn(ExperimentalOkHttpApi::class)
class RadioTransportEvidenceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "radio-transport-evidence"
    @After fun cleanup() { context.deleteDatabase(name) }
    @Test fun appliedCreateWithLostReplyIsNotRepeatedAfterRestart() = runBlocking {
        val synthetic = MockWebServer()
        synthetic.start(InetAddress.getByName("127.0.0.1"), 0)
        try {
            val applied = AtomicInteger()
            synthetic.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    applied.incrementAndGet()
                    return MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()
                }
            }
            val client = Subsonic(SubsonicPreferences().apply {
                serverUrl = "http://127.0.0.1:${synthetic.port}"; username = "synthetic-user"
            })
            val http = OkHttpClient.Builder().connectTimeout(2, TimeUnit.SECONDS).readTimeout(2, TimeUnit.SECONDS).build()
            val retrofit = Retrofit.Builder().baseUrl(client.url).client(http).addConverterFactory(GsonConverterFactory.create()).build()
            val dispatchers = object : DispatcherProvider {
                override val main: CoroutineDispatcher = Dispatchers.IO
                override val default: CoroutineDispatcher = Dispatchers.IO
                override val io: CoroutineDispatcher = Dispatchers.IO
            }
            val network = OutboxWriteClient({ client }, { false }, { retrofit }, dispatchers)
            var db = TestDatabases.buildProduction(context, name)
            db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
            var changes = ServerChangeCounter()
            val station = RadioStationValue("observed", "station", "https://stream.test", null)
            fun handler() = RadioOutbox(db, changes, { RadioRead.Fresh(if (applied.get() == 0) emptyList() else listOf(station)) },
                network::send, { _, _ -> true }, { _, _ -> }, { false })
            var outbox = handler()
            val temp = outbox.create("a", 0, "station", "https://stream.test", null)!!
            OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox)).run("a")
            assertEquals(1, applied.get())
            assertEquals(OutboxProcessor.UNCERTAIN, db.outboxDao().get("a", "radio:$temp")!!.state)
            db.close()
            db = TestDatabases.buildProduction(context, name); changes = ServerChangeCounter(); outbox = handler()
            val processor = OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox))
            processor.run("a"); processor.run("a")
            assertEquals(1, applied.get()); assertEquals(1, synthetic.requestCount)
            assertEquals("observed", outbox.overlay("a", emptyList()).single().pendingCandidate)
            val row = db.outboxDao().get("a", "radio:$temp")!!
            assertTrue(outbox.resolveCandidate("a", 0, temp, row.revision))
            assertNull(db.outboxDao().get("a", "radio:$temp"))
            db.close()
        } finally { synthetic.shutdown() }
    }
}
