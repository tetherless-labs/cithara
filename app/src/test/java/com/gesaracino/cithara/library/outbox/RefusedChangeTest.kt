@file:kotlin.OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@file:OptIn(markerClass = [UnstableApi::class])

package com.gesaracino.cithara.library.outbox

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.database.outbox.OutboxEntry
import com.gesaracino.cithara.interfaces.StarCallback
import com.gesaracino.cithara.library.album.toSongEntity
import com.gesaracino.cithara.library.bookmark.BookmarkDeletionOutbox
import com.gesaracino.cithara.library.bookmark.BookmarkPositionOutbox
import com.gesaracino.cithara.library.favorites.FavoriteIntentWriter
import com.gesaracino.cithara.library.favorites.FavoriteOutboxProcessor
import com.gesaracino.cithara.library.favorites.FavoriteSender
import com.gesaracino.cithara.library.favorites.FavoriteWriteSender
import com.gesaracino.cithara.library.playlist.PlaylistCatalogueStore
import com.gesaracino.cithara.library.playlist.PlaylistSummaryProjection
import com.gesaracino.cithara.library.playlist.PlaylistDetailStore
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
import com.gesaracino.cithara.model.Chronology
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.model.Queue
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import com.gesaracino.cithara.util.Preferences
import com.google.gson.Gson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.function.Consumer

/**
 * What the person finds after the server said clearly that it will not do a change: the list of waiting changes, what
 * Retry and Discard do, what is sent after a restart, and what the screens show. Every kind of queued change, with the
 * production handlers, write client and Room (a database file, so a restart closes and opens it) against a local
 * server that answers the reads normally and the write with the answer under test.
 */
