package com.gesaracino.cithara.library.outbox

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.cancelAndJoinBlocking
import com.gesaracino.cithara.library.queue.QueueSnapshot
import com.gesaracino.cithara.library.queue.QueueSnapshotOutbox
import com.gesaracino.cithara.library.queue.QueueSnapshotReader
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
 * AC-2, queue variant: a play-queue snapshot delivery is a multi-request operation (read, write, read back); the server is
 * edited to another address and account while one of its requests is held. Production wiring, two real local servers.
 */
@RunWith(AndroidJUnit4::class)
@kotlin.OptIn(ExperimentalOkHttpApi::class)
@OptIn(markerClass = [UnstableApi::class])
class OutboxQueueDeliveryIsolationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val a = MockWebServer(); private val b = MockWebServer()
    private val db = TestDatabases.inMemory(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val changes = ServerChangeCounter(scope)
    private val id = "queue-isolation-s"
    private val io = object : DispatcherProvider {
        override val main = Dispatchers.IO; override val default = Dispatchers.IO; override val io = Dispatchers.IO
    }

    private val reached = CompletableDeferred<Unit>(); private val release = CompletableDeferred<Unit>()
    /** The [holdNth] request (1-based) whose path ends with [holdPath] is held. */
    private var holdPath = "getPlayQueue"; private var holdNth = 1
    private val seenOnA = CopyOnWriteArrayList<String>()
    private var matching = 0

    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()
    private val queue = """{"subsonic-response":{"status":"ok","version":"1.16.1","playQueue":{"entry":[{"id":"old"}],"current":"old","position":5}}}"""
    private val ok = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""

    @Before fun start() {
        ServerProfileStore().remove(id)
        a.start(InetAddress.getByName("127.0.0.1"), 0); b.start(InetAddress.getByName("127.0.0.1"), 0)
        a.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path!!.substringBefore('?'); seenOnA += path.substringAfterLast('/')
                if (path.endsWith(holdPath) && ++matching == holdNth) { reached.complete(Unit); runBlocking { release.await() } }
                return json(if (path.endsWith("getPlayQueue")) queue else ok)
            }
        }
        b.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = json(queue) }
    }
    @After fun stop() { scope.cancelAndJoinBlocking(); a.close(); b.close(); db.close(); ServerProfileStore().remove(id) }

    private fun row(address: String) = Server(id, id, "user", "secret", address, 0, false, null)
    private val addressA get() = "http://127.0.0.1:${a.port}"
    private val addressB get() = "http://127.0.0.1:${b.port}"
    private fun newAccount(address: String) = Server(id, id, "other-user", "other-secret", address, 0, false, null)

    private suspend fun startDelivery(): Pair<QueueSnapshotOutbox, Job> {
        val factory = LibraryRemoteDataSourceFactory(db.serverDao())
        val store = OutboxStore(db, changes, io, clientForServer = factory::clientForServer)
        val outbox = QueueSnapshotOutbox(db, changes, QueueSnapshotReader(factory), OutboxWriteClient(factory), {})
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(outbox))
        db.serverDao().insertNew(row(addressA))
        assertTrue(outbox.enqueue(id, changes.current(id), QueueSnapshot(listOf("new"), "new", 0)))
        val run = scope.launch { processor.run(id) }
        withTimeout(30_000) { reached.await() }
        return outbox to run
    }

    private suspend fun editToAnotherLibrary() {
        changes.beginPurge(id)
        assertTrue(db.serverMutationDao().updateAndInvalidate(newAccount(addressB)))
        ServerProfileStore().remove(id)
        changes.endPurge(id)
    }

    private suspend fun assertNothingRemains() {
        assertTrue("no outbox row, baseline or conflict: ${db.outboxDao().forServer(id)}", db.outboxDao().forServer(id).isEmpty())
        assertNull(db.outboxDao().get(id, QueueSnapshotOutbox.BASELINE))
        assertNull(db.outboxDao().get(id, QueueSnapshotOutbox.OPERATION))
    }

    @Test fun anIdentityChangeDuringTheQueueReadSendsNothingToTheNewAddressAndRecordsNothing() = runBlocking {
        val (_, run) = startDelivery()   // the preliminary getPlayQueue is held
        editToAnotherLibrary()
        release.complete(Unit); withTimeout(30_000) { run.join() }
        assertEquals("nothing reached the new address, write or read", 0, b.requestCount)
        assertEquals("the write was never dispatched after the edit", listOf("getPlayQueue"), seenOnA.toList())
        assertNothingRemains()
    }

    @Test fun anIdentityChangeDuringTheWriteSendsNoReadBackToTheNewAddressAndRecordsNothing() = runBlocking {
        holdPath = "savePlayQueue"
        val (_, run) = startDelivery()   // the write was dispatched to the old address and is held; the read back follows it
        editToAnotherLibrary()
        release.complete(Unit); withTimeout(30_000) { run.join() }
        assertEquals("the write reached the old address, the read back was never dispatched", listOf("getPlayQueue", "savePlayQueue"), seenOnA.toList())
        assertEquals("nothing reached the new address", 0, b.requestCount)
        assertNothingRemains()
    }
}
