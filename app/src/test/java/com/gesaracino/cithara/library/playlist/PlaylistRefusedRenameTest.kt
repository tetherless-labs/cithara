package com.gesaracino.cithara.library.playlist

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.Subsonic
import com.gesaracino.cithara.subsonic.SubsonicPreferences
import com.gesaracino.cithara.subsonic.models.Playlist
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A refused playlist rename is not the playlist's name. The playlist shows the last confirmed name after the
 * refusal, a page load, a catalogue sync and a restart; the refused intent stays listed (Retry, Discard); only an
 * explicit Retry makes it effective again; and no later operation sends it. The server is modelled: it refuses every
 * rename while [refuse] is set, and [serverName] is the name it holds.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
@kotlin.OptIn(ExperimentalOkHttpApi::class)
class PlaylistRefusedRenameTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val server = MockWebServer()
    private val io = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.IO
        override val io: CoroutineDispatcher = Dispatchers.IO
    }

    @Volatile private var serverName = "Old"
    @Volatile private var public = false
    @Volatile private var refuse = true
    /** The `name` and `public` parameters of every updatePlaylist request, "-" when absent. */
    private val updates = CopyOnWriteArrayList<Pair<String, String>>()

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl!!.pathSegments.last().removeSuffix(".view")) {
                "updatePlaylist" -> {
                    val name = request.requestUrl!!.queryParameter("name")
                    val sentPublic = request.requestUrl!!.queryParameter("public")
                    updates += (name ?: "-") to (sentPublic ?: "-")
                    if (refuse && name != null) json("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":50,"message":"not authorized"}}}""")
                    else {
                        if (name != null) serverName = name
                        if (sentPublic != null) public = sentPublic == "true"
                        json("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
                    }
                }
                "getPlaylist" -> json("""{"subsonic-response":{"status":"ok","version":"1.16.1","playlist":{"id":"p","name":"$serverName","songCount":0,"public":$public}}}""")
                else -> json("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
            }
        }
        server.start()
    }
    @After fun stop() = server.shutdown()
    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    private fun outboxOver(db: AppDatabase, changes: ServerChangeCounter): PlaylistMetadataOutbox {
        val client = Subsonic(SubsonicPreferences().apply { serverUrl = server.url("/").toString().trimEnd('/'); username = "synthetic" })
        val retrofit = Retrofit.Builder().baseUrl(client.url).client(OkHttpClient()).addConverterFactory(GsonConverterFactory.create()).build()
        return PlaylistMetadataOutbox(db, changes, PlaylistRevision(), OutboxWriteClient({ client }, { false }, { retrofit }, io), {}, { _, _ -> }, io) { 100L }
    }
    private fun serverPlaylist() = Playlist("p", serverName).apply { isUniversal = public }
    private fun localName(db: AppDatabase) = db.playlistDao().getAllSync("a").single { it.id == "p" }.name
    private fun rows(db: AppDatabase) = runBlocking { db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")) }
    private fun intent(row: OutboxEntry) = com.google.gson.Gson().fromJson(row.payload, PlaylistMetadataIntent::class.java)

    private fun withDb(body: suspend (db: AppDatabase) -> Unit) {
        val db = TestDatabases.inMemory(context)
        try {
            serverName = "Old"; public = false; refuse = true; updates.clear()
            db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
            db.playlistDao().insertFor("a", serverPlaylist())
            runBlocking { body(db) }
        } finally { db.close() }
    }

    /** The person renames the playlist; the server refuses it. Returns the outbox in use. */
    private suspend fun refused(db: AppDatabase, to: String = "New"): PlaylistMetadataOutbox {
        val changes = ServerChangeCounter()
        val outbox = outboxOver(db, changes)
        assertTrue(outbox.enqueue("a", changes.current("a"), "p", to, null, null))
        assertEquals("the person's rename is shown at once", to, localName(db))
        outbox.run("a")
        assertEquals("refused", rows(db).single().state)
        return outbox
    }

    @Test fun aRefusedRenameIsNotShownAsTheNameAndStaysListed() = withDb { db ->
        refused(db)
        assertEquals("the last confirmed name is shown again", "Old", localName(db))
        val row = rows(db).single()
        assertEquals(PlaylistMetadataOutbox.KIND, row.kind)
        assertEquals("the refused intent is kept, as the person asked", "New", intent(row).name)
        assertEquals("only the refused request reached the server", 1, updates.size)
        assertEquals("Old", serverName)
    }

    @Test fun aPageLoadAfterTheRefusalKeepsTheConfirmedName() = withDb { db ->
        refused(db)
        PlaylistDetailStore(db).save("a", serverPlaylist(), emptyList())
        assertEquals("Old", localName(db))
        assertEquals("refused", rows(db).single().state)
    }

    @Test fun aCatalogueSyncAfterTheRefusalKeepsTheServersName() = withDb { db ->
        refused(db)
        PlaylistCatalogueStore(db).replaceAll("a", listOf(serverPlaylist()))
        assertEquals("Old", localName(db))
        assertEquals("refused", rows(db).single().state)
        // The server renamed it meanwhile: its name is what shows, not the refused one.
        serverName = "Elsewhere"
        PlaylistCatalogueStore(db).replaceAll("a", listOf(serverPlaylist()))
        assertEquals("Elsewhere", localName(db))
    }

    @Test fun aCatalogueSyncStillShowsARenameThatIsWaitingToBeSent() = withDb { db ->
        val changes = ServerChangeCounter()
        val outbox = outboxOver(db, changes)
        assertTrue(outbox.enqueue("a", changes.current("a"), "p", "New", null, null))
        PlaylistCatalogueStore(db).replaceAll("a", listOf(serverPlaylist()))
        assertEquals("a pending rename is the effective name", "New", localName(db))
        assertEquals(0, updates.size)
    }

    @Test fun aRestartKeepsTheConfirmedNameAndTheRefusedRowActionable() = withDb { db ->
        refused(db)
        // New objects over the same database: nothing is remembered in memory.
        val changes = ServerChangeCounter()
        val outbox = outboxOver(db, changes)
        PlaylistDetailStore(db).save("a", serverPlaylist(), emptyList())
        PlaylistCatalogueStore(db).replaceAll("a", listOf(serverPlaylist()))
        assertEquals("Old", localName(db))
        outbox.run("a")
        assertEquals("the refused row is not sent again by a pass", 1, updates.size)
        refuse = false
        assertTrue("Retry still works after a restart", outbox.retry(rows(db).single(), changes.current("a")))
        assertEquals("New", localName(db))
        outbox.run("a")
        assertTrue(rows(db).isEmpty())
        assertEquals("New", serverName)
        assertEquals("New", localName(db))
    }

    @Test fun anExplicitRetryMakesTheRenameEffectiveAgainWithoutARefresh() = withDb { db ->
        val outbox = refused(db)
        refuse = false
        assertTrue(outbox.retry(rows(db).single(), ServerChangeCounter().current("a")))
        assertEquals("shown as the person's choice while it waits", "New", localName(db))
        outbox.run("a")
        assertTrue(rows(db).isEmpty())
        assertEquals("New", serverName)
        assertEquals(2, updates.size)
    }

    @Test fun anExplicitRetryMakesTheRenameEffectiveAgainAfterARefresh() = withDb { db ->
        val outbox = refused(db)
        PlaylistDetailStore(db).save("a", serverPlaylist(), emptyList())
        PlaylistCatalogueStore(db).replaceAll("a", listOf(serverPlaylist()))
        refuse = false
        assertTrue(outbox.retry(rows(db).single(), ServerChangeCounter().current("a")))
        PlaylistCatalogueStore(db).replaceAll("a", listOf(serverPlaylist()))
        assertEquals("a refresh keeps the retried rename", "New", localName(db))
        outbox.run("a")
        assertTrue(rows(db).isEmpty())
        assertEquals("New", serverName)
        assertEquals("New", localName(db))
    }

    @Test fun aRetryRefusedAgainIsStillNotShown() = withDb { db ->
        val outbox = refused(db)
        assertTrue(outbox.retry(rows(db).single(), ServerChangeCounter().current("a")))
        outbox.run("a")
        assertEquals("refused", rows(db).single().state)
        assertEquals("Old", localName(db))
        PlaylistCatalogueStore(db).replaceAll("a", listOf(serverPlaylist()))
        assertEquals("Old", localName(db))
        assertEquals(2, updates.size)
    }

    @Test fun discardingTheRefusedRenameKeepsTheConfirmedNameAndSendsNothing() = withDb { db ->
        val outbox = refused(db)
        assertTrue(outbox.discard(rows(db).single(), ServerChangeCounter().current("a")))
        assertTrue(rows(db).isEmpty())
        assertEquals("Old", localName(db))
        outbox.run("a")
        PlaylistCatalogueStore(db).replaceAll("a", listOf(serverPlaylist()))
        assertEquals("Old", localName(db))
        assertEquals("nothing is sent after the Discard", 1, updates.size)
    }

    @Test fun aSubsequentRenameBuildsOnTheConfirmedNameAndNeverSendsTheRefusedOne() = withDb { db ->
        val outbox = refused(db, "Refused")
        val changes = ServerChangeCounter()
        assertTrue(outbox.enqueue("a", changes.current("a"), "p", "Second", null, null))
        assertEquals("Second", localName(db))
        assertEquals("a rename builds on the confirmed name, not on the refused one", "Old", intent(rows(db).last()).baseName)
        PlaylistCatalogueStore(db).replaceAll("a", listOf(serverPlaylist()))
        assertEquals("the later rename is the effective one", "Second", localName(db))
        outbox.run("a")
        assertEquals("the refused row holds the order: nothing is sent behind it", 1, updates.size)
        // Discarding the later rename shows the confirmed name, not the refused one.
        assertTrue(outbox.discard(rows(db).last(), changes.current("a")))
        assertEquals("Old", localName(db))
        assertEquals("refused", rows(db).single().state)
        // Discarding the refused one lets a new rename go out alone.
        assertTrue(outbox.enqueue("a", changes.current("a"), "p", "Third", null, null))
        assertTrue(outbox.discard(rows(db).first(), changes.current("a")))
        refuse = false
        outbox.run("a")
        assertEquals(listOf("Refused" to "-", "Third" to "-"), updates.toList())
        assertEquals("Third", serverName)
        assertEquals("Third", localName(db))
        assertTrue(rows(db).isEmpty())
    }

    @Test fun anUnrelatedVisibilityEditNeverSendsTheRefusedName() = withDb { db ->
        val outbox = refused(db, "Refused")
        val changes = ServerChangeCounter()
        assertTrue(outbox.enqueue("a", changes.current("a"), "p", null, true, null))
        assertEquals("Old", localName(db))
        assertNull("the visibility change carries no name", intent(rows(db).last()).name)
        outbox.run("a")
        assertEquals("nothing is sent behind the refused rename", 1, updates.size)
        assertTrue(outbox.discard(rows(db).first(), changes.current("a")))
        refuse = false
        outbox.run("a")
        assertEquals("only the visibility goes out, with no name", listOf("Refused" to "-", "-" to "true"), updates.toList())
        assertEquals("Old", serverName)
        assertEquals(true, public)
        assertEquals("Old", localName(db))
    }

    @Test fun aRenameQueuedBeforeTheRefusalIsKeptWhenTheRefusedOneIsDiscarded() = withDb { db ->
        val changes = ServerChangeCounter()
        val outbox = outboxOver(db, changes)
        assertTrue(outbox.enqueue("a", changes.current("a"), "p", "First", null, null))
        assertTrue(outbox.enqueue("a", changes.current("a"), "p", "Second", null, null))
        outbox.run("a")
        assertEquals(listOf("refused", "pending"), rows(db).map { it.state })
        assertEquals("the later rename still stands", "Second", localName(db))
        assertTrue(outbox.discard(rows(db).first(), changes.current("a")))
        assertEquals("Second", localName(db))
        refuse = false
        outbox.run("a")
        assertEquals("Second", serverName)
        assertEquals(listOf("First" to "-", "Second" to "-"), updates.toList())
    }

    @Test fun theNameShownByThePageIsTheEffectiveOneNotTheRefusedOne() = withDb { db ->
        refused(db)
        assertEquals("a refused rename alone is not a name to show", "Old", PlaylistMetadataOutbox.effectiveName(rows(db), null))
        assertEquals("Old", PlaylistMetadataOutbox.effectiveName(emptyList(), "Old"))
        assertNull(PlaylistMetadataOutbox.effectiveName(emptyList(), null))
    }
}
