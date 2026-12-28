@file:kotlin.OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@file:OptIn(markerClass = [UnstableApi::class])

package com.gesaracino.cithara.library.radio

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.R
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.ui.adapter.RadioPendingPresentations
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A station change that the server refuses, before it is sent (the station list read before every change) and after:
 * how often the server is asked, what the person is told and whether "Keep on this device" is offered. The production
 * handler, list reader, write client and Room run against a local mock server.
 */
@RunWith(AndroidJUnit4::class)
class RadioRefusalTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    /** The answers of the list read and of the write; [asked] holds the operations in order. */
    @Volatile private var list: () -> MockResponse = { stations() }
    @Volatile private var write: () -> MockResponse = { json(OK) }
    private val asked = CopyOnWriteArrayList<String>()

    private lateinit var db: AppDatabase
    private val changes = ServerChangeCounter()
    private var now = System.currentTimeMillis()

    @Before fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val operation = request.requestUrl!!.pathSegments.last()
                asked += operation
                return if (operation == "getInternetRadioStations") list() else write()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        reset()
    }

    @After fun tearDown() {
        mock.shutdown()
        db.close()
    }

    private fun reset() {
        if (::db.isInitialized) db.close()
        db = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        db.serverDao().insertNew(Server(SERVER, SERVER, "synthetic", "synthetic", mock.url("/").toString().trimEnd('/'), 0, false, null))
        db.internetRadioStationDao().insertFor(SERVER, InternetRadioStationCache(id = "r1", name = "original", streamUrl = "https://stream.test"))
        list = { stations() }
        write = { json(OK) }
        asked.clear()
    }

    private fun json(body: String, status: Int = 200) =
        MockResponse.Builder().code(status).addHeader("Content-Type", "application/json").body(body).build()

    private fun page(status: Int) =
        MockResponse.Builder().code(status).addHeader("Content-Type", "text/plain").body("error page").build()

    private fun failed(code: Int, status: Int = 200) =
        json("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"x"}}}""", status)

    private fun stations() = json("""{"subsonic-response":{"status":"ok","version":"1.16.1","internetRadioStations":{"internetRadioStation":[{"id":"r1","name":"original","streamUrl":"https://stream.test"}]}}}""")

    private fun outbox() = LibraryRemoteDataSourceFactory(db.serverDao()).let { factory ->
        RadioOutbox(db, changes, RadioSnapshotReader(factory), OutboxWriteClient(factory))
    }

    private suspend fun deliver(outbox: RadioOutbox, passes: Int = 1) {
        val processor = OutboxProcessor(db.outboxDao(), OutboxStore(db, changes), changes, listOf(outbox), { now })
        repeat(passes) {
            processor.run(SERVER)
            now += 3_600_000 // every backed-off row is due again
        }
    }

    private enum class Action { CREATE, EDIT, DELETE }

    private suspend fun save(outbox: RadioOutbox, action: Action): String {
        val epoch = changes.current(SERVER)
        return when (action) {
            Action.CREATE -> outbox.create(SERVER, epoch, "new", "https://new.test", null)!!
            Action.EDIT -> "r1".also { check(outbox.edit(SERVER, epoch, "r1", "edited", "https://stream.test", null)) }
            Action.DELETE -> "r1".also { check(outbox.delete(SERVER, epoch, "r1")) }
        }
    }

    private suspend fun row(key: String) = db.outboxDao().get(SERVER, "radio:$key")!!
    private fun shown(outbox: RadioOutbox, key: String) = outbox.overlay(SERVER, emptyList()).single { it.pendingKey == key }
    private fun keepOffered(outbox: RadioOutbox, key: String): Boolean = shown(outbox, key).let {
        RadioPendingPresentations.of(it.pendingState, it.pendingReason, it.pendingAction, it.pendingSent).card?.keepOnDevice == true
    }
    private fun message(outbox: RadioOutbox, key: String): Int? = shown(outbox, key).let {
        RadioPendingPresentations.of(it.pendingState, it.pendingReason, it.pendingAction, it.pendingSent).card?.message
    }

    private val writes get() = asked.count { it != "getInternetRadioStations" }
    private val reads get() = asked.count { it == "getInternetRadioStations" }

    @Test fun aRefusedListIsARefusalWithNothingSentAndAskedOnce() = runBlocking {
        val refusals = listOf<Pair<String, () -> MockResponse>>("403" to { page(403) }, "403 with error 0" to { failed(0, 403) },
            "error 60" to { failed(60) }, "403 with error 60" to { failed(60, 403) }, "error 43" to { failed(43) },
            "error 10" to { failed(10) }, "400" to { page(400) })
        for ((label, answer) in refusals) for (action in Action.entries) {
            val cell = "$action, $label"
            reset()
            list = answer
            val outbox = outbox()
            val key = save(outbox, action)
            deliver(outbox, 3)
            assertEquals(cell, 1, reads)
            assertEquals(cell, 0, writes)
            assertEquals(cell, OutboxProcessor.REFUSED, row(key).state)
            assertEquals(cell, RadioDeliveryReason.REFUSED_BEFORE_SEND, shown(outbox, key).pendingReason)
            assertFalse(cell, RadioDeliveryReason.requestWasSent(shown(outbox, key).pendingReason))
            assertEquals(cell, R.string.radio_refused_before_message, message(outbox, key))
            assertEquals(cell, action == Action.CREATE, keepOffered(outbox, key))
            assertEquals(cell, action == Action.CREATE, outbox.keepOnDevice(SERVER, changes.current(SERVER), key, row(key).revision))
        }
    }

    @Test fun aRefusedWriteIsSentOnceAndOnlyAnUnexplained403LeavesANewStationUnknown() = runBlocking {
        val refusals = listOf<Pair<String, () -> MockResponse>>("403" to { page(403) }, "403 with error 0" to { failed(0, 403) },
            "error 60" to { failed(60) }, "403 with error 60" to { failed(60, 403) })
        for ((label, answer) in refusals) for (action in Action.entries) {
            val cell = "$action, $label"
            reset()
            write = answer
            val outbox = outbox()
            val key = save(outbox, action)
            deliver(outbox, 3)
            assertEquals(cell, 1, writes)
            val unknown = action == Action.CREATE && label.startsWith("403") && !label.endsWith("60")
            if (unknown) {
                assertEquals(cell, OutboxProcessor.UNCERTAIN, row(key).state)
                assertNull(cell, shown(outbox, key).pendingReason)
                assertFalse(cell, keepOffered(outbox, key))
                assertFalse(cell, outbox.keepOnDevice(SERVER, changes.current(SERVER), key, row(key).revision))
            } else {
                assertEquals(cell, OutboxProcessor.REFUSED, row(key).state)
                assertEquals(cell, RadioDeliveryReason.REFUSED_AFTER_SEND, shown(outbox, key).pendingReason)
                assertEquals(cell, action == Action.CREATE, keepOffered(outbox, key))
            }
        }
    }

    /** The control: error 50 is a permission refusal, before and after sending, and a new station can be kept. */
    @Test fun aPermissionRefusalUnder403KeepsItsReasonAndOffersKeep() = runBlocking {
        for (beforeSending in listOf(true, false)) for (action in Action.entries) {
            val cell = "$action, before sending: $beforeSending"
            reset()
            if (beforeSending) list = { failed(50, 403) } else write = { failed(50, 403) }
            val outbox = outbox()
            val key = save(outbox, action)
            deliver(outbox, 3)
            assertEquals(cell, if (beforeSending) 0 else 1, writes)
            assertEquals(cell, OutboxProcessor.REFUSED, row(key).state)
            assertEquals(cell, if (beforeSending) RadioDeliveryReason.PERMISSION_BEFORE_SEND else RadioDeliveryReason.PERMISSION_AFTER_SEND,
                shown(outbox, key).pendingReason)
            assertEquals(cell, action == Action.CREATE, keepOffered(outbox, key))
        }
    }

    /**
     * After a write with no answer, a refused list does not say that nothing was sent. It was expected to refuse the
     * change: wrong, a refused read says nothing about the write, so the change stays unconfirmed.
     */
    @Test fun aRefusedListAfterAnUnclearAttemptDoesNotClaimThatNothingWasSent() = runBlocking {
        for (refusal in listOf(403, 50)) for (action in listOf(Action.EDIT, Action.DELETE)) {
            val cell = "$action, $refusal"
            reset()
            write = { MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build() }
            val outbox = outbox()
            val key = save(outbox, action)
            deliver(outbox)
            assertEquals(cell, OutboxProcessor.UNCERTAIN, row(key).state)
            val unconfirmed = message(outbox, key)
            list = { if (refusal == 50) failed(50) else page(403) }
            deliver(outbox, 2)
            assertEquals(cell, 1, writes)
            assertEquals(cell, OutboxProcessor.UNCERTAIN, row(key).state)
            assertNull(cell, shown(outbox, key).pendingReason)
            assertEquals(cell, unconfirmed, message(outbox, key))
        }
    }

    /** A change saved while the replaced one is being sent cannot say that nothing was sent either. */
    @Test fun anEditSavedOverOneBeingSentDoesNotClaimThatNothingWasSent() = runBlocking {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        list = {
            entered.countDown()
            release.await(30, TimeUnit.SECONDS)
            stations()
        }
        write = { MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build() }
        val outbox = outbox()
        val key = save(outbox, Action.EDIT)
        val first = async(Dispatchers.IO) { deliver(outbox) }
        assertTrue(withContext(Dispatchers.IO) { entered.await(20, TimeUnit.SECONDS) })
        assertTrue(withTimeout(20_000) { outbox.edit(SERVER, changes.current(SERVER), "r1", "edited again", "https://stream.test", null) })
        release.countDown()
        first.await()
        list = { page(403) }
        deliver(outbox)
        assertEquals(OutboxProcessor.UNCERTAIN, row(key).state)
        assertNull(shown(outbox, key).pendingReason)
    }

    /** A row saved before the marker existed says nothing about what was sent. */
    @Test fun aRefusedListOfAnOldRowDoesNotClaimThatNothingWasSent() = runBlocking {
        db.outboxDao().put(OutboxEntry(SERVER, "radio:r1", "old-1", RadioOutbox.KIND, "radio:r1",
            """{"key":"r1","serverId":"r1","action":"update","name":"edited","stream":"https://stream.test"}""",
            1, 1, 0, OutboxProcessor.PENDING))
        list = { page(403) }
        val outbox = outbox()
        deliver(outbox)
        assertEquals(OutboxProcessor.UNCERTAIN, row("r1").state)
        assertNull(shown(outbox, "r1").pendingReason)
    }

    /** 421 and 425 say the request was not handled: the list is read again and the station created once more. */
    @Test fun aNewStationTheServerDidNotHandleIsReadForAndThenSentAgain() = runBlocking {
        for (status in listOf(421, 425)) {
            reset()
            write = { page(status) }
            val outbox = outbox()
            val key = save(outbox, Action.CREATE)
            deliver(outbox)
            assertEquals("$status", OutboxProcessor.RETRY, row(key).state)
            assertTrue("$status", row(key).payload.contains("\"dispatched\":true"))
            assertFalse("$status", keepOffered(outbox, key))
            write = { json(OK) }
            deliver(outbox)
            assertEquals("$status", listOf("getInternetRadioStations", "createInternetRadioStation",
                "getInternetRadioStations", "createInternetRadioStation", "getInternetRadioStations"), asked.toList())
        }
    }

    /** A wait after a sent creation does not let a later refused list offer "Keep on this device". */
    @Test fun aRefusedListAfterASentCreationWaitedOffersNoKeep() = runBlocking {
        write = { page(421) }
        val outbox = outbox()
        val key = save(outbox, Action.CREATE)
        deliver(outbox)
        list = { page(403) }
        deliver(outbox)
        assertEquals(OutboxProcessor.REFUSED, row(key).state)
        assertNull(shown(outbox, key).pendingReason)
        assertFalse(keepOffered(outbox, key))
    }

    private companion object {
        const val SERVER = "a"
        const val OK = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""
    }
}
