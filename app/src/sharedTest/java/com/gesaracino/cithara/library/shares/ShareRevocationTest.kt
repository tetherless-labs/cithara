package com.gesaracino.cithara.library.shares

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.google.gson.Gson
import okhttp3.Protocol
import okhttp3.Request
import retrofit2.Response
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class ShareRevocationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "share-revocation-test"
    @After fun cleanup() { context.deleteDatabase(name) }
    private fun server(id: String) = Server(id, id, "user", "secret", "https://example.test", 0, false, null)

    @Test fun queuedRevokeSurvivesRestartSupersedesEditAndConfirmationHidesStaleCache() = runBlocking {
        val db = TestDatabases.buildProduction(context, name)
        db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
        val changes = ServerChangeCounter()
        val store = OutboxStore(db, changes)
        val factory = LibraryRemoteDataSourceFactory(db.serverDao())
        val handler = ShareRevocation(db.outboxDao(), store, changes, factory, OutboxWriteClient(factory))
        assertTrue(store.enqueue("a", changes.current("a"), "edit", ShareRevocation.EDIT_KIND, ShareRevocation.key("s"), "{}", 1) {})
        assertTrue(store.enqueue("b", changes.current("b"), "edit", ShareRevocation.EDIT_KIND, ShareRevocation.key("s"), "{}", 1) {})
        assertTrue(handler.enqueue("a", changes.current("a"), "s"))
        assertNull(db.outboxDao().get("a", "edit"))
        assertNotNull(db.outboxDao().get("b", "edit"))
        val row = db.outboxDao().get("a", ShareRevocation.operationId("s"))!!
        assertFalse(row.payload.contains("http"))
        assertTrue(handler.enqueue("a", changes.current("a"), "s"))
        assertEquals(row.revision, db.outboxDao().get("a", row.operationId)!!.revision)
        db.close()

        val reopened = TestDatabases.buildProduction(context, name)
        val persisted = reopened.outboxDao().get("a", row.operationId)!!
        val reopenedStore = OutboxStore(reopened, changes)
        val reopenedFactory = LibraryRemoteDataSourceFactory(reopened.serverDao())
        val reopenedHandler = ShareRevocation(reopened.outboxDao(), reopenedStore, changes, reopenedFactory, OutboxWriteClient(reopenedFactory))
        reopenedStore.confirm(persisted) { reopenedHandler.confirmed(persisted) }
        assertNull(reopened.outboxDao().get("a", row.operationId))
        assertEquals("confirmed", reopened.outboxDao().get("a", "share-revoked:s")!!.state)
        reopened.close()
    }
    private fun answer(json: String, network: Boolean): Response<ApiResponse> {
        val request = Request.Builder().url("https://example.test/rest/getShares").build()
        fun raw() = okhttp3.Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        val response = raw().apply { if (network) networkResponse(raw().build()) else cacheResponse(raw().build()) }.build()
        return Response.success(Gson().fromJson(json, ApiResponse::class.java), response)
    }

    @Test fun timeoutStaysPendingUntilFreshAbsenceAndCachedAbsenceCannotConfirm() = runBlocking {
        val db = TestDatabases.inMemory(context)
        db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        val store = OutboxStore(db, changes)
        val factory = LibraryRemoteDataSourceFactory(db.serverDao())
        val client = OutboxWriteClient(factory)
        var network = false
        var sends = 0
        val handler = ShareRevocation(db.outboxDao(), store, changes, factory, client,
            sendWrite = { _, revision, _, _ -> sends++; WriteResult.Uncertain(revision, "TIMEOUT") },
            readFresh = { answer("""{"subsonic-response":{"status":"ok","shares":{}}}""", network) })
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(handler))
        assertTrue(handler.enqueue("a", changes.current("a"), "s"))
        processor.run("a")
        assertEquals("uncertain", db.outboxDao().get("a", ShareRevocation.operationId("s"))!!.state)
        assertFalse(ShareMetadataOutbox(db.outboxDao(), store, factory, changes, client).enqueue("a", changes.current("a"), "s", "late edit", null))
        processor.run("a")
        assertNotNull("cached absence cannot acknowledge", db.outboxDao().get("a", ShareRevocation.operationId("s")))
        assertEquals(1, sends)
        network = true
        processor.run("a")
        assertNull(db.outboxDao().get("a", ShareRevocation.operationId("s")))
        assertNotNull(db.outboxDao().get("a", ShareRevocation.confirmedId("s")))
        assertFalse(ShareMetadataOutbox(db.outboxDao(), store, factory, changes, client).enqueue("a", changes.current("a"), "s", "late edit", null))
        db.close()
    }

    @Test fun freshPresenceAfterTimeoutSchedulesRetryWithoutFalseConfirmation() = runBlocking {
        val db = TestDatabases.inMemory(context)
        db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        val store = OutboxStore(db, changes)
        val factory = LibraryRemoteDataSourceFactory(db.serverDao())
        val handler = ShareRevocation(db.outboxDao(), store, changes, factory, OutboxWriteClient(factory),
            sendWrite = { _, revision, _, _ -> WriteResult.Uncertain(revision, "TIMEOUT") },
            readFresh = { answer("""{"subsonic-response":{"status":"ok","shares":{"share":[{"id":"s"}]}}}""", true) })
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(handler))
        assertTrue(handler.enqueue("a", changes.current("a"), "s"))
        processor.run("a")
        assertTrue(processor.run("a"))
        assertEquals("retry", db.outboxDao().get("a", ShareRevocation.operationId("s"))!!.state)
        assertNull(db.outboxDao().get("a", ShareRevocation.confirmedId("s")))
        db.close()
    }

    /** A save never waits for a request in flight: the revoke is kept at once and sent after the edit's answer. */
    @Test fun aRevokeIsSavedWhileAnEditIsSentAndNoEditFollowsIt() = runBlocking {
        val db = TestDatabases.inMemory(context)
        db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        val store = OutboxStore(db, changes)
        val factory = LibraryRemoteDataSourceFactory(db.serverDao())
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val sent = mutableListOf<String>()
        val writer = OutboxWriteClient(factory)
        val handler = ShareRevocation(db.outboxDao(), store, changes, factory, writer,
            sendWrite = { _, revision, operation, _ -> sent += operation.path; WriteResult.Confirmed(revision) })
        val metadata = ShareMetadataOutbox(db.outboxDao(), store, factory, changes, writer,
            sendWrite = { _, revision, operation, _ ->
                sent += operation.path
                entered.complete(Unit)
                release.await()
                WriteResult.Confirmed(revision)
            })
        val epoch = changes.current("a")
        assertTrue(metadata.enqueue("a", epoch, "s", "change", null))
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(handler, metadata))
        val edit = async { processor.run("a") }
        entered.await()

        // The edit is answered only further down. The limit ends a test whose save waits for it, which would never return.
        assertTrue(withTimeout(20_000) { handler.enqueue("a", epoch, "s") })
        assertEquals("pending", db.outboxDao().get("a", ShareRevocation.operationId("s"))!!.state)
        assertTrue("the edit is still held", edit.isActive)
        assertFalse(metadata.enqueue("a", epoch, "s", "late", null))

        release.complete(Unit)
        edit.await()
        processor.run("a")
        assertEquals(listOf("updateShare", "deleteShare"), sent)
        assertNotNull(db.outboxDao().get("a", ShareRevocation.confirmedId("s")))
        assertFalse(metadata.enqueue("a", epoch, "s", "later", null))
        db.close()
    }

    @Test fun serverRefusalRemainsVisibleInsteadOfAcknowledgingRevoke() = runBlocking {
        val db = TestDatabases.inMemory(context)
        db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        val store = OutboxStore(db, changes)
        val factory = LibraryRemoteDataSourceFactory(db.serverDao())
        val handler = ShareRevocation(db.outboxDao(), store, changes, factory, OutboxWriteClient(factory),
            sendWrite = { _, revision, _, _ -> WriteResult.Refused(revision, "SUBSONIC_50") })
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(handler))
        assertTrue(handler.enqueue("a", changes.current("a"), "s"))
        processor.run("a")
        assertEquals("refused", db.outboxDao().get("a", ShareRevocation.operationId("s"))!!.state)
        assertNull(db.outboxDao().get("a", ShareRevocation.confirmedId("s")))
        db.close()
    }

    @Test fun notFoundOnRevokeIsConfirmedWhenTheFreshListNoLongerHoldsTheShare() = runBlocking {
        val db = TestDatabases.inMemory(context)
        db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        val store = OutboxStore(db, changes)
        val factory = LibraryRemoteDataSourceFactory(db.serverDao())
        val handler = ShareRevocation(db.outboxDao(), store, changes, factory, OutboxWriteClient(factory),
            sendWrite = { _, revision, _, _ -> WriteResult.Refused(revision, "SUBSONIC_70") },
            readFresh = { answer("""{"subsonic-response":{"status":"ok","shares":{}}}""", true) })
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(handler))
        assertTrue(handler.enqueue("a", changes.current("a"), "s"))
        processor.run("a")
        assertNull("no banner: the revoke row is gone", db.outboxDao().get("a", ShareRevocation.operationId("s")))
        assertEquals("confirmed", db.outboxDao().get("a", ShareRevocation.confirmedId("s"))!!.state)
        db.close()
    }

    @Test fun aNewRevokeTapReplacesARefusedOrSignInRowButNotAWaitingOne() = runBlocking {
        val db = TestDatabases.inMemory(context)
        db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        val store = OutboxStore(db, changes)
        val factory = LibraryRemoteDataSourceFactory(db.serverDao())
        val handler = ShareRevocation(db.outboxDao(), store, changes, factory, OutboxWriteClient(factory))
        val operation = ShareRevocation.operationId("s")
        assertTrue(handler.enqueue("a", changes.current("a"), "s"))
        val first = db.outboxDao().get("a", operation)!!
        assertTrue(handler.enqueue("a", changes.current("a"), "s"))
        assertEquals("a waiting row keeps its revision", first.revision, db.outboxDao().get("a", operation)!!.revision)
        for (state in listOf("refused", "auth")) {
            val before = db.outboxDao().get("a", operation)!!
            db.outboxDao().updateDelivery("a", operation, before.revision, state, 0, 0)
            assertTrue(handler.enqueue("a", changes.current("a"), "s"))
            val after = db.outboxDao().get("a", operation)!!
            assertEquals(state, "pending", after.state)
            assertNotEquals(state, before.revision, after.revision)
        }
        db.close()
    }

    @Test fun aNewEditTapReplacesARefusedEditWithANewRevision() = runBlocking {
        val db = TestDatabases.inMemory(context)
        db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter()
        val store = OutboxStore(db, changes)
        val factory = LibraryRemoteDataSourceFactory(db.serverDao())
        val metadata = ShareMetadataOutbox(db.outboxDao(), store, factory, changes, OutboxWriteClient(factory))
        val operation = ShareMetadataOutbox.operationId("s")
        assertTrue(metadata.enqueue("a", changes.current("a"), "s", "first", null))
        val first = db.outboxDao().get("a", operation)!!
        db.outboxDao().updateDelivery("a", operation, first.revision, "refused", 0, 0)
        assertTrue(metadata.enqueue("a", changes.current("a"), "s", "second", null))
        val retried = db.outboxDao().get("a", operation)!!
        assertEquals("pending", retried.state)
        assertNotEquals(first.revision, retried.revision)
        assertEquals("second", metadata.payload(retried)!!.description)
        db.close()
    }

}
