package com.gesaracino.cithara.library.shares

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import okhttp3.Protocol
import okhttp3.Request
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Response

@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class ShareMetadataOutboxTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "share-metadata-outbox-test"
    @After fun cleanup() { context.deleteDatabase(name) }
    private fun server(id: String) = Server(id, id, "user", "secret", "https://example.test", 0, false, null)
    private fun answer(json: String, fresh: Boolean): Response<ApiResponse> {
        val request = Request.Builder().url("https://example.test/rest/getShares").build()
        fun raw() = okhttp3.Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        return Response.success(Gson().fromJson(json, ApiResponse::class.java), raw().apply {
            if (fresh) networkResponse(raw().build()) else cacheResponse(raw().build())
        }.build())
    }

    @Test fun queuedEditAndRevokeUpdateServerAndConfirmedProjections() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val factory = LibraryRemoteDataSourceFactory(db.serverDao()); val writer = OutboxWriteClient(factory)
        var remoteDescription: String? = "original"
        val edits = ShareMetadataOutbox(db.outboxDao(), store, factory, changes, writer,
            sendWrite = { _, revision, _, params ->
                remoteDescription = params.first { it.first == "description" }.second
                WriteResult.Confirmed(revision)
            })
        val revoke = ShareRevocation(db.outboxDao(), store, changes, factory, writer,
            sendWrite = { _, revision, _, _ -> remoteDescription = null; WriteResult.Confirmed(revision) })
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(edits, revoke))
        assertTrue(edits.enqueue("a", 0, "s", "device edit", null))
        assertEquals("device edit", edits.payload(db.outboxDao().get("a", ShareMetadataOutbox.operationId("s"))!!)?.description)
        remoteDescription = "other device edit"
        processor.run("a")
        assertEquals("device edit", remoteDescription)
        assertNull(db.outboxDao().get("a", ShareMetadataOutbox.operationId("s")))
        assertEquals("device edit", edits.payload(db.outboxDao().get("a", ShareMetadataOutbox.confirmedId("s"))!!)?.description)
        assertTrue(revoke.enqueue("a", 0, "s"))
        assertNotNull(db.outboxDao().get("a", ShareRevocation.operationId("s")))
        remoteDescription = "other device edit after save"
        processor.run("a")
        assertNull(remoteDescription)
        assertNull(db.outboxDao().get("a", ShareRevocation.operationId("s")))
        assertEquals("confirmed", db.outboxDao().get("a", ShareRevocation.confirmedId("s"))!!.state)
        db.close()
    }

    @Test fun latestEditSurvivesRestartAndRevokeSupersedesOnlyItsServer() = runBlocking {
        var db = TestDatabases.buildProduction(context, name)
        db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
        val changes = ServerChangeCounter()
        var store = OutboxStore(db, changes)
        var factory = LibraryRemoteDataSourceFactory(db.serverDao())
        var edits = ShareMetadataOutbox(db.outboxDao(), store, factory, changes, OutboxWriteClient(factory))
        assertTrue(edits.enqueue("a", 0, "s", "first", 100))
        val old = db.outboxDao().get("a", ShareMetadataOutbox.operationId("s"))!!
        assertTrue(edits.enqueue("a", 0, "s", "latest", null))
        assertEquals(0, db.outboxDao().acknowledge("a", old.operationId, old.revision))
        assertTrue(edits.enqueue("b", 0, "s", "other", null))
        db.close()
        db = TestDatabases.buildProduction(context, name); store = OutboxStore(db, changes)
        factory = LibraryRemoteDataSourceFactory(db.serverDao())
        edits = ShareMetadataOutbox(db.outboxDao(), store, factory, changes, OutboxWriteClient(factory))
        assertEquals(ShareMetadataIntent("s", "latest", 100, earlier = listOf(ShareValue("first", 100)), sent = false),
            edits.payload(db.outboxDao().get("a", ShareMetadataOutbox.operationId("s"))!!))
        val revoke = ShareRevocation(db.outboxDao(), store, changes, factory, OutboxWriteClient(factory))
        assertTrue(revoke.enqueue("a", 0, "s"))
        assertNull(db.outboxDao().get("a", ShareMetadataOutbox.operationId("s")))
        assertNotNull(db.outboxDao().get("b", ShareMetadataOutbox.operationId("s")))
        assertFalse(edits.enqueue("a", 0, "s", "too late", null))
        db.close()
    }

    @Test fun uncertainEditNeedsFreshMatchingReadAndConflictIsRefused() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val factory = LibraryRemoteDataSourceFactory(db.serverDao()); val writer = OutboxWriteClient(factory)
        var fresh = false
        var description = "latest"
        var sends = 0
        val edits = ShareMetadataOutbox(db.outboxDao(), store, factory, changes, writer,
            sendWrite = { _, revision, _, _ -> sends++; WriteResult.Uncertain(revision, "TIMEOUT") },
            readFresh = { answer("""{"subsonic-response":{"status":"ok","shares":{"share":[{"id":"s","description":"$description"}]}}}""", fresh) })
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(edits))
        assertTrue(edits.enqueue("a", 0, "s", "latest", null, ShareValue("original", null)))
        processor.run("a"); processor.run("a")
        assertEquals("uncertain", db.outboxDao().get("a", ShareMetadataOutbox.operationId("s"))!!.state)
        assertEquals(1, sends)
        fresh = true; description = "someone else"
        processor.run("a")
        assertEquals("refused", db.outboxDao().get("a", ShareMetadataOutbox.operationId("s"))!!.state)
        assertTrue(edits.enqueue("a", 0, "s", "latest", null))
        // The server is back at the value of before the edit: the edit is read, sent again, and then found applied.
        description = "original"
        processor.run("a"); description = "latest"; processor.run("a")
        assertNull(db.outboxDao().get("a", ShareMetadataOutbox.operationId("s")))
        assertEquals(2, sends)
        db.close()
    }
    @Test fun acknowledgementProjectionSurvivesRestartAndOnlyCapturedFreshRevisionCanUpdateIt() = runBlocking {
        var db = TestDatabases.buildProduction(context, name); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); var store = OutboxStore(db, changes)
        var factory = LibraryRemoteDataSourceFactory(db.serverDao())
        var edits = ShareMetadataOutbox(db.outboxDao(), store, factory, changes, OutboxWriteClient(factory),
            sendWrite = { _, revision, _, _ -> WriteResult.Confirmed(revision) })
        assertTrue(edits.enqueue("a", 0, "s", "confirmed", 200))
        OutboxProcessor(db.outboxDao(), store, changes, listOf(edits)).run("a")
        val first = db.outboxDao().get("a", ShareMetadataOutbox.confirmedId("s"))!!
        assertEquals("confirmed-partial", first.state)
        db.close()
        db = TestDatabases.buildProduction(context, name); store = OutboxStore(db, changes)
        factory = LibraryRemoteDataSourceFactory(db.serverDao())
        edits = ShareMetadataOutbox(db.outboxDao(), store, factory, changes, OutboxWriteClient(factory),
            sendWrite = { _, revision, _, _ -> WriteResult.Confirmed(revision) })
        assertEquals("confirmed", edits.payload(db.outboxDao().get("a", first.operationId)!!)?.description)
        assertTrue(edits.enqueue("a", 0, "s", "newer", null))
        OutboxProcessor(db.outboxDao(), store, changes, listOf(edits)).run("a")
        edits.refreshConfirmed("a", 0, listOf("s" to first.revision), listOf(com.gesaracino.cithara.subsonic.models.Share(id = "s", description = "stale")))
        val newer = db.outboxDao().get("a", first.operationId)!!
        assertEquals("newer", edits.payload(newer)?.description)
        edits.refreshConfirmed("a", 0, listOf("s" to newer.revision), listOf(com.gesaracino.cithara.subsonic.models.Share(id = "s", description = "external")))
        val fresh = db.outboxDao().get("a", first.operationId)!!
        assertEquals("confirmed", fresh.state)
        assertEquals("external", edits.payload(fresh)?.description)
        assertNull(edits.payload(fresh)?.expires)
        db.close()
    }

}
