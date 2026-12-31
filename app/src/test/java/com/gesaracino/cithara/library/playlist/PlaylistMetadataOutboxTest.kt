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
    @After fun stop() {
        com.gesaracino.cithara.subsonic.profile.ServerProfileStore().remove("a")
        server.shutdown()
    }
    /** A server whose stored type keeps the visibility: a rename for it is sent without a read before it. */
    private fun storedAsNavidrome() = com.gesaracino.cithara.subsonic.profile.ServerProfileStore()
        .put("a", com.gesaracino.cithara.subsonic.profile.ServerProfile(type = "navidrome", refreshedAt = 1L))
    private fun ok() = MockResponse.Builder().addHeader("Content-Type", "application/json")
        .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""").build()

    @Test fun tiedClockEnqueuesArePersistedAndSentInOrderWhileTracksStayBlocked() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            storedAsNavidrome()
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
            assertNull("a rename of a public playlist names no visibility", first.requestUrl!!.queryParameter("public"))
            assertNull(second.requestUrl!!.queryParameter("public"))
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
            storedAsNavidrome()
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
            storedAsNavidrome()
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
            fun stillPublic() = MockResponse.Builder().addHeader("Content-Type", "application/json")
                .body("""{"subsonic-response":{"status":"ok","playlist":{"id":"p","name":"Name","public":true}}}""").build()
            // The read before the write, the write, and the read that must show the change.
            server.enqueue(stillPublic()); server.enqueue(ok()); server.enqueue(stillPublic())
            outbox.run("a")
            assertEquals("conflict_visibility", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single().state)
            assertEquals("getPlaylist", server.takeRequest(5, TimeUnit.SECONDS)!!.requestUrl!!.pathSegments.last())
            assertEquals("false", server.takeRequest(5, TimeUnit.SECONDS)!!.requestUrl!!.queryParameter("public"))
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

    // ---- a creation whose answer does not prove what happened ------------------------------------------------------

    /** A server that allows equal names, behind a gateway that may replace the answer of a creation it carried out. */
    private inner class CreatingServer : mockwebserver3.Dispatcher() {
        val playlists = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String>>()
        val songs = java.util.concurrent.ConcurrentHashMap<String, List<String>>()
        val requests = java.util.concurrent.CopyOnWriteArrayList<okhttp3.HttpUrl>()
        /** Taken by the next creations or list reads instead of the normal answer; a creation is carried out first. */
        val createFaults = java.util.concurrent.ConcurrentLinkedQueue<MockResponse>()
        val listFaults = java.util.concurrent.ConcurrentLinkedQueue<MockResponse>()
        var carryOutFaulted = true

        fun sent(operation: String) = requests.filter { it.pathSegments.last() == operation }

        private fun answer(inner: String) = MockResponse.Builder().addHeader("Content-Type", "application/json")
            .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"$inner}}""").build()

        private fun one(id: String): String {
            val entries = songs[id].orEmpty()
            val name = playlists.single { it.first == id }.second
            return """{"id":"$id","name":"$name","songCount":${entries.size},"entry":[${entries.joinToString { """{"id":"$it"}""" }}]}"""
        }

        override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse {
            val url = request.requestUrl!!
            requests += url
            return when (url.pathSegments.last()) {
                "getPlaylists" -> listFaults.poll() ?: answer(""","playlists":{"playlist":[${
                    playlists.joinToString { """{"id":"${it.first}","name":"${it.second}","songCount":${songs[it.first]?.size ?: 0}}""" }}]}""")
                "createPlaylist" -> {
                    val fault = createFaults.poll()
                    if (fault != null && !carryOutFaulted) return fault
                    val id = "p${playlists.size + 1}"
                    playlists += id to url.queryParameter("name")!!
                    songs[id] = url.queryParameterValues("songId").filterNotNull()
                    fault ?: answer(""","playlist":${one(id)}""")
                }
                "getPlaylist" -> answer(""","playlist":${one(url.queryParameter("id")!!)}""")
                else -> answer("")
            }
        }
    }

    private fun gatewayPage(status: Int) = MockResponse.Builder().code(status).addHeader("Content-Type", "text/html")
        .body("<html>gateway</html>").build()

    private var now = 1_000_000L
    private val refuseConnection = java.util.concurrent.atomic.AtomicBoolean(false)
    private val createFile = "playlist-create-outcome-test"

    /** One server row on a database file, so that a restart is a new set of objects over the same saved rows. */
    private inner class CreateFixture(val remote: CreatingServer = CreatingServer()) : AutoCloseable {
        lateinit var db: com.gesaracino.cithara.database.AppDatabase
        lateinit var changes: ServerChangeCounter
        lateinit var outbox: PlaylistMetadataOutbox
        private val profiles = com.gesaracino.cithara.subsonic.profile.ServerProfileStore()

        init {
            server.dispatcher = remote
            context.deleteDatabase(createFile)
            open()
            addServer(db)
            profiles.put("a", com.gesaracino.cithara.subsonic.profile.ServerProfile(type = "navidrome", refreshedAt = 1L))
        }

        private fun open() {
            db = TestDatabases.buildProduction(context, createFile)
            changes = ServerChangeCounter()
            val client = Subsonic(SubsonicPreferences().apply {
                serverUrl = server.url("/").toString().trimEnd('/')
                username = "synthetic"
            })
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                if (refuseConnection.get()) throw java.net.ConnectException("refused")
                chain.proceed(chain.request())
            }.build()
            val retrofit = Retrofit.Builder().baseUrl(client.url).client(http)
                .addConverterFactory(GsonConverterFactory.create()).build()
            outbox = PlaylistMetadataOutbox(db, changes, PlaylistRevision(),
                OutboxWriteClient({ client }, { false }, { retrofit }, io), {}, { _, _ -> }, io) { now }
        }

        fun restart() { db.close(); open() }
        suspend fun create(): String = outbox.enqueueCreate("a", changes.current("a"), "Mix", listOf("s1", "s2"))!!
        /** [count] passes, each after the longest backoff has passed. */
        suspend fun passes(count: Int) = repeat(count) { outbox.run("a"); now += 1_000_000L }
        suspend fun rows() = db.outboxDao().forServer("a").map { "${it.kind}:${it.state}" }

        override fun close() {
            db.close()
            context.deleteDatabase(createFile)
            profiles.remove("a")
        }
    }

    private val createRow = PlaylistMetadataOutbox.CREATE

    private fun unprovenCreateIsNeverSentAgain(fault: MockResponse) = runBlocking {
        CreateFixture().use { f ->
            f.remote.createFaults += fault
            f.create()
            f.passes(3)
            assertEquals("creations after further passes", 1, f.remote.sent("createPlaylist").size)
            assertEquals(listOf("$createRow:conflict"), f.rows())
            f.restart()
            f.passes(3)
            assertEquals("creations after a restart", 1, f.remote.sent("createPlaylist").size)
            assertEquals(listOf("$createRow:conflict"), f.rows())
            assertEquals("playlists on the server", 1, f.remote.playlists.size)
        }
    }

    @Test fun aCreationAnsweredWith502IsNeverSentAgain() = unprovenCreateIsNeverSentAgain(gatewayPage(502))
    @Test fun aCreationAnsweredWith503IsNeverSentAgain() = unprovenCreateIsNeverSentAgain(gatewayPage(503))
    @Test fun aCreationAnsweredWith504IsNeverSentAgain() = unprovenCreateIsNeverSentAgain(gatewayPage(504))
    @Test fun aCreationAnsweredWith303IsNeverSentAgain() = unprovenCreateIsNeverSentAgain(
        MockResponse.Builder().code(303).addHeader("Location", "/elsewhere").build())

    @Test fun aListReadThatFailsBeforeTheCreationIsTriedLaterAndTheCreationIsSentOnce() = runBlocking {
        for (status in listOf(502, 503, 504)) {
            CreateFixture().use { f ->
                f.remote.listFaults += gatewayPage(status)
                f.create()
                f.outbox.run("a")
                assertEquals("$status", listOf("$createRow:retry"), f.rows())
                assertEquals("$status: nothing was sent", 0, f.remote.sent("createPlaylist").size)
                now += 1_000_000L
                f.passes(3)
                assertEquals("$status", 1, f.remote.sent("createPlaylist").size)
                assertEquals("$status", emptyList<String>(), f.rows())
            }
        }
    }

    @Test fun aCreationAnsweredAsNotHandledIsSentAgainAndCreatesOnePlaylist() = runBlocking {
        for (status in listOf(429, 301, 302, 307, 308)) {
            CreateFixture().use { f ->
                f.remote.carryOutFaulted = false
                f.remote.createFaults += MockResponse.Builder().code(status).addHeader("Location", "/elsewhere").build()
                f.create()
                f.outbox.run("a")
                assertEquals("$status", listOf("$createRow:retry"), f.rows())
                now += 1_000_000L
                f.passes(3)
                assertEquals("$status: the refused one and one more", 2, f.remote.sent("createPlaylist").size)
                assertEquals("$status", 1, f.remote.playlists.size)
                assertEquals("$status", emptyList<String>(), f.rows())
            }
        }
    }

    @Test fun aCreationThatNeverLeftThePhoneIsSentOnceLater() = runBlocking {
        CreateFixture().use { f ->
            refuseConnection.set(true)
            f.create()
            f.outbox.run("a")
            assertEquals(listOf("$createRow:retry"), f.rows())
            assertEquals(0, f.remote.sent("createPlaylist").size)
            refuseConnection.set(false)
            now += 1_000_000L
            f.passes(3)
            assertEquals(1, f.remote.sent("createPlaylist").size)
            assertEquals(emptyList<String>(), f.rows())
        }
    }

    @Test fun a503ThatAsksToRepeatAtOncePutsOneCreationOnTheWire() = runBlocking {
        CreateFixture().use { f ->
            f.remote.createFaults += MockResponse.Builder().code(503).addHeader("Retry-After", "0").build()
            f.create()
            f.passes(3)
            assertEquals(1, f.remote.sent("createPlaylist").size)
            assertEquals(listOf("$createRow:conflict"), f.rows())
        }
    }

    @Test fun editsMadeWhileTheQuestionIsOpenReachThePlaylistThePersonLinks() = runBlocking {
        CreateFixture().use { f ->
            f.remote.createFaults += gatewayPage(502)
            val temporary = f.create()
            f.passes(1)
            assertTrue(f.outbox.enqueue("a", f.changes.current("a"), temporary, "Renamed", null, null))
            assertTrue(f.outbox.enqueueTracks("a", f.changes.current("a"), temporary, "append", null, null,
                listOf(com.gesaracino.cithara.subsonic.models.Child("s3")), null))
            f.restart()
            f.passes(3)
            // The playlist of that name on the server links nothing by itself, and the edits wait behind the question.
            assertEquals(listOf("$createRow:conflict", "${PlaylistMetadataOutbox.KIND}:pending", "${PlaylistMetadataOutbox.TRACKS}:pending"), f.rows())
            assertEquals(0, f.remote.sent("updatePlaylist").size)

            val row = f.db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(temporary)).first()
            val candidate = f.outbox.createCandidates("a", f.changes.current("a"), temporary, row.operationId, row.revision)!!.single()
            assertTrue(f.outbox.adoptCreateCandidate("a", f.changes.current("a"), temporary, row.operationId, row.revision, candidate.id!!, false))
            f.passes(3)
            val updates = f.remote.sent("updatePlaylist")
            assertEquals(listOf(candidate.id, candidate.id), updates.map { it.queryParameter("playlistId") })
            assertEquals("Renamed", updates.first().queryParameter("name"))
            assertEquals("s3", updates.last().queryParameter("songIdToAdd"))
            assertEquals(1, f.remote.sent("createPlaylist").size)
            assertEquals(emptyList<String>(), f.rows())
        }
    }

    /**
     * Residual of an update: a creation that an older version left waiting after a gateway error does not record why it
     * waits, so it is sent once more. From that attempt on the rule above applies.
     */
    @Test fun aCreationAlreadyWaitingForARetryIsSentOnceMoreAndThenNeverAgain() = runBlocking {
        CreateFixture().use { f ->
            f.create()
            val row = f.db.outboxDao().forServer("a").single()
            f.db.outboxDao().updateDelivery("a", row.operationId, row.revision, "retry", 1, now - 1)
            f.remote.createFaults += gatewayPage(502)
            f.restart()
            f.passes(4)
            assertEquals(1, f.remote.sent("createPlaylist").size)
            assertEquals(listOf("$createRow:conflict"), f.rows())
        }
    }
}
