@file:kotlin.OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@file:OptIn(markerClass = [UnstableApi::class])

package com.gesaracino.cithara.library.outbox

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.interfaces.StarCallback
import com.gesaracino.cithara.library.bookmark.BookmarkDeletionOutbox
import com.gesaracino.cithara.library.bookmark.BookmarkPositionOutbox
import com.gesaracino.cithara.library.favorites.FavoriteIntentWriter
import com.gesaracino.cithara.library.favorites.FavoriteOutboxProcessor
import com.gesaracino.cithara.library.favorites.FavoriteSender
import com.gesaracino.cithara.library.favorites.FavoriteWriteSender
import com.gesaracino.cithara.library.playlist.PlaylistMetadataOutbox
import com.gesaracino.cithara.library.playlist.PlaylistRevision
import com.gesaracino.cithara.library.plays.PlayReportOutbox
import com.gesaracino.cithara.library.podcast.PodcastOutbox
import com.gesaracino.cithara.library.queue.QueueSnapshot
import com.gesaracino.cithara.library.queue.QueueSnapshotOutbox
import com.gesaracino.cithara.library.queue.QueueSnapshotReader
import com.gesaracino.cithara.library.radio.RadioOutbox
import com.gesaracino.cithara.library.radio.RadioSnapshotReader
import com.gesaracino.cithara.library.rating.RatingItemType
import com.gesaracino.cithara.library.rating.RatingOutbox
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.shares.ShareMetadataOutbox
import com.gesaracino.cithara.library.shares.ShareRevocation
import com.gesaracino.cithara.library.shares.ShareValue
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.library.sync.SyncOutcome
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.testutil.subsonic.FixtureLoader
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer

/**
 * What every kind of queued change makes of one answer to its write: how many writes reach the server over two passes,
 * what is stored, and what Retry and Discard do. The production handlers, write client, reads and Room run against a
 * local mock server that answers every read normally and the write with the answer under test.
 */
