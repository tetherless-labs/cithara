package com.gesaracino.cithara.library.podcast

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteOperation
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.google.gson.Gson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Protocol
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Response

/**
 * What becomes of a podcast change after its answer: a channel add that a gateway answered with 502 or 504 after dispatch
 * (it may have been applied, so it is reconciled with a fresh channel list and never sent again), and a change the server
 * refused (its reason is kept on the row).
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class PodcastDeliveryOutcomeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "podcast-delivery-outcome-test"
    private val feed = "https://example.test/feed"
    @After fun cleanup() { context.deleteDatabase(name) }

    private fun server(id: String) = Server(id, id, "user", "secret", "https://example.test", 0, false, null)
    private fun list(vararg channels: String) = """{"subsonic-response":{"status":"ok","podcasts":{"channel":[${channels.joinToString(",")}]}}}"""
    private fun channel(id: String, url: String?) = if (url == null) """{"id":"$id"}""" else """{"id":"$id","url":"$url"}"""
    private fun answer(json: String): Response<ApiResponse> {
        val req = Request.Builder().url("https://example.test/rest/getPodcasts").build()
        fun raw() = okhttp3.Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        return Response.success(Gson().fromJson(json, ApiResponse::class.java), raw().apply { networkResponse(raw().build()) }.build())
    }

    /** One server, the handler, a processor, and what the stubbed server saw. */
    private inner class Setup(val db: AppDatabase, val changes: ServerChangeCounter = ServerChangeCounter()) {
        val store = OutboxStore(db, changes)
        val factory = LibraryRemoteDataSourceFactory(db.serverDao())
        val writes = mutableListOf<WriteOperation>()
        var reads = 0
        var writeResult: (String) -> WriteResult = { WriteResult.Confirmed(it) }
        var readAnswer: suspend () -> Response<ApiResponse>? = { null }
        val handler = PodcastOutbox(db.outboxDao(), store, factory, OutboxWriteClient(factory), { _, _ -> true },
            { _, revision, operation, _ -> writes += operation; writeResult(revision) }, { reads++; readAnswer() })
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(handler))
        fun rows() = runBlocking { db.outboxDao().forServer("a") }
        fun addRow() = rows().single { it.kind == PodcastOutbox.KIND }
        fun creates() = writes.count { it == WriteOperation.CREATE_PODCAST_CHANNEL }
    }

    private fun setup(): Setup { val db = TestDatabases.inMemory(context); runBlocking { db.serverDao().insertNew(server("a")) }; return Setup(db) }

    // ---- the add answered 502 or 504 after dispatch

    @Test fun anAddAppliedByTheServerAndAnswered504OrAnswered502IsConfirmedByTheFreshListWithoutASecondAdd() = runBlocking {
        for (code in listOf("HTTP_504", "HTTP_502")) {
            val s = setup()
            s.writeResult = { WriteResult.Retryable(it, code) }
            assertTrue(s.handler.add("a", 0, feed))
            s.processor.run("a")
            val waiting = s.addRow()
            assertEquals(code, "uncertain", waiting.state) // not "retry": it is not sent again by itself
            assertEquals(code, 0, waiting.attempts)
            s.readAnswer = { answer(list(channel("c", feed))) } // the server applied it
            s.processor.run("a")
            assertEquals(code, PodcastOutbox.CONFIRMED_KIND, s.rows().single().kind)
            assertEquals(code, 1, s.creates())
            s.processor.run("a")
            assertEquals("no later pass adds again", 1, s.creates())
            s.db.close()
        }
    }

    @Test fun anAddTheServerDidNotApplyIsNeverSentAgainAndStaysNotConfirmedWithoutProofOfAbsence() = runBlocking {
        val s = setup()
        s.writeResult = { WriteResult.Retryable(it, "HTTP_504") }
        s.readAnswer = { answer(list(channel("other", "https://example.test/other"))) } // one fresh answer without it
        assertTrue(s.handler.add("a", 0, feed))
        repeat(4) { s.processor.run("a") }
        val row = s.addRow()
        assertEquals("one absence proves nothing: still not confirmed", "uncertain", row.state)
        assertEquals("never sent again", 1, s.creates())
        assertEquals(PodcastOutbox.ADD, s.handler.payload(row)?.action)
        // The person's choices stay: Discard drops it (an add has no Retry), or a new tap of the same add after a refusal.
        assertFalse(com.gesaracino.cithara.library.outbox.PendingChangeRules.retrySafe(PodcastOutbox.KIND, PodcastOutbox.ADD))
        // A later fresh list that does show it settles it.
        s.readAnswer = { answer(list(channel("c", feed))) }
        s.processor.run("a")
        assertEquals(PodcastOutbox.CONFIRMED_KIND, s.rows().single().kind)
        assertEquals(1, s.creates())
        s.db.close()
    }

    @Test fun aFailingReconcileReadLeavesTheAddUncertainAndNeverSendsItAgain() = runBlocking {
        val s = setup()
        s.writeResult = { WriteResult.Retryable(it, "HTTP_504") }
        assertTrue(s.handler.add("a", 0, feed))
        s.processor.run("a")
        val answers = listOf<suspend () -> Response<ApiResponse>?>(
            { null }, { throw java.io.IOException("read failed") }, { answer("""{"subsonic-response":{"status":"failed","error":{"code":0}}}""") },
        )
        for (read in answers) {
            s.readAnswer = read
            s.processor.run("a")
            assertEquals("uncertain", s.addRow().state)
        }
        assertEquals(3, s.reads)
        assertEquals(1, s.creates())
        s.db.close()
    }

    @Test fun aProcessThatDiedAfterTheDispatchReconcilesTheAddInsteadOfSendingIt() = runBlocking {
        val s = setup()
        assertTrue(s.handler.add("a", 0, feed))
        val row = s.addRow()
        // The process died with the request in flight: the row was left "sending".
        s.db.outboxDao().updateDelivery("a", row.operationId, row.revision, OutboxProcessor.SENDING, 0, 0)
        s.readAnswer = { answer(list(channel("c", feed))) }
        s.processor.run("a")
        assertEquals(PodcastOutbox.CONFIRMED_KIND, s.rows().single().kind)
        assertEquals("not sent again", 0, s.creates())
        s.db.close()
    }

    @Test fun anUncertainAddSurvivesARestartAndIsReconciledNotSent() = runBlocking {
        var db = TestDatabases.buildProduction(context, name); db.serverDao().insertNew(server("a"))
        var s = Setup(db)
        s.writeResult = { WriteResult.Retryable(it, "HTTP_504") }
        assertTrue(s.handler.add("a", 0, feed))
        s.processor.run("a")
        assertEquals("uncertain", s.addRow().state)
        db.close()
        db = TestDatabases.buildProduction(context, name)
        s = Setup(db)
        assertEquals("uncertain", s.addRow().state)
        s.readAnswer = { answer(list(channel("c", feed))) }
        s.processor.run("a")
        assertEquals(PodcastOutbox.CONFIRMED_KIND, s.rows().single().kind)
        assertEquals("the new process sent nothing", 0, s.creates())
        db.close()
    }

    @Test fun severalOrAmbiguousPossibleMatchesNeverConfirm() = runBlocking {
        val s = setup()
        s.writeResult = { WriteResult.Retryable(it, "HTTP_504") }
        assertTrue(s.handler.add("a", 0, feed))
        s.processor.run("a")
        val ambiguous = listOf(
            list(channel("c", feed), channel("d", feed)), // two channels with the address
            list(channel("c", feed), channel("d", null)), // a channel whose address is unknown: it may be the same
            list(channel("c", feed), """{"url":"https://example.test/x"}"""), // a channel without an id
            """{"subsonic-response":{"status":"ok"}}""", // no channel list at all
        )
        for (json in ambiguous) {
            s.readAnswer = { answer(json) }
            s.processor.run("a")
            assertEquals(json, "uncertain", s.addRow().state)
        }
        assertEquals(1, s.creates())
        s.db.close()
    }

    @Test fun anotherTapOnTheSameAddWhileItIsReconcilingQueuesNothingAndSendsNothing() = runBlocking {
        val s = setup()
        s.writeResult = { WriteResult.Retryable(it, "HTTP_504") }
        assertTrue(s.handler.add("a", 0, feed))
        s.processor.run("a")
        val waiting = s.addRow()
        // Not yet reconciled: the same add again is already queued.
        assertTrue(s.handler.add("a", 0, feed))
        assertEquals(waiting.revision, s.addRow().revision)
        // And while the reconcile read is in flight.
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        s.readAnswer = { entered.complete(Unit); release.await(); answer(list(channel("c", feed))) }
        val pass = async { s.processor.run("a") }
        withTimeout(30_000) { entered.await() } // fails fast instead of hanging when the read never starts
        assertTrue(s.handler.add("a", 0, feed))
        assertEquals("still the one row", 1, s.rows().size)
        assertEquals(waiting.revision, s.addRow().revision)
        release.complete(Unit); pass.await()
        assertEquals(PodcastOutbox.CONFIRMED_KIND, s.rows().single().kind)
        assertEquals(1, s.creates())
        s.db.close()
    }

    // ---- what stays retryable

    @Test fun otherGatewayAnswersAndTheRemovalsKeepTheirRetry() = runBlocking {
        val s = setup()
        // The add: only 502 and 504 are ambiguous; a 503 (and the rest) is the writer's own retry.
        s.writeResult = { WriteResult.Retryable(it, "HTTP_503") }
        assertTrue(s.handler.add("a", 0, feed))
        s.processor.run("a")
        assertEquals(OutboxProcessor.RETRY, s.addRow().state)
        assertEquals(1, s.addRow().attempts)
        // A removal sets a state: a 504 is retried, and "not found" is done.
        s.db.outboxDao().acknowledge("a", s.addRow().operationId, s.addRow().revision)
        s.writeResult = { WriteResult.Retryable(it, "HTTP_504") }
        assertTrue(s.handler.removeChannel("a", 0, "c"))
        s.processor.run("a")
        assertEquals(OutboxProcessor.RETRY, s.addRow().state)
        assertEquals(0, s.reads)
        s.db.close()
    }

    // ---- a refusal keeps its reason

    @Test fun aRefusedChangeKeepsTheClassifiedReasonAndNewerRevisionsAreNotTouched() = runBlocking {
        val s = setup()
        s.writeResult = { WriteResult.Refused(it, "SUBSONIC_50") }
        assertTrue(s.handler.removeChannel("a", 0, "c"))
        s.processor.run("a")
        val refused = s.addRow()
        assertEquals(OutboxProcessor.REFUSED, refused.state)
        assertEquals("SUBSONIC_50", s.handler.payload(refused)?.reason)
        assertEquals(PodcastOutbox.CHANNEL, s.handler.payload(refused)?.action)
        // A new tap replaces the row: the new revision has no reason.
        assertTrue(s.handler.removeChannel("a", 0, "c"))
        val tapped = s.addRow()
        assertNotEquals(refused.revision, tapped.revision)
        assertNull(s.handler.payload(tapped)?.reason)
        s.db.close()
    }

    @Test fun anAddAndAnEpisodeRemovalKeepTheirReasonToo() = runBlocking {
        val s = setup()
        s.writeResult = { WriteResult.Refused(it, "SUBSONIC_50") }
        assertTrue(s.handler.add("a", 0, feed)); assertTrue(s.handler.removeEpisode("a", 0, "c", "e"))
        s.processor.run("a")
        val rows = s.rows().filter { it.kind == PodcastOutbox.KIND }
        assertEquals(2, rows.size)
        for (row in rows) {
            assertEquals(OutboxProcessor.REFUSED, row.state)
            assertEquals("SUBSONIC_50", s.handler.payload(row)?.reason)
        }
        s.db.close()
    }

    @Test fun theReasonOfARefusalIsClearedWhenTheChangeIsSentAgain() = runBlocking {
        val s = setup()
        s.writeResult = { WriteResult.Refused(it, "SUBSONIC_50") }
        assertTrue(s.handler.removeChannel("a", 0, "c"))
        s.processor.run("a")
        val refused = s.addRow()
        assertTrue(s.store.retry("a", refused.operationId, refused.revision, 0L))
        s.writeResult = { WriteResult.Retryable(it, "HTTP_429") }
        s.processor.run("a")
        val again = s.addRow()
        assertEquals(OutboxProcessor.RETRY, again.state)
        assertNull("no reason shown for a change that is not refused", s.handler.payload(again)?.reason)
        s.db.close()
    }

    // ---- error 60: the trial is over

    @Test fun aTrialOverRefusalIsKeptNotRetriedNotReconciledAndTheRetryIsExplicit() = runBlocking {
        val s = setup()
        s.writeResult = { WriteResult.Refused(it, "SUBSONIC_60") }
        s.readAnswer = { answer(list()) }
        assertTrue(s.handler.removeChannel("a", 0, "c"))
        repeat(3) { s.processor.run("a") }
        val refused = s.addRow()
        assertEquals(OutboxProcessor.REFUSED, refused.state)
        assertEquals("SUBSONIC_60", s.handler.payload(refused)?.reason)
        assertEquals("no automatic retry", 1, s.writes.size)
        assertEquals("no reconcile", 0, s.reads)
        assertEquals(0, refused.attempts)
        // Understandable and actionable: listed as not accepted, with Retry offered (a removal sets a state).
        assertEquals(com.gesaracino.cithara.library.outbox.PendingChangeState.REFUSED,
            com.gesaracino.cithara.library.outbox.PendingChangeRules.stateOf(refused.state))
        assertTrue(com.gesaracino.cithara.library.outbox.PendingChangeRules.retrySafe(PodcastOutbox.KIND, PodcastOutbox.CHANNEL))
        // After the server-side condition is resolved, an explicit Retry sends it again and it is done.
        s.writeResult = { WriteResult.Confirmed(it) }
        assertTrue(s.store.retry("a", refused.operationId, refused.revision, 0L))
        s.processor.run("a")
        assertEquals(2, s.writes.size)
        assertTrue(s.rows().none { it.kind == PodcastOutbox.KIND })
        assertEquals("confirmed", s.db.outboxDao().get("a", PodcastOutbox.REFRESH_ID)?.state)
        s.db.close()
    }
}
