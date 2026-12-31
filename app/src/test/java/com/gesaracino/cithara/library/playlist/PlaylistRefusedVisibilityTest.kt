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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A refused playlist visibility change is not the server's visibility. The playlist never shows it
 * after the refusal, a page load or a catalogue sync, a later rename never sends it, and it stays listed until the
 * person retries or discards it. Both directions (public to private, private to public) at every step; "restart" is new
 * objects over the same database. The server is modelled: it refuses every visibility change (a value other than the one it holds) while [refuse] is set, and
 * [public] is what it holds.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
@kotlin.OptIn(ExperimentalOkHttpApi::class)
class PlaylistRefusedVisibilityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val server = MockWebServer()
    private val io = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.IO
        override val io: CoroutineDispatcher = Dispatchers.IO
    }

    @Volatile private var public = false
    @Volatile private var refuse = true
    /** The `public` parameter of every updatePlaylist request, "-" when absent. */
    private val updates = CopyOnWriteArrayList<String>()

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl!!.pathSegments.last().removeSuffix(".view")) {
                "updatePlaylist" -> {
                    val sent = request.requestUrl!!.queryParameter("public")
                    updates += sent ?: "-"
                    if (refuse && sent != null && (sent == "true") != public) json("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":50,"message":"not authorized"}}}""")
                    else {
                        if (sent != null) public = sent == "true"
                        json("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
                    }
                }
                // A server that keeps the visibility: an edit of a public playlist goes out without a question.
                "getPlaylist" -> json("""{"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome","playlist":{"id":"p","name":"Name","songCount":0,"public":$public}}}""")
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
    private fun serverPlaylist(isPublic: Boolean) = Playlist("p", "Name").apply { isUniversal = isPublic }
    private fun local(db: AppDatabase) = db.playlistDao().getAllSync("a").single { it.id == "p" }.isUniversal
    private fun rows(db: AppDatabase) = runBlocking { db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")) }
    private fun intent(row: com.gesaracino.cithara.database.outbox.OutboxEntry) = com.google.gson.Gson().fromJson(row.payload, PlaylistMetadataIntent::class.java)

    /** Each case runs from both starting visibilities, on a fresh database and a fresh model. */
    private fun both(body: suspend (db: AppDatabase, start: Boolean) -> Unit) {
        for (start in listOf(false, true)) {
            val db = TestDatabases.inMemory(context)
            try {
                public = start; refuse = true; updates.clear()
                db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
                db.playlistDao().insertFor("a", serverPlaylist(start))
                runBlocking { body(db, start) }
            } finally { db.close() }
        }
    }

    /** The person asks for the other visibility; the server refuses it. Returns the outbox in use. */
    private suspend fun refused(db: AppDatabase, start: Boolean): PlaylistMetadataOutbox {
        val changes = ServerChangeCounter()
        val outbox = outboxOver(db, changes)
        assertTrue(outbox.enqueue("a", changes.current("a"), "p", null, !start, null))
        assertEquals("the person's change is shown at once", !start, local(db))
        outbox.run("a")
        assertEquals("refused", rows(db).single().state)
        return outbox
    }

    /** A rename names no visibility of its own, whichever the playlist has (BS-000-713). */
    private fun PlaylistMetadataIntent.namesNoVisibility() = visibility == null && consent == null

    @Test fun aRefusedVisibilityIsNotShownAsTheServersAndStaysListed() = both { db, start ->
        refused(db, start)
        assertEquals("the playlist shows the effective visibility again", start, local(db))
        val row = rows(db).single()
        assertEquals(PlaylistMetadataOutbox.KIND, row.kind)
        assertEquals("the refused intent is kept, as the person asked", !start, intent(row).visibility)
        assertEquals("only the refused request reached the server", 1, updates.size)
        assertEquals(start, public)
    }

    @Test fun aPageLoadAfterTheRefusalKeepsTheServersVisibility() = both { db, start ->
        refused(db, start)
        PlaylistDetailStore(db).save("a", serverPlaylist(start), emptyList())
        assertEquals(start, local(db))
        assertEquals("refused", rows(db).single().state)
    }

    @Test fun aCatalogueSyncAfterTheRefusalKeepsTheServersVisibility() = both { db, start ->
        refused(db, start)
        PlaylistCatalogueStore(db).replaceAll("a", listOf(serverPlaylist(start)))
        assertEquals(start, local(db))
        assertEquals("refused", rows(db).single().state)
    }

    @Test fun aRenameNeverSendsTheRefusedVisibilityWithoutARefresh() = both { db, start ->
        val outbox = refused(db, start)
        val changes = ServerChangeCounter()
        assertTrue(outbox.enqueue("a", changes.current("a"), "p", "Renamed", null, null))
        val rename = rows(db).last()
        assertTrue("a rename names no visibility", intent(rename).namesNoVisibility())
        assertEquals("it builds on the confirmed visibility", start, intent(rename).baseVisibility)
        // The refused row is still listed and holds the order: nothing is sent until the person decides.
        outbox.run("a")
        assertEquals(1, updates.size)
        // Discard it: the rename goes out alone.
        assertTrue(outbox.discard(rows(db).first(), changes.current("a")))
        outbox.run("a")
        assertEquals("a rename sends no visibility, of a public playlist or of a private one", "-", updates.last())
        assertEquals(start, public)
        assertEquals(start, local(db))
        assertTrue(rows(db).isEmpty())
    }

    @Test fun aRenameNeverSendsTheRefusedVisibilityAfterARefresh() = both { db, start ->
        val outbox = refused(db, start)
        PlaylistDetailStore(db).save("a", serverPlaylist(start), emptyList())
        PlaylistCatalogueStore(db).replaceAll("a", listOf(serverPlaylist(start)))
        val changes = ServerChangeCounter()
        assertTrue(outbox.enqueue("a", changes.current("a"), "p", "Renamed", null, null))
        assertTrue(intent(rows(db).last()).namesNoVisibility())
        assertEquals(start, intent(rows(db).last()).baseVisibility)
        assertTrue(outbox.discard(rows(db).first(), changes.current("a")))
        outbox.run("a")
        assertEquals("-", updates.last())
        assertEquals(start, public)
    }

    @Test fun aRenameAfterARestartNeverSendsTheRefusedVisibility() = both { db, start ->
        refused(db, start)
        // New objects over the same database: nothing is remembered in memory.
        val changes = ServerChangeCounter()
        val outbox = outboxOver(db, changes)
        PlaylistDetailStore(db).save("a", serverPlaylist(start), emptyList())
        assertEquals(start, local(db))
        assertTrue(outbox.enqueue("a", changes.current("a"), "p", "Renamed", null, null))
        assertTrue(intent(rows(db).last()).namesNoVisibility())
        assertEquals(start, intent(rows(db).last()).baseVisibility)
        outbox.run("a")
        assertEquals("the refused row still holds the order after a restart", 1, updates.size)
        assertTrue(outbox.discard(rows(db).first(), changes.current("a")))
        outbox.run("a")
        assertEquals("-", updates.last())
        assertEquals(start, public)
    }

    @Test fun aLegacyRefusedRowWhoseProjectionWasNeverRevertedDoesNotLeakIntoARename() = both { db, start ->
        val outbox = refused(db, start)
        // A refusal recorded before the correction left the refused value on the playlist.
        db.playlistDao().updateVisibility("a", "p", !start)
        val changes = ServerChangeCounter()
        assertTrue(outbox.enqueue("a", changes.current("a"), "p", "Renamed", null, null))
        assertTrue(intent(rows(db).last()).namesNoVisibility())
        assertEquals("computed from the confirmed value, not from what the playlist shows", start, intent(rows(db).last()).baseVisibility)
        PlaylistCatalogueStore(db).replaceAll("a", listOf(serverPlaylist(start)))
        assertEquals(start, local(db))
    }

    @Test fun aRenameQueuedBeforeTheRefusalIsRebasedWhenTheRefusedChangeIsDiscarded() = both { db, start ->
        val changes = ServerChangeCounter()
        val outbox = outboxOver(db, changes)
        assertTrue(outbox.enqueue("a", changes.current("a"), "p", null, !start, null))
        assertTrue(outbox.enqueue("a", changes.current("a"), "p", "Renamed", null, null))
        assertEquals("queued behind the new visibility, the rename builds on it", !start, intent(rows(db).last()).baseVisibility)
        outbox.run("a")
        assertEquals(listOf("refused", "pending"), rows(db).map { it.state })
        assertEquals("the refusal re-bases what was queued behind it", start, intent(rows(db).last()).baseVisibility)
        assertEquals(start, local(db))
        assertTrue(outbox.discard(rows(db).first(), changes.current("a")))
        outbox.run("a")
        assertEquals("only the refused request and the rename's own", 2, updates.size)
        assertEquals("-", updates.last())
        assertEquals(start, public)
    }

    @Test fun anExplicitRetryMayResendTheRefusedVisibilityAndShowsItAgain() = both { db, start ->
        val outbox = refused(db, start)
        PlaylistDetailStore(db).save("a", serverPlaylist(start), emptyList())
        val changes = ServerChangeCounter()
        refuse = false
        assertTrue(outbox.retry(rows(db).single(), changes.current("a")))
        assertEquals("sent again on request, shown as the person's choice while it waits", !start, local(db))
        outbox.run("a")
        assertTrue(rows(db).isEmpty())
        assertEquals(!start, public)
        assertEquals(!start, local(db))
    }

    @Test fun anIntermediateRefreshDoesNotLetARefusedChangeBackIn() = both { db, start ->
        val outbox = refused(db, start)
        // The person retries, and the server refuses again: the second refusal is also not shown.
        val changes = ServerChangeCounter()
        assertTrue(outbox.retry(rows(db).single(), changes.current("a")))
        outbox.run("a")
        assertEquals("refused", rows(db).single().state)
        assertEquals(start, local(db))
        PlaylistCatalogueStore(db).replaceAll("a", listOf(serverPlaylist(start)))
        assertEquals(start, local(db))
        assertFalse(updates.isEmpty())
    }
}
