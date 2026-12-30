@file:kotlin.OptIn(ExperimentalOkHttpApi::class) // mockwebserver3 is experimental in OkHttp 5.0.0-alpha.14
@file:OptIn(markerClass = [UnstableApi::class])

package com.gesaracino.cithara.library.playlist

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.outbox.OutboxWriteClient
import com.gesaracino.cithara.library.outbox.PendingChangeState
import com.gesaracino.cithara.library.outbox.UnsentChangesList
import com.gesaracino.cithara.library.remote.LibraryRemoteDataSourceFactory
import com.gesaracino.cithara.library.sync.ServerChangeCounter
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.specification.KnownDeviation
import com.gesaracino.cithara.specification.SpecificationRule
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketPolicy
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress

/**
 * A song added to a playlist on a server that keeps the list, which another device may have changed: what the server
 * holds afterwards, whether the person is asked, and whether the server is read before the song is sent again.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistAddToChangedTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val specification = SpecificationRule()

    private val lock = Any()
    /** The playlist as the server holds it. */
    private var remote = listOf<String>()
    /** The next write is carried out and its answer is lost. */
    private var loseReply = false
    private var writes = 0
    private var readsAfterAWrite = 0

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = synchronized(lock) {
                val url = request.requestUrl!!
                when (url.pathSegments.last()) {
                    "getPlaylist" -> {
                        if (writes > 0) readsAfterAWrite++
                        val entries = remote.joinToString(",") { """{"id":"$it","title":"$it"}""" }
                        json(""","playlist":{"id":"p1","name":"Mix","songCount":${remote.size},"entry":[$entries]}""")
                    }
                    "updatePlaylist" -> {
                        val removed = url.queryParameterValues("songIndexToRemove").map { it!!.toInt() }.toSet()
                        remote = remote.filterIndexed { index, _ -> index !in removed } +
                            url.queryParameterValues("songIdToAdd").map { it!! }
                        written()
                    }
                    "createPlaylist" -> {
                        remote = url.queryParameterValues("songId").map { it!! }
                        written()
                    }
                    else -> json("")
                }
            }

            private fun written(): MockResponse {
                writes++
                if (!loseReply) return json("")
                loseReply = false
                return MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build()
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
    }

    @After
    fun tearDown() {
        mock.shutdown()
    }

    // ==== the phone holds the songs =========================================================================

    @Test
    @KnownDeviation("BS-000-401",
        "^not added without a question: added elsewhere \\[CONFLICT\\], removed elsewhere \\[CONFLICT\\], moved elsewhere \\[CONFLICT\\]$")
    fun aSongIsAddedWithoutAQuestionToAListChangedElsewhere() {
        val asked = mutableListOf<String>()
        for ((label, other) in listOf(
            "added elsewhere" to listOf("a", "b", "c", "x"),
            "removed elsewhere" to listOf("a", "c"),
            "moved elsewhere" to listOf("c", "b", "a"),
        )) withPhone(saved = listOf("a", "b", "c")) { phone ->
            remote = other
            phone.add("n")
            phone.pass()
            val listed = phone.listed()
            // What the other device changed stays; where the new song lands is not promised.
            if (listed.isNotEmpty() || remote.filter { it != "n" } != other || remote.count { it == "n" } != 1) asked += "$label $listed"
        }
        assertTrue("not added without a question: ${asked.joinToString()}", asked.isEmpty())
    }

    @Test
    @KnownDeviation("BS-000-401", "^with duplicates off: the server holds \\[a, b, c, n\\], listed \\[CONFLICT\\]$")
    fun withDuplicatesOffASongTheReadShowsAlreadyThereIsLeftOut() = withPhone(saved = listOf("a", "b", "c")) { phone ->
        remote = listOf("a", "b", "c", "n")
        phone.add("n", "m", duplicates = false)
        phone.pass()
        val listed = phone.listed()
        // Where the new song lands is not promised.
        assertTrue("with duplicates off: the server holds $remote, listed $listed",
            remote.sorted() == listOf("a", "b", "c", "m", "n") && listed.isEmpty())
    }

    @Test
    @KnownDeviation("BS-000-401", "^the playlist was read 0 times after the lost reply$")
    fun afterALostReplyTheServerIsReadBeforeTheSongIsSentAgain() = readsAfterALostReply(saved = listOf("a", "b", "c"))

    // ==== the phone has never loaded the playlist ===========================================================

    @Test fun aPlaylistNeverLoadedIsReadAndTheSongsNotThereAreAddedWithoutAQuestion() = withPhone(saved = null) { phone ->
        remote = listOf("a", "n")
        phone.add("n", "m", duplicates = false)
        phone.pass()
        assertEquals(listOf("a", "m", "n"), remote.sorted())
        assertEquals(emptyList<PendingChangeState>(), phone.listed())
    }

    @Test
    @KnownDeviation("BS-000-402", "^the playlist was read 0 times after the lost reply$")
    fun afterALostReplyAPlaylistNeverLoadedIsReadBeforeTheSongIsSentAgain() = readsAfterALostReply(saved = null)

    // ==== both ==============================================================================================

    @Test fun aSongWhoseConfirmationIsMissingIsNotSentAgainBlindly() {
        for (saved in listOf(listOf("a"), null)) withPhone(saved) { phone ->
            remote = listOf("a")
            phone.add("n")
            loseReply = true
            phone.pass()
            phone.pass()
            assertEquals(1, writes)
            assertEquals(listOf("a", "n"), remote)
        }
    }

    private fun readsAfterALostReply(saved: List<String>?) = withPhone(saved) { phone ->
        remote = listOf("a", "b", "c")
        phone.add("n")
        loseReply = true
        phone.pass()
        check(writes == 1 && remote == listOf("a", "b", "c", "n")) { "set-up: $writes writes, the server holds $remote" }
        readsAfterAWrite = 0
        phone.pass()
        assertTrue("the playlist was read $readsAfterAWrite times after the lost reply", readsAfterAWrite > 0)
        assertEquals("the song was sent again although the read shows it", listOf("a", "b", "c", "n"), remote)
    }

    // ==== the phone =========================================================================================

    private class Phone(private val database: AppDatabase, private val saved: List<String>?) {
        private var now = 1_000L
        private val changes = ServerChangeCounter()
        private val outbox = PlaylistMetadataOutbox(database, changes, PlaylistRevision(),
            OutboxWriteClient(LibraryRemoteDataSourceFactory(database.serverDao())), {}, { _, _ -> }) { now }

        suspend fun add(vararg ids: String, duplicates: Boolean = true) {
            val additions = ids.map(::Child)
            val observed = saved?.map(::Child)
            check(outbox.enqueueTracks(SERVER, changes.current(SERVER), "p1", "append", observed, observed?.plus(additions),
                additions, null, allowDuplicates = duplicates)) { "set-up: the addition was not queued" }
        }

        /** A delivery pass, later than any wait of the one before. */
        suspend fun pass() {
            outbox.run(SERVER)
            now += 3_600_000
        }

        suspend fun listed(): List<PendingChangeState> = UnsentChangesList({ database }).list(SERVER).map { it.state }
    }

    /** A phone that holds the songs [saved] of the playlist, or has never loaded it (null). */
    private fun withPhone(saved: List<String>?, block: suspend (Phone) -> Unit) {
        synchronized(lock) {
            remote = saved.orEmpty()
            loseReply = false
            writes = 0
            readsAfterAWrite = 0
        }
        val database = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        try {
            database.serverDao().insertNew(Server(SERVER, SERVER, "synthetic", "synthetic",
                mock.url("/").toString().trimEnd('/'), 0, false, null))
            val playlist = Playlist("p1", "Mix").apply { songCount = saved?.size ?: 0 }
            database.playlistDao().insertIfAbsentFor(SERVER, playlist)
            if (saved != null) PlaylistDetailStore(database).save(SERVER, playlist, saved.map(::Child))
            runBlocking { block(Phone(database, saved)) }
        } finally {
            database.close()
        }
    }

    private fun json(extra: String) = MockResponse.Builder().addHeader("Content-Type", "application/json")
        .body("""{"subsonic-response":{"status":"ok","version":"1.16.1"$extra}}""").build()

    private companion object {
        const val SERVER = "a"
    }
}
