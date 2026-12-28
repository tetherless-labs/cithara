package com.gesaracino.cithara.library.playlist

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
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
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

/** The outbox's fresh reads of a playlist: no tracks and no sent count is an incomplete answer, not an empty playlist. */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
@kotlin.OptIn(ExperimentalOkHttpApi::class)
class PlaylistOutboxUnsaidCountTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val server = MockWebServer()
    private val io = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.IO
        override val io: CoroutineDispatcher = Dispatchers.IO
    }
    private lateinit var db: AppDatabase
    private val changes = ServerChangeCounter()
    private lateinit var outbox: PlaylistMetadataOutbox
    private val key = PlaylistMetadataOutbox.key("p")

    @Before fun start() {
        server.start()
        db = TestDatabases.inMemory(context)
        db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
        db.playlistDao().insertFor("a", Playlist("p", "Mix").apply { songCount = 2 })
        val client = Subsonic(SubsonicPreferences().apply { serverUrl = server.url("/").toString().trimEnd('/'); username = "synthetic" })
        val retrofit = Retrofit.Builder().baseUrl(client.url).client(OkHttpClient()).addConverterFactory(GsonConverterFactory.create()).build()
        outbox = PlaylistMetadataOutbox(db, changes, PlaylistRevision(), OutboxWriteClient({ client }, { false }, { retrofit }, io), {}, { _, _ -> }, io) { 100L }
    }

    @After fun stop() { db.close(); server.shutdown() }

    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json")
        .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"$body}}""").build()
    private fun read(members: String) = json(""","playlist":{"id":"p","name":"Mix","duration":0$members}""")

    private fun queuedRows() = runBlocking { db.outboxDao().forKey("a", key) }
    private fun savedCopy() = PlaylistDetailStore.readSnapshot(db, "a", "p")?.map { it.id }
    private fun shown() = PlaylistDetailStore.readProjection(db, "a", "p")?.map { it.id }

    private fun appendWithoutACopy(members: String) = runBlocking {
        check(outbox.enqueueTracks("a", changes.current("a"), "p", "append", null, null, listOf(Child("z")), null))
        server.enqueue(read(members)); server.enqueue(json(""))
        outbox.run("a")
    }

    private fun keepsTheAppendWaiting(members: String) {
        appendWithoutACopy(members)
        assertNull("no empty copy is saved", savedCopy())
        assertNull("the added song does not replace the playlist", shown())
        val row = queuedRows().single()
        assertNull("the base stays unknown", outbox.parseTracks(row)!!.base)
        assertEquals("nothing is written on the server", 1, server.requestCount)
    }

    @Test fun anAppendIsNotSentOnAMissingCount() = keepsTheAppendWaiting("")
    @Test fun anAppendIsNotSentOnANullCount() = keepsTheAppendWaiting(""","songCount":null""")

    @Test fun anAppendIsSentToAPlaylistSaidToBeEmpty() {
        appendWithoutACopy(""","songCount":0""")
        assertTrue(queuedRows().isEmpty())
        assertEquals(2, server.requestCount)
    }

    private fun useServerVersion(members: String): Boolean = runBlocking {
        PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 2 }, listOf(Child("x"), Child("y")))
        check(outbox.enqueueTracks("a", changes.current("a"), "p", "replace", listOf(Child("x"), Child("y")), listOf(Child("y")), emptyList(), null))
        val queued = queuedRows().single()
        db.outboxDao().put(queued.copy(state = "conflict"))
        server.enqueue(read(members))
        outbox.resolve("a", changes.current("a"), "p", queued.operationId, queued.revision, false)
    }

    private fun keepsTheCopyAndTheChange(members: String) {
        assertFalse(useServerVersion(members))
        assertEquals(listOf("x", "y"), savedCopy())
        assertEquals(listOf("y"), shown())
        assertEquals(2, db.playlistDao().getAllSync("a").single().songCount)
        assertEquals("conflict", queuedRows().single().state)
    }

    @Test fun useServerVersionKeepsEverythingOnAMissingCount() = keepsTheCopyAndTheChange("")
    @Test fun useServerVersionKeepsEverythingOnANullCount() = keepsTheCopyAndTheChange(""","songCount":null""")

    @Test fun useServerVersionTakesAPlaylistSaidToBeEmpty() {
        assertTrue(useServerVersion(""","songCount":0"""))
        assertEquals(emptyList<String>(), savedCopy())
        assertTrue(queuedRows().isEmpty())
    }
}