@RunWith(AndroidJUnit4::class)
class RefusedChangeTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val specification = SpecificationRule()

    private val accepted: () -> MockResponse = { json(ok("")) }

    @Volatile private var answer: () -> MockResponse = accepted
    @Volatile private var writeOperations = emptySet<String>()
    private val written = CopyOnWriteArrayList<String>()
    /** The one song of the queue the server holds. */
    @Volatile private var serverQueue = "old"
    /** The address and the body of every write, in order. */
    private val sent = CopyOnWriteArrayList<String>()
    private var clock = 1_000L

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val operation = request.requestUrl!!.pathSegments.last()
                if (operation !in writeOperations) return json(read(operation))
                written += operation
                sent += "${request.requestUrl} ${request.body.snapshot().utf8()}"
                // The queue is read back after it is saved.
                if (operation == "savePlayQueue" && answer === accepted) serverQueue = request.requestUrl!!.queryParameter("id") ?: "new"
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

    // ==== the clauses the app meets =========================================================================

    /**
     * "Not allowed", and the 4xx answers that no rule explains: a plain page from something that is not the server, or
     * the unspecific error 0.
     */
    private val refusals: List<Pair<String, () -> MockResponse>> =
        listOf(400, 409, 413, 414, 422).map { status -> "$status" to { page(status) } } +
            listOf<Pair<String, () -> MockResponse>>(
                "400 with error 0" to { json(failed(0), 400) },
                "not allowed" to { json(failed(50)) },
            )

    @Test fun aRefusedChangeIsListedAsNotAcceptedAndNotSentAgainAlsoAfterARestart() {
        val wrong = mutableListOf<String>()
        for (kind in kinds()) for ((label, response) in refusals) withPhone(kind, response) { phone ->
            suspend fun expect(step: String, sends: Int, states: List<PendingChangeState>) {
                val got = phone.listed().map { it.state }
                if (written.size != sends || got != states) wrong += "${kind.name}, $label, $step: ${written.size} writes, listed $got"
            }
            val refused = listOf(PendingChangeState.REFUSED)
            phone.pass()
            expect("first pass", 1, refused)
            phone.pass()
            expect("second pass", 1, refused)
            phone.restart()
            phone.pass()
            phone.pass()
            expect("after a restart", 1, refused)
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    @Test fun discardDropsARefusedChangeOfEveryKindAndNothingMoreIsSent() {
        val wrong = mutableListOf<String>()
        for (kind in kinds()) withPhone(kind, { page(400) }) { phone ->
            phone.pass()
            val change = phone.listed().single()
            val dropped = phone.discard(change)
            phone.pass()
            phone.restart()
            phone.pass()
            val left = phone.listed().map { it.state }
            if (!dropped || left.isNotEmpty() || written.size != 1) wrong += "${kind.name}: discard $dropped, ${written.size} writes, listed $left"
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /** The kinds that offer Retry today; the others are asserted by the marked tests below. */
    @Test fun retrySendsARefusedChangeOnceMoreAndTheAcceptedChangeLeavesTheList() {
        val offered = mutableListOf<String>()
        val wrong = mutableListOf<String>()
        for (kind in kinds()) withPhone(kind, { page(400) }) { phone ->
            phone.pass()
            val change = phone.listed().single()
            if (!change.canRetry) return@withPhone
            offered += kind.name
            answer = accepted
            val retried = phone.retry(change)
            phone.pass()
            val left = phone.listed().map { it.state }
            if (!retried || left.isNotEmpty() || written.size != 2) wrong += "${kind.name}: retry $retried, ${written.size} writes, listed $left"
        }
        assertEquals("", wrong.joinToString("\n"))
        assertEquals(kinds().map { it.name } - setOf(PLAY, NEW_PLAYLIST, NEW_PODCAST, SONG_ADDITION, NEW_STATION), offered)
    }

    @Test fun aRefusedStationDeletionShowsTheStationWithItsNameAgain() = withPhone(kind(STATION_DELETION), { page(400) }) { phone ->
        phone.pass()
        phone.restart()
        val station = shownStations(phone.env).single()
        assertEquals("original", station.name)
        assertEquals("delete:refused", station.pendingState)
    }

    /** A refused new station is shown only as a change that was not accepted: it is not one of the server's stations. */
    @Test fun aRefusedNewStationIsNotAmongTheSavedStationsOfTheServer() = withPhone(kind(NEW_STATION), { page(400) }) { phone ->
        phone.pass()
        phone.restart()
        phone.pass()
        val saved = phone.env.database.internetRadioStationDao().getAll(SERVER)
        assertEquals(listOf("r1"), saved.map { it.id })
        val shown = RadioOutbox.overlay(phone.env.database, SERVER, listOf(InternetRadioStation(id = "r1", name = "original",
            streamUrl = "https://stream.test")))
        assertEquals(listOf("new" to "refused", "original" to null), shown.map { it.name to it.pendingState })
        assertEquals(1, written.size)
    }

    /** The refusal of a play, a queue or a position concerns what the server holds, not what the phone holds. */
    @Test fun aRefusedPlayQueueOrPositionLeavesTheHistoryTheQueueAndThePositionOfThePhone() {
        for (name in listOf(PLAY, "queue", "position")) withPhone(kind(name), { page(400) }) { phone ->
            val database = phone.env.database
            database.chronologyDao().insert(Chronology("s1", 5L, SERVER))
            database.queueDao().insert(Queue(Child("s1")).apply { serverId = SERVER; lastPlay = 7; playingChanged = 1234 })
            val point = checkNotNull(Preferences.saveResumePointFor(SERVER, "b1", 1000, "b1", null, null, null, null, "podcast", 5000, "b1"))
            if (name == "position") {
                val row = database.outboxDao().forServer(SERVER).single()
                database.outboxDao().put(row.copy(payload = Gson().toJson(point)))
            }
            phone.pass()
            phone.restart()
            phone.pass()
            val after = phone.env.database
            assertEquals("$name: set-up", listOf(PendingChangeState.REFUSED), phone.listed().map { it.state })
            assertEquals("$name: history", listOf("s1" to 5L), after.chronologyDao().getLastPlayedSync(SERVER, 10).map { it.id to it.timestamp })
            assertEquals("$name: queue", listOf(Triple("s1", 7L, 1234L)),
                after.queueDao().getAllSimple(SERVER).map { Triple(it.id, it.lastPlay, it.playingChanged) })
            assertEquals("$name: position", point, Preferences.resumePointForBookmark(SERVER, "b1", "b1"))
            assertEquals("$name: writes", 1, written.size)
        }
    }

    /** A newer change is saved while the older one is at the server, which then refuses the older one. */
    @Test fun theRefusalOfAnOlderChangeDoesNotLoseANewerOne() {
        val newer = listOf<Triple<String, String, suspend (Env) -> Unit>>(
            Triple("rating", "rating=2", { env ->
                check(RatingOutbox(env.database, env.store, env.changes, env.client)
                    .enqueue(SERVER, env.epoch, RatingItemType.SONG, "s1", 2, 2L))
            }),
            Triple("queue", "id=newer", { env ->
                check(QueueSnapshotOutbox(env.database, env.changes, QueueSnapshotReader(env.factory), env.client, {}, { true }, {})
                    .enqueue(SERVER, env.epoch, QueueSnapshot(listOf("newer"), "newer", 0)))
            }),
            Triple("position", "position=2000", { env ->
                val row = env.database.outboxDao().forServer(SERVER).single()
                env.database.outboxDao().put(row.copy(revision = "position-2", payload = """{"id":"b1","position":2000,"timestamp":2,"pending":true}"""))
            }),
            Triple(STATION_EDIT, "name=later", { env ->
                check(RadioOutbox(env.database, env.changes, RadioSnapshotReader(env.factory), env.client)
                    .edit(SERVER, env.epoch, "r1", "later", "https://stream.test", null))
            }),
        )
        for ((name, value, change) in newer) {
            sent.clear()
            withPhone(kind(name), accepted) { phone ->
                answer = {
                    answer = accepted
                    runBlocking { change(phone.env) }
                    page(400)
                }
                phone.pass()
                phone.pass()
                assertEquals("$name: writes", 2, written.size)
                assertTrue("$name: the second write holds the newer value: ${sent.last()}", value in sent.last())
                assertEquals("$name: still listed", emptyList<PendingChangeState>(), phone.listed().map { it.state })
            }
        }
    }

    // ==== where the app differs =============================================================================

    @Test
    @KnownDeviation("BS-003-005", "^the playlists shown after a refused creation: \\[new, old\\]$")
    fun aRefusedNewPlaylistIsNotShownAmongThePlaylistsOfTheServer() = withPhone(kind(NEW_PLAYLIST), { page(400) }) { phone ->
        phone.pass()
        check(phone.listed().single().state == PendingChangeState.REFUSED) { "set-up: the creation is not refused" }
        phone.restart()
        val database = phone.env.database
        // The list is loaded again: the server answers with the one playlist it has.
        PlaylistCatalogueStore(database).replaceAll(SERVER, listOf(Playlist("p1", "old")))
        // What the lists of playlists read.
        val shown = PlaylistSummaryProjection.observeFlow(database, SERVER, flowOf(database.playlistDao().getAllSync(SERVER)), null, null)
            .first().map { it.name.orEmpty() }.sorted()
        assertTrue("the playlists shown after a refused creation: $shown", shown == listOf("old"))
    }

    @Test
    @KnownDeviation("BS-000-415", "^Retry is not offered for a refused: play, new playlist, new podcast$")
    fun retryIsOfferedForARefusedPlayNewPlaylistAndNewPodcast() = assertRetryOffered(PLAY, NEW_PLAYLIST, NEW_PODCAST)

    @Test
    @KnownDeviation("BS-000-415", "^Retry is not offered for a refused: playlist song addition, new station$")
    fun retryIsOfferedForARefusedSongAdditionAndNewStation() = assertRetryOffered(SONG_ADDITION, NEW_STATION)

    private fun assertRetryOffered(vararg names: String) {
        val missing = mutableListOf<String>()
        for (name in names) withPhone(kind(name), { page(400) }) { phone ->
            phone.pass()
            val change = phone.listed().single()
            check(change.state == PendingChangeState.REFUSED) { "set-up: $name is ${change.state}" }
            if (!change.canRetry) missing += name
        }
        assertTrue("Retry is not offered for a refused: ${missing.joinToString()}", missing.isEmpty())
        // Once offered, it has to work.
        for (name in names) withPhone(kind(name), { page(400) }) { phone ->
            phone.pass()
            answer = accepted
            assertTrue("$name: Retry", phone.retry(phone.listed().single()))
            phone.pass()
            assertEquals("$name: writes", 2, written.size)
            assertEquals("$name: still listed", emptyList<PendingChangeState>(), phone.listed().map { it.state })
        }
    }

    @Test
    @KnownDeviation("BS-000-415", "^not waiting after a 413 with Retry-After: " +
        "like=REFUSED, rating=REFUSED, position=REFUSED, position deletion=REFUSED, " +
        "play=REFUSED, queue=REFUSED, new playlist=REFUSED, playlist song addition=REFUSED, " +
        "playlist name=REFUSED, playlist visibility=REFUSED, playlist deletion=REFUSED, share removal=REFUSED, " +
        "share edit=REFUSED, new podcast=REFUSED, channel removal=REFUSED, episode removal=REFUSED, " +
        "new station=REFUSED, station edit=REFUSED, station deletion=REFUSED$")
    fun aTooLargeAnswerThatNamesATimeKeepsEveryChangeWaiting() {
        val notWaiting = mutableListOf<String>()
        for (kind in kinds()) withPhone(kind, { page(413, retryAfter = "60") }) { phone ->
            phone.pass()
            check(written.size == 1) { "set-up: ${kind.name} sent ${written.size} times" }
            val state = phone.listed().single().state
            if (state != PendingChangeState.WAITING) notWaiting += "${kind.name}=$state"
        }
        assertTrue("not waiting after a 413 with Retry-After: ${notWaiting.joinToString()}", notWaiting.isEmpty())
    }

    @Test
    @KnownDeviation("BS-003-005", "^a like of an item the server no longer has: heart filled=true, listed=\\[\\]$")
    fun aLikeOfAnItemTheServerNoLongerHasGoesBackAndIsListedAsNotAccepted() =
        withPhone(kind(LIKE), { json(failed(70, "Song not found")) }) { phone ->
            check(phone.heartFilled()) { "set-up: the heart is not filled before the like is sent" }
            phone.pass()
            check(written.size == 1) { "set-up: the like was sent ${written.size} times" }
            suspend fun assertKeptAndReverted() {
                val filled = phone.heartFilled()
                val listed = phone.listed()
                assertTrue("a like of an item the server no longer has: heart filled=$filled, listed=${listed.map { it.state }}",
                    !filled && listed.map { it.state } == listOf(PendingChangeState.REFUSED))
            }
            assertKeptAndReverted()
            phone.restart()
            phone.pass()
            assertKeptAndReverted()
            assertEquals(1, written.size)
        }

    @Test
    @KnownDeviation("BS-003-005", "^the station after a refused edit shows: edited$")
    fun aRefusedStationEditShowsTheServersStationAgain() = withPhone(kind(STATION_EDIT), { page(400) }) { phone ->
        phone.pass()
        check(phone.listed().single().state == PendingChangeState.REFUSED) { "set-up: the edit is not refused" }
        phone.restart()
        assertTrue("the station after a refused edit shows: ${shownStations(phone.env).single().name}",
            shownStations(phone.env).single().name == "original")
    }

    @Test
    @KnownDeviation("BS-003-005", "^the songs after a refused addition and a page load show: \\[s1, s2\\]$")
    fun aRefusedSongAdditionIsNotShownAfterAPageLoad() = withPhone(kind(SONG_ADDITION), { page(400) }) { phone ->
        phone.pass()
        check(phone.listed().single().state == PendingChangeState.REFUSED) { "set-up: the addition is not refused" }
        phone.restart()
        val database = phone.env.database
        // The page is loaded again: the server answers with the list it kept.
        PlaylistDetailStore(database).save(SERVER, Playlist("p1", "old"), listOf(Child("s1")))
        // What the saved page and the editor read.
        val shown = (PlaylistDetailStore.readProjection(database, SERVER, "p1")
            ?: PlaylistDetailStore.readSnapshot(database, SERVER, "p1"))!!.map { it.id }
        assertTrue("the songs after a refused addition and a page load show: $shown", shown == listOf("s1"))
    }

    private fun shownStations(env: Env): List<InternetRadioStation> = RadioOutbox.overlay(env.database, SERVER,
        listOf(InternetRadioStation(id = "r1", name = "original", streamUrl = "https://stream.test")))

    // ==== what the server holds, and its answers ============================================================

    private fun read(operation: String): String = ok(when (operation) {
        "getPlayQueue" -> ""","playQueue":{"entry":[{"id":"$serverQueue"}],"current":"$serverQueue","position":0}"""
        "getPlaylists" -> ""","playlists":{"playlist":[]}"""
        "getPlaylist" -> ""","playlist":{"id":"p1","name":"old","songCount":1,"public":false,"entry":[{"id":"s1","title":"s1"}]}"""
        "getBookmarks" -> ""","bookmarks":{"bookmark":[{"position":1,"entry":{"id":"b1","title":"b1"}}]}"""
        "getShares" -> ""","shares":{"share":[{"id":"sh1","url":"https://share.test/sh1"}]}"""
        "getPodcasts" -> ""","podcasts":{"channel":[{"id":"c1","url":"https://feed.test","title":"c1","episode":[{"id":"e1","status":"completed"}]}]}"""
        "getInternetRadioStations" -> ""","internetRadioStations":{"internetRadioStation":[{"id":"r1","name":"original","streamUrl":"https://stream.test"}]}"""
        else -> ""
    })

    private fun ok(extra: String) = """{"subsonic-response":{"status":"ok","version":"1.16.1"$extra}}"""

    private fun failed(code: Int, message: String = "Something went wrong") =
        """{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":$code,"message":"$message"}}}"""

    private fun json(body: String, status: Int = 200) =
        MockResponse.Builder().code(status).addHeader("Content-Type", "application/json").body(body).build()

    private fun page(status: Int, retryAfter: String? = null): MockResponse {
        val page = MockResponse.Builder().code(status).addHeader("Content-Type", "text/plain").body("error page")
        if (retryAfter != null) page.addHeader("Retry-After", retryAfter)
        return page.build()
    }

    // ==== the phone =========================================================================================

    private class Env(val database: AppDatabase) {
        val changes = ServerChangeCounter()
        val store = OutboxStore(database, changes)
        val factory = LibraryRemoteDataSourceFactory(database.serverDao())
        val client = OutboxWriteClient(factory)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val epoch get() = changes.current(SERVER)
    }

    /** One kind of change over one [Env]: the owner that saves, delivers, retries and discards it. */
    private class Owner(
        val save: suspend () -> Unit,
        val pass: suspend () -> Unit,
        val retry: suspend (PendingChange) -> Boolean,
        val discard: suspend (PendingChange) -> Boolean,
    )

    private class Kind(val name: String, val operations: Set<String>, val owner: (Env) -> Owner)

    private inner class Phone(private val kind: Kind) {
        private val file = "refused-change-${UUID.randomUUID()}.db"
        var env = open()
            private set
        private lateinit var owner: Owner

        private fun open() = Env(TestDatabases.buildProduction(context, file))

        suspend fun save() {
            val database = env.database
            database.serverDao().insertNew(
                Server(SERVER, SERVER, "synthetic", "synthetic", mock.url("/").toString().trimEnd('/'), 0, false, null))
            database.librarySongDao().upsertSongs(listOf(Child("s1").apply { title = "s1" }.toSongEntity(SERVER, null, 1)))
            // The phone knows the playlist as private, as the server holds it: a change of the visibility goes out.
            database.playlistDao().insertIfAbsentFor(SERVER, Playlist("p1", "old").apply { isUniversal = false })
            database.internetRadioStationDao().insertFor(SERVER,
                InternetRadioStationCache(id = "r1", name = "original", streamUrl = "https://stream.test"))
            owner = kind.owner(env)
            owner.save()
            clock += 120_000 // past the Undo window of a deletion
        }

        /** The app is closed and opened again. */
        fun restart() {
            env.scope.cancel()
            env.database.close()
            env = open()
            owner = kind.owner(env)
        }

        fun close() {
            env.scope.cancel()
            env.database.close()
            context.deleteDatabase(file)
        }

        suspend fun pass() = owner.pass()
        suspend fun listed(): List<PendingChange> = UnsentChangesList({ env.database }).list(SERVER)
        suspend fun retry(change: PendingChange) = change.canRetry && owner.retry(change)
        suspend fun discard(change: PendingChange) = owner.discard(change)
        suspend fun heartFilled() = env.database.librarySongDao().getSong(SERVER, "s1")?.starred != null
    }

    /** A new phone with one saved change of [kind], whose write is answered with [response]. */
    private fun withPhone(kind: Kind, response: () -> MockResponse, block: suspend (Phone) -> Unit) {
        writeOperations = kind.operations
        answer = response
        serverQueue = "old"
        written.clear()
        val phone = Phone(kind)
        try {
            runBlocking {
                withTimeout(30_000) {
                    phone.save()
                    block(phone)
                }
            }
        } finally {
            phone.close()
        }
    }

    // ==== the kinds =========================================================================================

    private fun PendingChange.row(): OutboxEntry = (source as PendingChangeSource.Outbox).entry

    private fun outbox(env: Env, handler: OutboxHandler, discard: suspend (OutboxEntry) -> Boolean, save: suspend () -> Unit): Owner {
        val processor = OutboxProcessor(env.database.outboxDao(), env.store, env.changes, listOf(handler))
        return Owner(save, { processor.run(SERVER) },
            { env.store.retry(SERVER, it.row().operationId, it.row().revision, System.currentTimeMillis()) },
            { discard(it.row()) })
    }

    private fun rating(env: Env): Owner {
        val handler = RatingOutbox(env.database, env.store, env.changes, env.client)
        return outbox(env, handler, { handler.discard(it, env.epoch) }) {
            check(handler.enqueue(SERVER, env.epoch, RatingItemType.SONG, "s1", 4, 1L))
        }
    }

    private fun bookmarkDeletion(env: Env) = BookmarkDeletionOutbox(env.database, env.store, env.changes, env.client, env.factory)

    private fun position(env: Env): Owner {
        val deletion = bookmarkDeletion(env)
        val handler = BookmarkPositionOutbox(env.database, env.changes, deletion, env.client) {}
        return outbox(env, handler, { handler.discard(it, env.epoch) }) {
            val operation = deletion.key("b1")
            env.database.outboxDao().put(OutboxEntry(SERVER, operation, "position-1", BookmarkPositionOutbox.KIND, operation,
                """{"id":"b1","position":1000,"timestamp":1,"pending":true}""", 1, 1, 0, "pending"))
        }
    }

    private fun positionDeletion(env: Env): Owner {
        val handler = bookmarkDeletion(env)
        return outbox(env, handler, { handler.discard(it, env.epoch) }) {
            check(handler.complete(SERVER, env.epoch, "b1", "b1", null))
        }
    }

    private fun play(env: Env): Owner {
        val handler = PlayReportOutbox(env.database, env.store, env.changes, env.client, { true }, {})
        return outbox(env, handler, { handler.discard(it, env.epoch) }) {
            check(handler.enqueue(SERVER, env.epoch, "s1", 1L))
        }
    }

    private fun queue(env: Env): Owner {
        val handler = QueueSnapshotOutbox(env.database, env.changes, QueueSnapshotReader(env.factory), env.client, {}, { true }, {})
        return outbox(env, handler, { handler.discard(it, env.epoch) }) {
            check(handler.enqueue(SERVER, env.epoch, QueueSnapshot(listOf("new"), "new", 0)))
        }
    }

    private fun podcast(env: Env, save: suspend (PodcastOutbox) -> Boolean): Owner {
        val handler = PodcastOutbox(env.database.outboxDao(), env.store, env.factory, env.client)
        return outbox(env, handler, { handler.discard(it, env.epoch) }) { check(save(handler)) }
    }

    private fun shareRemoval(env: Env): Owner {
        val handler = ShareRevocation(env.database.outboxDao(), env.store, env.changes, env.factory, env.client)
        return outbox(env, handler, { handler.discard(it, env.epoch) }) { check(handler.enqueue(SERVER, env.epoch, "sh1")) }
    }

    private fun shareEdit(env: Env): Owner {
        val handler = ShareMetadataOutbox(env.database.outboxDao(), env.store, env.factory, env.changes, env.client)
        val owner = outbox(env, handler, { handler.discard(it, env.epoch) }) {
            check(handler.enqueue(SERVER, env.epoch, "sh1", "edited", null, ShareValue("", null)))
        }
        // A share edit has its own Retry.
        return Owner(owner.save, owner.pass, { handler.retry(it.row(), env.epoch) }, owner.discard)
    }

    private fun radio(env: Env, save: suspend (RadioOutbox) -> Boolean): Owner {
        val handler = RadioOutbox(env.database, env.changes, RadioSnapshotReader(env.factory), env.client)
        return outbox(env, handler, { handler.discard(it, env.epoch) }) { check(save(handler)) }
    }

    private fun playlist(env: Env, save: suspend (PlaylistMetadataOutbox) -> Unit): Owner {
        val outbox = PlaylistMetadataOutbox(env.database, env.changes, PlaylistRevision(), env.client, {}, { _, _ -> }) { clock }
        return Owner({ save(outbox) }, { outbox.run(SERVER) },
            { outbox.retry(it.row(), env.epoch) }, { outbox.discard(it.row(), env.epoch) })
    }

    private fun like(env: Env): Owner {
        // The main thread is the one the test blocks: the writer's callbacks run off it.
        val dispatchers = object : DispatcherProvider {
            override val main = Dispatchers.IO
            override val default = Dispatchers.IO
            override val io = Dispatchers.IO
        }
        val intents = FavoriteIntentWriter(env.database, env.changes, {}, env.scope, dispatchers, activeServer = { SERVER })
        val unused = object : FavoriteSender {
            override fun star(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback) = error("not used")
            override fun unstar(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback) = error("not used")
        }
        val processor = FavoriteOutboxProcessor(env.database.favoriteDao(), unused, SyncCoordinator(env.scope), {},
            activeServerId = MutableStateFlow(SERVER), scope = env.scope, dispatchers = dispatchers, nowMillis = { 0L },
            serverSend = FavoriteWriteSender(env.client, env.changes)::send, changes = env.changes, refuse = intents::refuse)
        fun PendingChange.itemKey() = (source as PendingChangeSource.Like).itemKey
        return Owner(
            save = {
                val saved = CompletableDeferred<Boolean>()
                intents.enqueue(SERVER, env.epoch, "s1", null, null, true, null, Consumer { saved.complete(it.saved) })
                check(saved.await())
            },
            pass = { processor.flush() },
            retry = { intents.retry(SERVER, env.epoch, it.itemKey()) },
            discard = { intents.discard(SERVER, env.epoch, it.itemKey()) },
        )
    }

    private fun kinds(): List<Kind> = listOf(
        Kind(LIKE, setOf("star"), ::like),
        Kind("rating", setOf("setRating"), ::rating),
        Kind("position", setOf("createBookmark"), ::position),
        Kind("position deletion", setOf("deleteBookmark"), ::positionDeletion),
        Kind(PLAY, setOf("scrobble"), ::play),
        Kind("queue", setOf("savePlayQueue"), ::queue),
        Kind(NEW_PLAYLIST, setOf("createPlaylist")) { env ->
            playlist(env) { checkNotNull(it.enqueueCreate(SERVER, env.epoch, "new", listOf("s1"))) }
        },
        Kind(SONG_ADDITION, setOf("updatePlaylist", "createPlaylist")) { env ->
            playlist(env) { check(it.enqueueTracks(SERVER, env.epoch, "p1", "append", null, null, listOf(Child("s2")), null)) }
        },
        Kind("playlist name", setOf("updatePlaylist")) { env ->
            playlist(env) { check(it.enqueue(SERVER, env.epoch, "p1", "new", null, null)) }
        },
        Kind("playlist visibility", setOf("updatePlaylist")) { env ->
            playlist(env) { check(it.enqueue(SERVER, env.epoch, "p1", null, true, null)) }
        },
        Kind("playlist deletion", setOf("deletePlaylist")) { env ->
            playlist(env) { check(it.enqueueDelete(SERVER, env.epoch, "p1")) }
        },
        Kind("share removal", setOf("deleteShare"), ::shareRemoval),
        Kind("share edit", setOf("updateShare"), ::shareEdit),
        Kind(NEW_PODCAST, setOf("createPodcastChannel")) { env ->
            podcast(env) { it.add(SERVER, env.epoch, "https://other.test/feed") }
        },
        Kind("channel removal", setOf("deletePodcastChannel")) { env ->
            podcast(env) { it.removeChannel(SERVER, env.epoch, "c1") }
        },
        Kind("episode removal", setOf("deletePodcastEpisode")) { env ->
            podcast(env) { it.removeEpisode(SERVER, env.epoch, "c1", "e1") }
        },
        Kind(NEW_STATION, setOf("createInternetRadioStation")) { env ->
            radio(env) { it.create(SERVER, env.epoch, "new", "https://new.test", null) != null }
        },
        Kind(STATION_EDIT, setOf("updateInternetRadioStation")) { env ->
            radio(env) { it.edit(SERVER, env.epoch, "r1", "edited", "https://stream.test", null) }
        },
        Kind(STATION_DELETION, setOf("deleteInternetRadioStation")) { env ->
            radio(env) { it.delete(SERVER, env.epoch, "r1") }
        },
    )

    private fun kind(name: String) = kinds().single { it.name == name }

    private companion object {
        const val SERVER = "a"
        const val LIKE = "like"
        const val PLAY = "play"
        const val NEW_PLAYLIST = "new playlist"
        const val SONG_ADDITION = "playlist song addition"
        const val NEW_PODCAST = "new podcast"
        const val NEW_STATION = "new station"
        const val STATION_EDIT = "station edit"
        const val STATION_DELETION = "station deletion"
    }
}
