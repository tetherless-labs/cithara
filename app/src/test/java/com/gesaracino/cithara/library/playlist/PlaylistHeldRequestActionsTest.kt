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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * No lock is held across a playlist request. A request of the playlist is held at the server (a
 * barrier, no sleeps) and the person's actions on that playlist answer at once, with an accurate outcome: a row that is
 * being sent is never reported as cancelled, and a request already dispatched is reconciled by its own answer.
 */
@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
@kotlin.OptIn(ExperimentalOkHttpApi::class)
class PlaylistHeldRequestActionsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val server = MockWebServer()
    private val io = object : DispatcherProvider {
        override val main: CoroutineDispatcher = Dispatchers.IO
        override val default: CoroutineDispatcher = Dispatchers.IO
        override val io: CoroutineDispatcher = Dispatchers.IO
    }

    /** What the server holds: [holdPath] requests wait on [release] after announcing themselves on [arrived]. */
    @Volatile private var holdPath: String? = null
    private var arrived = CountDownLatch(1)
    private val release = CountDownLatch(1)
    private val served = CopyOnWriteArrayList<String>()

    @Before fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.pathSegments.last().removeSuffix(".view")
                served += path
                if (path == holdPath) { arrived.countDown(); release.await(20, TimeUnit.SECONDS) }
                return when (path) {
                    "getPlaylist" -> json("""{"subsonic-response":{"status":"ok","version":"1.16.1","playlist":{"id":"${request.requestUrl!!.queryParameter("id")}","name":"New","songCount":0}}}""")
                    else -> json("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
                }
            }
        }
        server.start()
    }
    @After fun stop() { release.countDown(); server.shutdown() }
    private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    private fun outboxOver(db: AppDatabase, changes: ServerChangeCounter): PlaylistMetadataOutbox {
        val client = Subsonic(SubsonicPreferences().apply { serverUrl = server.url("/").toString().trimEnd('/'); username = "synthetic" })
        val retrofit = Retrofit.Builder().baseUrl(client.url).client(OkHttpClient()).addConverterFactory(GsonConverterFactory.create()).build()
        return PlaylistMetadataOutbox(db, changes, PlaylistRevision(), OutboxWriteClient({ client }, { false }, { retrofit }, io), {}, { _, _ -> }, io) { 100L }
    }
    private fun withDb(body: suspend CoroutineScope.(AppDatabase, ServerChangeCounter, PlaylistMetadataOutbox) -> Unit) {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(Server("a", "a", "user", "secret", "https://example.test", 0, false, null))
            db.playlistDao().insertFor("a", Playlist("p", "Old"))
            val changes = ServerChangeCounter()
            runBlocking { body(this, db, changes, outboxOver(db, changes)) }
        } finally { release.countDown(); db.close() }
    }
    private fun rows(db: AppDatabase, id: String = "p") = runBlocking { db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(id)) }

    /** An action must answer within 250 ms; a wait on a lock held across the request fails here (5 s guard) instead of hanging. */
    private suspend fun <T> quickly(what: String, action: suspend () -> T): T {
        val started = System.nanoTime()
        val result = withTimeout(5_000) { action() }
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("$what took $ms ms with a request held", ms <= 250)
        return result
    }

    /** Starts a pass and returns once its request of [path] is held at the server. */
    private suspend fun CoroutineScope.hold(path: String, outbox: PlaylistMetadataOutbox): Deferred<Boolean> {
        holdPath = path
        val pass = async(Dispatchers.IO) { outbox.run("a") }
        assertTrue("the request reached the server", withContext(Dispatchers.IO) { arrived.await(10, TimeUnit.SECONDS) })
        return pass
    }

    @Test fun discardRetryDropMissingAndTheLockAnswerAtOnceWhileARowIsBeingSent() = withDb { db, changes, outbox ->
        val epoch = changes.current("a")
        assertTrue(outbox.enqueue("a", epoch, "p", "First", null, null))
        val pass = hold("updatePlaylist", outbox)
        val sending = rows(db).single()
        assertEquals("sending", sending.state)

        assertFalse("a row being sent is not cancelled: Discard says it cannot", quickly("Discard") { outbox.discard(sending, epoch) })
        assertFalse("Retry does not requeue a row being sent", quickly("Retry") { outbox.retry(sending, epoch) })
        assertFalse("Drop-missing needs no change in flight", quickly("Drop-missing") { outbox.discardMissing("a", epoch, "p") })
        quickly("the playlist's lock") { outbox.withTrackLock("a", "p") { } }
        assertEquals("nothing changed: still being sent", listOf("sending"), rows(db).map { it.state })

        // A change queued meanwhile can be discarded at once, while the first is still in the air.
        assertTrue(quickly("a later enqueue") { outbox.enqueue("a", epoch, "p", "Second", null, null) })
        val later = rows(db).last()
        assertTrue("a pending row behind the one being sent is discarded", quickly("Discard of the later row") { outbox.discard(later, epoch) })
        assertEquals(listOf(sending.operationId), rows(db).map { it.operationId })

        release.countDown()
        pass.await()
        assertTrue("the request that was out is reconciled by its own answer", rows(db).isEmpty())
        assertEquals("one request, never resent", 1, served.count { it == "updatePlaylist" })
        assertEquals("First", db.playlistDao().getAllSync("a").single().name)
    }

    @Test fun undoOfALaterDeleteIsNotRefusedWhileAnEarlierEditIsInFlight() = withDb { db, changes, outbox ->
        val epoch = changes.current("a")
        assertTrue(outbox.enqueue("a", epoch, "p", "First", null, null))
        val pass = hold("updatePlaylist", outbox)
        assertTrue(quickly("the delete") { outbox.enqueueDelete("a", epoch, "p") })
        assertTrue("the delete was never sent: Undo takes it back", quickly("Undo") { outbox.undoDelete("a", epoch, "p") })
        assertTrue(rows(db).none { it.kind == PlaylistMetadataOutbox.DELETE })
        assertTrue(db.playlistDao().getAllSync("a").any { it.id == "p" })
        release.countDown()
        pass.await()
        // The edit that was already out stays what it was: applied once, not reported as cancelled.
        assertEquals(1, served.count { it == "updatePlaylist" })
        assertEquals(0, served.count { it == "deletePlaylist" })
    }

    @Test fun undoOfTheDeleteBeingSentIsRefusedAtOnce() = withDb { db, changes, outbox ->
        val epoch = changes.current("a")
        assertTrue(outbox.enqueueDelete("a", epoch, "p"))
        // The Undo window of a never-sent creation does not apply to an existing playlist: the delete is due at once.
        val pass = hold("deletePlaylist", outbox)
        assertEquals("sending", rows(db).single().state)
        assertFalse("sent already: cannot be taken back", quickly("Undo") { outbox.undoDelete("a", epoch, "p") })
        assertFalse("nor discarded", quickly("Discard") { outbox.discard(rows(db).single(), epoch) })
        release.countDown()
        pass.await()
        assertTrue("the delete is confirmed and the playlist is gone", rows(db).isEmpty() && db.playlistDao().getAllSync("a").none { it.id == "p" })
    }

    @Test fun discardAnswersAtOnceWhileTheFreshReadOfResolveIsHeld() = withDb { db, changes, outbox ->
        val epoch = changes.current("a")
        assertTrue(outbox.enqueue("a", epoch, "p", "Mine", null, null))
        val queued = rows(db).single()
        db.outboxDao().updateDelivery("a", queued.operationId, queued.revision, "refused", 0, 0)
        val refused = rows(db).single()
        holdPath = "getPlaylist"
        val resolving = async(Dispatchers.IO) {
            outbox.resolve("a", epoch, "p", refused.operationId, refused.revision, false)
        }
        assertTrue(withContext(Dispatchers.IO) { arrived.await(10, TimeUnit.SECONDS) })
        assertTrue("Discard does not wait for the read", quickly("Discard") { outbox.discard(refused, epoch) })
        assertTrue(rows(db).isEmpty())
        release.countDown()
        assertFalse("the resolution finds its group gone and changes nothing", resolving.await())
        assertTrue(rows(db).isEmpty())
    }

    @Test fun discardAnswersAtOnceWhileTheCandidateReadOfAdoptIsHeld() = withDb { db, changes, outbox ->
        val epoch = changes.current("a")
        val temporary = "local-playlist:t"
        val create = OutboxEntry("a", "op-create", "rev-create", PlaylistMetadataOutbox.CREATE, PlaylistMetadataOutbox.key(temporary),
            com.google.gson.Gson().toJson(PlaylistCreateIntent(temporary, "New", emptyList())), 1, 1, 0, "conflict")
        db.outboxDao().put(create)
        holdPath = "getPlaylist"
        val adopting = async(Dispatchers.IO) { outbox.adoptCreateCandidate("a", epoch, temporary, create.operationId, create.revision, "cand", false) }
        assertTrue(withContext(Dispatchers.IO) { arrived.await(10, TimeUnit.SECONDS) })
        assertTrue("Discard does not wait for the read", quickly("Discard") { outbox.discard(create, epoch) })
        release.countDown()
        assertFalse("the adoption finds its row gone and changes nothing", adopting.await())
        assertTrue(rows(db, temporary).isEmpty())
    }

    @Test fun anUncertainRowIsGuardedWhileItsReconcileReadIsHeldAndTheReadsCommitDecides() = withDb { db, changes, outbox ->
        val epoch = changes.current("a")
        assertTrue(outbox.enqueue("a", epoch, "p", "New", null, null))
        val queued = rows(db).single()
        db.outboxDao().updateDelivery("a", queued.operationId, queued.revision, "uncertain", 0, 0)
        // The playlist is marked missing too, so only the in-flight guard can make Drop-missing answer false.
        db.librarySavedSongListDao().saveSync(com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity(
            "a", PlaylistDetailStore.missingKey("p"), "true", 1L))
        val uncertain = rows(db).single()
        assertEquals("uncertain", uncertain.state)
        val pass = hold("getPlaylist", outbox)

        assertFalse("a row being reconciled is not cancelled", quickly("Discard") { outbox.discard(uncertain, epoch) })
        assertFalse("nor requeued", quickly("Retry") { outbox.retry(uncertain, epoch) })
        assertFalse("nor dropped with its playlist", quickly("Drop-missing") { outbox.discardMissing("a", epoch, "p") })
        assertEquals("nothing changed while the read is out", listOf("uncertain"), rows(db).map { it.state })

        release.countDown()
        pass.await()
        // The read found the name applied: its own commit confirms the row.
        assertTrue("the reconcile's answer decides", rows(db).isEmpty())
        assertEquals("never resent: the read only", 0, served.count { it == "updatePlaylist" })
    }
}
