package com.gesaracino.cithara.library.radio

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * OBR-001 (REM-003): "Use this match" sends its verifying station-list read with no lock held (and bounded), and adopts the
 * candidate under the fence only if the epoch and the row's revision are unchanged. The read is held by a barrier.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class ResolveCandidateHeldReadTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = TestDatabases.inMemory(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val changes = ServerChangeCounter(scope)
    private val io = object : DispatcherProvider {
        override val main = Dispatchers.IO; override val default = Dispatchers.IO; override val io = Dispatchers.IO
    }
    private val server = "resolve-held"
    @Volatile private var stations = emptyList<RadioStationValue>()
    @Volatile private var hold = false
    private var reached = CompletableDeferred<Unit>()
    private val release = CompletableDeferred<Unit>()
    private val revision = RadioRevision()

    @Before fun start() { db.serverDao().insertNew(Server(server, server, "user", "secret", "https://example.test", 0, false, null)) }
    @After fun stop() { release.complete(Unit); scope.cancel(); db.close() }

    private val outbox = RadioOutbox(db, changes, {
        if (hold) { reached.complete(Unit); release.await() }
        RadioRead.Fresh(stations)
    }, { _, revision, operation, params ->
        if (operation == WriteOperation.CREATE_INTERNET_RADIO_STATION) {
            stations = listOf(RadioStationValue("remote", params.first { it.first == "name" }.second, params.first { it.first == "streamUrl" }.second, null))
            WriteResult.Uncertain(revision, "LOST_REPLY")
        } else WriteResult.Confirmed(revision)
    }, { false }, radioRevision = revision)

    /** An uncertain creation with a candidate, ready for "Use this match". Returns the key and the row's revision. */
    private suspend fun uncertainWithCandidate(): Pair<String, String> {
        val key = outbox.create(server, changes.current(server), "Station", "https://stream.test", null)!!
        val processor = OutboxProcessor(db.outboxDao(), OutboxStore(db, changes, io), changes, listOf(outbox))
        processor.run(server); processor.run(server)
        assertEquals("remote", outbox.overlay(server, emptyList()).single().pendingCandidate)
        return key to db.outboxDao().get(server, "radio:$key")!!.revision
    }

    @Test fun aLocalCommitCompletesWhileTheCandidateReadIsHeld() = runBlocking {
        val (key, rev) = uncertainWithCandidate()
        hold = true
        val resolving = async(Dispatchers.IO) { outbox.resolveCandidate(server, changes.current(server), key, rev) }
        withTimeout(30_000) { reached.await() }
        assertTrue(withTimeout(10_000) { OutboxStore(db, changes, io).enqueue(server, changes.current(server), "op", "test-kind", "op", "x", 1) {} })
        release.complete(Unit)
        assertTrue(withTimeout(30_000) { resolving.await() })
        assertTrue("the candidate was adopted: ${db.outboxDao().forKindSync(server, RadioOutbox.KIND)}", db.outboxDao().get(server, "radio:$key") == null)
    }

    @Test fun aPurgeDuringTheHeldReadDiscardsTheAnswer() = runBlocking {
        val (key, rev) = uncertainWithCandidate()
        hold = true
        val resolving = async(Dispatchers.IO) { outbox.resolveCandidate(server, changes.current(server), key, rev) }
        withTimeout(30_000) { reached.await() }
        val bumpsBefore = revision.current(server)
        changes.beginPurge(server); changes.endPurge(server)
        release.complete(Unit)
        assertFalse(withTimeout(30_000) { resolving.await() })
        assertNull("no mapping was written", db.outboxDao().get(server, "radio-map:$key"))
        assertTrue("no station was cached", db.internetRadioStationDao().getAll().none { it.id == "remote" })
        assertEquals("nothing was written, so the radio counter did not move", bumpsBefore, revision.current(server))
    }

    @Test fun aNewerRevisionDuringTheHeldReadIsNotOverwritten() = runBlocking {
        val (key, rev) = uncertainWithCandidate()
        hold = true
        val resolving = async(Dispatchers.IO) { outbox.resolveCandidate(server, changes.current(server), key, rev) }
        withTimeout(30_000) { reached.await() }
        assertTrue(outbox.edit(server, changes.current(server), key, "Edited", "https://stream.test", null))
        release.complete(Unit)
        assertFalse("the older revision's candidate is not adopted", withTimeout(30_000) { resolving.await() })
        assertNull(db.outboxDao().get(server, "radio-map:$key"))
    }
}
