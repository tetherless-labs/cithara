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
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A change of a playlist's songs that may have reached the server (the write was answered 303, 502, 503 or 504), and
 * the read the app makes before it tries again. Production outbox, write client and Room against a local server.
 */
@RunWith(AndroidJUnit4::class)
class PlaylistSongsRefusedReadTest {
    private val mock = MockWebServer()

    @get:Rule
    val subsonic = SubsonicClientRule.forMockServer(mock)

    @get:Rule
    val specification = SpecificationRule()

    @Volatile private var writeStatus = 303
    @Volatile private var readAnswer: () -> MockResponse = ::savedList
    private val written = CopyOnWriteArrayList<String>()

    @Before
    fun setUp() {
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (val operation = request.requestUrl!!.pathSegments.last()) {
                    "getPlaylist" -> readAnswer()
                    "updatePlaylist", "createPlaylist" -> {
                        written += operation
                        page(writeStatus)
                    }
                    else -> json("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
                }
            }
        }
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
    }

    @After
    fun tearDown() {
        mock.shutdown()
    }

    @Test
    @KnownDeviation("BS-003-009",
        "^Not accepted because of a refused read: addition after 303, 502, 503, 504; removal after 303, 502, 503, 504$")
    fun aRefusedReadNeverEndsASongChangeThatMayHaveArrivedAsNotAccepted() {
        val refused = mutableListOf<String>()
        for (action in listOf("addition", "removal")) {
            val statuses = WRITE_STATUSES.filter { status ->
                afterTheRead(action, status) { page(403) } == PendingChangeState.REFUSED
            }
            if (statuses.isNotEmpty()) refused += "$action after ${statuses.joinToString()}"
        }
        assertTrue("Not accepted because of a refused read: ${refused.joinToString("; ")}", refused.isEmpty())
    }

    @Test fun aFailedReadNeverEndsASongChangeThatMayHaveArrivedAsNotAccepted() {
        val failures: List<Pair<String, () -> MockResponse>> = listOf(
            "500" to { page(500) },
            "no answer" to { MockResponse.Builder().socketPolicy(SocketPolicy.DisconnectAfterRequest).build() },
        )
        val wrong = mutableListOf<String>()
        for (action in listOf("addition", "removal")) for (status in WRITE_STATUSES) for ((label, read) in failures) {
            val state = afterTheRead(action, status, read)
            if (state == PendingChangeState.REFUSED) wrong += "$action after $status, read $label: $state"
        }
        assertEquals("", wrong.joinToString("\n"))
    }

    /**
     * One change of the saved list x, y whose write is answered [status], then a second pass at which the read before
     * the next attempt is answered [read]. Returns how the change is listed. Nothing is written twice either way.
     */
    private fun afterTheRead(action: String, status: Int, read: () -> MockResponse): PendingChangeState {
        writeStatus = status
        readAnswer = ::savedList
        written.clear()
        val database: AppDatabase = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        try {
            database.serverDao().insertNew(Server(SERVER, SERVER, "synthetic", "synthetic",
                mock.url("/").toString().trimEnd('/'), 0, false, null))
            val playlist = Playlist("p1", "Mix").apply { songCount = 2 }
            database.playlistDao().insertIfAbsentFor(SERVER, playlist)
            val saved = listOf(Child("x"), Child("y"))
            PlaylistDetailStore(database).save(SERVER, playlist, saved)
            var now = 1_000L
            val changes = ServerChangeCounter()
            val client = OutboxWriteClient(LibraryRemoteDataSourceFactory(database.serverDao()))
            val outbox = PlaylistMetadataOutbox(database, changes, PlaylistRevision(), client, {}, { _, _ -> }) { now }
            return runBlocking {
                val epoch = changes.current(SERVER)
                check(
                    if (action == "addition") outbox.enqueueTracks(SERVER, epoch, "p1", "append", saved, saved + Child("z"),
                        listOf(Child("z")), null)
                    else outbox.enqueueTracks(SERVER, epoch, "p1", "remove", saved, listOf(Child("x")), emptyList(), 1)
                ) { "set-up: the $action was not queued" }
                suspend fun state() = UnsentChangesList({ database }).list(SERVER).single().state
                outbox.run(SERVER)
                check(written.size == 1 && state() != PendingChangeState.REFUSED) {
                    "set-up: $action after $status: ${written.size} writes, ${state()}"
                }
                readAnswer = read
                now += 3_600_000
                outbox.run(SERVER)
                check(written.size == 1) { "$action after $status: written ${written.size} times" }
                state()
            }
        } finally {
            database.close()
        }
    }

    private fun savedList(): MockResponse = json(
        """{"subsonic-response":{"status":"ok","version":"1.16.1","playlist":{"id":"p1","name":"Mix","songCount":2,""" +
            """"entry":[{"id":"x","title":"x"},{"id":"y","title":"y"}]}}}""")

    private fun json(body: String) =
        MockResponse.Builder().addHeader("Content-Type", "application/json").body(body).build()

    private fun page(status: Int) =
        MockResponse.Builder().code(status).addHeader("Content-Type", "text/plain").body("error page").build()

    private companion object {
        const val SERVER = "a"
        val WRITE_STATUSES = listOf(303, 502, 503, 504)
    }
}
