package com.gesaracino.cithara.repository

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.playlist.PlaylistDetailStore
import com.gesaracino.cithara.library.playlist.PlaylistMetadataOutbox
import com.gesaracino.cithara.library.playlist.PlaylistRevision
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.SubsonicPreferences
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.subsonic.profile.ServerProfile
import com.gesaracino.cithara.subsonic.profile.ServerProfileStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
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

/** Ampache index-zero removal is verified through the durable processor and its fresh read. */
@RunWith(AndroidJUnit4::class)
@kotlin.OptIn(ExperimentalOkHttpApi::class)
class PlaylistRepositoryFirstSongRemovalTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val server = MockWebServer()
    private val profiles = ServerProfileStore()
    private val io = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.IO
        override val io: CoroutineDispatcher = Dispatchers.IO
    }
    @Before fun start() = server.start()
    @After fun stop() { profiles.remove("a"); server.shutdown() }

    private fun detail(ids: List<String>, public: Boolean): MockResponse {
        val entries = ids.joinToString(",") { """{"id":"$it","title":"Track"}""" }
        // Ampache names its type in its answers.
        return json("""{"subsonic-response":{"status":"ok","type":"ampache","playlist":{"id":"p","name":"Mix","songCount":${ids.size},"public":$public,"entry":[$entries]}}}""")
    }
    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()
    private fun ok() = json("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
    private fun processor(db: com.gesaracino.cithara.database.AppDatabase, changes: ServerChangeCounter, post: Boolean = true): PlaylistMetadataOutbox {
        val client = Subsonic(SubsonicPreferences().apply { serverUrl = server.url("/").toString().trimEnd('/'); username = "synthetic" })
        val retrofit = Retrofit.Builder().baseUrl(client.url).client(OkHttpClient()).addConverterFactory(GsonConverterFactory.create()).build()
        return PlaylistMetadataOutbox(db, changes, PlaylistRevision(), OutboxWriteClient({ client }, { post }, { retrofit }, io), {}, { _, _ -> }, io)
    }
    private fun setup(db: com.gesaracino.cithara.database.AppDatabase, public: Boolean) {
        db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
        db.playlistDao().insertFor("a", Playlist("p", "Mix").apply { isUniversal = public })
        profiles.put("a", ServerProfile(type = "ampache", serverVersion = "8.4.0"))
    }
    private fun ids(vararg ids: String) = ids.map(::Child)

    /** A replacement on Ampache waits for the user; "Apply and make public" then lets it go out. */
    private suspend fun choosePublicAfterTheQuestion(db: com.gesaracino.cithara.database.AppDatabase,
        changes: ServerChangeCounter, outbox: PlaylistMetadataOutbox, listed: List<String>) {
        server.enqueue(detail(listed, public = true))
        outbox.run("a")
        val rows = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p"))
        assertEquals("conflict_visibility", rows.single().state)
        assertEquals("getPlaylist", server.takeRequest(5, TimeUnit.SECONDS)!!.requestUrl!!.pathSegments.last())
        assertEquals("nothing is written while the question is open", 1, server.requestCount)
        assertTrue(outbox.chooseVisibility("a", changes.current("a"), "p",
            PlaylistMetadataOutbox.visibilityQuestion(rows)!!.token, true))
    }

    @Test fun privateZeroIndexReplacementIsQueuedForReviewAndSendsNoWrite() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            setup(db, false)
            val changes = ServerChangeCounter(); val outbox = processor(db, changes, post = false)
            val base = ids("a", "b", "a")
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 3 }, base)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "remove", null, null, emptyList(), 0, listOf(0)))
            server.enqueue(detail(listOf("a", "b", "a"), public = false))
            outbox.run("a")
            assertEquals("conflict_visibility", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single().state)
            assertEquals("getPlaylist", server.takeRequest(5, TimeUnit.SECONDS)!!.requestUrl!!.pathSegments.last())
            assertEquals(1, server.requestCount)
        } finally { db.close() }
    }

    @Test fun normalRemovalSendsTheRequestedIndexAndAcknowledgesOnlyAfterFreshRead() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            setup(db, false)
            val changes = ServerChangeCounter(); val outbox = processor(db, changes, post = false)
            val base = ids("a", "b", "a", "c")
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 4 }, base)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "remove", base, ids("a", "a", "c"), emptyList(), 1, listOf(1)))
            server.enqueue(detail(listOf("a", "b", "a", "c"), public = false)); server.enqueue(ok())
            outbox.run("a")
            val read = server.takeRequest(5, TimeUnit.SECONDS)!!
            val write = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("getPlaylist", read.requestUrl!!.pathSegments.last())
            assertEquals("updatePlaylist", write.requestUrl!!.pathSegments.last())
            assertEquals(listOf("1"), write.requestUrl!!.queryParameterValues("songIndexToRemove"))
            assertNull(write.requestUrl!!.queryParameter("public"))
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
        } finally { db.close() }
    }

    @Test fun invalidPreflightIndexSendsNoWrite() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            setup(db, false)
            val changes = ServerChangeCounter(); val outbox = processor(db, changes, post = false)
            val base = ids("a", "b", "c")
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 3 }, base)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "remove", base, ids("a", "c"), emptyList(), 1, listOf(1)))
            // The server changed since the user observed this playlist, so index 1 must not be sent.
            server.enqueue(detail(listOf("x", "a", "b", "c"), public = false))
            outbox.run("a")
            assertEquals(1, server.requestCount)
            assertEquals("conflict", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single().state)
        } finally { db.close() }
    }

    @Test fun unreadablePreflightSendsNoWrite() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            setup(db, false)
            val changes = ServerChangeCounter(); val outbox = processor(db, changes, post = false)
            val base = ids("a", "b")
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 2 }, base)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "remove", base, ids("b"), emptyList(), 0, listOf(0)))
            server.enqueue(json("""{"subsonic-response":{"status":"failed","error":{"code":70,"message":"unavailable"}}}"""))
            outbox.run("a")
            assertEquals(1, server.requestCount)
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isNotEmpty())
        } finally { db.close() }
    }

    @Test fun publicAmpacheZeroFallbackReplacesInOccurrenceOrder() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            setup(db, true)
            val changes = ServerChangeCounter(); val outbox = processor(db, changes)
            val base = ids("a", "b", "a", "c")
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 4; isUniversal = true }, base)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "remove", base, ids("b", "a", "c"), emptyList(), 0, listOf(0)))
            choosePublicAfterTheQuestion(db, changes, outbox, listOf("a", "b", "a", "c"))
            server.enqueue(detail(listOf("a", "b", "a", "c"), public = true)); server.enqueue(ok())
            outbox.run("a")
            assertEquals("getPlaylist", server.takeRequest(5, TimeUnit.SECONDS)!!.requestUrl!!.pathSegments.last())
            val write = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("createPlaylist", write.requestUrl!!.pathSegments.last())
            assertEquals(listOf("b", "a", "c"), write.body.snapshot().utf8().split('&')
                .filter { it.startsWith("songId=") }
                .map { java.net.URLDecoder.decode(it.removePrefix("songId="), "UTF-8") })
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
        } finally { db.close() }
    }

    @Test fun verifiedPublicAmpacheCanReplaceWithAnEmptyPlaylist() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            setup(db, true)
            val changes = ServerChangeCounter(); val outbox = processor(db, changes)
            val base = ids("only")
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 1; isUniversal = true }, base)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "remove", base, emptyList(), emptyList(), 0, listOf(0)))
            choosePublicAfterTheQuestion(db, changes, outbox, listOf("only"))
            server.enqueue(detail(listOf("only"), public = true)); server.enqueue(ok())
            outbox.run("a")
            assertEquals("getPlaylist", server.takeRequest(5, TimeUnit.SECONDS)!!.requestUrl!!.pathSegments.last())
            val write = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("createPlaylist", write.requestUrl!!.pathSegments.last())
            assertTrue(write.body.snapshot().utf8().contains("playlistId=p"))
            assertFalse(write.body.snapshot().utf8().contains("songId="))
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
        } finally { db.close() }
    }
}
