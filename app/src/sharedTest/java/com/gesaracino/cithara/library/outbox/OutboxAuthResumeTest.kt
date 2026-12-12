package com.gesaracino.cithara.library.outbox

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Changes paused for sign-in resume by themselves (OUX-1.06): at start, and when the flag clears. */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class OutboxAuthResumeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = TestDatabases.inMemory(context)
    private val changes = ServerChangeCounter()
    private var wakes = 0
    private val store = OutboxStore(db, changes, onEnqueued = { wakes++ })
    private val sent = mutableListOf<String>()
    private var answer: (OutboxEntry) -> WriteResult = { WriteResult.Confirmed(it.revision) }
    private val writer = object : OutboxHandler {
        override val kind = "test"
        override suspend fun send(entry: OutboxEntry): WriteResult { sent += "${entry.serverId}:${entry.operationId}"; return answer(entry) }
    }
    private var now = 1_000L
    private val refused = mutableListOf<String>()
    private fun processor() = OutboxProcessor(db.outboxDao(), store, changes, listOf(writer), { now }, onAuthenticationRequired = { refused += it })
    private var deliveryRequests = 0
    private val resumed = mutableListOf<String>()
    private fun resume(cleared: kotlinx.coroutines.flow.Flow<String> = emptyFlow(), active: String? = "a") =
        OutboxAuthResume(cleared, { active }, { resumed += it; store.resumeAuthentication(it, now) }, { deliveryRequests++ })

    private suspend fun server(id: String) {
        db.serverDao().insertNew(Server(id, id, "user", "secret", "https://$id.example.test", 0, false, null))
    }

    private suspend fun add(serverId: String, id: String) {
        assertTrue(store.enqueue(serverId, changes.current(serverId), id, "test", id, "payload", now++) {})
    }

    private suspend fun pause(serverId: String, id: String) {
        val row = db.outboxDao().get(serverId, id)!!
        db.outboxDao().updateDelivery(serverId, id, row.revision, OutboxProcessor.AUTH, row.attempts, row.nextAttemptAt)
    }

    @After fun close() { db.close() }

    @Test fun startUpResumeMakesTheActiveServersAuthRowsPendingAndTheyAreDelivered() = runBlocking {
        server("a"); add("a", "like"); pause("a", "like")
        wakes = 0
        resume().resumeAtStart()
        assertEquals(OutboxProcessor.PENDING, db.outboxDao().get("a", "like")!!.state)
        assertEquals("delivery is requested", 1, wakes)
        processor().run("a")
        assertEquals(listOf("a:like"), sent)
        assertNull(db.outboxDao().get("a", "like"))
    }

    @Test fun anotherServersRowsAreNotTouched() = runBlocking {
        server("a"); server("b"); add("a", "mine"); pause("a", "mine"); add("b", "theirs"); pause("b", "theirs")
        resume().resumeAtStart()
        assertEquals(OutboxProcessor.PENDING, db.outboxDao().get("a", "mine")!!.state)
        assertEquals(OutboxProcessor.AUTH, db.outboxDao().get("b", "theirs")!!.state)
    }

    @Test fun nothingResumesWithoutAnActiveServer() = runBlocking {
        server("a"); add("a", "x"); pause("a", "x")
        resume(active = null).resumeAtStart()
        assertEquals(OutboxProcessor.AUTH, db.outboxDao().get("a", "x")!!.state)
    }

    @Test fun aClearedFlagResumesOnlyTheActiveServersRows() = runBlocking {
        server("a"); server("b"); add("a", "mine"); pause("a", "mine"); add("b", "theirs"); pause("b", "theirs")
        resume(cleared = flowOf("b", "a")).run()
        assertEquals(OutboxProcessor.PENDING, db.outboxDao().get("a", "mine")!!.state)
        assertEquals(OutboxProcessor.AUTH, db.outboxDao().get("b", "theirs")!!.state)
    }

    @Test fun aFlagClearingAfterTheStartResumeResumesRowsPausedLater() = runBlocking {
        server("a"); add("a", "like")
        // The row is paused only after the start resume ran: the flow body runs once run() collects it.
        val cleared = flow {
            pause("a", "like")
            assertEquals(OutboxProcessor.AUTH, db.outboxDao().get("a", "like")!!.state)
            emit("a")
        }
        resume(cleared = cleared).run()
        assertEquals(OutboxProcessor.PENDING, db.outboxDao().get("a", "like")!!.state)
        assertEquals(listOf("a", "a"), resumed)
    }

    @Test fun aClearWithNoAuthRowsStillRequestsDeliveryOnce() = runBlocking {
        server("a")
        resume(cleared = flowOf("a")).run()
        assertEquals(1, deliveryRequests)
    }

    @Test fun aClearForAnotherServerResumesNothingAndRequestsNothing() = runBlocking {
        server("a"); server("b")
        resume(cleared = flowOf("b")).run()
        assertEquals("only the start resume", listOf("a"), resumed)
        assertEquals(0, deliveryRequests)
    }

    @Test fun theStartResumeDoesNotRequestDeliveryItself() = runBlocking {
        server("a")
        resume().resumeAtStart()
        assertEquals(listOf("a"), resumed)
        assertEquals(0, deliveryRequests)
    }

    @Test fun aServerThatStillRefusesPutsTheRowBackToAuthAndTellsTheFlagOnce() = runBlocking {
        server("a"); add("a", "like"); pause("a", "like")
        answer = { WriteResult.AuthenticationRequired(it.revision, "SUBSONIC_40") }
        resume().resumeAtStart()
        processor().run("a")
        assertEquals(OutboxProcessor.AUTH, db.outboxDao().get("a", "like")!!.state)
        assertEquals(listOf("a"), refused)
        // No loop: a pass with the row back in auth sends nothing until the flag clears again.
        sent.clear(); processor().run("a")
        assertTrue(sent.isEmpty())
        assertEquals(listOf("a"), refused)
    }
}
