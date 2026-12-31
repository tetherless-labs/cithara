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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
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

/** Playlist membership writes are checked at the durable processor transport boundary. */
@RunWith(AndroidJUnit4::class)
@kotlin.OptIn(ExperimentalOkHttpApi::class)
class PlaylistRepositoryWriteTransportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val server = MockWebServer()
    private val io = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.IO
        override val io: CoroutineDispatcher = Dispatchers.IO
    }
    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()
    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()
    private fun detail(ids: List<String>) = json("""{"subsonic-response":{"status":"ok","type":"navidrome","playlist":{"id":"p","name":"Mix","songCount":${ids.size},"public":false,"entry":[${ids.joinToString(",") { """{"id":"$it","title":"Track"}""" }}]}}}""")
    private fun ok() = json("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
    private fun setup(db: com.gesaracino.cithara.database.AppDatabase, ids: List<String>, post: Boolean = true): Pair<ServerChangeCounter, PlaylistMetadataOutbox> {
        db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
        db.playlistDao().insertFor("a", Playlist("p", "Mix"))
        val client = Subsonic(SubsonicPreferences().apply { serverUrl = server.url("/").toString().trimEnd('/'); username = "synthetic" })
        val retrofit = Retrofit.Builder().baseUrl(client.url).client(OkHttpClient()).addConverterFactory(GsonConverterFactory.create()).build()
        val changes = ServerChangeCounter()
        val outbox = PlaylistMetadataOutbox(db, changes, PlaylistRevision(), OutboxWriteClient({ client }, { post }, { retrofit }, io), {}, { _, _ -> }, io)
        PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = ids.size }, ids.map(::Child))
        return changes to outbox
    }
    private fun manyIds(count: Int) = (0 until count).map { "song-%04d-0123456789abcdefghijklm".format((it * 7919) % 10007) }

    @Test fun queuedReplaceUsesFormPostAndKeepsAllSixHundredOccurrencesInOrder() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            val base = manyIds(600); val desired = base.reversed()
            val (changes, outbox) = setup(db, base)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "replace", base.map(::Child), desired.map(::Child), emptyList(), null))
            val queued = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p"))
            assertEquals("pending", queued.single().state)
            assertEquals(0, server.requestCount) // saving the intent is not an acknowledgement or a send
            server.enqueue(detail(base)); server.enqueue(ok()); outbox.run("a")
            val read = server.takeRequest(5, TimeUnit.SECONDS)!!
            val write = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("getPlaylist", read.requestUrl!!.pathSegments.last())
            assertEquals("POST", write.method)
            assertEquals("createPlaylist", write.requestUrl!!.pathSegments.last())
            assertTrue(write.requestUrl!!.queryParameterNames.isEmpty())
            assertEquals(desired, write.body.snapshot().utf8().split('&').filter { it.startsWith("songId=") }.map { java.net.URLDecoder.decode(it.removePrefix("songId="), "UTF-8") })
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
        } finally { db.close() }
    }

    @Test fun queuedReplaceFallsBackToGetAndKeepsAllSixHundredOccurrencesInOrder() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            val base = manyIds(600); val desired = base.reversed()
            val (changes, outbox) = setup(db, base, post = false)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "replace", base.map(::Child), desired.map(::Child), emptyList(), null))
            assertEquals("pending", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single().state)
            server.enqueue(detail(base)); server.enqueue(ok()); outbox.run("a")
            server.takeRequest(5, TimeUnit.SECONDS)
            val write = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("GET", write.method)
            assertEquals("createPlaylist", write.requestUrl!!.pathSegments.last())
            assertEquals(desired, write.requestUrl!!.queryParameterValues("songId"))
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
        } finally { db.close() }
    }

    @Test fun queuedNormalRemovalUsesGetAndCarriesIndexInQuery() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            val base = listOf("a", "b", "c"); val (changes, outbox) = setup(db, base, post = false)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "remove", base.map(::Child), listOf("a", "c").map(::Child), emptyList(), 1, listOf(1)))
            server.enqueue(detail(base)); server.enqueue(ok()); outbox.run("a")
            server.takeRequest(5, TimeUnit.SECONDS)
            val write = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("GET", write.method)
            assertEquals("1", write.requestUrl!!.queryParameter("songIndexToRemove"))
        } finally { db.close() }
    }

    @Test fun lostWriteResponseIsDurableAndNeverReplayed() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            val base = listOf("a"); val (changes, outbox) = setup(db, base)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "append", null, null, listOf(Child("b")), null))
            server.enqueue(detail(base)); server.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build())
            outbox.run("a")
            assertEquals("conflict", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single().state)
            server.enqueue(detail(listOf("a", "b"))); outbox.run("a")
            assertEquals(2, server.requestCount) // one read and one attempted write; uncertainty blocks replay
            assertEquals("conflict", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single().state)
        } finally { db.close() }
    }
}
