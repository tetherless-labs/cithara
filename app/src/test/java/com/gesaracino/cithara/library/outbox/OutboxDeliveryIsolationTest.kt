package com.gesaracino.cithara.library.outbox

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.library.radio.RadioOutbox
import com.gesaracino.cithara.library.radio.RadioSnapshotReader
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import kotlinx.coroutines.*
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList

/**
 * B1 and the capability isolation of the claim, send and commit, over the production wiring (the server factory,
 * the write client, the radio reader and outbox, the store and processor) and two real local servers: a radio change is
 * a multi-request operation (list, write, list), and the server is edited while one of its requests is held.
 */
@RunWith(AndroidJUnit4::class)
@kotlin.OptIn(ExperimentalOkHttpApi::class)
@OptIn(markerClass = [UnstableApi::class])
class OutboxDeliveryIsolationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val a = MockWebServer(); private val b = MockWebServer()
    private val db = TestDatabases.inMemory(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val changes = ServerChangeCounter(scope)
    private val id = "isolation-s"
    private val io = object : DispatcherProvider {
        override val main = Dispatchers.IO; override val default = Dispatchers.IO; override val io = Dispatchers.IO
    }

    /** The request that is held: its path ends with [holdPath]; [reached] says it arrived, [release] lets it be answered. */
    private val reached = CompletableDeferred<Unit>(); private val release = CompletableDeferred<Unit>()
    private var holdPath = "getInternetRadioStations"
    private val seenOnA = CopyOnWriteArrayList<String>()

    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()
    private val list = """{"subsonic-response":{"status":"ok","version":"1.16.1","internetRadioStations":{"internetRadioStation":[]}}}"""
    private val ok = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""

    @Before fun start() {
        ServerProfileStore().remove(id)
        a.start(InetAddress.getByName("127.0.0.1"), 0); b.start(InetAddress.getByName("127.0.0.1"), 0)
        a.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!.substringBefore('?'); seenOnA += path.substringAfterLast('/')
                if (path.endsWith(holdPath) && !reached.isCompleted) { reached.complete(Unit); runBlocking { release.await() } }
                return json(if (path.endsWith("getInternetRadioStations")) list else ok)
            }
        }
        b.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = json(list) }
    }
    @After fun stop() { scope.cancelAndJoinBlocking(); a.close(); b.close(); db.close(); ServerProfileStore().remove(id) }

    private fun row(address: String) = Server(id, id, "user", "secret", address, 0, false, null)
    private val addressA get() = "http://127.0.0.1:${a.port}"
    private val addressB get() = "http://127.0.0.1:${b.port}"

    private class Wiring(val radio: RadioOutbox, val processor: OutboxProcessor)
    private fun wiring(): Wiring {
        val factory = LibraryRemoteDataSourceFactory(db.serverDao())
        val store = OutboxStore(db, changes, io, clientForServer = factory::clientForServer)
        val radio = RadioOutbox(db, changes, RadioSnapshotReader(factory), OutboxWriteClient(factory))
        return Wiring(radio, OutboxProcessor(db.outboxDao(), store, changes, listOf(radio)))
    }

    private suspend fun startCreate(w: Wiring): Job {
        db.serverDao().insertNew(row(addressA))
        assertNotNull(w.radio.create(id, changes.current(id), "Station", "http://stream.test/s", null))
        val run = scope.launch { w.processor.run(id) }
        withTimeout(30_000) { reached.await() }
        return run
    }

    private suspend fun editToAnotherLibrary() {
        changes.beginPurge(id)
        assertTrue(db.serverMutationDao().updateAndInvalidate(row(addressB)))
        ServerProfileStore().remove(id)
        changes.endPurge(id)
    }

    @Test fun anIdentityChangeDuringAMultiRequestSendSendsNothingToTheNewAddressAndWritesNothing() = runBlocking {
        val w = wiring(); val run = startCreate(w)   // the first list read is held
        editToAnotherLibrary()
        release.complete(Unit); withTimeout(30_000) { run.join() }
        assertEquals("nothing reached the new address", 0, b.requestCount)
        assertEquals("the write was never dispatched after the edit", listOf("getInternetRadioStations"), seenOnA.toList())
        assertTrue(db.outboxDao().forServer(id).isEmpty())
        assertTrue(db.internetRadioStationDao().getAll().none { it.name == "Station" })
    }

    @Test fun everyRequestOfTheOperationUsesTheClientCapturedAtTheClaim() = runBlocking {
        val w = wiring(); val run = startCreate(w)
        // The row now points elsewhere with no purge (no epoch change): the captured client must still be used.
        db.serverDao().update(row(addressB))
        release.complete(Unit); withTimeout(30_000) { run.join() }
        assertEquals("no request resolved the edited row", 0, b.requestCount)
        assertTrue("the write went to the claimed address", "createInternetRadioStation" in seenOnA)
    }

    @Test fun anAnswerThatArrivesAfterAnIdentityChangeRecordsNoCapabilityForTheNewLibrary() = runBlocking {
        holdPath = "createInternetRadioStation"
        val w = wiring(); val run = startCreate(w)   // the write itself is held; the list read before it was answered
        editToAnotherLibrary()
        release.complete(Unit); withTimeout(30_000) { run.join() }
        val profile = ServerProfileStore().get(id)
        assertTrue("no capability learnt from the old library: ${profile.supportedOperations.keys}", profile.supportedOperations.isEmpty())
        assertTrue(profile.unsupportedOperations.isEmpty())
        assertTrue(db.outboxDao().forServer(id).isEmpty())
    }

    private suspend fun bumpEpochKeepingRows() { changes.beginPurge(id); changes.endPurge(id) }

    @Test fun noWriteIsDispatchedAfterTheEpochChangedEvenWhileTheRowStillExists() = runBlocking {
        val w = wiring(); val run = startCreate(w)   // the preliminary list read is held
        bumpEpochKeepingRows()
        release.complete(Unit); withTimeout(30_000) { run.join() }
        assertEquals(listOf("getInternetRadioStations"), seenOnA.toList())
        assertEquals(0, b.requestCount)
    }

    @Test fun noReconciliationReadIsDispatchedAfterTheEpochChanged() = runBlocking {
        holdPath = "createInternetRadioStation"
        val w = wiring(); val run = startCreate(w)   // the write is held; it was dispatched before the change
        bumpEpochKeepingRows()
        release.complete(Unit); withTimeout(30_000) { run.join() }
        assertEquals(listOf("getInternetRadioStations", "createInternetRadioStation"), seenOnA.toList())
    }
}
