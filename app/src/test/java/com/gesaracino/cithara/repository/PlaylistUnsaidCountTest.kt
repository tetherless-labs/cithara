package com.gesaracino.cithara.repository

import android.os.Looper
import androidx.annotation.OptIn
import androidx.arch.core.executor.testing.InstantTaskExecutorRule
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.gesaracino.cithara.App
import com.gesaracino.cithara.database.AppDatabase
import com.gesaracino.cithara.database.TestDatabases
import com.gesaracino.cithara.library.playlist.PlaylistCatalogueGateway
import com.gesaracino.cithara.library.playlist.PlaylistDetailStore
import com.gesaracino.cithara.model.Server
import com.gesaracino.cithara.subsonic.models.Child
import com.gesaracino.cithara.subsonic.models.Playlist
import com.gesaracino.cithara.testutil.subsonic.SubsonicClientRule
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.ExperimentalOkHttpApi
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.whenever
import org.robolectric.Shadows.shadowOf
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * A playlist answer without tracks empties the saved playlist only if it says that there are none: a song count of 0
 * that was sent. A count left out or sent as `null` reads as 0 in the model. Real client, real Room, every read that is saved.
 */
@RunWith(AndroidJUnit4::class)
@kotlin.OptIn(ExperimentalOkHttpApi::class)
@OptIn(markerClass = [UnstableApi::class])
class PlaylistUnsaidCountTest {
    private val mock = MockWebServer()
    @get:Rule val subsonic = SubsonicClientRule.forMockServer(mock, serverId = SERVER)
    @get:Rule val instant = InstantTaskExecutorRule()
    private lateinit var database: AppDatabase
    private var before: AppDatabase? = null
    private val field = AppDatabase::class.java.getDeclaredField("instance").apply { isAccessible = true }

    @Before fun setUp() {
        mock.start(InetAddress.getByName("127.0.0.1"), 0)
        subsonic.signIn()
        database = TestDatabases.inMemory(ApplicationProvider.getApplicationContext())
        before = field.get(null) as AppDatabase?
        field.set(null, database)
        onWorker {
            database.serverDao().insertNew(Server(SERVER, SERVER, "user", "secret", "https://example.test", 0, false, null))
            PlaylistDetailStore(database).save(SERVER, Playlist("p", "Mix").apply { songCount = 2 }, listOf(Child("x"), Child("y")))
        }
    }

    @After fun tearDown() {
        // After a failed assertion a request may still be held; the server cannot close with it.
        heldRequests.forEach { it.release.countDown() }
        mock.shutdown()
        field.set(null, before)
        database.close()
    }

    private fun <T> onWorker(work: () -> T): T {
        var result: Result<T>? = null
        val thread = Thread { result = runCatching(work) }
        thread.start()
        thread.join()
        return result!!.getOrThrow()
    }

    private fun repository(): PlaylistRepository {
        val gateway = mock(PlaylistCatalogueGateway::class.java)
        doAnswer { it.getArgument<Runnable>(2).run(); true }.whenever(gateway).commitDetailBlocking(any(), any(), any())
        return object : PlaylistRepository() {
            override fun catalogueGateway() = gateway
            override fun executeCacheWrite(work: Runnable) { onWorker { work.run() } }
        }
    }

    private fun response(members: String) = MockResponse.Builder().addHeader("Content-Type", "application/json").body(
        """{"subsonic-response":{"status":"ok","version":"1.16.1","playlist":{"id":"p","name":"Mix","duration":0$members}}}"""
    ).build()

    private fun answer(members: String) = mock.enqueue(response(members))

    /** A request the server holds until [answer] is called. */
    private class Held {
        val release = CountDownLatch(1)
        @Volatile var members = ""
        fun answer(value: String) { members = value; release.countDown() }
    }

    private val heldRequests = CopyOnWriteArrayList<Held>()

