package com.gesaracino.cithara.library.playlist

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.SubsonicPreferences
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
@kotlin.OptIn(ExperimentalOkHttpApi::class)
class PlaylistMetadataOutboxTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val server = MockWebServer()
    private val io = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.IO
        override val io: CoroutineDispatcher = Dispatchers.IO
    }
    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()
    private fun ok() = MockResponse.Builder().addHeader("Content-Type", "application/json")
        .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""").build()

    @Test fun tiedClockEnqueuesArePersistedAndSentInOrderWhileTracksStayBlocked() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
            db.playlistDao().insertFor("a", com.gesaracino.cithara.subsonic.models.Playlist("p", "Original").apply { isUniversal = true })
            val client = Subsonic(SubsonicPreferences().apply {
                serverUrl = server.url("/").toString().trimEnd('/')
                username = "synthetic"
            })
            val retrofit = Retrofit.Builder().baseUrl(client.url).client(OkHttpClient())
                .addConverterFactory(GsonConverterFactory.create()).build()
            val changes = ServerChangeCounter()
            val sender = OutboxWriteClient({ client }, { false }, { retrofit }, io)
            val outbox = PlaylistMetadataOutbox(db, changes, PlaylistRevision(), sender, {}, { _, _ -> }, io) { 100L }
            assertTrue(outbox.enqueue("a", changes.current("a"), "p", "First", null, null))
            assertTrue(outbox.enqueue("a", changes.current("a"), "p", "Second", null, listOf("x", "y")))
            assertEquals("Second", db.playlistDao().getAllSync("a").single().name)
            val rows = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p"))
            assertEquals(listOf(100L, 101L, 102L), rows.map { it.createdAt })
            server.enqueue(ok()); server.enqueue(ok())
            assertFalse(outbox.run("a"))
            val first = server.takeRequest(5, TimeUnit.SECONDS)!!
            val second = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("First", first.requestUrl!!.queryParameter("name"))
            assertEquals("true", first.requestUrl!!.queryParameter("public"))
            assertEquals("Second", second.requestUrl!!.queryParameter("name"))
            val remaining = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p"))
            assertEquals(listOf(PlaylistMetadataOutbox.TRACKS), remaining.map { it.kind })
            assertEquals(listOf("x", "y"), outbox.parseTracks(remaining.single())!!.desired!!.map { it.id })
            assertEquals("Second", db.playlistDao().getAllSync("a").single().name)
        } finally { db.close() }
    }
    @Test fun laterEditPersistsWhileFirstResponseIsInFlight() = runBlocking {
        val db = TestDatabases.inMemory(context)
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
            val client = Subsonic(SubsonicPreferences().apply {
                serverUrl = server.url("/").toString().trimEnd('/')
                username = "synthetic"
            })
            val retrofit = Retrofit.Builder().baseUrl(client.url).client(OkHttpClient())
                .addConverterFactory(GsonConverterFactory.create()).build()
            server.dispatcher = object : mockwebserver3.Dispatcher() {
                override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse {
                    arrived.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    return ok()
                }
            }
            val changes = ServerChangeCounter()
            val outbox = PlaylistMetadataOutbox(db, changes, PlaylistRevision(),
                OutboxWriteClient({ client }, { false }, { retrofit }, io), {}, { _, _ -> }, io) { 100L }
            assertTrue(outbox.enqueue("a", changes.current("a"), "p", "First", null, null))
            val pass = async(Dispatchers.IO) { outbox.run("a") }
            assertTrue(withContext(Dispatchers.IO) { arrived.await(5, TimeUnit.SECONDS) })
            assertTrue(withTimeout(2_000) { outbox.enqueue("a", changes.current("a"), "p", "Second", null, null) })
            assertEquals(2, db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).size)
            release.countDown()
            pass.await()
            val remaining = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p"))
            assertEquals("Second", outbox.parse(remaining.single())!!.name)
            outbox.run("a")
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
        } finally { release.countDown(); db.close() }
    }

    @Test fun queuedMetadataAndPartialTrackSaveSurviveRestart() = runBlocking {
        val file = "playlist-metadata-outbox-test"
        context.deleteDatabase(file)
        var db = TestDatabases.buildProduction(context, file)
        try {
            db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
            db.playlistDao().insertFor("a", com.gesaracino.cithara.subsonic.models.Playlist("p", "Old"))
            val client = Subsonic(SubsonicPreferences().apply {
                serverUrl = server.url("/").toString().trimEnd('/')
                username = "synthetic"
            })
            val retrofit = Retrofit.Builder().baseUrl(client.url).client(OkHttpClient())
                .addConverterFactory(GsonConverterFactory.create()).build()
            val changes = ServerChangeCounter()
            val outbox = PlaylistMetadataOutbox(db, changes, PlaylistRevision(),
                OutboxWriteClient({ client }, { false }, { retrofit }, io), {}, { _, _ -> }, io) { 100L }
            assertTrue(outbox.enqueue("a", changes.current("a"), "p", "New", null, listOf("x", "x")))
            db.close()
            db = TestDatabases.buildProduction(context, file)
            assertEquals("New", db.playlistDao().getAllSync("a").single().name)
            val rows = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p"))
            assertEquals(listOf(PlaylistMetadataOutbox.KIND, PlaylistMetadataOutbox.TRACKS), rows.map { it.kind })
            assertEquals(listOf("x", "x"), com.google.gson.Gson().fromJson(rows.last().payload, PlaylistTracksIntent::class.java).desired!!.map { it.id })
        } finally { db.close(); context.deleteDatabase(file) }
    }

    @Test fun lostReplyNeedsFreshMatchingStateAndDoesNotReplayOnConflict() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
            db.playlistDao().insertFor("a", com.gesaracino.cithara.subsonic.models.Playlist("p", "Old"))
            val client = Subsonic(SubsonicPreferences().apply {
                serverUrl = server.url("/").toString().trimEnd('/')
                username = "synthetic"
            })
            val retrofit = Retrofit.Builder().baseUrl(client.url).client(OkHttpClient())
                .addConverterFactory(GsonConverterFactory.create()).build()
            val changes = ServerChangeCounter()
            val outbox = PlaylistMetadataOutbox(db, changes, PlaylistRevision(),
                OutboxWriteClient({ client }, { false }, { retrofit }, io), {}, { _, _ -> }, io) { 100L }
            assertTrue(outbox.enqueue("a", changes.current("a"), "p", "New", null, null))
            server.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build())
            outbox.run("a")
            assertEquals("uncertain", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single().state)
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json")
                .body("""{"subsonic-response":{"status":"ok","playlist":{"id":"p","name":"Other"}}}""").build())
            outbox.run("a")
            assertEquals("uncertain", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single().state)
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json")
                .body("""{"subsonic-response":{"status":"ok","playlist":{"id":"p","name":"New"}}}""").build())
            outbox.run("a")
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
            assertEquals(3, server.requestCount)
        } finally { db.close() }
    }

    @Test fun zeroDroppingServerDoesNotAcknowledgePrivateChangeWithoutFreshProof() = runBlocking {
        val db = TestDatabases.inMemory(context)
        val profiles = com.gesaracino.cithara.subsonic.profile.ServerProfileStore()
        try {
            profiles.put("a", com.gesaracino.cithara.subsonic.profile.ServerProfile(type = "ampache", serverVersion = "8.4.0"))
            db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
            db.playlistDao().insertFor("a", com.gesaracino.cithara.subsonic.models.Playlist("p", "Name").apply { isUniversal = true })
            val client = Subsonic(SubsonicPreferences().apply {
                serverUrl = server.url("/").toString().trimEnd('/')
                username = "synthetic"
            })
            val retrofit = Retrofit.Builder().baseUrl(client.url).client(OkHttpClient())
                .addConverterFactory(GsonConverterFactory.create()).build()
            val changes = ServerChangeCounter()
            val outbox = PlaylistMetadataOutbox(db, changes, PlaylistRevision(),
                OutboxWriteClient({ client }, { false }, { retrofit }, io), {}, { _, _ -> }, io) { 100L }
            assertTrue(outbox.enqueue("a", changes.current("a"), "p", null, false, null))
            server.enqueue(ok())
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json")
                .body("""{"subsonic-response":{"status":"ok","playlist":{"id":"p","name":"Name","public":true}}}""").build())
            outbox.run("a")
            assertEquals("uncertain", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single().state)
            assertNull(server.takeRequest(5, TimeUnit.SECONDS)!!.requestUrl!!.queryParameter("public"))
            assertEquals("getPlaylist", server.takeRequest(5, TimeUnit.SECONDS)!!.requestUrl!!.pathSegments.last())
        } finally { profiles.remove("a"); db.close() }
    }

    @Test fun replacingServerInvalidatesOnlyItsQueuedPlaylistEdits() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            fun row(id: String) = Server(id, id, "user", "secret", "https://example.test", 0, false, null)
            db.serverDao().insertNew(row("a")); db.serverDao().insertNew(row("b"))
            val client = Subsonic(SubsonicPreferences().apply {
                serverUrl = server.url("/").toString().trimEnd('/')
                username = "synthetic"
            })
            val retrofit = Retrofit.Builder().baseUrl(client.url).client(OkHttpClient())
                .addConverterFactory(GsonConverterFactory.create()).build()
            val changes = ServerChangeCounter()
            val outbox = PlaylistMetadataOutbox(db, changes, PlaylistRevision(),
                OutboxWriteClient({ client }, { false }, { retrofit }, io), {}, { _, _ -> }, io) { 100L }
            val oldEpoch = changes.current("a")
            assertTrue(outbox.enqueue("a", oldEpoch, "p", "A edit", null, null))
            assertTrue(outbox.enqueue("b", changes.current("b"), "p", "B edit", null, null))
            changes.beginPurge("a")
            assertTrue(db.serverMutationDao().updateAndInvalidate(row("a").copy(username = "other")))
            changes.endPurge("a")
            assertFalse(outbox.enqueue("a", oldEpoch, "p", "late", null, null))
            outbox.run("a")
            assertEquals(0, server.requestCount)
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
            assertEquals(1, db.outboxDao().forKey("b", PlaylistMetadataOutbox.key("p")).size)
        } finally { db.close() }
    }

    private fun fixture(db: com.gesaracino.cithara.database.AppDatabase, changes: ServerChangeCounter): PlaylistMetadataOutbox {
        val client = Subsonic(SubsonicPreferences().apply {
            serverUrl = server.url("/").toString().trimEnd('/')
            username = "synthetic"
        })
        val retrofit = Retrofit.Builder().baseUrl(client.url).client(OkHttpClient())
            .addConverterFactory(GsonConverterFactory.create()).build()
        return PlaylistMetadataOutbox(db, changes, PlaylistRevision(), OutboxWriteClient({ client }, { false }, { retrofit }, io), {}, { _, _ -> }, io) { 100L }
    }
    private fun notFound() = MockResponse.Builder().addHeader("Content-Type", "application/json")
        .body("""{"subsonic-response":{"status":"failed","error":{"code":70,"message":"missing"}}}""").build()
    private fun playlist(id: String, name: String) = com.gesaracino.cithara.subsonic.models.Playlist(id, name)
    private fun addServer(db: com.gesaracino.cithara.database.AppDatabase) =
        db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))

    @Test fun refusedRowAndFreshNotFoundLetUseServerVersionRemoveRowsAndPlaylist() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            addServer(db); db.playlistDao().insertFor("a", playlist("p", "Old"))
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueue("a", changes.current("a"), "p", "Renamed", null, null))
            server.enqueue(notFound())
            outbox.run("a")
            val refused = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single()
            assertEquals("refused", refused.state)
            assertNotNull("the page's card can say the server deleted it", db.librarySavedSongListDao().getSync("a", PlaylistDetailStore.missingKey("p")))
            server.enqueue(notFound())
            var gone = false
            assertTrue(outbox.resolve("a", changes.current("a"), "p", refused.operationId, refused.revision, false) { gone = true })
            assertTrue(gone)
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
            assertTrue(db.playlistDao().getAllSync("a").none { it.id == "p" })
            assertNull(db.librarySavedSongListDao().getSync("a", PlaylistDetailStore.missingKey("p")))
        } finally { db.close() }
    }

    @Test fun applyMyEditOnAPlaylistTheServerDeletedKeepsTheRowsAndMarksItMissing() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            addServer(db); db.playlistDao().insertFor("a", playlist("p", "Old"))
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueue("a", changes.current("a"), "p", "Renamed", null, null))
            val queued = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single()
            db.outboxDao().updateDelivery("a", queued.operationId, queued.revision, "refused", 0, 0)
            val refused = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single()
            server.enqueue(notFound())
            var gone = false
            assertFalse(outbox.resolve("a", changes.current("a"), "p", refused.operationId, refused.revision, true) { gone = true })
            assertFalse(gone)
            assertEquals(1, db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).size)
            assertTrue(db.playlistDao().getAllSync("a").any { it.id == "p" })
            assertNotNull(db.librarySavedSongListDao().getSync("a", PlaylistDetailStore.missingKey("p")))
        } finally { db.close() }
    }

    @Test fun discardChangesOfAMissingPlaylistWorksOfflineAndNeedsTheMarker() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            addServer(db); db.playlistDao().insertFor("a", playlist("p", "Old"))
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueue("a", changes.current("a"), "p", "Renamed", null, null))
            assertFalse("not marked as deleted on the server", outbox.discardMissing("a", changes.current("a"), "p"))
            assertEquals(1, db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).size)
            db.librarySavedSongListDao().saveSync(com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity(
                "a", PlaylistDetailStore.missingKey("p"), "true", 1))
            assertTrue(outbox.discardMissing("a", changes.current("a"), "p"))
            assertEquals(0, server.requestCount)
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
            assertTrue(db.playlistDao().getAllSync("a").none { it.id == "p" })
            assertNull(db.librarySavedSongListDao().getSync("a", PlaylistDetailStore.missingKey("p")))
        } finally { db.close() }
    }

    @Test fun trackEditOnAPlaylistTheServerDeletedIsRefusedAndMarkedWhileOtherReadFailuresStillRetry() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            addServer(db); db.playlistDao().insertFor("a", playlist("p", "Mix"))
            val base = listOf(com.gesaracino.cithara.subsonic.models.Child("x"))
            PlaylistDetailStore(db).save("a", playlist("p", "Mix").apply { songCount = 1 }, base)
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "replace", base, emptyList(), emptyList(), null))
            // A read that fails on the network stays a retry, with no mark.
            server.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build())
            outbox.run("a")
            assertEquals("retry", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single().state)
            assertNull(db.librarySavedSongListDao().getSync("a", PlaylistDetailStore.missingKey("p")))
            // Make it due again; the fresh read now answers error 70.
            val row = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single()
            db.outboxDao().updateDelivery("a", row.operationId, row.revision, "pending", 0, 0)
            server.enqueue(notFound())
            outbox.run("a")
            assertEquals("refused", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single().state)
            assertNotNull(db.librarySavedSongListDao().getSync("a", PlaylistDetailStore.missingKey("p")))
            assertEquals("only the two reads, no write", 2, server.requestCount)
        } finally { db.close() }
    }

    @Test fun undoOfAnUndispatchedDeleteRestoresThePlaylist() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            addServer(db); db.playlistDao().insertFor("a", playlist("p", "Mix"))
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueDelete("a", changes.current("a"), "p"))
            assertEquals(listOf("playlist:p"), db.outboxDao().pendingPlaylistDeleteKeys("a"))
            assertTrue(outbox.undoDelete("a", changes.current("a"), "p"))
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
            assertTrue(db.outboxDao().pendingPlaylistDeleteKeys("a").isEmpty())
            assertTrue(db.playlistDao().getAllSync("a").any { it.id == "p" })
            assertEquals(0, server.requestCount)
            assertFalse("nothing left to undo", outbox.undoDelete("a", changes.current("a"), "p"))
        } finally { db.close() }
    }

    @Test fun undoAfterTheDispatchStartedChangesNothing() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            addServer(db); db.playlistDao().insertFor("a", playlist("p", "Mix"))
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueDelete("a", changes.current("a"), "p"))
            val row = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single()
            for (state in listOf("sending", "uncertain")) {
                db.outboxDao().updateDelivery("a", row.operationId, row.revision, state, 0, 0)
                assertFalse(state, outbox.undoDelete("a", changes.current("a"), "p"))
                assertEquals(state, db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single().state)
            }
            // A delivery of this playlist holds its lock: the undo never waits for it.
            db.outboxDao().updateDelivery("a", row.operationId, row.revision, "pending", 0, 0)
            outbox.withTrackLock("a", "p") {
                assertFalse(outbox.undoDelete("a", changes.current("a"), "p"))
            }
            assertEquals("pending", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single().state)
            // Acknowledged (sent and confirmed): gone, nothing to undo, the playlist stays gone.
            db.outboxDao().acknowledge("a", row.operationId, row.revision)
            assertFalse(outbox.undoDelete("a", changes.current("a"), "p"))
        } finally { db.close() }
    }
}
