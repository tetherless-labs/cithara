package com.gesaracino.cithara.library.podcast

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxProcessor
import com.gesaracino.cithara.library.outbox.OutboxStore
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.WriteResult
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.base.ApiResponse
import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import okhttp3.Protocol
import okhttp3.Request
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import retrofit2.Response

@RunWith(AndroidJUnit4::class)
@OptIn(markerClass = [UnstableApi::class])
class PodcastOutboxTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val name = "podcast-outbox-test"
    @After fun cleanup() { context.deleteDatabase(name) }
    private fun server(id: String) = Server(id, id, "user", "secret", "https://example.test", 0, false, null)
    private fun answer(json: String, fresh: Boolean): Response<ApiResponse> {
        val req = Request.Builder().url("https://example.test/rest/getPodcasts").build()
        fun raw() = okhttp3.Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
        return Response.success(Gson().fromJson(json, ApiResponse::class.java), raw().apply {
            if (fresh) networkResponse(raw().build()) else cacheResponse(raw().build())
        }.build())
    }

    @Test fun channelDeletionSupersedesEpisodeAndSurvivesRestartWithoutTouchingOtherServer() = runBlocking {
        var db = TestDatabases.buildProduction(context, name)
        db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
        val changes = ServerChangeCounter(); var store = OutboxStore(db, changes)
        var factory = LibraryRemoteDataSourceFactory(db.serverDao())
        var handler = PodcastOutbox(db.outboxDao(), store, factory, OutboxWriteClient(factory), { _, _ -> true })
        assertTrue(handler.removeEpisode("a", 0, "c", "e"))
        val old = db.outboxDao().forServer("a").single()
        assertTrue(handler.removeEpisode("b", 0, "c", "e"))
        assertTrue(handler.removeChannel("a", 0, "c"))
        assertFalse(handler.removeEpisode("a", 0, "c", "later"))
        assertEquals(0, db.outboxDao().acknowledge("a", old.operationId, old.revision))
        db.close()
        db = TestDatabases.buildProduction(context, name); store = OutboxStore(db, changes)
        factory = LibraryRemoteDataSourceFactory(db.serverDao())
        handler = PodcastOutbox(db.outboxDao(), store, factory, OutboxWriteClient(factory), { _, _ -> true })
        assertEquals(PodcastOutbox.CHANNEL, handler.payload(db.outboxDao().forServer("a").single())?.action)
        assertEquals(PodcastOutbox.EPISODE, handler.payload(db.outboxDao().forServer("b").single())?.action)
        changes.changed("a")
        assertFalse(handler.add("a", 0, "https://example.test/other"))
        assertEquals(1, db.outboxDao().forServer("a").size)
        db.close()
    }

    @Test fun uncertainFeedRequiresUniqueFreshUrlAndNeverBlindlyReplays() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val factory = LibraryRemoteDataSourceFactory(db.serverDao()); val writer = OutboxWriteClient(factory)
        var fresh = false; var sends = 0
        var json = """{"subsonic-response":{"status":"ok","podcasts":{"channel":[{"id":"c","url":"https://example.test/feed"}]}}}"""
        val handler = PodcastOutbox(db.outboxDao(), store, factory, writer, { _, _ -> true },
            { _, revision, _, _ -> sends++; WriteResult.Uncertain(revision, "TIMEOUT") }, { answer(json, fresh) })
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(handler))
        assertTrue(handler.add("a", 0, "https://example.test/feed"))
        processor.run("a"); processor.run("a")
        assertEquals("uncertain", db.outboxDao().forServer("a").single().state)
        assertEquals(1, sends)
        fresh = true
        json = """{"subsonic-response":{"status":"ok","podcasts":{"channel":[{"id":"c"}]}}}"""
        processor.run("a"); assertEquals("uncertain", db.outboxDao().forServer("a").single().state)
        json = """{"subsonic-response":{"status":"ok","podcasts":{"channel":[{"id":"c","url":"https://example.test/feed"},{"id":"d","url":"https://example.test/feed"}]}}}"""
        processor.run("a"); assertEquals("uncertain", db.outboxDao().forServer("a").single().state)
        json = """{"subsonic-response":{"status":"ok","podcasts":{"channel":[{"id":"c","url":"https://example.test/feed"}]}}}"""
        processor.run("a")
        val marker = db.outboxDao().forServer("a").single()
        assertEquals(PodcastOutbox.CONFIRMED_KIND, marker.kind)
        assertEquals("{}", marker.payload)
        assertEquals(1, sends)
        db.close()
    }

    @Test fun capabilityRefusalIsDurableAndDoesNotCallWriter() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val factory = LibraryRemoteDataSourceFactory(db.serverDao()); var sends = 0
        val handler = PodcastOutbox(db.outboxDao(), store, factory, OutboxWriteClient(factory), { _, _ -> false },
            { _, revision, _, _ -> sends++; WriteResult.Confirmed(revision) })
        assertTrue(handler.removeChannel("a", 0, "c"))
        OutboxProcessor(db.outboxDao(), store, changes, listOf(handler)).run("a")
        val refused = db.outboxDao().forServer("a").single()
        assertEquals("refused", refused.state); assertEquals(0, sends)
        // A new tap on the same object replaces the refused row with a new pending revision (OUX-3.08).
        assertTrue(handler.removeChannel("a", 0, "c"))
        val retried = db.outboxDao().forServer("a").single()
        assertEquals("pending", retried.state)
        assertNotEquals(refused.revision, retried.revision)
        db.close()
    }

    @Test fun refusedOrSignInRowIsReplacedByANewTapButAWaitingRowIsNot() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val factory = LibraryRemoteDataSourceFactory(db.serverDao())
        val handler = PodcastOutbox(db.outboxDao(), store, factory, OutboxWriteClient(factory), { _, _ -> true })
        assertTrue(handler.removeEpisode("a", 0, "c", "e"))
        val first = db.outboxDao().forServer("a").single()
        assertTrue(handler.removeEpisode("a", 0, "c", "e"))
        assertEquals("a pending row keeps its revision", first.revision, db.outboxDao().forServer("a").single().revision)
        for (state in listOf("refused", "auth")) {
            val before = db.outboxDao().forServer("a").single()
            db.outboxDao().updateDelivery("a", before.operationId, before.revision, state, 0, 0)
            assertTrue(handler.removeEpisode("a", 0, "c", "e"))
            val after = db.outboxDao().forServer("a").single()
            assertEquals(state, "pending", after.state)
            assertNotEquals(state, before.revision, after.revision)
        }
        assertTrue(handler.add("a", 0, "https://example.test/feed"))
        val add = db.outboxDao().forServer("a").single { handler.payload(it)?.action == PodcastOutbox.ADD }
        db.outboxDao().updateDelivery("a", add.operationId, add.revision, "refused", 0, 0)
        assertTrue(handler.add("a", 0, "https://example.test/feed"))
        assertNotEquals(add.revision, db.outboxDao().get("a", add.operationId)!!.revision)
        db.close()
    }

    @Test fun notFoundOnARemovalIsConfirmedWhenTheFreshListNoLongerHoldsItButNotOnAnAdd() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val factory = LibraryRemoteDataSourceFactory(db.serverDao())
        val handler = PodcastOutbox(db.outboxDao(), store, factory, OutboxWriteClient(factory), { _, _ -> true },
            { _, revision, _, _ -> WriteResult.Refused(revision, "SUBSONIC_70") },
            { answer("""{"subsonic-response":{"status":"ok","podcasts":{}}}""", true) })
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(handler))
        assertTrue(handler.removeEpisode("a", 0, "c", "e")); processor.run("a")
        assertTrue("the episode is already gone", db.outboxDao().forServer("a").none { it.kind == PodcastOutbox.KIND })
        assertEquals("confirmed", db.outboxDao().get("a", PodcastOutbox.REFRESH_ID)?.state)
        assertTrue(handler.removeChannel("a", 0, "c")); processor.run("a")
        assertTrue("the channel is already gone", db.outboxDao().forServer("a").none { it.kind == PodcastOutbox.KIND })
        assertTrue(handler.add("a", 0, "https://example.test/feed")); processor.run("a")
        assertEquals("refused", db.outboxDao().forServer("a").single { it.kind == PodcastOutbox.KIND }.state)
        db.close()
    }
    @Test fun uncertainEpisodeIsSupersededByChannelRemovalAndIsNotReplayed() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val factory = LibraryRemoteDataSourceFactory(db.serverDao()); val sends = mutableListOf<String>()
        val handler = PodcastOutbox(db.outboxDao(), store, factory, OutboxWriteClient(factory), { _, _ -> true },
            { _, revision, operation, _ ->
                sends += operation.path
                if (operation.path == "deletePodcastEpisode") WriteResult.Uncertain(revision, "TIMEOUT") else WriteResult.Confirmed(revision)
            }, { answer("""{"subsonic-response":{"status":"ok","podcasts":{"channel":[{"id":"c","episode":[{"id":"e"}]}]}}}""", true) })
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(handler))
        assertTrue(handler.removeEpisode("a", 0, "c", "e")); processor.run("a")
        assertTrue(handler.removeChannel("a", 0, "c"))
        val rows = db.outboxDao().forServer("a")
        assertEquals(listOf(PodcastOutbox.CHANNEL), rows.map { handler.payload(it)?.action })
        processor.run("a"); processor.run("a")
        assertEquals(listOf("deletePodcastEpisode", "deletePodcastChannel"), sends)
        assertEquals(setOf(PodcastOutbox.REMOVED_KIND, PodcastOutbox.CONFIRMED_KIND), db.outboxDao().forServer("a").map { it.kind }.toSet())
        assertFalse(handler.removeEpisode("a", 0, "c", "late"))
        db.close()
    }

    /** A save never waits for a send (ADR-002, 002-2), and what the person asked for last is what is sent next (002-4). */
    @Test fun aChannelRemovalIsSavedWhileAnEpisodeRemovalIsSentAndNoEpisodeRemovalFollowsIt() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val factory = LibraryRemoteDataSourceFactory(db.serverDao())
        val entered = CompletableDeferred<Unit>(); val release = CompletableDeferred<Unit>()
        val sent = mutableListOf<Pair<String, String>>()
        val handler = PodcastOutbox(db.outboxDao(), store, factory, OutboxWriteClient(factory), { _, _ -> true },
            { _, revision, operation, parameters ->
                sent += operation.path to parameters.single().second
                if (operation.path == "deletePodcastEpisode") { entered.complete(Unit); release.await() }
                WriteResult.Confirmed(revision)
            })
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(handler))
        suspend fun saved() = db.outboxDao().forServer("a").filter { it.kind == PodcastOutbox.KIND }
            .map { row -> handler.payload(row)!!.let { Triple(it.action, it.id, row.state) } }
        val episode = "deletePodcastEpisode" to "e"; val channel = "deletePodcastChannel" to "c"

        assertTrue(handler.removeEpisode("a", 0, "c", "e"))
        val active = async { processor.run("a") }
        entered.await()
        assertEquals(listOf(Triple(PodcastOutbox.EPISODE, "e", OutboxProcessor.SENDING)), saved())

        // The request is answered only further down. The limit ends a test whose save waits for it, which would never return.
        assertTrue(withTimeout(20_000) { handler.removeChannel("a", 0, "c") })
        val waiting = listOf(Triple(PodcastOutbox.CHANNEL, "c", OutboxProcessor.PENDING))
        assertEquals("saved in place of the episode's, which is still being sent", waiting, saved())
        assertTrue("the request is still held", active.isActive)
        assertEquals("nothing else is sent meanwhile", listOf(episode), sent)
        assertFalse(handler.removeEpisode("a", 0, "c", "other"))
        assertEquals(waiting, saved())

        release.complete(Unit)
        active.await()
        assertEquals("the answer for the episode takes nothing from the channel's removal", waiting, saved())
        assertFalse(handler.removeEpisode("a", 0, "c", "other"))

        processor.run("a")
        assertEquals(listOf(episode, channel), sent)
        assertFalse("also once the channel is gone", handler.removeEpisode("a", 0, "c", "late"))
        assertEquals(emptyList<Any>(), saved())
        processor.run("a")
        assertEquals("nothing follows the channel's removal", listOf(episode, channel), sent)
        db.close()
    }

    @Test fun acknowledgementRefreshMarkerSurvivesRestartWithoutRetainingFeedUrl() = runBlocking {
        var db = TestDatabases.buildProduction(context, name); db.serverDao().insertNew(server("a")); db.serverDao().insertNew(server("b"))
        val changes = ServerChangeCounter(); var store = OutboxStore(db, changes)
        var factory = LibraryRemoteDataSourceFactory(db.serverDao())
        var handler = PodcastOutbox(db.outboxDao(), store, factory, OutboxWriteClient(factory), { _, _ -> true },
            { _, revision, _, _ -> WriteResult.Confirmed(revision) })
        assertTrue(handler.add("a", 0, "https://example.test/feed"))
        OutboxProcessor(db.outboxDao(), store, changes, listOf(handler)).run("a")
        db.close()
        db = TestDatabases.buildProduction(context, name); store = OutboxStore(db, changes)
        factory = LibraryRemoteDataSourceFactory(db.serverDao())
        handler = PodcastOutbox(db.outboxDao(), store, factory, OutboxWriteClient(factory), { _, _ -> true })
        val marker = db.outboxDao().get("a", PodcastOutbox.REFRESH_ID)!!
        assertEquals("confirmed", marker.state); assertEquals("{}", marker.payload)
        assertNull(db.outboxDao().get("b", PodcastOutbox.REFRESH_ID))
        db.close()
    }

    @Test fun offlineActionsReachServerAndSignalRefreshForEachChange() = runBlocking {
        val db = TestDatabases.inMemory(context); db.serverDao().insertNew(server("a"))
        val changes = ServerChangeCounter(); val store = OutboxStore(db, changes)
        val factory = LibraryRemoteDataSourceFactory(db.serverDao())
        var online = false; var now = 1000L
        val channels = mutableMapOf("existing" to mutableSetOf("episode"))
        val handler = PodcastOutbox(db.outboxDao(), store, factory, OutboxWriteClient(factory), { _, _ -> true },
            { _, revision, operation, params ->
                if (!online) WriteResult.Retryable(revision, "OFFLINE") else {
                    when (operation.path) {
                        "createPodcastChannel" -> channels["added"] = mutableSetOf()
                        "deletePodcastEpisode" -> channels["existing"]!!.remove(params.single().second)
                        "deletePodcastChannel" -> channels.remove(params.single().second)
                        else -> error("unexpected operation")
                    }
                    WriteResult.Confirmed(revision)
                }
            })
        val processor = OutboxProcessor(db.outboxDao(), store, changes, listOf(handler), { now })
        suspend fun deliver() {
            processor.run("a")
            val row = db.outboxDao().forServer("a").single { it.kind == PodcastOutbox.KIND }
            assertEquals(OutboxProcessor.RETRY, row.state)
            now = row.nextAttemptAt; online = true; processor.run("a")
            assertTrue(db.outboxDao().forServer("a").none { it.kind == PodcastOutbox.KIND })
            assertEquals("confirmed", db.outboxDao().get("a", PodcastOutbox.REFRESH_ID)?.state)
            online = false
        }
        assertTrue(handler.add("a", 0, "https://example.test/feed")); deliver()
        assertTrue(channels.containsKey("added"))
        assertTrue(handler.removeEpisode("a", 0, "existing", "episode")); deliver()
        assertTrue(channels.getValue("existing").isEmpty())
        assertTrue(handler.removeChannel("a", 0, "existing")); deliver()
        assertFalse(channels.containsKey("existing")); assertTrue(channels.containsKey("added"))
        db.close()
    }

}
