@file:kotlin.OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@file:OptIn(markerClass = [UnstableApi::class])

package com.gesaracino.cithara.library.outbox

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.core.coroutines.DispatcherProvider
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.interfaces.StarCallback
import com.gesaracino.cithara.library.album.toSongEntity
import com.gesaracino.cithara.library.favorites.FavoriteIntentWriter
import com.gesaracino.cithara.library.favorites.FavoriteOutboxProcessor
import com.gesaracino.cithara.library.favorites.FavoriteSender
import com.gesaracino.cithara.library.favorites.FavoriteWriteSender
import com.gesaracino.cithara.library.playlist.PlaylistDetailStore
import com.gesaracino.cithara.library.playlist.PlaylistMetadataOutbox
import com.gesaracino.cithara.library.playlist.PlaylistRevision
import com.gesaracino.cithara.library.queue.QueueSnapshot
import com.gesaracino.cithara.library.queue.QueueSnapshotOutbox
import com.gesaracino.cithara.library.queue.QueueSnapshotReader
import com.gesaracino.cithara.library.radio.RadioOutbox
import com.gesaracino.cithara.library.radio.RadioSnapshotReader
import com.gesaracino.cithara.library.rating.RatingItemType
import com.gesaracino.cithara.library.rating.RatingOutbox
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.shares.ShareMetadataOutbox
import com.gesaracino.cithara.library.shares.ShareValue
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.library.sync.SyncCoordinator
import com.gesaracino.cithara.model.InternetRadioStationCache
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.InternetRadioStation
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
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
import java.util.function.Consumer

/**
 * After changes made while nothing was delivered, and after a question is answered, the server holds the person's last
 * choice, the phone shows what the server holds and nothing waits. The server here is a stand-in that keeps what it is
 * told; what real servers make of the same writes is the integration suites' subject.
 */