    private fun holdRequests(): LinkedBlockingQueue<Held> {
        val arrived = LinkedBlockingQueue<Held>()
        mock.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val held = Held()
                heldRequests.add(held)
                arrived.put(held)
                check(held.release.await(20, TimeUnit.SECONDS)) { "A held answer was never released" }
                return response(held.members)
            }
        }
        return arrived
    }

    private fun await(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (!done()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < end) { "Timed out waiting for $what" }
            Thread.sleep(5)
        }
    }

    /** Reader 1, the plain one: it has no outcome, so the answer is the published list. */
    private fun plain() {
        val songs = repository().getPlaylistSongs("p", false, null)
        await("the songs") { songs.value != null }
    }

    /** Reader 2, the pull. True when it reports a failed load. */
    private fun pull(): Boolean {
        var failed: Boolean? = null
        repository().getPlaylistSongs("p", null, null) { failed = it }
        await("the outcome") { failed != null }
        return failed!!
    }

    /** Reader 3, the opening of the page. True when it reports a failed load. */
    private fun opening(): Boolean {
        var failed: Boolean? = null
        repository().getPlaylistSongsOrSaved("p", null, {}) { failed = it }
        await("the outcome") { failed != null }
        return failed!!
    }

    private fun saved(): Saved = onWorker {
        Saved(
            database.playlistDao().getAllSync(SERVER).single().songCount,
            database.playlistSongDao().getSongsForPlaylistSync(SERVER, "p").map { it.id },
            PlaylistDetailStore.readSnapshot(database, SERVER, "p")?.map { it.id },
            PlaylistDetailStore.readProjection(database, SERVER, "p")?.map { it.id },
        )
    }

    private data class Saved(val count: Int, val rows: List<String>, val copy: List<String>?, val waiting: List<String>?)

    private val untouched = Saved(2, listOf("x", "y"), listOf("x", "y"), null)
    private val emptied = Saved(0, emptyList(), emptyList(), null)

    private fun keepsEverything(members: String) {
        answer(members); plain()
        assertEquals("plain reader, $members", untouched, saved())
        answer(members)
        assertEquals("pull reports a failure, $members", true, pull())
        assertEquals("pull, $members", untouched, saved())
        answer(members)
        assertEquals("opening reports a failure, $members", true, opening())
        assertEquals("opening, $members", untouched, saved())
    }

    @Test fun aMissingCountChangesNothing() = keepsEverything("")
    @Test fun aNullCountChangesNothing() = keepsEverything(""","songCount":null""")
    @Test fun anEmptyTrackListWithoutACountChangesNothing() = keepsEverything(""","entry":[]""")
    @Test fun aNullTrackListWithoutACountChangesNothing() = keepsEverything(""","entry":null""")

    @Test fun aCountOfZeroEmptiesItThroughThePlainReader() {
        answer(""","songCount":0"""); plain()
        assertEquals(emptied, saved())
    }

    @Test fun aCountOfZeroEmptiesItThroughThePull() {
        answer(""","songCount":0""")
        assertEquals(false, pull())
        assertEquals(emptied, saved())
    }

    @Test fun aCountOfZeroEmptiesItThroughTheOpening() {
        answer(""","songCount":0,"entry":[]""")
        assertEquals(false, opening())
        assertEquals(emptied, saved())
    }

    @Test fun aRealListIsSavedByEachReader() {
        for ((index, read) in listOf<() -> Unit>({ plain() }, { assertEquals(false, pull()) }, { assertEquals(false, opening()) }).withIndex()) {
            val id = "n$index"
            answer(""","songCount":1,"entry":[{"id":"$id"}]""")
            read()
            assertEquals(Saved(1, listOf(id), listOf(id), null), saved())
        }
    }

    /** A queued track change, as the outbox saves it: its list stays whatever the answer says. */
    private fun queueAChange() = onWorker { kotlinx.coroutines.runBlocking {
        database.outboxDao().put(com.gesaracino.cithara.database.outbox.OutboxEntry(
            SERVER, "op", "r", com.gesaracino.cithara.library.playlist.PlaylistMetadataOutbox.TRACKS,
            com.gesaracino.cithara.library.playlist.PlaylistMetadataOutbox.key("p"), "{}", 1, 1, 0, "pending"))
        database.librarySavedSongListDao().saveSync(com.gesaracino.cithara.database.library.entity.LibrarySavedSongListEntity(
            SERVER, PlaylistDetailStore.projectionKey("p"), """[{"id":"x"},{"id":"y"},{"id":"z"}]""", 1))
    } }

    @Test fun aWaitingChangeSurvivesAMissingAndAZeroCount() {
        queueAChange()
        val waiting = listOf("x", "y", "z")
        answer("")
        assertEquals(true, pull())
        assertEquals(untouched.copy(waiting = waiting), saved())
        answer(""","songCount":0""")
        assertEquals(false, pull())
        assertEquals(emptied.copy(waiting = waiting), saved())
        assertEquals(1, onWorker { kotlinx.coroutines.runBlocking { database.outboxDao().forKey(SERVER, com.gesaracino.cithara.library.playlist.PlaylistMetadataOutbox.key("p")).size } })
    }

    /** The add-to-playlist read: the same answer is a failed read there, so the add is queued as unchecked. */
    @Test fun theReadBeforeAnAddTakesAnUnsaidCountAsFailed() {
        for ((members, expected) in listOf(
            "" to AddToPlaylistRead.Fetch.FAILURE,
            ""","songCount":null""" to AddToPlaylistRead.Fetch.FAILURE,
            ""","entry":[]""" to AddToPlaylistRead.Fetch.FAILURE,
            ""","songCount":0""" to AddToPlaylistRead.Fetch.ANSWER,
            ""","songCount":1,"entry":[{"id":"n"}]""" to AddToPlaylistRead.Fetch.ANSWER,
        )) {
            answer(members)
            val read = onWorker { App.getSubsonicClientInstance(false).playlistClient.getPlaylistFresh("p").execute() }
            assertEquals(members, expected, PlaylistRepository.classifyRead(read, "p", true))
        }
    }

    /** A refused answer does not count as used: the good answer of a read sent before it is still saved. */
    private fun aRefusedNewerAnswerLeavesTheOlderOneUsable(newer: (PlaylistRepository, () -> Unit) -> Unit) {
        val arrived = holdRequests()
        var olderFailed: Boolean? = null
        var newerDone = false
        repository().getPlaylistSongs("p", null, null) { olderFailed = it }
        val older = checkNotNull(arrived.poll(20, TimeUnit.SECONDS))
        newer(repository()) { newerDone = true }
        val later = checkNotNull(arrived.poll(20, TimeUnit.SECONDS))
        later.answer("")
        await("the newer outcome") { newerDone }
        assertEquals(untouched, saved())
        older.answer(""","songCount":1,"entry":[{"id":"n"}]""")
        await("the older outcome") { olderFailed != null }
        assertEquals(false, olderFailed)
        assertEquals(Saved(1, listOf("n"), listOf("n"), null), saved())
    }

    @Test fun aRefusedNewerPullLeavesTheOlderAnswerUsable() = aRefusedNewerAnswerLeavesTheOlderOneUsable { repository, done ->
        repository.getPlaylistSongs("p", null, null) { done() }
    }

    @Test fun aRefusedNewerOpeningLeavesTheOlderAnswerUsable() = aRefusedNewerAnswerLeavesTheOlderOneUsable { repository, done ->
        repository.getPlaylistSongsOrSaved("p", null, {}) { done() }
    }

    @Test fun aRefusedNewerPlainReadLeavesTheOlderAnswerUsable() = aRefusedNewerAnswerLeavesTheOlderOneUsable { repository, done ->
        repository.getPlaylistSongs("p", false, null).observeForever { done() }
    }

    private companion object { const val SERVER = "srv-unsaid-count" }
}
