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
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.atomic.AtomicInteger

/**
 * A playlist change whose answer was ambiguous (a server that answers error 0 to the update of a deleted playlist) is
 * reconciled by a fresh read. A fresh, conclusive error 70 there means the playlist is gone: the row is refused, the
 * playlist is marked missing (the page's "Discard changes" card) and nothing is sent again. Any other answer to the read,
 * or none, is never taken for a missing playlist: the row stays uncertain.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
@kotlin.OptIn(ExperimentalOkHttpApi::class)
class PlaylistMissingMetadataTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val server = MockWebServer()
    private val io = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.IO
        override val io: CoroutineDispatcher = Dispatchers.IO
    }
    private val updates = AtomicInteger()
    private val reads = AtomicInteger()
    @Volatile private var read: () -> MockResponse = { notFound() }

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl!!.pathSegments.last().removeSuffix(".view")) {
                // Gonic: the update of a deleted playlist answers error 0.
                "updatePlaylist" -> { updates.incrementAndGet(); failed(0) }
                "getPlaylist" -> { reads.incrementAndGet(); read() }
                else -> json("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
            }
        }
        server.start()
    }
    @After fun stop() {
        com.gesaracino.cithara.subsonic.profile.ServerProfileStore().remove("a")
        server.shutdown()
    }
    private fun json(body: String, status: Int = 200) = MockResponse.Builder().code(status).addHeader("Content-Type", "application/json").body(body).build()
    private fun failed(code: Int) = json("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"x"}}}""")
    private fun notFound() = failed(70)

    private fun outboxOver(db: AppDatabase, changes: ServerChangeCounter): PlaylistMetadataOutbox {
        val client = Subsonic(SubsonicPreferences().apply { serverUrl = server.url("/").toString().trimEnd('/'); username = "synthetic" })
        val retrofit = Retrofit.Builder().baseUrl(client.url).client(OkHttpClient()).addConverterFactory(GsonConverterFactory.create()).build()
        return PlaylistMetadataOutbox(db, changes, PlaylistRevision(), OutboxWriteClient({ client }, { false }, { retrofit }, io), {}, { _, _ -> }, io) { 100L }
    }
    private fun rows(db: AppDatabase) = runBlocking { db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")) }
    private fun missing(db: AppDatabase) = db.librarySavedSongListDao().getSync("a", PlaylistDetailStore.missingKey("p"))

    private fun withDb(body: suspend (db: AppDatabase) -> Unit) {
        val db = TestDatabases.inMemory(context)
        try {
            updates.set(0); reads.set(0); read = { notFound() }
            // Gonic keeps the visibility, so a rename for it is sent without a read before it.
            com.gesaracino.cithara.subsonic.profile.ServerProfileStore()
                .put("a", com.gesaracino.cithara.subsonic.profile.ServerProfile(type = "gonic", refreshedAt = 1L))
            db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
            db.playlistDao().insertFor("a", Playlist("p", "Old").apply { isUniversal = false })
            runBlocking { body(db) }
        } finally { db.close() }
    }

    /** The change is sent once and left uncertain by the server's error 0; the next pass reads the playlist. */
    private suspend fun uncertain(db: AppDatabase, name: String?, visibility: Boolean?): Pair<PlaylistMetadataOutbox, ServerChangeCounter> {
        val changes = ServerChangeCounter()
        val outbox = outboxOver(db, changes)
        assertTrue(outbox.enqueue("a", changes.current("a"), "p", name, visibility, null))
        // A change of the visibility reads the playlist before it writes: still there and private at that moment.
        val later = read
        if (visibility != null) read = {
            json("""{"subsonic-response":{"status":"ok","version":"1.16.1","playlist":{"id":"p","name":"Old","songCount":0,"public":false}}}""")
        }
        outbox.run("a")
        assertEquals("uncertain", rows(db).single().state)
        assertEquals(1, updates.get())
        assertEquals("no read before the reconcile pass, but the one a change of visibility needs",
            if (visibility != null) 1 else 0, reads.get())
        read = later
        reads.set(0)
        return outbox to changes
    }

    private fun conclusive(name: String?, visibility: Boolean?) = withDb { db ->
        val (outbox, changes) = uncertain(db, name, visibility)
        val before = rows(db).single()
        outbox.run("a")
        val row = rows(db).single()
        assertEquals("a fresh error 70 refuses the change", "refused", row.state)
        assertEquals("the same revision: nothing was sent again", before.revision, row.revision)
        assertEquals("one read, no second write", 1, reads.get())
        assertEquals(1, updates.get())
        assertNotNull("the page's card can say the server deleted it", missing(db))
        // The person's input is preserved in the pending change.
        val intent = com.google.gson.Gson().fromJson(row.payload, PlaylistMetadataIntent::class.java)
        assertEquals(name, intent.name)
        assertEquals(visibility, intent.visibility)
        // Later passes send nothing and read nothing.
        outbox.run("a")
        assertEquals(1, reads.get())
        assertEquals(1, updates.get())
        assertEquals("refused", rows(db).single().state)
        // The playlist is not listed for ever: the missing playlist's changes can be discarded, offline, and it goes.
        val requests = server.requestCount
        assertTrue(outbox.discardMissing("a", changes.current("a"), "p"))
        assertEquals("the Discard needs no connection", requests, server.requestCount)
        assertTrue(rows(db).isEmpty())
        assertTrue(db.playlistDao().getAllSync("a").none { it.id == "p" })
        assertNull(missing(db))
    }

    @Test fun aFreshNotFoundForAnUncertainRenameRefusesItAndMarksThePlaylistMissing() = conclusive("New", null)

    @Test fun aFreshNotFoundForAnUncertainVisibilityChangeRefusesItAndMarksThePlaylistMissing() = conclusive(null, true)

    @Test fun theRefusedRowOfAMissingPlaylistCanBeDiscardedOnItsOwn() = withDb { db ->
        val (outbox, changes) = uncertain(db, "New", null)
        outbox.run("a")
        assertEquals("refused", rows(db).single().state)
        assertTrue(outbox.discard(rows(db).single(), changes.current("a")))
        assertTrue(rows(db).isEmpty())
        assertEquals("the confirmed name is shown again", "Old", db.playlistDao().getAllSync("a").single().name)
    }

    @Test fun theMissingPlaylistIsNoLongerKeptByTheCatalogueOnceItsChangesAreDiscarded() = withDb { db ->
        val (outbox, changes) = uncertain(db, null, true)
        outbox.run("a")
        assertTrue(outbox.discard(rows(db).single(), changes.current("a")))
        PlaylistCatalogueStore(db).replaceAll("a", emptyList())
        assertTrue("the server no longer lists it and nothing is queued for it", db.playlistDao().getAllSync("a").none { it.id == "p" })
    }

    private fun staysUncertain(answer: () -> MockResponse) = withDb { db ->
        val (outbox, _) = uncertain(db, "New", null)
        read = answer
        outbox.run("a")
        assertEquals("not a confirmed missing playlist", "uncertain", rows(db).single().state)
        assertNull("not marked missing", missing(db))
        assertEquals(1, updates.get())
        assertEquals("the playlist is still there", "New", db.playlistDao().getAllSync("a").single().name)
    }

    @Test fun aGatewayErrorToTheReadIsNotAMissingPlaylist() = staysUncertain { json("<html>bad gateway</html>", 502) }

    @Test fun aGatewayNotFoundWithoutAnEnvelopeIsNotAMissingPlaylist() = staysUncertain { json("<html>not found</html>", 404) }

    @Test fun aMalformedAnswerToTheReadIsNotAMissingPlaylist() = staysUncertain { json("{ this is not json") }

    @Test fun anAnswerWithoutAnEnvelopeCodeIsNotAMissingPlaylist() = staysUncertain { json("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"message":"x"}}}""") }

    @Test fun anotherErrorCodeToTheReadIsNotAMissingPlaylist() = staysUncertain { failed(0) }

    @Test fun aReadThatFailsOnTheNetworkIsNotAMissingPlaylist() = staysUncertain { MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build() }

    @Test fun aNotFoundForTheReadBeforeARenameRefusesItWithoutAWrite() = withDb { db ->
        // A server that is not identified is read before a rename.
        com.gesaracino.cithara.subsonic.profile.ServerProfileStore().remove("a")
        val changes = ServerChangeCounter()
        val outbox = outboxOver(db, changes)
        assertTrue(outbox.enqueue("a", changes.current("a"), "p", "New", null, null))
        outbox.run("a")
        assertEquals("refused", rows(db).single().state)
        assertEquals("nothing was written", 0, updates.get())
        assertNotNull(missing(db))
    }

    @Test fun anUncertainRowStillConfirmsWhenTheFreshReadMatches() = withDb { db ->
        val (outbox, _) = uncertain(db, "New", null)
        read = { json("""{"subsonic-response":{"status":"ok","version":"1.16.1","playlist":{"id":"p","name":"New","songCount":0}}}""") }
        outbox.run("a")
        assertTrue("a read that shows the change confirms it", rows(db).isEmpty())
        assertNull(missing(db))
    }
}
