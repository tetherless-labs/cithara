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
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.CopyOnWriteArrayList

/**
 * OBR-005: a playlist page load saves the server's answer while a visibility change is still queued. The queued
 * visibility must survive it, so a later rename never sends the server's old visibility back.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
@kotlin.OptIn(ExperimentalOkHttpApi::class)
class PlaylistQueuedVisibilityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val web = MockWebServer()
    private val io = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.IO
        override val io: CoroutineDispatcher = Dispatchers.IO
    }
    @Volatile private var serverPublic = false
    private val seen = CopyOnWriteArrayList<String>()

    @Before fun start() {
        web.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                // A change of the visibility reads the playlist before it writes.
                if (url.pathSegments.last().removeSuffix(".view") == "getPlaylist") return MockResponse.Builder()
                    .addHeader("Content-Type", "application/json")
                    .body("""{"subsonic-response":{"status":"ok","version":"1.16.1","playlist":{"id":"p","name":"Mix","songCount":0,"public":$serverPublic}}}""")
                    .build()
                val pub = url.queryParameter("public")
                if (pub != null) serverPublic = pub == "true" // Subsonic: absent means unchanged
                seen += "name=${url.queryParameter("name") ?: "-"} public=${pub ?: "-"}"
                return MockResponse.Builder().addHeader("Content-Type", "application/json")
                    .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""").build()
            }
        }
        web.start()
    }
    @After fun stop() = web.shutdown()

    private fun scenario(startsPublic: Boolean, wantPublic: Boolean) = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            serverPublic = startsPublic
            db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
            db.playlistDao().insertFor("a", Playlist("p", "Mix").apply { isUniversal = startsPublic })
            val client = Subsonic(SubsonicPreferences().apply {
                serverUrl = web.url("/").toString().trimEnd('/'); username = "synthetic"
            })
            val retrofit = Retrofit.Builder().baseUrl(client.url).client(OkHttpClient())
                .addConverterFactory(GsonConverterFactory.create()).build()
            val changes = ServerChangeCounter()
            val outbox = PlaylistMetadataOutbox(db, changes, PlaylistRevision(),
                OutboxWriteClient({ client }, { false }, { retrofit }, io), {}, { _, _ -> }, io)
            fun local() = db.playlistDao().getAllSync("a").single().isUniversal

            assertTrue(outbox.enqueue("a", changes.current("a"), "p", null, wantPublic, null))
            assertEquals(wantPublic, local())
            // A page load answers with the server's old visibility while the change is queued.
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { isUniversal = startsPublic }, listOf(Child("s1")))
            assertEquals("a page load must not undo the queued visibility", wantPublic, local())
            assertTrue(outbox.enqueue("a", changes.current("a"), "p", "Renamed", null, null))
            assertEquals(wantPublic, local())

            outbox.run("a")
            assertEquals("the server ends with the person's last intent", wantPublic, serverPublic)
            assertTrue("one request at least was sent: $seen", seen.isNotEmpty())
            assertTrue("no request restores the server's old visibility: $seen",
                seen.none { it.endsWith("public=${startsPublic}") })
            assertEquals(wantPublic, local())
        } finally { db.close() }
    }

    @Test fun queuedMakePrivateSurvivesPageLoadAndRename() = scenario(startsPublic = true, wantPublic = false)

    @Test fun queuedMakePublicSurvivesPageLoadAndRename() = scenario(startsPublic = false, wantPublic = true)
}
