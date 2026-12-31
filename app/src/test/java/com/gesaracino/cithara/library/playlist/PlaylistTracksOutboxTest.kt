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
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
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
class PlaylistTracksOutboxTest {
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
    /**
     * A playlist answer; [type] is the server's name in it. The playlist is public, so the server is one that keeps the
     * visibility, where an edit goes out without a question.
     */
    private fun detail(vararg ids: String, type: String? = "navidrome"): MockResponse {
        val entries = ids.joinToString(",") { """{"id":"$it","title":"Track"}""" }
        return MockResponse.Builder().addHeader("Content-Type", "application/json")
            .body("""{"subsonic-response":{"status":"ok",${type?.let { "\"type\":\"$it\"," }.orEmpty()}"playlist":{"id":"p","name":"Mix","songCount":${ids.size},"public":true,"entry":[$entries]}}}""").build()
    }
    private fun fixture(db: com.gesaracino.cithara.database.AppDatabase, changes: ServerChangeCounter): PlaylistMetadataOutbox {
        val client = Subsonic(SubsonicPreferences().apply {
            serverUrl = server.url("/").toString().trimEnd('/')
            username = "synthetic"
        })
        val retrofit = Retrofit.Builder().baseUrl(client.url).client(OkHttpClient())
            .addConverterFactory(GsonConverterFactory.create()).build()
        return PlaylistMetadataOutbox(db, changes, PlaylistRevision(), OutboxWriteClient({ client }, { false }, { retrofit }, io), {}, { _, _ -> }, io,
            wakeAfterUndoWindow = { wakeUps += it }) { now }
    }
    private var now = 1_000_000L
    private val wakeUps = mutableListOf<Long>()
    private fun row() = Server("a", "a", "user", "secret", "https://example.test", 0, false, null)
    private fun songs(vararg ids: String) = ids.map(::Child)