@RunWith(AndroidJUnit4::class)
class PhoneAndServerEndEqualTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val specification = SpecificationRule()

    private val server = StandIn()

    @Before
    fun setUp() {
        mock.dispatcher = server
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
    }

    @After
    fun tearDown() {
        mock.shutdown()
    }

    // ==== without a question ================================================================================

    @Test fun theLastChoiceOfSeveralMadeBeforeDeliveryIsWhatBothSidesHoldAfterwards() = withPhone { phone ->
        phone.like("s1", true)
        phone.like("s1", false)
        phone.like("s2", true)
        phone.rate(4)
        phone.rate(2)
        phone.rename("first")
        phone.rename("second")

        phone.deliver()

        assertEquals(setOf("s2"), server.starred)
        assertEquals(2, server.rating)
        assertEquals("second", server.name)
        assertEquals(listOf(false, true), listOf(phone.heartFilled("s1"), phone.heartFilled("s2")))
        assertEquals(2, phone.shownRating())
        assertEquals("second", phone.shownName())
        assertEquals(emptyList<PendingChangeState>(), phone.listed())
    }

    // ==== after a question ==================================================================================

    @Test fun aReorderOfAListChangedElsewhereEndsEqualWhicheverAnswerIsGiven() {
        for (applyMine in listOf(true, false)) withPhone { phone ->
            check(phone.playlist.enqueueTracks(SERVER, phone.epoch, "p1", "replace", songs("a", "b"), songs("b", "a"),
                emptyList(), null))
            server.songs = listOf("a", "b", "x")
            phone.deliver()
            assertEquals("answer mine=$applyMine: a question", listOf(PendingChangeState.CONFLICT), phone.listed())

            assertTrue(phone.answerPlaylist(applyMine))
            phone.deliver()

            assertEquals(if (applyMine) listOf("b", "a") else listOf("a", "b", "x"), server.songs)
            assertEquals("answer mine=$applyMine: phone", server.songs, phone.shownSongs())
            assertEquals("answer mine=$applyMine: waiting", emptyList<PendingChangeState>(), phone.listed())
        }
    }

    @Test fun aRenameInDoubtEndsEqualWhicheverAnswerIsGiven() {
        for (applyMine in listOf(true, false)) withPhone { phone ->
            phone.rename("mine")
            server.failNextWrite = true
            phone.deliver()
            server.name = "theirs"
            phone.deliver()
            assertEquals("answer mine=$applyMine: a question", 1, phone.listed().size)

            assertTrue(phone.answerPlaylist(applyMine))
            phone.deliver()

            assertEquals(if (applyMine) "mine" else "theirs", server.name)
            assertEquals("answer mine=$applyMine: phone", server.name, phone.shownName())
            assertEquals("answer mine=$applyMine: waiting", emptyList<PendingChangeState>(), phone.listed())
        }
    }

    /**
     * "Keep server copy" leaves the server as it is and nothing waiting. That the player then shows that queue is not
     * part of this delivery layer and is not asserted here.
     */
    @Test fun aQueueChangedElsewhereEndsAsAnsweredAndNothingWaits() {
        for (keepDevice in listOf(true, false)) withPhone { phone ->
            check(phone.queue.enqueue(SERVER, phone.epoch, QueueSnapshot(listOf("a"), "a", 0)))
            phone.deliver()
            server.queue = listOf("elsewhere")
            check(phone.queue.enqueue(SERVER, phone.epoch, QueueSnapshot(listOf("b"), "b", 0)))
            phone.deliver()
            assertEquals("keep device=$keepDevice: a question", listOf(PendingChangeState.CONFLICT), phone.listed())

            val row = phone.database.outboxDao().forKindSync(SERVER, phone.queue.kind).single()
            assertTrue(phone.queue.resolve(SERVER, phone.epoch, row.revision, keepDevice))
            phone.deliver()

            assertEquals(if (keepDevice) listOf("b") else listOf("elsewhere"), server.queue)
            assertEquals("keep device=$keepDevice: waiting", emptyList<PendingChangeState>(), phone.listed())
        }
    }

    /** A share edit is compared with the server only after a first attempt: that one is not carried out. */
    @Test fun aShareEditInDoubtEndsEqualWhetherMineIsAppliedOrDiscarded() {
        for (applyMine in listOf(true, false)) withPhone { phone ->
            check(phone.share.enqueue(SERVER, phone.epoch, "sh1", "mine", null, ShareValue("", null)))
            server.failNextWrite = true
            phone.deliver()
            server.description = "theirs"
            phone.deliver()
            val row = phone.database.outboxDao().forKindSync(SERVER, phone.share.kind).single()
            assertEquals("answer mine=$applyMine: a question", 1, phone.listed().size)

            assertTrue(if (applyMine) phone.share.retry(row, phone.epoch) else phone.share.discard(row, phone.epoch))
            phone.deliver()

            assertEquals(if (applyMine) "mine" else "theirs", server.description)
            // With nothing waiting, the phone shows the server's list as it is.
            assertEquals("answer mine=$applyMine: waiting", emptyList<PendingChangeState>(), phone.listed())
        }
    }

    @Test fun aStationEditedElsewhereShowsTheServersStationOnceTheEditIsDiscarded() = withPhone { phone ->
        check(phone.radio.edit(SERVER, phone.epoch, "r1", "mine", "https://stream.test", null))
        server.station = "theirs"
        phone.deliver()
        assertEquals("a question", listOf(PendingChangeState.CONFLICT), phone.listed())

        val row = phone.database.outboxDao().forKindSync(SERVER, phone.radio.kind).single()
        assertTrue(phone.radio.discard(row, phone.epoch))
        phone.deliver()

        assertEquals("theirs", server.station)
        assertEquals("theirs", RadioOutbox.overlay(phone.database, SERVER,
            listOf(InternetRadioStation(id = "r1", name = server.station, streamUrl = "https://stream.test"))).single().name)
        assertEquals(emptyList<PendingChangeState>(), phone.listed())
    }

    // ==== where the app differs =============================================================================

    @Test
    @KnownDeviation("BS-003-014", "^phone and server differ: heart filled=true, liked on the server=false$")
    fun aLikeOfAnItemTheServerNoLongerHasLeavesPhoneAndServerEqual() = withPhone { phone ->
        server.gone = true
        phone.like("s1", true)
        phone.deliver()
        val filled = phone.heartFilled("s1")
        val onServer = "s1" in server.starred
        assertTrue("phone and server differ: heart filled=$filled, liked on the server=$onServer", filled == onServer)
    }

    // ==== the stand-in server ===============================================================================

    private class StandIn : Dispatcher() {
        @Volatile var starred = emptySet<String>()
        @Volatile var rating = 0
        @Volatile var name = "Old"
        @Volatile var songs = listOf("a", "b")
        @Volatile var queue = emptyList<String>()
        @Volatile var description = ""
        @Volatile var station = "original"
        /** The songs cannot be liked any more: error 70. */
        @Volatile var gone = false
        /** The next write is not carried out and its answer does not say so. */
        @Volatile var failNextWrite = false

        @Synchronized
        override fun dispatch(request: RecordedRequest): MockResponse {
            val url = request.requestUrl!!
            val operation = url.pathSegments.last()
            fun all(name: String) = url.queryParameterValues(name).map { it!! }
            fun one(name: String) = url.queryParameter(name)
            if (failNextWrite && !operation.startsWith("get")) {
                failNextWrite = false
                return MockResponse.Builder().code(500).body("error page").build()
            }
            val answer = when (operation) {
                "star" -> {
                    if (gone) return json("""{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":70,"message":"Song not found"}}}""")
                    starred = starred + all("id")
                    ""
                }
                "unstar" -> { starred = starred - all("id").toSet(); "" }
                "setRating" -> { rating = one("rating")!!.toInt(); "" }
                "getPlaylist" -> {
                    val entries = songs.joinToString(",") { """{"id":"$it","title":"$it"}""" }
                    // The server names its type, as the ones the app is used with do: Navidrome keeps the visibility.
                    ""","type":"navidrome","playlist":{"id":"p1","name":"$name","songCount":${songs.size},"entry":[$entries]}"""
                }
                "updatePlaylist" -> {
                    one("name")?.let { name = it }
                    val removed = all("songIndexToRemove").map { it.toInt() }.toSet()
                    songs = songs.filterIndexed { index, _ -> index !in removed } + all("songIdToAdd")
                    ""
                }
                "createPlaylist" -> { songs = all("songId"); "" }
                "getPlayQueue" -> {
                    if (queue.isEmpty()) "" else {
                        val entries = queue.joinToString(",") { """{"id":"$it"}""" }
                        ""","playQueue":{"entry":[$entries],"current":"${queue.first()}","position":0}"""
                    }
                }
                "savePlayQueue" -> { queue = all("id"); "" }
                "getShares" -> ""","shares":{"share":[{"id":"sh1","url":"https://share.test/sh1","description":"$description"}]}"""
                "updateShare" -> { description = one("description").orEmpty(); "" }
                "getInternetRadioStations" ->
                    ""","internetRadioStations":{"internetRadioStation":[{"id":"r1","name":"$station","streamUrl":"https://stream.test"}]}"""
                "updateInternetRadioStation" -> { station = one("name")!!; "" }
                else -> ""
            }
            return json("""{"subsonic-response":{"status":"ok","version":"1.16.1"$answer}}""")
        }

        private fun json(body: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()
    }

    // ==== the phone =========================================================================================

    private class Phone(val database: AppDatabase, val scope: CoroutineScope) {
        private var now = 1_000L
        private val changes = ServerChangeCounter()
        private val store = OutboxStore(database, changes)
        private val factory = LibraryRemoteDataSourceFactory(database.serverDao())
        private val client = OutboxWriteClient(factory)
        val epoch get() = changes.current(SERVER)

        private val dispatchers = object : DispatcherProvider {
            override val main = Dispatchers.IO
            override val default = Dispatchers.IO
            override val io = Dispatchers.IO
        }
        private val likes = FavoriteIntentWriter(database, changes, {}, scope, dispatchers, activeServer = { SERVER })
        private val likeSender = FavoriteOutboxProcessor(database.favoriteDao(), object : FavoriteSender {
            override fun star(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback) = error("not used")
            override fun unstar(id: String?, albumId: String?, artistId: String?, starCallback: StarCallback) = error("not used")
        }, SyncCoordinator(scope), {}, activeServerId = MutableStateFlow(SERVER), scope = scope, dispatchers = dispatchers,
            nowMillis = { 0L }, serverSend = FavoriteWriteSender(client, changes)::send, changes = changes, refuse = likes::refuse)

        private val ratings = RatingOutbox(database, store, changes, client)
        val queue = QueueSnapshotOutbox(database, changes, QueueSnapshotReader(factory), client, {}, { true }, {})
        val share = ShareMetadataOutbox(database.outboxDao(), store, factory, changes, client)
        val radio = RadioOutbox(database, changes, RadioSnapshotReader(factory), client)
        val playlist = PlaylistMetadataOutbox(database, changes, PlaylistRevision(), client, {}, { _, _ -> }) { now }
        private val delivery = OutboxProcessor(database.outboxDao(), store, changes, listOf(ratings, queue, share, radio))

        suspend fun like(song: String, star: Boolean) {
            val saved = CompletableDeferred<Boolean>()
            likes.enqueue(SERVER, epoch, song, null, null, star, null, Consumer { saved.complete(it.saved) })
            check(saved.await()) { "set-up: the like was not saved" }
        }

        suspend fun rate(stars: Int) = check(ratings.enqueue(SERVER, epoch, RatingItemType.SONG, "s1", stars, 1L))

        suspend fun rename(name: String) = check(playlist.enqueue(SERVER, epoch, "p1", name, null, null))

        /** One pass of every delivery, later than any wait of the one before. */
        suspend fun deliver() {
            likeSender.flush()
            delivery.run(SERVER)
            playlist.run(SERVER)
            now += 3_600_000
        }

        suspend fun answerPlaylist(applyMine: Boolean): Boolean {
            val row = database.outboxDao().forKey(SERVER, PlaylistMetadataOutbox.key("p1")).first()
            return playlist.resolve(SERVER, epoch, "p1", row.operationId, row.revision, applyMine)
        }

        suspend fun listed(): List<PendingChangeState> = UnsentChangesList({ database }).list(SERVER).map { it.state }
        suspend fun heartFilled(song: String) = database.librarySongDao().getSong(SERVER, song)?.starred != null
        suspend fun shownRating() = database.userItemStateDao().get(SERVER, "SONG", "s1")?.rating
        fun shownName() = database.playlistDao().getPlaylistName(SERVER, "p1")
        fun shownSongs() = (PlaylistDetailStore.readProjection(database, SERVER, "p1")
            ?: PlaylistDetailStore.readSnapshot(database, SERVER, "p1"))!!.map { it.id }
    }

    private fun songs(vararg ids: String) = ids.map(::Child)

    /** A phone that has loaded the playlist "Old" (songs a, b) and the station "original". */
    private fun withPhone(block: suspend (Phone) -> Unit) {
        server.apply {
            starred = emptySet(); rating = 0; name = "Old"; songs = listOf("a", "b"); queue = emptyList()
            description = ""; station = "original"; gone = false; failNextWrite = false
        }
        val database = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            database.serverDao().insertNew(Server(SERVER, SERVER, "synthetic", "synthetic",
                mock.url("/").toString().trimEnd('/'), 0, false, null))
            runBlocking {
                database.librarySongDao().upsertSongs(listOf("s1", "s2").map { id ->
                    Child(id).apply { title = id }.toSongEntity(SERVER, null, 1)
                })
            }
            val playlist = Playlist("p1", "Old").apply { songCount = 2 }
            database.playlistDao().insertIfAbsentFor(SERVER, playlist)
            PlaylistDetailStore(database).save(SERVER, playlist, songs("a", "b"))
            database.internetRadioStationDao().insertFor(SERVER,
                InternetRadioStationCache(id = "r1", name = "original", streamUrl = "https://stream.test"))
            runBlocking { withTimeout(30_000) { block(Phone(database, scope)) } }
        } finally {
            scope.cancel()
            database.close()
        }
    }

    private companion object {
        const val SERVER = "a"
    }
}
