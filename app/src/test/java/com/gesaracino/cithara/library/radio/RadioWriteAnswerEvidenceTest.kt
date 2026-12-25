package com.gesaracino.cithara.library.radio

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.SubsonicPreferences
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import com.gesaracino.cithara.testutil.FakeSharedPreferences
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.net.InetAddress

/**
 * What the radio outbox makes of the real answers of a server to a write, through the real write transport: an
 * answer that only looks like "no such operation" (Ampache's error 0 "Error creating response.", a 404, 410 or 501
 * without a Subsonic body) leaves the change unresolved and is never remembered; error 50 is a permission refusal
 * of a request that was sent; an ok answer is remembered for its own operation only.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
@kotlin.OptIn(ExperimentalOkHttpApi::class)
class RadioWriteAnswerEvidenceTest {
    private val remote = MockWebServer()
    private val db: AppDatabase = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
    private val changes = ServerChangeCounter()
    private val store = ServerProfileStore(FakeSharedPreferences())
    private var stations = listOf<RadioStationValue>()
    private val original = RadioStationValue("r1", "original", "https://stream.test", null)
    private val ampacheError = """{"subsonic-response":{"status":"failed","version":"1.16.1","type":"ampache","serverVersion":"8.4.0","openSubsonic":true,"error":{"code":0,"message":"Error creating response.","helpUrl":"https://host.invalid/api/subsonic"}}}"""

    @Before fun start() {
        remote.start(InetAddress.getByName("127.0.0.1"), 0)
        db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
        db.internetRadioStationDao().insertFor("a", InternetRadioStationCache(id = "r1", name = "original", streamUrl = "https://stream.test"))
        stations = listOf(original)
    }

    @After fun stop() { remote.shutdown(); db.close() }

    private fun outbox(): RadioOutbox {
        val client = Subsonic(SubsonicPreferences().apply { serverUrl = "http://127.0.0.1:${remote.port}"; username = "user" })
        val retrofit = Retrofit.Builder().baseUrl(client.url).client(OkHttpClient()).addConverterFactory(GsonConverterFactory.create()).build()
        val dispatchers = object : DispatcherProvider {
            override val main: CoroutineDispatcher = Dispatchers.IO
            override val default: CoroutineDispatcher = Dispatchers.IO
            override val io: CoroutineDispatcher = Dispatchers.IO
        }
        val network = OutboxWriteClient({ client }, { false }, { retrofit }, dispatchers)
        return RadioOutbox(db, changes, { RadioRead.Fresh(stations) }, network::send, { false },
            { RadioCapabilities.forServer(it, store) }, network::sendAnswer)
    }

    private fun json(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    private fun text(code: Int) = MockResponse.Builder().code(code).addHeader("Content-Type", "text/plain").body("nope").build()

    private fun failed(code: Int) = json("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"x"}}}""")

    private suspend fun deliver(outbox: RadioOutbox) { OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox)).run("a") }

    private fun nothingNegativeIsStored() {
        assertTrue(store.get("a").unsupportedOperations.isEmpty())
        assertTrue(store.get("a").supportedOperations.isEmpty())
    }

    @Test fun aCreateAnsweredWithAmpachesErrorZeroIsUncertainAndNeverSentAgain() = runBlocking {
        remote.enqueue(json(ampacheError))
        val outbox = outbox()
        val temp = outbox.create("a", 0, "station", "https://stream.test", null)!!
        deliver(outbox); deliver(outbox)
        assertEquals(1, remote.requestCount)
        assertEquals(OutboxProcessor.UNCERTAIN, db.outboxDao().get("a", "radio:$temp")!!.state)
        nothingNegativeIsStored()
    }

    @Test fun aCreateAnsweredWithAMissingRouteAndNoBodyIsUncertain() = runBlocking {
        for (status in listOf(404, 410, 501)) {
            remote.enqueue(text(status))
            val outbox = outbox()
            val temp = outbox.create("a", 0, "station $status", "https://stream.test", null)!!
            deliver(outbox)
            assertEquals("HTTP $status", OutboxProcessor.UNCERTAIN, db.outboxDao().get("a", "radio:$temp")!!.state)
        }
        nothingNegativeIsStored()
    }

    @Test fun anUpdateAnsweredWithAMissingRouteAndNoBodyIsUncertain() = runBlocking {
        remote.enqueue(text(404))
        val outbox = outbox()
        assertTrue(outbox.edit("a", 0, "r1", "edited", "https://stream.test", null))
        deliver(outbox)
        assertEquals(OutboxProcessor.UNCERTAIN, db.outboxDao().get("a", "radio:r1")!!.state)
        nothingNegativeIsStored()
    }

    @Test fun aDeleteAnsweredWithErrorZeroIsUncertain() = runBlocking {
        remote.enqueue(json(ampacheError))
        val outbox = outbox()
        assertTrue(outbox.delete("a", 0, "r1"))
        deliver(outbox)
        assertEquals(OutboxProcessor.UNCERTAIN, db.outboxDao().get("a", "radio:r1")!!.state)
        nothingNegativeIsStored()
    }

    private fun genericError(code: Int) = """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"Something went wrong"}}}"""

    /** A Subsonic error 0 under each HTTP status: the answer says nothing about whether the server applied the write. */
    private val errorZeroAnswers = listOf(
        "404 with error 0" to { json(ampacheError, 404) },
        "410 with error 0" to { json(ampacheError, 410) },
        "500 with error 0" to { json(ampacheError, 500) },
        "200 with error 0" to { json(ampacheError, 200) },
        // A generic message matches no "not supported" shape: the shared classification is a plain HTTP refusal.
        "404 with a generic error 0" to { json(genericError(0), 404) },
        "410 with a generic error 0" to { json(genericError(0), 410) },
        "404 with a generic error 1" to { json(genericError(1), 404) },
    )

    @Test fun aCreateAnsweredWithAnErrorBodyUnderAnyStatusIsUncertainNeverKeptAndNeverSentAgain() = runBlocking {
        for ((label, answer) in errorZeroAnswers) {
            val before = remote.requestCount
            remote.enqueue(answer())
            val outbox = outbox()
            val temp = outbox.create("a", 0, "station $label", "https://stream.test", null)!!
            deliver(outbox); deliver(outbox)
            assertEquals(label, 1, remote.requestCount - before)
            assertEquals(label, OutboxProcessor.UNCERTAIN, db.outboxDao().get("a", "radio:$temp")!!.state)
            val shown = outbox.overlay("a", emptyList()).single { it.pendingKey == temp }
            assertEquals(label, null, shown.pendingReason)
            assertTrue(label, shown.pendingSent)
            assertFalse(label, RadioKeepOnDevice.allowed(shown.pendingAction, shown.pendingState, shown.pendingReason, shown.pendingSent))
            assertFalse(label, outbox.keepOnDevice("a", 0, temp, db.outboxDao().get("a", "radio:$temp")!!.revision))
            assertNotNull(label, db.outboxDao().get("a", "radio:$temp"))
        }
        nothingNegativeIsStored()
    }

    @Test fun aCreateAnswered401WithAnErrorZeroBodyWaitsForSignInAndIsSentOnce() = runBlocking {
        val generic = """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"x"}}}"""
        for (status in listOf(401)) for ((label, body) in listOf("Ampache text" to ampacheError, "generic" to generic)) {
            val before = remote.requestCount
            remote.enqueue(json(body, status))
            val outbox = outbox()
            val temp = outbox.create("a", 0, "station $status $label", "https://stream.test", null)!!
            deliver(outbox)
            assertEquals("HTTP $status $label", OutboxProcessor.AUTH, db.outboxDao().get("a", "radio:$temp")!!.state)
            assertEquals("HTTP $status $label", 1, remote.requestCount - before)
            val shown = outbox.overlay("a", emptyList()).single { it.pendingKey == temp }
            assertEquals("HTTP $status $label", RadioDeliveryReason.AUTHENTICATION_AFTER_SEND, shown.pendingReason)
            assertTrue("HTTP $status $label", shown.pendingSent)
            assertTrue("HTTP $status $label", RadioKeepOnDevice.allowed(shown.pendingAction, shown.pendingState, shown.pendingReason, shown.pendingSent))
            assertTrue("HTTP $status $label", com.gesaracino.cithara.ui.adapter.RadioPendingPresentations.of(shown.pendingState, shown.pendingReason, shown.pendingAction, shown.pendingSent).card!!.keepOnDevice)
            assertTrue("HTTP $status $label", outbox.keepOnDevice("a", 0, temp, db.outboxDao().get("a", "radio:$temp")!!.revision))
            assertEquals("HTTP $status $label", null, db.outboxDao().get("a", "radio:$temp"))
        }
        nothingNegativeIsStored()
    }

    /** HTTP 403 without a documented code does not say whether the station was created, unlike 401. */
    @Test fun aCreateAnswered403WithoutADocumentedCodeIsUncertainNeverKeptAndSentOnce() = runBlocking {
        for ((label, answer) in listOf("Ampache text" to { json(ampacheError, 403) }, "generic" to { json(genericError(0), 403) },
            "unlisted code" to { json(genericError(75), 403) }, "no body" to { text(403) })) {
            val before = remote.requestCount
            remote.enqueue(answer())
            val outbox = outbox()
            val temp = outbox.create("a", 0, "station $label", "https://stream.test", null)!!
            deliver(outbox); deliver(outbox); deliver(outbox)
            assertEquals(label, 1, remote.requestCount - before)
            assertEquals(label, OutboxProcessor.UNCERTAIN, db.outboxDao().get("a", "radio:$temp")!!.state)
            val shown = outbox.overlay("a", emptyList()).single { it.pendingKey == temp }
            assertEquals(label, null, shown.pendingReason)
            assertFalse(label, RadioKeepOnDevice.allowed(shown.pendingAction, shown.pendingState, shown.pendingReason, shown.pendingSent))
        }
        nothingNegativeIsStored()
    }

    @Test fun aCreateAnswered403WithError50IsRefusedAfterSendingForPermissionAndKeepIsOffered() = runBlocking {
        remote.enqueue(json("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":50,"message":"x"}}}""", 403))
        val outbox = outbox()
        val temp = outbox.create("a", 0, "station", "https://stream.test", null)!!
        deliver(outbox)
        assertEquals(1, remote.requestCount)
        assertEquals(OutboxProcessor.REFUSED, db.outboxDao().get("a", "radio:$temp")!!.state)
        val shown = outbox.overlay("a", emptyList()).single()
        assertEquals(RadioDeliveryReason.PERMISSION_AFTER_SEND, shown.pendingReason)
        assertTrue(RadioKeepOnDevice.allowed(shown.pendingAction, shown.pendingState, shown.pendingReason, shown.pendingSent))
        nothingNegativeIsStored()
    }

    @Test fun anUpdateAnsweredWithAnErrorBodyUnderAnyStatusIsUncertain() = runBlocking {
        for ((label, answer) in errorZeroAnswers) {
            remote.enqueue(answer())
            val outbox = outbox()
            assertTrue(label, outbox.edit("a", 0, "r1", "edited $label", "https://stream.test", null))
            deliver(outbox)
            assertEquals(label, OutboxProcessor.UNCERTAIN, db.outboxDao().get("a", "radio:r1")!!.state)
            assertTrue(label, db.outboxDao().deleteKindForKey("a", "radio:r1", RadioOutbox.KIND) == 1)
        }
        nothingNegativeIsStored()
    }

    @Test fun aDeleteAnsweredWithAnErrorBodyUnderAnyStatusIsUncertain() = runBlocking {
        for ((label, answer) in errorZeroAnswers) {
            remote.enqueue(answer())
            val outbox = outbox()
            assertTrue(label, outbox.delete("a", 0, "r1"))
            deliver(outbox)
            assertEquals(label, OutboxProcessor.UNCERTAIN, db.outboxDao().get("a", "radio:r1")!!.state)
            assertTrue(label, db.outboxDao().deleteKindForKey("a", "radio:r1", RadioOutbox.KIND) == 1)
        }
        nothingNegativeIsStored()
    }

    @Test fun aWriteAnswered50IsRefusedWithThePermissionReasonAfterSending() = runBlocking {
        remote.enqueue(failed(50))
        val outbox = outbox()
        assertTrue(outbox.edit("a", 0, "r1", "edited", "https://stream.test", null))
        deliver(outbox)
        assertEquals(OutboxProcessor.REFUSED, db.outboxDao().get("a", "radio:r1")!!.state)
        val shown = outbox.overlay("a", emptyList()).single()
        assertEquals(RadioDeliveryReason.PERMISSION_AFTER_SEND, shown.pendingReason)
        assertTrue(RadioDeliveryReason.requestWasSent(shown.pendingReason))
        nothingNegativeIsStored()
    }

    /**
     * Every write answered HTTP 501 with a Subsonic error body is "not supported" for the shared classification; the
     * radio outbox reads what the body decided: error 50 a permission refusal, 10 (and 20 or 30) a refusal after
     * sending, 70 a refusal after sending, error 0 an unresolved write.
     */
    private fun answered501(code: Int, message: String) =
        json("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"$message"}}}""", 501)

    private data class Expected(val state: String, val reason: String?)

    private val answeredWith501 = listOf(
        Triple(50, "x", Expected(OutboxProcessor.REFUSED, RadioDeliveryReason.PERMISSION_AFTER_SEND)),
        Triple(10, "x", Expected(OutboxProcessor.REFUSED, RadioDeliveryReason.REFUSED_AFTER_SEND)),
        Triple(20, "x", Expected(OutboxProcessor.REFUSED, RadioDeliveryReason.REFUSED_AFTER_SEND)),
        Triple(30, "x", Expected(OutboxProcessor.REFUSED, RadioDeliveryReason.REFUSED_AFTER_SEND)),
        Triple(70, "x", Expected(OutboxProcessor.REFUSED, RadioDeliveryReason.REFUSED_AFTER_SEND)),
        Triple(0, "x", Expected(OutboxProcessor.UNCERTAIN, null)),
        // A body whose message is a known "not supported" text takes the same shared path: the evidence still decides.
        Triple(0, "Not implemented.", Expected(OutboxProcessor.UNCERTAIN, null)),
        Triple(50, "Not implemented.", Expected(OutboxProcessor.REFUSED, RadioDeliveryReason.PERMISSION_AFTER_SEND)),
        Triple(10, "Requested action getX is not supported", Expected(OutboxProcessor.REFUSED, RadioDeliveryReason.REFUSED_AFTER_SEND)),
    )

    @Test fun aCreateAnswered501WithASubsonicErrorBodyIsMappedFromItsEvidence() = runBlocking {
        for ((code, message, expected) in answeredWith501) {
            val label = "error $code \"$message\""
            remote.enqueue(answered501(code, message))
            val outbox = outbox()
            val temp = outbox.create("a", 0, "station $code $message", "https://stream.test", null)!!
            deliver(outbox)
            assertEquals(label, expected.state, db.outboxDao().get("a", "radio:$temp")!!.state)
            val shown = outbox.overlay("a", emptyList()).single { it.pendingKey == temp }
            assertEquals(label, expected.reason, shown.pendingReason)
            // Keep follows the shared rule: a refusal that guarantees the server did not create the station.
            assertEquals(label, expected.state == OutboxProcessor.REFUSED,
                RadioKeepOnDevice.allowed(shown.pendingAction, shown.pendingState, shown.pendingReason, shown.pendingSent))
        }
        nothingNegativeIsStored()
    }

    @Test fun anUpdateAnswered501WithASubsonicErrorBodyIsMappedFromItsEvidence() = runBlocking {
        for ((code, message, expected) in answeredWith501) {
            val label = "error $code \"$message\""
            remote.enqueue(answered501(code, message))
            val outbox = outbox()
            assertTrue(label, outbox.edit("a", 0, "r1", "edited $code $message", "https://stream.test", null))
            deliver(outbox)
            assertEquals(label, expected.state, db.outboxDao().get("a", "radio:r1")!!.state)
            assertEquals(label, expected.reason, outbox.overlay("a", emptyList()).single().pendingReason)
            assertEquals(label, 1, db.outboxDao().deleteKindForKey("a", "radio:r1", RadioOutbox.KIND))
        }
        nothingNegativeIsStored()
    }

    @Test fun aDeleteAnswered501WithASubsonicErrorBodyIsMappedFromItsEvidence() = runBlocking {
        for ((code, message, expected) in answeredWith501) {
            val label = "error $code \"$message\""
            remote.enqueue(answered501(code, message))
            val outbox = outbox()
            assertTrue(label, outbox.delete("a", 0, "r1"))
            deliver(outbox)
            assertEquals(label, expected.state, db.outboxDao().get("a", "radio:r1")!!.state)
            assertEquals(label, expected.reason, outbox.overlay("a", emptyList()).single().pendingReason)
            assertEquals(label, 1, db.outboxDao().deleteKindForKey("a", "radio:r1", RadioOutbox.KIND))
        }
        nothingNegativeIsStored()
    }

    @Test fun aRefusedUpdateIsNotSentAgainByTheNextPass() = runBlocking {
        remote.enqueue(answered501(50, "x"))
        val outbox = outbox()
        assertTrue(outbox.edit("a", 0, "r1", "edited", "https://stream.test", null))
        deliver(outbox); deliver(outbox)
        assertEquals(1, remote.requestCount)
        assertEquals(OutboxProcessor.REFUSED, db.outboxDao().get("a", "radio:r1")!!.state)
    }

    @Test fun anotherRefusalIsRefusedAfterSending() = runBlocking {
        remote.enqueue(failed(10))
        val outbox = outbox()
        assertTrue(outbox.edit("a", 0, "r1", "edited", "https://stream.test", null))
        deliver(outbox)
        assertEquals(OutboxProcessor.REFUSED, db.outboxDao().get("a", "radio:r1")!!.state)
        assertEquals(RadioDeliveryReason.REFUSED_AFTER_SEND, outbox.overlay("a", emptyList()).single().pendingReason)
    }

    @Test fun anOkUpdateIsRememberedForTheUpdateOnly() = runBlocking {
        remote.enqueue(json("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""))
        val outbox = outbox()
        assertTrue(outbox.edit("a", 0, "r1", "edited", "https://stream.test", null))
        deliver(outbox)
        assertEquals(null, db.outboxDao().get("a", "radio:r1"))
        assertEquals(setOf(RadioCapabilities.UPDATE), store.get("a").supportedOperations.keys)
    }
}