    @Test fun offlineAppendPreservesConcurrentServerAppendAndUpdatesProjection() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val base = songs("a")
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 1 }, base)
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            val remote = mutableListOf("a")
            server.dispatcher = object : mockwebserver3.Dispatcher() {
                override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse {
                    val url = request.requestUrl!!
                    return when (url.pathSegments.last()) {
                        "getPlaylist" -> detail(*remote.toTypedArray())
                        "updatePlaylist" -> { remote.addAll(url.queryParameterValues("songIdToAdd").filterNotNull()); ok() }
                        else -> error("unexpected operation")
                    }
                }
            }
            assertTrue(outbox.enqueueTracks("a", 0, "p", "append", base, null, songs("local"), null))
            assertEquals(listOf("a", "local"), PlaylistDetailStore.readProjection(db, "a", "p")!!.map { it.id })
            assertTrue(outbox.enqueueTracks("a", 0, "p", "append", songs("a", "local"), null, songs("second"), null))
            remote.add("other")
            outbox.run("a")
            val conflict = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).first()
            assertEquals("conflict", conflict.state)
            assertEquals(listOf("a", "other"), remote)
            assertTrue(outbox.resolve("a", 0, "p", conflict.operationId, conflict.revision, true))
            assertEquals("append", outbox.parseTracks(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single())!!.action)
            outbox.run("a")
            assertEquals(listOf("a", "other", "local", "second"), remote)
            assertEquals(remote, PlaylistDetailStore.readProjection(db, "a", "p")!!.map { it.id })
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
        } finally { db.close() }
    }

    @Test fun deleteSupersedesUnsentEditsAndFreshAbsenceRetiresItsProjection() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueue("a", changes.current("a"), "p", "New name", null, null))
            assertTrue(outbox.enqueueDelete("a", changes.current("a"), "p"))
            assertEquals(listOf(PlaylistMetadataOutbox.DELETE), db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).map { it.kind })
            val absent = MockResponse.Builder().body("""{"subsonic-response":{"status":"failed","error":{"code":70,"message":"missing"}}}""").build()
            server.enqueue(absent); server.enqueue(absent)
            outbox.run("a")
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
            assertTrue(db.playlistDao().getAllSync("a").none { it.id == "p" })
            assertEquals("deletePlaylist", server.takeRequest(5, TimeUnit.SECONDS)!!.requestUrl!!.pathSegments.last())
            assertEquals("getPlaylist", server.takeRequest(5, TimeUnit.SECONDS)!!.requestUrl!!.pathSegments.last())
        } finally { db.close() }
    }

    @Test fun cancellingUnsentCreateSendsNoRequest() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row())
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            val id = outbox.enqueueCreate("a", changes.current("a"), "Mix", listOf("a"))!!
            assertTrue(outbox.enqueueDelete("a", changes.current("a"), id))
            now += PlaylistMetadataOutbox.UNDO_HOLD_MILLIS + 1
            outbox.run("a")
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(id)).isEmpty())
            assertEquals(0, server.requestCount)
        } finally { db.close() }
    }

    @Test fun aPassInsideTheUndoWindowLeavesADeletedNeverSentPlaylistAloneAndUndoStillGivesItBack() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row())
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            val id = outbox.enqueueCreate("a", changes.current("a"), "Mix", listOf("a"))!!
            assertTrue(outbox.enqueueDelete("a", changes.current("a"), id))
            assertEquals("a wake-up is asked for the end of the window", 1, wakeUps.size)
            assertTrue(wakeUps.single() > PlaylistMetadataOutbox.UNDO_HOLD_MILLIS)

            now += 5_000L // the bar is still on screen
            assertTrue("the held row asks for another pass", outbox.run("a"))
            assertEquals(listOf(PlaylistMetadataOutbox.CREATE, PlaylistMetadataOutbox.DELETE),
                db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(id)).map { it.kind })
            assertTrue(db.playlistDao().getAllSync("a").any { it.id == id })
            assertEquals(0, server.requestCount)

            assertTrue(outbox.undoDelete("a", changes.current("a"), id))
            assertEquals(listOf(PlaylistMetadataOutbox.CREATE), db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(id)).map { it.kind })
            assertTrue(db.playlistDao().getAllSync("a").any { it.id == id })
            assertNotNull("its tracks are still there", PlaylistDetailStore.readProjection(db, "a", id))
        } finally { db.close() }
    }

    @Test fun theUndoHoldCoversTheUndoBar() {
        assertTrue(PlaylistMetadataOutbox.UNDO_HOLD_MILLIS > com.gesaracino.cithara.ui.feedback.ActionFeedback.UNDO_DURATION_MS)
    }

    @Test fun theHoldIsNeverUnderSixSecondsAndFollowsALongerBar() {
        assertEquals(6_000L, PlaylistMetadataOutbox.undoHoldMillis(2_000L))
        assertEquals(6_000L, PlaylistMetadataOutbox.undoHoldMillis(5_000L))
        assertEquals(31_000L, PlaylistMetadataOutbox.undoHoldMillis(30_000L))
    }

    @Test fun aBarStretchedByAccessibilitySettingsKeepsTheDeletedPlaylistRestorableAndTheTimerUsesTheSameValue() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row())
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            val id = outbox.enqueueCreate("a", changes.current("a"), "Mix", listOf("a"))!!
            assertTrue(outbox.enqueueDelete("a", changes.current("a"), id))
            outbox.holdUndo("a", id, 30_000L) // the bar shows for 30 s
            assertEquals("the timer asks for the end of the 31 s hold", PlaylistMetadataOutbox.undoHoldMillis(30_000L) + 250L, wakeUps.last())

            now += 20_000L
            assertTrue("still held at 20 s", outbox.run("a"))
            assertEquals(0, server.requestCount)
            assertTrue(outbox.undoDelete("a", changes.current("a"), id))
            assertEquals(listOf(PlaylistMetadataOutbox.CREATE), db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(id)).map { it.kind })
        } finally { db.close() }
    }

    @Test fun aLongBarHoldEndsAfterItsDurationAndAShortBarKeepsTheSixSecondFloor() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row())
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            val long = outbox.enqueueCreate("a", changes.current("a"), "Long", listOf("a"))!!
            assertTrue(outbox.enqueueDelete("a", changes.current("a"), long))
            outbox.holdUndo("a", long, 30_000L)
            val short = outbox.enqueueCreate("a", changes.current("a"), "Short", listOf("a"))!!
            assertTrue(outbox.enqueueDelete("a", changes.current("a"), short))
            outbox.holdUndo("a", short, 2_000L)

            now += 6_001L
            outbox.run("a")
            assertTrue("the short bar's playlist is dropped after the floor", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(short)).isEmpty())
            assertEquals("the long bar's playlist is still there", 2, db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(long)).size)

            now += 25_000L // 31 s since the bar showed
            outbox.run("a")
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(long)).isEmpty())
            assertEquals(0, server.requestCount)
        } finally { db.close() }
    }

    @Test fun anIndefiniteBarHoldsUntilItIsReleasedAndReleasingAsksForThePass() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row())
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            val id = outbox.enqueueCreate("a", changes.current("a"), "Mix", listOf("a"))!!
            assertTrue(outbox.enqueueDelete("a", changes.current("a"), id))
            outbox.holdUndo("a", id, null) // queued or indefinite: held until it is gone

            now += 10 * 60_000L
            assertTrue(outbox.run("a"))
            assertEquals(2, db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(id)).size)

            val before = wakeUps.size
            outbox.releaseUndoHold("a", id)
            assertEquals("the release asks for a pass", before + 1, wakeUps.size)
            outbox.run("a")
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(id)).isEmpty())
            assertEquals(0, server.requestCount)
        } finally { db.close() }
    }

    @Test fun undoOfADeletedNeverSentPlaylistGivesItBackWholeAndNothingIsSent() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row())
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            val id = outbox.enqueueCreate("a", changes.current("a"), "Mix", listOf("a"))!!
            assertTrue(outbox.enqueueDelete("a", changes.current("a"), id))
            // Hidden like any pending deletion, but still whole until the Undo window is over.
            assertEquals(listOf(PlaylistMetadataOutbox.key(id)), db.outboxDao().pendingPlaylistDeleteKeys("a"))
            assertTrue(db.playlistDao().getAllSync("a").any { it.id == id })

            assertTrue(outbox.undoDelete("a", changes.current("a"), id))
            assertEquals(listOf(PlaylistMetadataOutbox.CREATE), db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(id)).map { it.kind })
            assertTrue(db.outboxDao().pendingPlaylistDeleteKeys("a").isEmpty())
            assertTrue(db.playlistDao().getAllSync("a").any { it.id == id })
            assertEquals(0, server.requestCount)
        } finally { db.close() }
    }

    @Test fun aPassDropsADeletedNeverSentPlaylistWithEverythingQueuedForItAndSendsNothing() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row())
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            val id = outbox.enqueueCreate("a", changes.current("a"), "Mix", listOf("a"))!!
            assertTrue(outbox.enqueueDelete("a", changes.current("a"), id))
            now += PlaylistMetadataOutbox.UNDO_HOLD_MILLIS + 1
            outbox.run("a")
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(id)).isEmpty())
            assertTrue(db.playlistDao().getAllSync("a").none { it.id == id })
            assertFalse("nothing left to undo", outbox.undoDelete("a", changes.current("a"), id))
            assertEquals(0, server.requestCount)
        } finally { db.close() }
    }

    private fun writeAnswered70ThenReadAnswering(second: (Int) -> MockResponse) {
        var reads = 0
        server.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse =
                when (request.requestUrl!!.pathSegments.last()) {
                    "getPlaylist" -> if (++reads == 1) detail("a") else second(reads)
                    "updatePlaylist" -> MockResponse.Builder().body("""{"subsonic-response":{"status":"failed","error":{"code":70,"message":"song not found"}}}""").build()
                    else -> error("unexpected operation")
                }
        }
    }

    /** Enqueues an append against a one-song playlist ["a"] and returns the saved flag, the reported count and the rows left. */
    private suspend fun appendWithDuplicates(db: com.gesaracino.cithara.database.AppDatabase, allowDuplicates: Boolean,
        added: List<Child>, withSnapshot: Boolean = true): Triple<Boolean, Int, Int> {
        db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
        val base = songs("a")
        if (withSnapshot) PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 1 }, base)
        val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
        var count = -1
        val saved = outbox.enqueueTracks("a", changes.current("a"), "p", "append", null, null, added, null,
            emptyList(), false, allowDuplicates) { count = it }
        return Triple(saved, count, db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).size)
    }

    @Test fun withDuplicatesOffAnAppendOfSongsAlreadyInThePlaylistQueuesNothingAndReportsZero() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            val (saved, count, rows) = appendWithDuplicates(db, false, songs("a"))
            assertTrue(saved); assertEquals(0, count); assertEquals("nothing is queued", 0, rows)
        } finally { db.close() }
    }

    @Test fun withDuplicatesOffAMixedAppendQueuesOnlyTheNewSongsAndReportsHowMany() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            val (saved, count, rows) = appendWithDuplicates(db, false, songs("a", "new", "new"))
            assertTrue(saved); assertEquals(1, count); assertEquals(1, rows)
            assertEquals(listOf("a", "new"), PlaylistDetailStore.readProjection(db, "a", "p")!!.map { it.id })
        } finally { db.close() }
    }

    @Test fun withDuplicatesAllowedAnAppendQueuesEverySongAndReportsAll() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            val (saved, count, rows) = appendWithDuplicates(db, true, songs("a", "b"))
            assertTrue(saved); assertEquals(2, count); assertEquals(1, rows)
        } finally { db.close() }
    }

    @Test fun withDuplicatesOffAndNoSnapshotToCompareWithNothingIsDroppedAndAllAreReported() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            val (saved, count, rows) = appendWithDuplicates(db, false, songs("a"), withSnapshot = false)
            assertTrue(saved); assertEquals(1, count); assertEquals(1, rows)
        } finally { db.close() }
    }

    @Test fun aTrackWriteAnswered70WhileThePlaylistStillExistsIsAnOrdinaryRefusal() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val base = songs("a")
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 1 }, base)
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "append", base, null, songs("gone-song"), null))
            // Fresh read ok, write answered 70 (a missing song), and the confirming read says the playlist is there.
            writeAnswered70ThenReadAnswering { detail("a") }
            outbox.run("a")
            assertEquals("refused", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single().state)
            assertNull("the playlist is not reported as deleted on the server",
                db.librarySavedSongListDao().getSync("a", PlaylistDetailStore.missingKey("p")))
        } finally { db.close() }
    }

    @Test fun aTrackWriteAnswered70IsAMissingPlaylistOnlyWhenAFreshReadAlsoSaysNotFound() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val base = songs("a")
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 1 }, base)
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "append", base, null, songs("x"), null))
            writeAnswered70ThenReadAnswering {
                MockResponse.Builder().body("""{"subsonic-response":{"status":"failed","error":{"code":70,"message":"missing"}}}""").build()
            }
            outbox.run("a")
            assertEquals("refused", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single().state)
            assertNotNull(db.librarySavedSongListDao().getSync("a", PlaylistDetailStore.missingKey("p")))
        } finally { db.close() }
    }

    @Test fun lostCreateResponseBlocksWithoutAutomaticSecondCreate() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row())
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            val id = outbox.enqueueCreate("a", changes.current("a"), "Mix", listOf("a"))!!
            server.enqueue(MockResponse.Builder().body("""{"subsonic-response":{"status":"ok","playlists":{}}}""").build())
            server.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build())
            outbox.run("a")
            assertEquals("conflict", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(id)).single().state)
            outbox.run("a")
            assertEquals(2, server.requestCount)
        } finally { db.close() }
    }

    @Test fun candidateAdoptionChecksExactRevisionAndDeleteWarning() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row())
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            val id = outbox.enqueueCreate("a", changes.current("a"), "Mix", listOf("a"))!!
            server.enqueue(MockResponse.Builder().body("""{"subsonic-response":{"status":"ok","playlists":{}}}""").build())
            server.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build())
            outbox.run("a")
            val create = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(id)).single()
            assertTrue(outbox.enqueueDelete("a", changes.current("a"), id))
            assertFalse(outbox.adoptCreateCandidate("a", changes.current("a"), id, create.operationId, "old-revision", "p", true))
            server.enqueue(detail("a"))
            assertFalse(outbox.adoptCreateCandidate("a", changes.current("a"), id, create.operationId, create.revision, "p", false))
            server.enqueue(detail("a"))
            assertTrue(outbox.adoptCreateCandidate("a", changes.current("a"), id, create.operationId, create.revision, "p", true))
            assertEquals("p", outbox.resolvedId("a", id))
            assertEquals(listOf(PlaylistMetadataOutbox.DELETE), db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).map { it.kind })
        } finally { db.close() }
    }

    @Test fun createMapsIdentityBeforeDependentAppend() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row())
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            val temporary = outbox.enqueueCreate("a", changes.current("a"), "Mix", listOf("a"))!!
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), temporary, "append", null, null, songs("b"), null))
            server.enqueue(MockResponse.Builder().body("""{"subsonic-response":{"status":"ok","playlists":{}}}""").build())
            server.enqueue(MockResponse.Builder().body("""{"subsonic-response":{"status":"ok","playlist":{"id":"real","name":"Mix"}}}""").build())
            outbox.run("a")
            assertTrue("rows=${db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(temporary)).map { it.kind to it.state }}, requests=${server.requestCount}",
                db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(temporary)).isEmpty())
            assertEquals("real", outbox.resolvedId("a", temporary))
            assertEquals(PlaylistMetadataOutbox.TRACKS, db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("real")).single().kind)
            assertEquals(2, server.requestCount)
            server.enqueue(MockResponse.Builder().body("""{"subsonic-response":{"status":"ok","type":"navidrome","playlist":{"id":"real","songCount":1,"public":true,"entry":[{"id":"a"}]}}}""").build())
            server.enqueue(ok())
            outbox.run("a")
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("real")).isEmpty())
            val requests = (1..4).map { server.takeRequest(5, TimeUnit.SECONDS)!! }
            assertTrue(requests.none { it.requestUrl.toString().contains(temporary) })
            assertEquals("real", requests.last().requestUrl!!.queryParameter("playlistId"))
        } finally { db.close() }
    }

    @Test fun queuedCreatePersistsTemporaryIdentityAndEveryTrackOccurrence() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row())
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            val id = outbox.enqueueCreate("a", changes.current("a"), "Mix", listOf("a", "b", "a"))!!
            assertTrue(id.startsWith("local-playlist:"))
            assertEquals(PlaylistMetadataOutbox.CREATE, db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(id)).single().kind)
            assertEquals(listOf("a", "b", "a"), PlaylistDetailStore.readProjection(db, "a", id)!!.map { it.id })
            assertEquals(0, server.requestCount)
        } finally { db.close() }
    }

    @Test fun unknownPrecedingEditCannotBorrowAnOlderSnapshot() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 1 }, songs("a"))
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "remove", songs("other"), null, emptyList(), 0, listOf(0)))
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "append", null, null, songs("b"), null))
            val rows = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p"))
            assertEquals("conflict", rows.first().state)
            val intent = com.gesaracino.cithara.library.album.LibraryJson.gson.fromJson(rows.last().payload, PlaylistTracksIntent::class.java)
            assertNull(intent.base)
            outbox.run("a")
            assertEquals(0, server.requestCount)
        } finally { db.close() }
    }

    @Test fun missingPlaylistMarksOnlyItsPendingEditsForReview() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "append", null, null, songs("b"), null))
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "other", "append", null, null, songs("c"), null))
            val dao = db.outboxDao()
            assertTrue(dao.hasPlaylistEditsSync("a", PlaylistMetadataOutbox.key("p")))
            dao.markMissingPlaylistConflictSync("a", PlaylistMetadataOutbox.key("p"))
            assertEquals("conflict", dao.forKey("a", PlaylistMetadataOutbox.key("p")).single().state)
            assertEquals("pending", dao.forKey("a", PlaylistMetadataOutbox.key("other")).single().state)
        } finally { db.close() }
    }

    @Test fun removeSecondDuplicateUsesFreshFullOrderAndExactOccurrence() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row())
            db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val base = songs("a", "b", "a", "c")
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 4 }, base)
            val changes = ServerChangeCounter()
            val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "remove", base,
                songs("a", "b", "c"), emptyList(), 2, listOf(2)))
            server.enqueue(detail("a", "b", "a", "c")); server.enqueue(ok())
            outbox.run("a")
            val read = server.takeRequest(5, TimeUnit.SECONDS)!!
            val write = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("getPlaylist", read.requestUrl!!.pathSegments.last())
            assertEquals("2", write.requestUrl!!.queryParameter("songIndexToRemove"))
            assertEquals(listOf("a", "b", "c"), PlaylistDetailStore.readProjection(db, "a", "p")!!.map { it.id })
            assertNull("old base must not be used after the acknowledgement", PlaylistDetailStore.readSnapshot(db, "a", "p"))
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
        } finally { db.close() }
    }

    @Test fun queuedRemovalsPreserveServerAppendsAndOccurrences() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val base = songs("a", "b", "a", "c")
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 4 }, base)
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "remove", base, songs("a", "b", "c"), emptyList(), 2, listOf(2)))
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "remove", songs("a", "b", "c"), songs("a", "c"), emptyList(), 1, listOf(1)))
            server.enqueue(detail("a", "b", "a", "c", "a", "d")); server.enqueue(ok())
            server.enqueue(detail("a", "b", "c", "a", "d")); server.enqueue(ok())
            outbox.run("a")
            val requests = (1..4).map { server.takeRequest(5, TimeUnit.SECONDS)!! }
            assertEquals("2", requests[1].requestUrl!!.queryParameter("songIndexToRemove"))
            assertEquals("1", requests[3].requestUrl!!.queryParameter("songIndexToRemove"))
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
            assertEquals(listOf("a", "c", "a", "d"), PlaylistDetailStore.readProjection(db, "a", "p")!!.map { it.id })
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 4 }, songs("a", "c", "a", "d"))
            assertNull(PlaylistDetailStore.readProjection(db, "a", "p"))
            assertEquals(listOf("a", "c", "a", "d"), PlaylistDetailStore.readSnapshot(db, "a", "p")!!.map { it.id })
        } finally { db.close() }
    }

    @Test fun removalOnlyEditorSavePreservesAppendedTail() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val base = songs("a", "b", "c")
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 3 }, base)
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "replace", base, songs("a", "c"), emptyList(), null))
            server.enqueue(detail("a", "b", "c", "d", "d")); server.enqueue(ok()); outbox.run("a")
            server.takeRequest(5, TimeUnit.SECONDS)
            val write = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("updatePlaylist", write.requestUrl!!.pathSegments.last())
            assertEquals(listOf("1"), write.requestUrl!!.queryParameterValues("songIndexToRemove"))
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
        } finally { db.close() }
    }

    @Test fun editorRemovalWithAmbiguousDuplicatesStillConflicts() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val base = songs("a", "a")
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 2 }, base)
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "replace", base, songs("a"), emptyList(), null))
            server.enqueue(detail("a", "a", "b")); outbox.run("a")
            assertEquals("conflict", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single().state)
            assertEquals(1, server.requestCount)
        } finally { db.close() }
    }

    @Test fun resolvingConflictWithServerVersionSavesFreshSummary() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val base = songs("a", "b")
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 2 }, base)
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "remove", base, songs("a"), emptyList(), 1, listOf(1)))
            server.enqueue(detail("b", "a", "c")); outbox.run("a")
            val blocked = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single()
            server.enqueue(detail("b", "a", "c"))
            assertTrue(outbox.resolve("a", changes.current("a"), "p", blocked.operationId, blocked.revision, false))
            assertEquals(3, db.playlistDao().getAllSync("a").single().songCount)
            assertNull(PlaylistDetailStore.readProjection(db, "a", "p"))
        } finally { db.close() }
    }

    @Test fun resolvingConflictedRemovalKeepsProvableAppends() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val base = songs("a", "b", "c")
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 3 }, base)
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "remove", base, songs("a", "c"), emptyList(), 1, listOf(1)))
            server.enqueue(detail("b", "a", "c")); outbox.run("a")
            val blocked = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single()
            server.enqueue(detail("a", "b", "c", "d"))
            assertTrue(outbox.resolve("a", changes.current("a"), "p", blocked.operationId, blocked.revision, true))
            val intent = outbox.parseTracks(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single())!!
            assertEquals(listOf("a", "c", "d"), intent.desired!!.map { it.id })
            assertEquals("remove", intent.action)
            assertEquals(listOf(1), intent.requestedIndices)
        } finally { db.close() }
    }

    @Test fun concurrentReorderBlocksOldIndexWithoutSendingAWrite() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val base = songs("a", "b", "c")
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 3 }, base)
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "remove", base, songs("a", "c"), emptyList(), 1, listOf(1)))
            server.enqueue(detail("b", "a", "c")); outbox.run("a")
            assertEquals("conflict", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single().state)
            assertEquals(1, server.requestCount)
        } finally { db.close() }
    }

    @Test fun firstAppendWithoutSavedBaseReadsFreshAndSendsOnlyNewOccurrences() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "append", null, null, songs("b", "b"), null))
            server.enqueue(detail("a")); server.enqueue(ok()); outbox.run("a")
            val read = server.takeRequest(5, TimeUnit.SECONDS)!!
            val write = server.takeRequest(5, TimeUnit.SECONDS)!!
            assertEquals("getPlaylist", read.requestUrl!!.pathSegments.last())
            assertEquals(listOf("b", "b"), write.requestUrl!!.queryParameterValues("songIdToAdd"))
            assertNull(write.requestUrl!!.queryParameter("songId"))
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
        } finally { db.close() }
    }

    @Test fun afterAConfirmedAppendTheSameSongAddedAgainIsSkippedAsADuplicate() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            // The phone holds no copy of the playlist: the first add is queued without a base.
            var first = -1
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "append", null, null, songs("b"), null,
                emptyList(), false, false) { first = it })
            assertEquals(1, first)
            // Real servers date their entries; the dates must survive the copy kept for the next add.
            server.enqueue(MockResponse.Builder().addHeader("Content-Type", "application/json").body(
                """{"subsonic-response":{"status":"ok","version":"1.16.1","type":"navidrome","playlist":{"id":"p","name":"Mix","songCount":1,"public":true,
                    "entry":[{"id":"a","title":"Track","created":"2024-05-01T10:20:30.000Z"}]}}}""").build())
            server.enqueue(ok()); outbox.run("a")
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
            // What the phone now holds is the playlist as it is on the server: [a, b].
            assertEquals(listOf("a", "b"), PlaylistDetailStore.readProjection(db, "a", "p")?.map { it.id })
            var second = -1
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "append", null, null, songs("b"), null,
                emptyList(), false, false) { second = it })
            assertEquals("the second add is a duplicate", 0, second)
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
        } finally { db.close() }
    }

    @Test fun hasBaseFollowsTheSameRuleAsTheQueueTimeFilter() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertFalse("no copy, no row", outbox.hasBase("a", "p"))
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 1 }, songs("a"))
            assertTrue("a saved snapshot", outbox.hasBase("a", "p"))
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "append", null, null, songs("b"), null,
                emptyList(), false, false))
            assertTrue("a pending append leaves a list", outbox.hasBase("a", "p"))
        } finally { db.close() }
    }

    @Test fun hasBaseIsFalseWhenAPendingAppendWasQueuedWithoutAnyCopy() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "append", null, null, songs("b"), null,
                emptyList(), false, false))
            assertFalse("the row has no desired list yet", outbox.hasBase("a", "p"))
        } finally { db.close() }
    }

    @Test fun lostAppendResponseNeverReplaysEvenIfServerNowMatches() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "append", null, null, songs("b"), null))
            // Every read is answered, after the lost reply too: the server then shows the song. A write is taken and
            // recorded, and the connection is dropped before any reply.
            val writes = setOf("updatePlaylist", "createPlaylist", "deletePlaylist")
            val written = java.util.concurrent.atomic.AtomicBoolean()
            server.dispatcher = object : mockwebserver3.Dispatcher() {
                override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse =
                    when (request.requestUrl!!.pathSegments.last()) {
                        "getPlaylist" -> if (written.get()) detail("a", "b") else detail("a")
                        in writes -> {
                            written.set(true)
                            MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()
                        }
                        else -> ok()
                    }
            }
            outbox.run("a")
            assertEquals("conflict", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single().state)
            outbox.run("a")
            val operations = List(server.requestCount) {
                server.takeRequest(5, TimeUnit.SECONDS)!!.requestUrl!!.pathSegments.last()
            }
            assertEquals("one write in all: a write with a lost reply is never repeated blindly; requests $operations",
                listOf("updatePlaylist"), operations.filter { it in writes })
            assertEquals("conflict", db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single().state)
        } finally { db.close() }
    }
    @Test fun undoImmediatelyAfterAckUsesConfirmedProjectionAsCandidateBase() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val base = songs("a", "b", "a")
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 3 }, base)
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            val shorter = songs("a", "b")
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "remove", base, shorter, emptyList(), 2, listOf(2)))
            server.enqueue(detail("a", "b", "a")); server.enqueue(ok()); outbox.run("a")
            assertNull(PlaylistDetailStore.readSnapshot(db, "a", "p"))
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "undo", shorter, base, emptyList(), null))
            val pending = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single()
            assertEquals("pending", pending.state)
            assertEquals(listOf("a", "b"), outbox.parseTracks(pending)!!.base!!.map { it.id })
            // An undo writes the whole list: it goes out without a question only where the server keeps the visibility.
            server.enqueue(detail("a", "b", type = "navidrome")); server.enqueue(ok()); outbox.run("a")
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
        } finally { db.close() }
    }

    @Test fun revisionCheckedResolutionDiscardsDisplayedGroup() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val base = songs("a", "b", "c", "d", "e", "f", "g")
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 7 }, base)
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "remove", base,
                songs("a", "b", "c", "d", "e", "f"), emptyList(), 6, listOf(6)))
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "remove", songs("a", "b", "c", "d", "e", "f"), songs("a"), emptyList(), 1, listOf(1, 2, 3, 4, 5)))
            server.enqueue(detail("g", "f", "e", "d", "c", "b", "a")); outbox.run("a")
            val rows = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p"))
            assertEquals("conflict", rows.first().state)
            assertFalse(outbox.resolve("a", changes.current("a"), "p", rows.first().operationId, "old-revision", false))
            assertEquals(1, server.requestCount)
            server.enqueue(detail("g", "f", "e", "d", "c", "b", "a"))
            assertTrue(outbox.resolve("a", changes.current("a"), "p", rows.first().operationId, rows.first().revision, false))
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
            assertNull(PlaylistDetailStore.readProjection(db, "a", "p"))
            assertEquals(listOf("g", "f", "e", "d", "c", "b", "a"), PlaylistDetailStore.readSnapshot(db, "a", "p")!!.map { it.id })
        } finally { db.close() }
    }

    @Test fun applyCombinesDisplayedMetadataAndTracksAndRejectsStaleGroup() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", 0, "p", "replace", songs("a"), songs("b", "b"), emptyList(), null))
            val first = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single()
            val stale = listOf("${first.operationId}:${first.revision}")
            assertTrue(outbox.enqueue("a", 0, "p", "Renamed", null, null))
            assertFalse(outbox.resolve("a", 0, "p", first.operationId, first.revision, true, stale))
            assertEquals(0, server.requestCount)
            val group = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p"))
            server.enqueue(detail("c"))
            assertTrue(outbox.resolve("a", 0, "p", first.operationId, first.revision, true,
                group.map { "${it.operationId}:${it.revision}" }))
            val planned = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p"))
            assertEquals(2, planned.size)
            assertEquals("Renamed", outbox.parse(planned.first())!!.name)
            assertEquals(listOf("b", "b"), outbox.parseTracks(planned.last())!!.desired!!.map { it.id })
            assertTrue(planned.all { it.state == "pending" })
        } finally { db.close() }
    }

    @Test fun unknownBaseReplacementCanBeExplicitlyRebasedWithoutLosingDuplicates() = runBlocking {
        val db = TestDatabases.inMemory(context)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "replace", songs("a"),
                songs("a", "a"), emptyList(), null))
            val blocked = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single()
            assertEquals("conflict", blocked.state)
            server.enqueue(detail("b", "a"))
            assertTrue(outbox.resolve("a", changes.current("a"), "p", blocked.operationId, blocked.revision, true))
            val rebased = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single()
            assertNotEquals(blocked.revision, rebased.revision)
            assertEquals("pending", rebased.state)
            assertEquals(listOf("b", "a"), outbox.parseTracks(rebased)!!.base!!.map { it.id })
            assertEquals(listOf("a", "a"), outbox.parseTracks(rebased)!!.desired!!.map { it.id })
            // A new order goes out without a question only where the server keeps the visibility.
            server.enqueue(detail("b", "a", type = "navidrome")); server.enqueue(ok()); outbox.run("a")
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
        } finally { db.close() }
    }

    @Test fun serverReplacementDuringFreshReadCannotDispatchOldWrite() = runBlocking {
        val db = TestDatabases.inMemory(context)
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val base = songs("a", "b")
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 2 }, base)
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "remove", base, songs("a"), emptyList(), 1, listOf(1)))
            server.dispatcher = object : mockwebserver3.Dispatcher() {
                override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse {
                    arrived.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    return detail("a", "b")
                }
            }
            val pass = async(Dispatchers.IO) { outbox.run("a") }
            assertTrue(withContext(Dispatchers.IO) { arrived.await(5, TimeUnit.SECONDS) })
            changes.beginPurge("a")
            assertTrue(db.serverMutationDao().updateAndInvalidate(row().copy(username = "replacement")))
            changes.endPurge("a")
            release.countDown()
            withTimeout(10_000) { pass.await() }
            assertEquals(1, server.requestCount)
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
        } finally { release.countDown(); db.close() }
    }

    @Test fun ambiguousAppendRemainsBlockedAfterProcessRestart() = runBlocking {
        val file = "playlist-track-restart-test"
        context.deleteDatabase(file)
        var db = TestDatabases.buildProduction(context, file)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val changes = ServerChangeCounter(); var outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "append", null, null, songs("b"), null))
            server.enqueue(detail("a")); server.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build())
            outbox.run("a")
            val original = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single()
            assertEquals("conflict", original.state)
            db.close(); db = TestDatabases.buildProduction(context, file)
            outbox = fixture(db, changes)
            server.enqueue(detail("a", "b"))
            outbox.run("a")
            val restored = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).single()
            assertEquals(original.revision, restored.revision)
            assertEquals("conflict", restored.state)
            assertEquals(listOf("a", "b"), outbox.parseTracks(restored)!!.desired!!.map { it.id })
            assertEquals(2, server.requestCount)
        } finally { db.close(); context.deleteDatabase(file) }
    }

    @Test fun ambiguousCreateRemainsBlockedAfterProcessRestart() = runBlocking {
        val file = "playlist-create-restart-test"
        context.deleteDatabase(file)
        var db = TestDatabases.buildProduction(context, file)
        try {
            db.serverDao().insertNew(row())
            val changes = ServerChangeCounter(); var outbox = fixture(db, changes)
            val id = outbox.enqueueCreate("a", changes.current("a"), "Mix", listOf("a"))!!
            server.enqueue(MockResponse.Builder().body("""{"subsonic-response":{"status":"ok","playlists":{}}}""").build())
            server.enqueue(MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAtStart).build())
            outbox.run("a")
            val original = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(id)).single()
            assertEquals("conflict", original.state)
            db.close(); db = TestDatabases.buildProduction(context, file)
            outbox = fixture(db, changes); outbox.run("a")
            val restored = db.outboxDao().forKey("a", PlaylistMetadataOutbox.key(id)).single()
            assertEquals(original.revision, restored.revision)
            assertEquals("conflict", restored.state)
            assertEquals(2, server.requestCount)
        } finally { db.close(); context.deleteDatabase(file) }
    }

    @Test fun deletionDuringEarlierPreflightPreventsTheOldWrite() = runBlocking {
        val db = TestDatabases.inMemory(context)
        val arrived = CountDownLatch(1); val release = CountDownLatch(1)
        try {
            db.serverDao().insertNew(row()); db.playlistDao().insertFor("a", Playlist("p", "Mix"))
            val base = songs("a", "b")
            PlaylistDetailStore(db).save("a", Playlist("p", "Mix").apply { songCount = 2 }, base)
            val changes = ServerChangeCounter(); val outbox = fixture(db, changes)
            assertTrue(outbox.enqueueTracks("a", changes.current("a"), "p", "remove", base, songs("a"), emptyList(), 1, listOf(1)))
            server.dispatcher = object : mockwebserver3.Dispatcher() {
                override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse {
                    if (request.requestUrl!!.pathSegments.last() == "getPlaylist") {
                        arrived.countDown(); release.await(5, TimeUnit.SECONDS); return detail("a", "b")
                    }
                    return ok()
                }
            }
            val first = async(Dispatchers.IO) { outbox.run("a") }
            assertTrue(withContext(Dispatchers.IO) { arrived.await(5, TimeUnit.SECONDS) })
            assertTrue(outbox.enqueueDelete("a", changes.current("a"), "p"))
            release.countDown(); withTimeout(10_000) { first.await() }
            outbox.run("a")
            val requests = (1..2).map { server.takeRequest(5, TimeUnit.SECONDS)!!.requestUrl!!.pathSegments.last() }
            assertEquals(listOf("getPlaylist", "deletePlaylist"), requests)
            assertTrue(db.outboxDao().forKey("a", PlaylistMetadataOutbox.key("p")).isEmpty())
        } finally { release.countDown(); db.close() }
    }

}