@RunWith(AndroidJUnit4::class)
class WriteOutcomeTableTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @Volatile private var answer: () -> MockResponse = { json(OK) }
    @Volatile private var writeOperations = emptySet<String>()
    private val written = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val operation = request.requestUrl!!.pathSegments.last()
                if (operation !in writeOperations) return json(read(operation))
                written += operation
                return answer()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
    }

    @After
    fun tearDown() {
        mock.shutdown()
    }

    // ==== what the server holds =============================================================================

    private fun read(operation: String): String = ok(when (operation) {
        "getPlayQueue" -> ""","playQueue":{"entry":[{"id":"old"}],"current":"old","position":0}"""
        "getPlaylists" -> ""","playlists":{"playlist":[]}"""
        "getPlaylist" -> ""","playlist":{"id":"p1","name":"old","songCount":1,"public":false,"entry":[{"id":"s1","title":"s1"}]}"""
        "getBookmarks" -> ""","bookmarks":{"bookmark":[{"position":1,"entry":{"id":"b1","title":"b1"}}]}"""
        "getShares" -> ""","shares":{"share":[{"id":"sh1","url":"https://share.test/sh1"}]}"""
        "getPodcasts" -> ""","podcasts":{"channel":[{"id":"c1","url":"https://feed.test","title":"c1","episode":[{"id":"e1","status":"completed"}]}]}"""
        "getInternetRadioStations" -> ""","internetRadioStations":{"internetRadioStation":[{"id":"r1","name":"original","streamUrl":"https://stream.test"}]}"""
        else -> ""
    })

    // ==== the answers =======================================================================================

    private fun ok(extra: String) = """{"subsonic-response":{"status":"ok","version":"1.16.1"$extra}}"""

    private fun failed(code: Int, message: String = "Something went wrong") =
        """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"$message"}}}"""

    private fun json(body: String, status: Int = 200) =
        MockResponse.Builder().code(status).addHeader("Content-Type", "application/json").body(body).build()

    private fun page(status: Int) =
        MockResponse.Builder().code(status).addHeader("Content-Type", "text/plain").body("error page").build()

    private val unknownAnswers: List<Pair<String, () -> MockResponse>> = listOf(
        "404" to { page(404) },
        "410" to { page(410) },
        "404 with error 0" to { json(failed(0), 404) },
        "410 with error 0" to { json(failed(0), 410) },
        "501" to { page(501) },
        "501 with error 0" to { json(failed(0), 501) },
        "200 Not implemented" to { json(failed(0, "Not implemented")) },
        "200 Error creating response." to { json(failed(0, "Error creating response.")) },
        "200 Requested action is not supported" to { json(failed(0, "Requested action setX is not supported")) },
        "200 Unknown API method" to { json(failed(0, "Unknown API method")) },
        "408" to { page(408) },
        "cut after dispatch" to { MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build() },
    )

    private val waitingAnswers: List<Pair<String, () -> MockResponse>> =
        listOf(421, 425, 429).map { status -> "$status" to { page(status) } }

    private val signInAnswers: List<Pair<String, () -> MockResponse>> =
        listOf("401" to { page(401) }, "error 40" to { json(failed(40)) })

    private val refusingAnswers: List<Pair<String, () -> MockResponse>> =
        listOf(10, 20, 30, 43, 50, 60).map { code -> "error $code" to { json(failed(code)) } } +
            listOf<Pair<String, () -> MockResponse>>("403" to { page(403) })

    // ==== the kinds =========================================================================================

    private class Env(val database: AppDatabase) {
        val changes = ServerChangeCounter()
        val store = OutboxStore(database, changes)
        val factory = LibraryRemoteDataSourceFactory(database.serverDao())
        val client = OutboxWriteClient(factory)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val epoch get() = changes.current(SERVER)
    }

    /** The end states of a kind, by class of answer. Null: the change is gone. */
    private data class Ends(
        val unknown: String, val waits: String = "retry", val signIn: String = "auth",
        val refused: String = "refused", val notFound: String? = "refused",
    )

    private abstract class Change(val env: Env) {
        /** Saves the change. */
        abstract suspend fun save()
        /** One delivery pass. */
        abstract suspend fun pass()
        abstract suspend fun state(): String?
        /** Retry, when the app offers it for the stored row; false when it does not. */
        abstract suspend fun retry(): Boolean
        abstract suspend fun discard(): Boolean
    }

    private abstract class OutboxChange(env: Env, private val handler: OutboxHandler) : Change(env) {
        private val processor = OutboxProcessor(env.database.outboxDao(), env.store, env.changes, listOf(handler))
        override suspend fun pass() { processor.run(SERVER) }
        private fun row(): OutboxEntry? = env.database.outboxDao().forKindSync(SERVER, handler.kind).singleOrNull()
        override suspend fun state(): String? = row()?.state
        override suspend fun retry(): Boolean {
            val row = row() ?: return false
            val action = Regex("\"action\":\"([a-z]+)\"").find(row.payload)?.groupValues?.get(1)
            val offered = PendingChangeRules.retrySafe(row.kind, action) && row.state in setOf("refused", "auth", "uncertain")
            return offered && env.store.retry(SERVER, row.operationId, row.revision, System.currentTimeMillis())
        }
        override suspend fun discard(): Boolean = row()?.let { drop(it) } ?: false
        abstract suspend fun drop(row: OutboxEntry): Boolean
    }

    private fun outboxChange(env: Env, handler: OutboxHandler, save: suspend () -> Unit, drop: suspend (OutboxEntry) -> Boolean): Change =
        object : OutboxChange(env, handler) {
            override suspend fun save() = save()
            override suspend fun drop(row: OutboxEntry) = drop(row)
        }

    private fun rating(env: Env): Change {
        val handler = RatingOutbox(env.database, env.store, env.changes, env.client)
        return outboxChange(env, handler,
            { check(handler.enqueue(SERVER, env.epoch, RatingItemType.SONG, "s1", 4, 1L)) },
            { handler.discard(it, env.epoch) })
    }

    private fun bookmarkDeletionHandler(env: Env) =
        BookmarkDeletionOutbox(env.database, env.store, env.changes, env.client, env.factory)

    private fun position(env: Env): Change {
        val deletion = bookmarkDeletionHandler(env)
        val handler = BookmarkPositionOutbox(env.database, env.changes, deletion, env.client) {}
        return outboxChange(env, handler, {
            val operation = deletion.key("b1")
            env.database.outboxDao().put(OutboxEntry(SERVER, operation, "position-1", BookmarkPositionOutbox.KIND, operation,
                """{"id":"b1","position":1000,"timestamp":1,"pending":true}""", 1, 1, 0, "pending"))
        }, { handler.discard(it, env.epoch) })
    }

    private fun positionDeletion(env: Env): Change {
        val handler = bookmarkDeletionHandler(env)
        return outboxChange(env, handler,
            { check(handler.complete(SERVER, env.epoch, "b1", "b1", null)) },
            { handler.discard(it, env.epoch) })
    }

    private fun play(env: Env): Change {
        val handler = PlayReportOutbox(env.database, env.store, env.changes, env.client, { true }, {})
        return outboxChange(env, handler,
            { check(handler.enqueue(SERVER, env.epoch, "s1", 1L)) },
            { handler.discard(it, env.epoch) })
    }

    private fun queue(env: Env): Change {
        val handler = QueueSnapshotOutbox(env.database, env.changes, QueueSnapshotReader(env.factory), env.client, {}, { true }, {})
        return outboxChange(env, handler,
            { check(handler.enqueue(SERVER, env.epoch, QueueSnapshot(listOf("new"), "new", 0))) },
            { handler.discard(it, env.epoch) })
    }

    private fun podcastHandler(env: Env) = PodcastOutbox(env.database.outboxDao(), env.store, env.factory, env.client)

    private fun podcast(env: Env, save: suspend (PodcastOutbox) -> Boolean): Change {
        val handler = podcastHandler(env)
        return outboxChange(env, handler, { check(save(handler)) }, { handler.discard(it, env.epoch) })
    }

    private fun shareRemoval(env: Env): Change {
        val handler = ShareRevocation(env.database.outboxDao(), env.store, env.changes, env.factory, env.client)
        return outboxChange(env, handler,
            { check(handler.enqueue(SERVER, env.epoch, "sh1")) },
            { handler.discard(it, env.epoch) })
    }

    private fun shareEdit(env: Env): Change {
        val handler = ShareMetadataOutbox(env.database.outboxDao(), env.store, env.factory, env.changes, env.client)
        return object : OutboxChange(env, handler) {
            override suspend fun save() {
                check(handler.enqueue(SERVER, env.epoch, "sh1", "edited", null, ShareValue("", null)))
            }
            // A share edit has its own Retry, which says what may be written over.
            override suspend fun retry(): Boolean {
                val row = env.database.outboxDao().forKindSync(SERVER, handler.kind).singleOrNull() ?: return false
                return row.state in setOf("refused", "auth", "uncertain") && handler.retry(row, env.epoch)
            }
            override suspend fun drop(row: OutboxEntry) = handler.discard(row, env.epoch)
        }
    }

    private fun radio(env: Env, save: suspend (RadioOutbox) -> Boolean): Change {
        val handler = RadioOutbox(env.database, env.changes, RadioSnapshotReader(env.factory), env.client)
        env.database.internetRadioStationDao().insertFor(SERVER,
            InternetRadioStationCache(id = "r1", name = "original", streamUrl = "https://stream.test"))
        return outboxChange(env, handler, { check(save(handler)) }, { handler.discard(it, env.epoch) })
    }

    private fun playlist(env: Env, save: suspend (PlaylistMetadataOutbox) -> Unit): Change {
        var now = 1_000L
        val outbox = PlaylistMetadataOutbox(env.database, env.changes, PlaylistRevision(), env.client, {}, { _, _ -> }) { now }
        env.database.playlistDao().insertIfAbsentFor(SERVER, Playlist("p1", "old"))
        val kinds = setOf(PlaylistMetadataOutbox.CREATE, PlaylistMetadataOutbox.DELETE, PlaylistMetadataOutbox.KIND,
            PlaylistMetadataOutbox.TRACKS, PlaylistMetadataOutbox.TRACKS_BLOCKED)
        return object : Change(env) {
            private fun row() = env.database.outboxDao().let { dao -> kinds.flatMap { dao.forKindSync(SERVER, it) }.singleOrNull() }
            override suspend fun save() {
                save(outbox)
                now += 120_000 // past the Undo window of a deletion
            }
            override suspend fun pass() { outbox.run(SERVER) }
            override suspend fun state() = row()?.state
            override suspend fun retry(): Boolean {
                val row = row() ?: return false
                val offered = PendingChangeRules.retrySafe(row.kind, null) && row.state in setOf("refused", "auth", "uncertain")
                return offered && outbox.retry(row, env.epoch)
            }
            override suspend fun discard(): Boolean = row()?.let { outbox.discard(it, env.epoch) } ?: false
        }
    }

    private fun like(env: Env): Change {
        // The main thread is the one the test blocks: the writer's callbacks run off it.
        val dispatchers = object : com.gesaracino.cithara.core.coroutines.DispatcherProvider {
            override val main = Dispatchers.IO
            override val default = Dispatchers.IO
            override val io = Dispatchers.IO
        }
        val intents = FavoriteIntentWriter(env.database, env.changes, {}, env.scope, dispatchers, activeServer = { SERVER })
        val unused = object : FavoriteSender {
            override fun star(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback) = error("not used")
            override fun unstar(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback) = error("not used")
        }
        var outcome: SyncOutcome? = null
        val processor = FavoriteOutboxProcessor(env.database.favoriteDao(), unused, SyncCoordinator(env.scope), {},
            activeServerId = MutableStateFlow(SERVER), scope = env.scope, dispatchers = dispatchers, nowMillis = { 0L },
            serverSend = FavoriteWriteSender(env.client, env.changes)::send, changes = env.changes, refuse = intents::refuse)
        return object : Change(env) {
            override suspend fun save() {
                val saved = kotlinx.coroutines.CompletableDeferred<Boolean>()
                intents.enqueue(SERVER, env.epoch, "s1", null, null, true, null, Consumer { saved.complete(it.saved) })
                check(kotlinx.coroutines.withTimeout(20_000) { saved.await() })
            }
            override suspend fun pass() { outcome = processor.flush() }
            override suspend fun state(): String? = env.database.favoriteDao().getForServer(SERVER).singleOrNull()
                ?.let { if (it.refusalCode != null) "refused" else "pending" }
            // A like's own Try again and discard are covered with the likes' tests.
            override suspend fun retry() = false
            override suspend fun discard() = false
        }
    }

    private class Kind(
        val name: String, val operations: Set<String>, val ends: Ends, val make: (Env) -> Change,
        /** An unknown answer is read again in the second pass, and the change sent once more only after that read. */
        val readsAndSendsAgain: Boolean = false,
        /** The state of an unknown change after that read found the entry still there: it may be sent again later. */
        val unknownAfterRead: String = ends.unknown,
    )

    private fun kinds(): List<Kind> = listOf(
        Kind("like", setOf("star"), Ends("pending", "pending", "pending", notFound = null), ::like),
        Kind("rating", setOf("setRating"), Ends("retry"), ::rating),
        Kind("position", setOf("createBookmark"), Ends("retry"), ::position),
        Kind("position deletion", setOf("deleteBookmark"), Ends("retry"), ::positionDeletion),
        Kind("play", setOf("scrobble"), Ends("uncertain"), ::play),
        Kind("queue", setOf("savePlayQueue"), Ends("uncertain"), ::queue, readsAndSendsAgain = true),
        Kind("new playlist", setOf("createPlaylist"), Ends("conflict"),
            { env -> playlist(env) { checkNotNull(it.enqueueCreate(SERVER, env.epoch, "new", listOf("s1"))) } }),
        Kind("playlist tracks", setOf("updatePlaylist", "createPlaylist"), Ends("conflict"),
            { env -> playlist(env) { check(it.enqueueTracks(SERVER, env.epoch, "p1", "append", null, null, listOf(Child("s2")), null)) } }),
        Kind("playlist name", setOf("updatePlaylist"), Ends("uncertain"),
            { env -> playlist(env) { check(it.enqueue(SERVER, env.epoch, "p1", "new", null, null)) } }),
        // Error 70 is followed by a read that still finds the playlist: not confirmed.
        Kind("playlist deletion", setOf("deletePlaylist"), Ends("uncertain", notFound = "uncertain"),
            { env -> playlist(env) { check(it.enqueueDelete(SERVER, env.epoch, "p1")) } }),
        Kind("share removal", setOf("deleteShare"), Ends("uncertain"), ::shareRemoval, unknownAfterRead = "retry"),
        Kind("share edit", setOf("updateShare"), Ends("uncertain"), ::shareEdit, readsAndSendsAgain = true),
        Kind("podcast add", setOf("createPodcastChannel"), Ends("uncertain"),
            { env -> podcast(env) { it.add(SERVER, env.epoch, "https://other.test/feed") } }),
        Kind("channel removal", setOf("deletePodcastChannel"), Ends("uncertain"),
            { env -> podcast(env) { it.removeChannel(SERVER, env.epoch, "c1") } }, unknownAfterRead = "retry"),
        Kind("episode removal", setOf("deletePodcastEpisode"), Ends("uncertain"),
            { env -> podcast(env) { it.removeEpisode(SERVER, env.epoch, "c1", "e1") } }, unknownAfterRead = "retry"),
        Kind("new station", setOf("createInternetRadioStation"), Ends("uncertain"),
            { env -> radio(env) { it.create(SERVER, env.epoch, "new", "https://new.test", null) != null } }),
        Kind("station edit", setOf("updateInternetRadioStation"), Ends("uncertain"),
            { env -> radio(env) { it.edit(SERVER, env.epoch, "r1", "edited", "https://stream.test", null) } }, readsAndSendsAgain = true),
        Kind("station deletion", setOf("deleteInternetRadioStation"), Ends("uncertain"),
            { env -> radio(env) { it.delete(SERVER, env.epoch, "r1") } }, readsAndSendsAgain = true),
    )

    // ==== the run ===========================================================================================

    private fun <T> withEnv(block: suspend (Env) -> T): T {
        val database = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        val env = Env(database)
        try {
            database.serverDao().insertNew(
                Server(SERVER, SERVER, "synthetic", "synthetic", mock.url("/").toString().trimEnd('/'), 0, false, null))
            return runBlocking { kotlinx.coroutines.withTimeout(20_000) { block(env) } }
        } finally {
            env.scope.cancel()
            database.close()
        }
    }

    /**
     * One kind and one answer: two passes, then Retry where it is offered, then Discard. Returns what differs from what
     * is expected, one line each.
     */
    private fun check(kind: Kind, label: String, response: () -> MockResponse, expected: (Kind) -> String?,
        passTwoSends: Int, afterTwo: (Kind) -> String?): List<String> = withEnv { env ->
        val cell = "${kind.name}, $label"
        val wrong = mutableListOf<String>()
        fun expect(what: String, want: Any?, got: Any?) { if (want != got) wrong += "$cell: $what expected $want but was $got" }
        writeOperations = kind.operations
        answer = response
        written.clear()
        val change = kind.make(env)
        change.save()
        val end = expected(kind)
        change.pass()
        expect("writes after one pass", 1, written.size)
        expect("state after one pass", end, change.state())
        change.pass()
        expect("writes after two passes", 1 + passTwoSends, written.size)
        expect("state after two passes", afterTwo(kind), change.state())
        val before = written.size
        if (change.retry()) {
            change.pass()
            expect("writes after Retry", before + 1, written.size)
        }
        val sent = written.size
        if (kind.name != "like" && change.state() != null) {
            expect("Discard", true, change.discard())
            expect("state after Discard", null, change.state())
            change.pass()
            expect("writes after Discard", sent, written.size)
        }
        wrong
    }

    private fun table(answers: List<Pair<String, () -> MockResponse>>, expected: (Kind) -> String?,
        passTwoSends: (Kind) -> Int = { 0 }, afterTwo: (Kind) -> String? = expected) {
        val wrong = mutableListOf<String>()
        for (kind in kinds()) for ((label, response) in answers) {
            wrong += try {
                check(kind, label, response, expected, passTwoSends(kind), afterTwo)
            } catch (e: Exception) {
                listOf("${kind.name}, $label: $e")
            }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test fun anAnswerThatDoesNotSayWhatTheServerDidIsNeverARefusalAndNeverRepeatedBlindly() =
        table(unknownAnswers, { it.ends.unknown }, { if (it.readsAndSendsAgain) 1 else 0 }, { it.unknownAfterRead })

    @Test fun aRequestTheServerDidNotHandleWaits() {
        table(waitingAnswers.filter { it.first != "429" }, { it.ends.waits })
        // A new station answered 429 stays unknown; every other kind waits.
        table(waitingAnswers.filter { it.first == "429" }, { if (it.name == "new station") "uncertain" else it.ends.waits })
    }

    /** A like has no paused state: every delivery asks again, and the sign-in signal holds nothing back. */
    @Test fun aSignInAnswerPausesTheChange() =
        table(signInAnswers, { it.ends.signIn }, { if (it.name == "like") 1 else 0 })

    @Test fun aRefusalIsKeptAndSentOnce() {
        table(refusingAnswers.filter { it.first != "403" }, { it.ends.refused })
        // HTTP 403 alone does not say whether a sent new station was created.
        table(refusingAnswers.filter { it.first == "403" }, { if (it.name == "new station") "uncertain" else it.ends.refused })
    }

    @Test fun gonicsViewNotFoundEndsAsItsKindSays() {
        val body = FixtureLoader.load("gonic", "0.23.0", "getShares", "unsupported").response.body.utf8()
        table(listOf<Pair<String, () -> MockResponse>>("view not found" to { json(body) }), { it.ends.notFound })
    }

    /** No connection at all: nothing was sent, so every change waits. */
    @Test fun aConnectionThatCannotBeMadeKeepsTheChangeWaiting() {
        val url = mock.url("/").toString().trimEnd('/')
        val wrong = mutableListOf<String>()
        mock.shutdown()
        for (kind in kinds()) {
            val database = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
            val env = Env(database)
            try {
                database.serverDao().insertNew(Server(SERVER, SERVER, "synthetic", "synthetic", url, 0, false, null))
                runBlocking {
                    val change = kind.make(env)
                    change.save()
                    change.pass()
                    val state = change.state()
                    if (state != kind.ends.waits) wrong += "${kind.name}: expected ${kind.ends.waits} but was $state"
                }
            } finally {
                env.scope.cancel()
                database.close()
            }
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    private companion object {
        const val SERVER = "a"
        const val OK = """{"subsonic-response":{"status":"ok","version":"1.16.1"}}"""
    }
}
